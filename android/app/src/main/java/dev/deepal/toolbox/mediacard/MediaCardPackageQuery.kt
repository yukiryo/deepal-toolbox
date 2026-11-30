package dev.deepal.toolbox.mediacard

import android.content.Context
import android.os.ParcelFileDescriptor
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.shizuku.ShizukuGateway
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/**
 * 用 Shizuku 的 shell 身份执行包管理命令。
 *
 * 工具箱 targetSdk 36，普通 PackageManager 查询受包可见性限制（只能看到 `<queries>` 里列出的包）。
 * 安装、卸载刚完成时目标槽位包可能仍然“看不见”，不能拿它判定结果。这里改用 shell 身份跑
 * `pm path` 与 `pm uninstall --user 0`，拿真实结果；没有可用 Shizuku 时返回 null，
 * 由调用方退回 PackageManager 或请用户手动卸载。
 */
object MediaCardPackageQuery {
    const val MODULE = "mediacard"

    data class ShellResult(val stdout: String, val stderr: String, val exitCode: Int) {
        val ok: Boolean get() = exitCode == 0
    }

    /** `pm path <package>` 有输出即存在于本机；没有可用 Shizuku 或命令本身失败返回 null。 */
    fun pmPathAvailable(context: Context, packageName: String?): Boolean? {
        val target = packageName?.trim().orEmpty()
        if (target.isEmpty()) return null
        val result = run(context, "pm", "path", target) ?: return null
        return when {
            result.stdout.isNotBlank() -> true
            result.ok -> false
            else -> null
        }
    }

    /** `pm uninstall --user 0 <package>`；没有可用 Shizuku 时返回 null。 */
    fun uninstall(context: Context, packageName: String?): ShellResult? {
        val target = packageName?.trim().orEmpty()
        if (target.isEmpty()) return null
        return run(context, "pm", "uninstall", "--user", "0", target)
    }

    fun run(context: Context, vararg command: String): ShellResult? {
        val state = ShizukuGateway.state(context.applicationContext)
        if (!state.running || !state.granted) return null
        return runCatching { exec(command) }.onFailure { error ->
            ToolboxDiagnostics.eventChain(
                MODULE,
                "shell",
                "Shizuku shell 执行失败：" + command.take(2).joinToString(" "),
                error
            )
        }.getOrNull()
    }

    private fun exec(command: Array<out String>): ShellResult {
        val service = IShizukuService.Stub.asInterface(Shizuku.getBinder())
        val process = service.newProcess(arrayOf(*command), null, null)
        // pm 的输出很小（远小于管道缓冲），先等进程结束再读，避免无输出的命令把读取卡住。
        val finished = runCatching { process.waitForTimeout(WAIT_TIMEOUT_SECONDS, "SECONDS") }
            .getOrDefault(false)
        val code = runCatching { process.exitValue() }.getOrDefault(if (finished) 0 else -1)
        val stdout = readAll(process.inputStream)
        val stderr = readAll(process.errorStream)
        if (!finished) runCatching { process.destroy() }
        return ShellResult(stdout, stderr, code)
    }

    private fun readAll(descriptor: ParcelFileDescriptor): String =
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            input.readBytes().toString(Charsets.UTF_8).take(MAX_OUTPUT_CHARS)
        }

    private const val WAIT_TIMEOUT_SECONDS = 10L
    private const val MAX_OUTPUT_CHARS = 8 * 1024
}
