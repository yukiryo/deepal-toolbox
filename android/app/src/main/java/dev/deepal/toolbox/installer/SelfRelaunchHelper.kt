package dev.deepal.toolbox.installer

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

object SelfRelaunchPolicy {
    const val MAX_PENDING_AGE_MS = 180_000L

    fun isPendingMarkerValid(markedAtMs: Long, nowMs: Long): Boolean =
        markedAtMs > 0L && nowMs >= markedAtMs && (nowMs - markedAtMs) <= MAX_PENDING_AGE_MS
}

object SelfRelaunchHelper {
    private const val MODULE = "update"
    private const val SHIZUKU_WAIT_TIMEOUT_MS = 3_500L
    private const val COMMAND_TIMEOUT_SECONDS = 5L
    private const val DEDUP_WINDOW_MS = 15_000L

    private val lastTriggeredElapsedMs = AtomicLong(0L)

    fun wasRecentlyTriggered(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean {
        val last = lastTriggeredElapsedMs.get()
        return last > 0L && nowElapsedMs >= last && (nowElapsedMs - last) < DEDUP_WINDOW_MS
    }

    fun relaunchMainActivity(context: Context, source: String): Boolean {
        val app = context.applicationContext
        ToolboxDiagnostics.initialize(app)
        val nowElapsed = SystemClock.elapsedRealtime()
        val prev = lastTriggeredElapsedMs.get()
        if (prev > 0L && nowElapsed >= prev && (nowElapsed - prev) < DEDUP_WINDOW_MS) {
            ToolboxDiagnostics.event(
                MODULE,
                "self_relaunch",
                DiagnosticResult.SUCCESS,
                "跳过重复自动重开；来源=$source"
            )
            return true
        }
        lastTriggeredElapsedMs.set(nowElapsed)
        ToolboxDiagnostics.event(MODULE, "self_relaunch", DiagnosticResult.START, "开始自动重新打开工具箱；来源=$source")

        val component = "${app.packageName}/${MainActivity::class.java.name}"
        if (awaitShizukuReady()) {
            val shizukuStarted = startViaShizuku(component)
            if (shizukuStarted) {
                ToolboxDiagnostics.event(
                    MODULE,
                    "self_relaunch",
                    DiagnosticResult.SUCCESS,
                    "已通过 Shizuku 自动重新打开主界面；来源=$source"
                )
                return true
            }
        }

        val fallbackStarted = runCatching {
            val launchIntent = Intent(app, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            app.startActivity(launchIntent)
            true
        }.onSuccess {
            ToolboxDiagnostics.event(
                MODULE,
                "self_relaunch",
                DiagnosticResult.SUCCESS,
                "已通过常规通道自动重新打开主界面；来源=$source"
            )
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(
                MODULE,
                "self_relaunch",
                "自更新后自动重开主界面失败；来源=$source",
                error
            )
        }.getOrDefault(false)
        return fallbackStarted
    }

    private fun awaitShizukuReady(): Boolean {
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            return runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        }
        val latch = CountDownLatch(1)
        val listener = Shizuku.OnBinderReceivedListener {
            latch.countDown()
        }
        runCatching { Shizuku.addBinderReceivedListenerSticky(listener) }
        try {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SHIZUKU_WAIT_TIMEOUT_MS)
            while (System.nanoTime() < deadline) {
                if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) break
                latch.await(250L, TimeUnit.MILLISECONDS)
            }
        } finally {
            runCatching { Shizuku.removeBinderReceivedListener(listener) }
        }
        return runCatching {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    private fun startViaShizuku(component: String): Boolean {
        var process: IRemoteProcess? = null
        return try {
            val binder = Shizuku.getBinder() ?: return false
            val service = IShizukuService.Stub.asInterface(binder) ?: return false
            process = service.newProcess(arrayOf("am", "start", "-n", component), null, null) ?: return false

            val stdoutDescriptor = process.inputStream
            val stderrDescriptor = process.errorStream
            val drainLatch = CountDownLatch(2)

            val outThread = Thread {
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(stdoutDescriptor).use { drainStream(it) }
                } catch (_: Throwable) {
                } finally {
                    drainLatch.countDown()
                }
            }.apply {
                name = "relaunch-stdout"
                isDaemon = true
            }

            val errThread = Thread {
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(stderrDescriptor).use { drainStream(it) }
                } catch (_: Throwable) {
                } finally {
                    drainLatch.countDown()
                }
            }.apply {
                name = "relaunch-stderr"
                isDaemon = true
            }

            // 必须在 waitForTimeout 之前启动读取线程排空输出管道，防止阻塞挂死
            outThread.start()
            errThread.start()

            val finished = process.waitForTimeout(COMMAND_TIMEOUT_SECONDS, "SECONDS")
            if (!finished) {
                runCatching { process.destroy() }
            }
            drainLatch.await(1L, TimeUnit.SECONDS)
            val exitCode = if (finished) runCatching { process.exitValue() }.getOrDefault(-1) else -1
            exitCode == 0
        } catch (error: Throwable) {
            runCatching { process?.destroy() }
            ToolboxDiagnostics.eventChain(MODULE, "self_relaunch_shizuku", "Shizuku 拉起主界面失败，尝试常规兜底", error)
            false
        }
    }

    private fun drainStream(input: InputStream) {
        val buf = ByteArray(1024)
        while (input.read(buf) != -1) {
            // discard output
        }
    }
}
