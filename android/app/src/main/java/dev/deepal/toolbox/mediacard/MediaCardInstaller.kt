package dev.deepal.toolbox.mediacard

import android.content.Context
import dev.deepal.toolbox.apk.ApkModifier
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

data class MediaCardInstallResult(
    val packageName: String,
    val versionName: String,
    val channel: String
)

/** [removed] 为 false 表示没有可用所选执行方式 通道，需要用户到应用详情页手动卸载。 */
data class MediaCardUninstallResult(
    val removed: Boolean,
    val channel: String
)

/**
 * 把模板桥改包名后装到所选槽位。
 *
 * 换槽位时旧桥必须先卸载：模板把 Provider authority 固定成 `dev.deepal.medicard.bridge`，
 * 两个同时安装会抢同一个 authority。卸载失败就中止，设置保持原样。
 *
 * 安装、卸载结果以所选执行方式 通道为准：工具箱受包可见性限制，PackageManager 在装完的瞬间
 * 可能查不到目标槽位包，不能拿它判断成败。
 */
object MediaCardInstaller {
    private const val MODULE = "mediacard"
    private const val MAX_TEMPLATE_BYTES = 4 * 1024 * 1024
    private const val SYSTEM_INSTALL_WAIT_MS = 90_000L
    private const val UNINSTALL_WAIT_MS = 15_000L

    suspend fun install(
        context: Context,
        slotPackage: String,
        parent: PrivilegeOperationGate.Lease? = null,
        onStage: (String) -> Unit = {}
    ): Result<MediaCardInstallResult> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        ToolboxDiagnostics.event(MODULE, "install", DiagnosticResult.START, "开始安装卡片来源=$slotPackage")
        MediaCardInstallPolicy.withOperation(
            acquire = { PrivilegeRuntime.acquire(appContext, PrivilegeOperation.MEDIA_CARD, parent) }
        ) { operation ->
            val slot = MediaCardSlots.find(slotPackage)
                ?: throw IllegalArgumentException("未知的卡片来源：$slotPackage")
            val target = slot.packageName
            val state = MediaCardSettings.state(appContext)
            if (target != state.installedPackage && MediaCardSlots.isInstalled(appContext, target, operation)) {
                throw IllegalStateException("这个来源已被真实应用占用，请换一个卡片来源。")
            }
            onStage("正在校验内置模板…")
            val template = readTemplate(appContext)
            ToolboxDiagnostics.event(
                MODULE,
                "verify",
                DiagnosticResult.SUCCESS,
                "内置模板校验通过；SHA256=${template.sha.take(16)}…；字节=${template.bytes.size}"
            )
            val cache = File(appContext.cacheDir, "installer")
            if (!cache.exists() && !cache.mkdirs()) throw IOException("无法创建安装缓存")
            pruneCache(cache)
            val stamp = System.currentTimeMillis()
            val templateFile = File(cache, "mediacard-template-$stamp.apk")
            val outputFile = File(cache, "mediacard-$target-$stamp.apk")
            try {
                templateFile.writeBytes(template.bytes)
                onStage("正在生成卡片来源…")
                val repack = ApkModifier.repackage(appContext, templateFile, target, outputFile)
                val repackMessage = repack.getOrThrow()
                ToolboxDiagnostics.event(
                    MODULE,
                    "repack",
                    DiagnosticResult.SUCCESS,
                    "$repackMessage；输出字节=${outputFile.length()}"
                )
                if (state.installedPackage.isNotBlank() && state.installedPackage != target) {
                    onStage("正在卸载旧的卡片来源…")
                    val removed = uninstall(appContext, state.installedPackage, operation, onStage).getOrThrow()
                    if (!removed.removed) {
                        throw IllegalStateException("更换卡片来源前要先卸载旧的桥，请确认所选执行方式 已就绪或到应用详情页手动卸载。")
                    }
                }
                onStage("正在安装到本机…")
                val outcome = ApkInstaller.installFile(
                    context = appContext,
                    apkFile = outputFile,
                    parent = operation,
                    onStage = onStage
                ).getOrThrow()
                val confirmed = outcome.confirmedInstalled
                var waited = false
                if (MediaCardInstallPolicy.needsInstallWait(confirmed)) {
                    onStage("等待系统安装完成…")
                    waited = awaitInstalled(appContext, target, SYSTEM_INSTALL_WAIT_MS, operation)
                }
                if (!MediaCardInstallPolicy.installReached(confirmed, waited)) {
                    throw IllegalStateException("未检测到安装完成，请确认系统安装界面后重试")
                }
                val info = runCatching { appContext.packageManager.getPackageInfo(target, 0) }
                val version = info.getOrNull()?.versionName.orEmpty()
                val shellPresent = MediaCardPackageQuery.pmPathAvailable(appContext, target, operation)
                val visibilityBlocked = MediaCardInstallPolicy.visibilityBlocked(info.isSuccess, shellPresent)
                if (visibilityBlocked) {
                    ToolboxDiagnostics.event(
                        MODULE,
                        "visibility",
                        DiagnosticResult.SUCCESS,
                        "PackageManager 看不到已安装的卡片来源=$target，已按 pm path 结果判定"
                    )
                }
                if (!MediaCardSettings.writeInstalled(appContext, target, version)) {
                    throw IllegalStateException("卡片来源已安装，但设置没能保存，请重新点一次「安装」。")
                }
                MediaCardBridge.reset()
                val reachable = runCatching { MediaCardBridge.status(appContext) != null }.getOrDefault(false)
                ToolboxDiagnostics.event(
                    MODULE,
                    "install",
                    DiagnosticResult.SUCCESS,
                    "卡片来源=$target 版本=${version.ifBlank { "未知" }} 通道=${outcome.channel.name} " +
                        "确认完成=${outcome.confirmedInstalled} pmPath=${MediaCardInstallPolicy.shellLabel(shellPresent)} " +
                        "getPackageInfo=${if (info.isSuccess) "成功" else "未找到"} " +
                        "可见性拦截=$visibilityBlocked 桥可连接=$reachable"
                )
                if (MediaCardSettings.enabled(appContext)) {
                    MediaCardService.restart(appContext)
                }
                MediaCardInstallResult(target, version, outcome.channel.name)
            } finally {
                runCatching { templateFile.delete() }
                runCatching { outputFile.delete() }
            }
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "install", "安装卡片来源失败", error)
            MediaCardSettings.writeError(
                appContext,
                "安装卡片来源失败：" + (error.message ?: error.javaClass.simpleName)
            )
        }
    }

    /**
     * 卸载已装的卡片来源：所选执行方式 可用时用 shell 身份 `pm uninstall --user 0`，确认消失后清设置；
     * 所选执行方式 不可用时返回 `removed = false`，由页面引导用户去应用详情页手动卸载。
     */
    suspend fun uninstall(
        context: Context,
        packageName: String,
        parent: PrivilegeOperationGate.Lease? = null,
        onStage: (String) -> Unit = {}
    ): Result<MediaCardUninstallResult> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val target = packageName.trim()
        ToolboxDiagnostics.event(MODULE, "uninstall", DiagnosticResult.START, "开始卸载卡片来源=$target")
        MediaCardInstallPolicy.withOperation(
            acquire = { PrivilegeRuntime.acquire(appContext, PrivilegeOperation.MEDIA_CARD, parent) }
        ) { operation ->
            if (target.isEmpty()) throw IllegalArgumentException("没有可卸载的卡片来源")
            onStage("正在卸载…")
            val shell = MediaCardPackageQuery.uninstall(appContext, target, operation)
            if (shell == null) {
                ToolboxDiagnostics.event(
                    MODULE,
                    "uninstall",
                    DiagnosticResult.FAILURE,
                    "所选执行方式 卸载通道未就绪，改为在应用详情页手动卸载=$target"
                )
                return@withOperation MediaCardUninstallResult(removed = false, channel = "pm")
            }
            val gone = awaitGone(appContext, target, UNINSTALL_WAIT_MS, operation)
            val info = runCatching { appContext.packageManager.getPackageInfo(target, 0) }
            val shellPresent = MediaCardPackageQuery.pmPathAvailable(appContext, target, operation)
            ToolboxDiagnostics.event(
                MODULE,
                "uninstall",
                if (gone) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
                    "卡片来源=$target 通道=${operation.session.backend} 退出码=${shell.exitCode} 已消失=$gone " +
                    "pmPath=${MediaCardInstallPolicy.shellLabel(shellPresent)} " +
                    "getPackageInfo=${if (info.isSuccess) "成功" else "未找到"}"
            )
            if (!gone) {
                val reason = shell.stderr.trim().ifBlank { shell.stdout.trim() }.take(120)
                throw IllegalStateException(
                    "系统没能卸载卡片来源" + (if (reason.isNotBlank()) "（$reason）" else "") +
                        "，请到应用详情页手动卸载"
                )
            }
            MediaCardSettings.clearInstalled(appContext)
            if (MediaCardSettings.enabled(appContext)) {
                MediaCardService.stop(appContext)
            }
            MediaCardUninstallResult(removed = true, channel = operation.session.backend.name)
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "uninstall", "卸载卡片来源失败", error)
            MediaCardSettings.writeError(
                appContext,
                "卸载卡片来源失败：" + (error.message ?: error.javaClass.simpleName)
            )
        }
    }

    private data class Template(val bytes: ByteArray, val sha: String)

    private fun readTemplate(context: Context): Template {
        val bytes = context.assets.open(MediaCardSlots.ASSET_TEMPLATE).use { it.readBytes() }
        if (bytes.isEmpty() || bytes.size > MAX_TEMPLATE_BYTES) {
            throw IOException("内置卡片模板大小异常")
        }
        val expected = context.assets.open(MediaCardSlots.ASSET_SHA256)
            .use { it.readBytes().toString(Charsets.UTF_8) }
            .trim()
            .lowercase()
        val actual = sha256(bytes)
        if (expected.isEmpty() || expected != actual) {
            throw IOException("内置卡片模板校验失败，已停止安装。")
        }
        return Template(bytes, actual)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private suspend fun awaitInstalled(context: Context, packageName: String, timeoutMs: Long, parent: PrivilegeOperationGate.Lease): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (MediaCardSlots.isInstalled(context, packageName, parent)) return true
            delay(1_000L)
        }
        return MediaCardSlots.isInstalled(context, packageName, parent)
    }

    private suspend fun awaitGone(context: Context, packageName: String, timeoutMs: Long, parent: PrivilegeOperationGate.Lease): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!MediaCardSlots.isInstalled(context, packageName, parent)) return true
            delay(500L)
        }
        return !MediaCardSlots.isInstalled(context, packageName, parent)
    }

    private fun pruneCache(cache: File) {
        val files = cache.listFiles()?.filter { it.isFile && it.name.startsWith("mediacard-") }
            ?.sortedByDescending(File::lastModified) ?: return
        files.drop(2).forEach { runCatching { it.delete() } }
    }
}
