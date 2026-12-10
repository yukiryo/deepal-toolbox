package dev.deepal.toolbox.privilege

import dev.deepal.toolbox.adb.LocalShellResult
import kotlinx.coroutines.CancellationException
import rikka.shizuku.Shizuku
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/** 每次命令均有超时、关闭和取消；不启动 ADB，不请求授权，不记录 shell 内容。 */
internal object ShizukuShellTransport {
    private val runner = ShellProcessRunner { command ->
        // 13.1.5 保留了远程 shell API，但将 Java 入口隐藏；反射只触及依赖自身类。
        val factory = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java,
            Array<String>::class.java, String::class.java).apply { isAccessible = true }
        factory.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
    }
    fun cancel() = runner.cancel()

    fun session(): PrivilegeShellSession = object : PrivilegeShellSession {
        override val backend = PrivilegeBackend.SHIZUKU
        override fun exec(command: String, timeoutMs: Int): LocalShellResult {
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val exit = runner.run(command, timeoutMs, { if (stdout.length < 262_144) stdout.append(it.take(262_144 - stdout.length)).append('\n') }, stderr)
            return LocalShellResult(exitCode = exit, stdout = stdout.toString(), stderr = stderr.toString())
        }
        override fun stream(command: String, timeoutMs: Int, onLine: (String) -> Unit): Int =
            runner.run(command, timeoutMs, onLine, StringBuilder())
    }

}

/** 可取消、有界的实际进程读取链路，由 Shizuku 适配器提供启动入口。 */
internal class ShellProcessRunner(private val startProcess: (String) -> Process) {
    private val active = ConcurrentHashMap.newKeySet<Process>()
    fun cancel() { active.forEach { active.remove(it); runCatching { it.destroy() } } }

    fun run(command: String, timeoutMs: Int, onLine: (String) -> Unit, stderr: StringBuilder): Int {
        if (Thread.currentThread().isInterrupted) throw CancellationException("系统操作已取消")
        val process = startProcess(command)
        active.add(process)
        val readers = CountDownLatch(2)
        val readerError = AtomicReference<Throwable?>()
        fun reader(name: String, block: () -> Unit) = Thread({
            try { block() } catch (error: Throwable) { readerError.compareAndSet(null, error) } finally { readers.countDown() }
        }, name).apply { isDaemon = true; start() }
        val outReader = reader("privilege-shell-output") { process.inputStream.bufferedReader().useLines { lines -> lines.forEach(onLine) } }
        val errReader = reader("privilege-shell-error") {
            process.errorStream.bufferedReader().useLines { lines -> lines.forEach { if (stderr.length < 8_192) stderr.append(it.take(8_192 - stderr.length)).append('\n') } }
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        try {
            while (true) {
                if (process !in active || Thread.currentThread().isInterrupted) throw CancellationException("系统操作已取消")
                readerError.get()?.let { throw it }
                val exit = try { process.exitValue() } catch (_: IllegalThreadStateException) { null }
                if (exit != null && readers.count == 0L) {
                    readerError.get()?.let { throw it }
                    return exit
                }
                if (System.nanoTime() >= deadline) throw TimeoutException("Shizuku 命令超时")
                readers.await(25L, TimeUnit.MILLISECONDS)
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("系统操作已取消", interrupted)
        } finally {
            active.remove(process)
            runCatching { process.destroy() }
            runCatching { process.inputStream.close() }; runCatching { process.errorStream.close() }; runCatching { process.outputStream.close() }
            outReader.interrupt(); errReader.interrupt()
        }
    }
}
