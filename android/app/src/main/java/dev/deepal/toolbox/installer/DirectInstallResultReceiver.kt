package dev.deepal.toolbox.installer

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.update.UpdatePreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import java.util.concurrent.ConcurrentHashMap

/**
 * Shizuku 直装会话的系统结果回调。
 * Manifest 中 exported=false；PendingIntent 必须使用显式组件，配合会话级 requestToken 防止伪造/迟到结果。
 */
class DirectInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val app = context.applicationContext
        handleResult(
            sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1),
            requestToken = intent.getStringExtra(EXTRA_REQUEST_TOKEN),
            status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE),
            message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty(),
            flagged = intent.getBooleanExtra(EXTRA_RELAUNCH_SELF, false),
            consumePendingSelfRelaunch = { UpdatePreferences.consumePendingSelfRelaunch(app) },
            wasRecentlyTriggered = { SelfRelaunchHelper.wasRecentlyTriggered() },
            relaunchSelf = {
                val pending = goAsync()
                Thread({
                    try {
                        SelfRelaunchHelper.relaunchMainActivity(app, "install_result")
                    } finally {
                        runCatching { pending.finish() }
                    }
                }, "deepal-self-relaunch").apply { isDaemon = true }.start()
            }
        )
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "dev.deepal.toolbox.installer.ACTION_DIRECT_INSTALL_RESULT"
        const val EXTRA_REQUEST_TOKEN = "dev.deepal.toolbox.installer.EXTRA_REQUEST_TOKEN"
        const val EXTRA_RELAUNCH_SELF = "dev.deepal.toolbox.installer.EXTRA_RELAUNCH_SELF"

        /**
         * 构造系统安装器回调用的显式 PendingIntent；Android 12+ 使用可变标记供系统填充结果。
         */
        fun resultPendingIntent(
            context: Context,
            sessionId: Int,
            requestToken: String,
            relaunchSelf: Boolean
        ): PendingIntent {
            val intent = Intent(context.applicationContext, DirectInstallResultReceiver::class.java).apply {
                action = ACTION_INSTALL_RESULT
                putExtra(EXTRA_REQUEST_TOKEN, requestToken)
                if (relaunchSelf) {
                    putExtra(EXTRA_RELAUNCH_SELF, true)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent.getBroadcast(context.applicationContext, sessionId, intent, flags)
        }

        /**
         * onReceive 的等价入口：分发系统结果并按成功状态决定自更新重开。
         * 只有命中当前登记的会话/令牌后才允许副作用；错 token、迟到或已取消的回调
         * 既不完成等待者，也不消费待重开标记、不启动自更新重开。
         * 返回 dispatch 是否命中了当前登记的会话/令牌。
         */
        internal fun handleResult(
            sessionId: Int,
            requestToken: String?,
            status: Int,
            message: String,
            flagged: Boolean,
            consumePendingSelfRelaunch: () -> Boolean,
            wasRecentlyTriggered: () -> Boolean,
            relaunchSelf: () -> Unit
        ): Boolean {
            val matched = dispatch(sessionId, requestToken, status, message)
            if (!matched || status != DirectInstallStatusPolicy.STATUS_SUCCESS) {
                return matched
            }
            val consumed = consumePendingSelfRelaunch()
            if (consumed || (flagged && !wasRecentlyTriggered())) {
                relaunchSelf()
            }
            return matched
        }

        private data class PendingWaiter(
            val requestToken: String,
            val deferred: CompletableDeferred<DirectInstallCallback>,
            val onTerminal: () -> Unit
        )

        private val waiters = ConcurrentHashMap<Int, PendingWaiter>()

        /** 提交一次；待确认、超时、取消都结束本次等待，注销后的结果不再产生重开副作用。 */
        internal suspend fun commitAndAwait(
            sessionId: Int,
            token: String,
            lease: PrivilegeOperationGate.Lease,
            timeoutMs: Long,
            cancelPending: () -> Unit,
            commit: () -> Unit
        ): DirectInstallCallback? {
            try {
                val deferred = register(sessionId, token) { lease.close() }
                commit()
                val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ToolboxDiagnostics.event("installer", "direct_wait_end",
                    if (result?.status == 0) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                    "result=${if (result == null) "timeout_unknown" else if (result.status == -1) "user_action_required" else "terminal"}")
                return result
            } catch (cancelled: CancellationException) {
                ToolboxDiagnostics.event("installer", "direct_wait_cancelled", DiagnosticResult.FAILURE,
                    "submitted_result_unknown=true")
                throw cancelled
            } finally {
                unregister(sessionId, token)
                runCatching { cancelPending() }
                lease.close()
                ToolboxDiagnostics.event("installer", "direct_wait_released", DiagnosticResult.SUCCESS,
                    "waiter_removed=true lease_closed=true")
            }
        }

        fun register(sessionId: Int, requestToken: String, onTerminal: () -> Unit = {}): CompletableDeferred<DirectInstallCallback> {
            val deferred = CompletableDeferred<DirectInstallCallback>()
            val previous = waiters.put(sessionId, PendingWaiter(requestToken, deferred, onTerminal))
            previous?.deferred?.cancel()
            previous?.onTerminal?.invoke()
            return deferred
        }

        fun unregister(sessionId: Int, requestToken: String) {
            waiters.compute(sessionId) { _, existing ->
                if (existing?.requestToken == requestToken) { runCatching { existing.onTerminal() }; null } else existing
            }
        }

        internal fun dispatch(
            sessionId: Int,
            requestToken: String?,
            status: Int,
            message: String
        ): Boolean {
            if (sessionId < 0 || status == Int.MIN_VALUE) return false
            var matched: PendingWaiter? = null
            waiters.compute(sessionId) { _, existing ->
                if (existing != null && existing.requestToken == requestToken) {
                    matched = existing
                    null
                } else {
                    existing
                }
            }
            val waiter = matched
            if (waiter != null) {
                waiter.deferred.complete(DirectInstallCallback(sessionId, status, message))
                runCatching { waiter.onTerminal() }
                return true
            }
            ToolboxDiagnostics.event(
                    "installer",
                    "direct_callback_ignored",
                    DiagnosticResult.FAILURE,
                    "reason=unregistered_or_token_mismatch status=$status"
                )
            return false
        }

        internal fun clearForTests() {
            waiters.values.forEach { runCatching { it.onTerminal() } }
            waiters.clear()
        }
    }
}
