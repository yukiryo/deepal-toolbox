package dev.deepal.toolbox.installer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

class DirectInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val requestToken = intent.getStringExtra(EXTRA_REQUEST_TOKEN)
        dispatch(sessionId, requestToken, status, message)
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "dev.deepal.toolbox.installer.ACTION_DIRECT_INSTALL_RESULT"
        const val EXTRA_REQUEST_TOKEN = "dev.deepal.toolbox.installer.EXTRA_REQUEST_TOKEN"

        private data class PendingWaiter(
            val requestToken: String,
            val deferred: CompletableDeferred<DirectInstallCallback>
        )

        private val waiters = ConcurrentHashMap<Int, PendingWaiter>()

        fun register(sessionId: Int, requestToken: String): CompletableDeferred<DirectInstallCallback> {
            val deferred = CompletableDeferred<DirectInstallCallback>()
            val previous = waiters.put(sessionId, PendingWaiter(requestToken, deferred))
            previous?.deferred?.cancel()
            return deferred
        }

        fun unregister(sessionId: Int, requestToken: String) {
            waiters.compute(sessionId) { _, existing ->
                if (existing?.requestToken == requestToken) null else existing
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
                return true
            }
            if (status == DirectInstallStatusPolicy.STATUS_PENDING_USER_ACTION) {
                ToolboxDiagnostics.event(
                    "installer",
                    "direct_late_pending",
                    DiagnosticResult.FAILURE,
                    "收到超时或取消后的待确认回调；session=$sessionId"
                )
            }
            return false
        }

        internal fun clearForTests() {
            waiters.clear()
        }
    }
}
