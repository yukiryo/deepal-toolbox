package dev.deepal.toolbox.installer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

class DirectInstallFailureException(val kind: DirectInstallFailureKind, message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

sealed class DirectInstallPreflight {
    data class Ready(val uid: Int, val userId: Int) : DirectInstallPreflight()
    data class Unavailable(val kind: DirectInstallFailureKind, val reason: String) : DirectInstallPreflight()
}

interface DirectInstallSession : Closeable {
    fun openWrite(expectedSize: Long): OutputStream
    fun fsync(output: OutputStream)
    suspend fun commitAndAwait(sessionId: Int, timeoutMs: Long, onCommitStarted: () -> Unit): DirectInstallCallback?
}

interface DirectInstallPort {
    fun preflight(): DirectInstallPreflight
    fun createSession(expectedSize: Long): Int
    fun openSession(sessionId: Int): DirectInstallSession
    fun abandonSession(sessionId: Int)
}

/** 单一提交链路；提交后异常/超时保留未知结果，不再开第二安装会话。 */
class DirectInstallCoordinator(private val port: DirectInstallPort, private val beforeCommit: () -> Unit = {}) {
    suspend fun install(apkSize: Long, openInput: () -> InputStream, onStage: (String) -> Unit = {}): InstallOutcome {
        require(apkSize > 0) { "安装包不存在或为空" }
        when (val preflight = port.preflight()) {
            is DirectInstallPreflight.Unavailable -> throw DirectInstallFailureException(preflight.kind, preflight.reason)
            is DirectInstallPreflight.Ready -> Unit
        }
        var id = -1
        var submitted = false
        var pendingUserAction = false
        try {
            currentCoroutineContext().ensureActive()
            onStage("正在通过 Shizuku 创建安装会话…")
            id = port.createSession(apkSize)
            port.openSession(id).use { session ->
                openInput().use { input ->
                    session.openWrite(apkSize).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            written += count
                        }
                        check(written == apkSize) { "安装包读取长度发生变化" }
                        session.fsync(output)
                    }
                }
                currentCoroutineContext().ensureActive()
                onStage("正在提交安装，等待系统确认…")
                val callback = session.commitAndAwait(id, 120_000L) {
                    beforeCommit()
                    submitted = true
                } ?: throw DirectInstallFailureException(DirectInstallFailureKind.TIMEOUT, "安装已提交但结果尚未确认，请检查应用列表后再决定是否重试")
                val kind = DirectInstallStatusPolicy.classifyStatus(callback.status)
                pendingUserAction = kind == DirectInstallFailureKind.USER_ACTION_REQUIRED
                if (kind != null) throw DirectInstallFailureException(kind, DirectInstallStatusPolicy.describeFailure(callback.status, callback.message))
                return InstallOutcome(InstallChannel.SHIZUKU_DIRECT, true, "已通过 Shizuku 完成安装")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: DirectInstallFailureException) {
            throw error
        } catch (error: Throwable) {
            throw DirectInstallFailureException(
                if (submitted) DirectInstallFailureKind.TIMEOUT else DirectInstallFailureKind.CHANNEL_UNAVAILABLE,
                if (submitted) "安装已提交但结果未知，请检查应用列表后再决定是否重试" else "Shizuku 安装通道未能提交", error)
        } finally {
            if (id >= 0 && (!submitted || pendingUserAction)) runCatching { port.abandonSession(id) }
        }
    }
}
