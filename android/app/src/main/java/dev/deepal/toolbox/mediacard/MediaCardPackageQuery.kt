package dev.deepal.toolbox.mediacard

import android.content.Context
import dev.deepal.toolbox.adb.LocalAdbRuntime
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

/**
 * 通过本机 ADB shell 身份执行包管理命令。
 *
 * 工具箱 targetSdk 36，普通 PackageManager 查询受包可见性限制（只能看到 `<queries>` 里列出的包）。
 * 安装、卸载刚完成时目标槽位包可能仍然“看不见”，不能拿它判定结果。这里改用本机 ADB 跑
 * `pm path` 与 `pm uninstall --user 0`，拿真实结果；本机 ADB 不可用时返回 null，
 * 由调用方退回 PackageManager 或请用户手动卸载。
 */
object MediaCardPackageQuery {
    const val MODULE = "mediacard"
    private val packageRegex = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    data class ShellResult(val stdout: String, val stderr: String, val exitCode: Int) {
        val ok: Boolean get() = exitCode == 0
    }

    /** `pm path <package>` 有输出即存在于本机；本机 ADB 不可用或命令本身失败返回 null。 */
    fun pmPathAvailable(context: Context, packageName: String?): Boolean? {
        val target = packageName?.trim().orEmpty()
        if (!packageRegex.matches(target)) return null
        val result = runShellCommand(context, "pm path '${shellEscape(target)}'", "pm_path") ?: return null
        return when {
            result.stdout.lineSequence().any { it.trim().startsWith("package:") } -> true
            result.ok -> false
            else -> null
        }
    }

    /** `pm uninstall --user 0 <package>`；本机 ADB 不可用时返回 null。 */
    fun uninstall(context: Context, packageName: String?): ShellResult? {
        val target = packageName?.trim().orEmpty()
        if (!packageRegex.matches(target)) return null
        return runShellCommand(context, "pm uninstall --user 0 '${shellEscape(target)}'", "pm_uninstall")
    }

    private fun runShellCommand(context: Context, command: String, action: String): ShellResult? {
        val app = context.applicationContext
        val status = runCatching { LocalAdbRuntime.probe(app) }.getOrNull()
        if (status?.ready != true) return null
        return runCatching {
            val res = LocalAdbRuntime.execShell(app, command, timeoutMs = WAIT_TIMEOUT_MS)
            ShellResult(
                stdout = res.stdout.take(MAX_OUTPUT_CHARS),
                stderr = res.stderr.take(MAX_OUTPUT_CHARS),
                exitCode = res.exitCode
            )
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(
                MODULE,
                "shell",
                "本机 ADB 执行失败：$action",
                error
            )
        }.getOrNull()
    }

    private fun shellEscape(value: String): String = value.replace("'", "'\\''")

    private const val WAIT_TIMEOUT_MS = 8_000
    private const val MAX_OUTPUT_CHARS = 8 * 1024
}
