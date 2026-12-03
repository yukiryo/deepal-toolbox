package dev.deepal.toolbox.apk

import android.content.Context
import android.net.Uri
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class ApkOptions(
    val enableSplit: Boolean = false,
    val dpi: Int? = null
)

data class ApkInspection(
    val entries: Int,
    val manifestCount: Int,
    val manifestBytes: Int,
    val hasRuntimeDex: Boolean
)

data class ApkRepackageResult(
    val templatePackage: String,
    val targetPackage: String,
    val certificateSha256: String
)

object ApkModifier {
    private const val MANIFEST = "AndroidManifest.xml"
    private const val RUNTIME_DEX = "assets/runtime.dex"
    private const val RUNTIME_SHA256 = "assets/runtime.sha256"
    private const val MAX_MANIFEST = 16 * 1024 * 1024
    private const val MAX_INPUT = 512L * 1024 * 1024

    suspend fun modify(
        context: Context,
        input: Uri,
        output: Uri,
        options: ApkOptions
    ): Result<String> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        ToolboxDiagnostics.event("apk", "modify", DiagnosticResult.START, "开始处理安装包")
        val cache = File(appContext.cacheDir, "apk-modifier")
        if (!cache.exists() && !cache.mkdirs()) {
            return@withContext fail("apk", "modify", "无法创建私有工作目录", IOException("cache directory unavailable"))
        }
        pruneStaleCache(cache)
        val source = File(cache, "input-${System.currentTimeMillis()}.apk")
        val staged = File(cache, "staged-${System.currentTimeMillis()}.apk")
        try {
            runCatching {
                validateOptions(options)
                copyInput(appContext, input, source)
                val scan = scan(source)
                ToolboxDiagnostics.event(
                    "apk", "inspect", DiagnosticResult.SUCCESS,
                    "清单数量=1 清单大小=${scan.manifestBytes} 条目=${scan.entries}"
                )
                val originalManifest = readManifest(source)
                val beforeInfo = BinaryManifest.read(originalManifest)
                var manifest = originalManifest
                var splitChangesCount = 0
                if (options.enableSplit) {
                    val split = BinaryManifest.enableL06Split(manifest)
                    manifest = split.bytes
                    splitChangesCount = split.changes.size
                    ToolboxDiagnostics.event(
                        "apk", "split", DiagnosticResult.SUCCESS,
                        "分屏清单改写完成 变更项=$splitChangesCount"
                    )
                }
                val payloads = runtimePayloads(appContext, scan, options)
                ToolboxDiagnostics.event("apk", "sign", DiagnosticResult.START, "使用本机签名身份重写并重签")
                val signed = try {
                    ApkSigningService.rewriteAndSign(source, staged, manifest, payloads, keyDirectory(appContext))
                } catch (error: Throwable) {
                    ToolboxDiagnostics.eventChain("apk", "sign", "本机重签名失败", error)
                    throw error
                }
                val resultManifest = readManifest(staged)
                val afterInfo = BinaryManifest.read(resultManifest)
                if (afterInfo.packageName != beforeInfo.packageName ||
                    afterInfo.activityCount != beforeInfo.activityCount ||
                    afterInfo.versionCode != beforeInfo.versionCode ||
                    (options.enableSplit && afterInfo.configuredActivityCount != afterInfo.activityCount) ||
                    !resultManifest.contentEquals(manifest)
                ) {
                    throw IOException("结果检查未通过，已停止保存。原 APK 没有改变。")
                }
                ToolboxDiagnostics.event(
                    "apk", "sign", DiagnosticResult.SUCCESS,
                    "本机签名完成 证书=${signed.certificateSha256.take(16)}…"
                )
                ToolboxDiagnostics.event(
                    "apk", "rewrite", DiagnosticResult.SUCCESS,
                    "输出条目=${signed.entries} 移除旧签名=${signed.removedSignatures} " +
                        "分屏兼容=${options.enableSplit}(变更=$splitChangesCount) 应用内DPI=${options.dpi ?: "未启用"}"
                )
                writeOutput(appContext, staged, output)
                val digest = sha256File(staged)
                val message = "已完成本机重签名：条目=${signed.entries} 证书=${signed.certificateSha256.take(16)}… SHA256=${digest.take(16)}…"
                ToolboxDiagnostics.event("apk", "modify", DiagnosticResult.SUCCESS, message)
                message
            }.onFailure { error ->
                ToolboxDiagnostics.eventChain("apk", "modify", "处理安装包失败", error)
                runCatching { appContext.contentResolver.delete(output, null, null) }
            }
        } finally {
            source.delete()
            staged.delete()
        }
    }

    /**
     * 用内置的本机签名身份把模板 APK 改成目标包名并重签。
     * 证书沿用本机签名密钥，旧包只有在同一身份下才能覆盖升级。
     */
    suspend fun repackage(
        context: Context,
        templateApk: File,
        targetPackage: String,
        outFile: File
    ): Result<String> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        ToolboxDiagnostics.event("apk", "repackage", DiagnosticResult.START, "开始改包名")
        runCatching {
            val result = repackageCore(templateApk, targetPackage, outFile, keyDirectory(appContext))
            val message = "改包名完成：${result.templatePackage} → ${result.targetPackage} 证书=${result.certificateSha256.take(16)}…"
            ToolboxDiagnostics.event("apk", "repackage", DiagnosticResult.SUCCESS, message)
            message
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("apk", "repackage", "改包名失败", error)
            runCatching { if (outFile.exists()) outFile.delete() }
        }
    }

    /** 改包名的纯逻辑核心：读模板清单 → 改包名 → 重签，宿主 JVM 可直接调用。 */
    internal fun repackageCore(
        templateApk: File,
        targetPackage: String,
        outFile: File,
        keyDirectory: File
    ): ApkRepackageResult {
        if (!templateApk.isFile) throw IOException("模板 APK 不存在")
        if (templateApk.canonicalFile == outFile.canonicalFile) throw IOException("输出文件不能覆盖模板 APK")
        val manifest = readManifest(templateApk)
        val templatePackage = BinaryManifest.read(manifest).packageName
        val rewritten = BinaryManifest.setPackageName(manifest, targetPackage)
        val signed = ApkSigningService.rewriteAndSign(templateApk, outFile, rewritten, emptyList(), keyDirectory)
        return ApkRepackageResult(templatePackage, targetPackage, signed.certificateSha256)
    }

    fun inspect(context: Context, input: Uri): Result<ApkInspection> = runCatching {
        val cache = File(context.applicationContext.cacheDir, "apk-modifier")
        if (!cache.exists() && !cache.mkdirs()) throw IOException("cache directory unavailable")
        val source = File(cache, "inspect-${System.currentTimeMillis()}.apk")
        try {
            copyInput(context.applicationContext, input, source)
            val scan = scan(source)
            ApkInspection(scan.entries, 1, scan.manifestBytes, scan.names.contains(RUNTIME_DEX))
        } finally {
            source.delete()
        }
    }.onFailure { error -> ToolboxDiagnostics.eventChain("apk", "inspect", "读取安装包失败", error) }

    /** 沿用 C# 版 `LocalApplicationData/DeepalToolbox/signing` 在 Android 上的落点。 */
    private fun keyDirectory(context: Context): File =
        File(context.applicationContext.filesDir, ".local/share/DeepalToolbox/signing")

    private fun validateOptions(options: ApkOptions) {
        if (!options.enableSplit && options.dpi == null) {
            throw IllegalArgumentException("请至少选择一项 APK 修改。")
        }
        val dpi = options.dpi
        if (dpi != null && dpi != 0 && dpi !in 80..1280) {
            throw IllegalArgumentException("DPI 需要是 0（跟随系统）或 80–1280。")
        }
    }

    private fun copyInput(context: Context, input: Uri, target: File) {
        val resolver = context.contentResolver
        val inputStream = resolver.openInputStream(input) ?: throw IOException("无法读取所选 APK")
        inputStream.use { source ->
            target.outputStream().use { destination ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_INPUT) throw IOException("APK 超过 512 MiB 安全限额")
                    destination.write(buffer, 0, read)
                }
            }
        }
        if (target.length() == 0L) throw IOException("所选 APK 是空文件")
    }

    private fun runtimePayloads(context: Context, scan: Scan, options: ApkOptions): List<ApkPayloadChange> {
        if (options.dpi == null) return emptyList()
        val runtime = readRuntime(context)
        return listOf(
            ApkPayloadChange(RUNTIME_DEX, runtime.dex, scan.names.contains(RUNTIME_DEX)),
            ApkPayloadChange(RUNTIME_SHA256, runtime.sha.toByteArray(Charsets.UTF_8), scan.names.contains(RUNTIME_SHA256))
        )
    }

    private fun scan(source: File): Scan {
        var manifestBytes = 0
        var entries = 0
        val names = HashSet<String>()
        ZipInputStream(source.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries++
                val name = validateEntryName(entry.name)
                if (!names.add(name)) throw IOException("APK 中存在重复条目：$name")
                if (name == MANIFEST) {
                    val bytes = readBounded(zip, MAX_MANIFEST)
                    manifestBytes = bytes.size
                    if (bytes.size < 4) throw IOException("APK 清单内容异常")
                }
                zip.closeEntry()
            }
        }
        if (names.count { it == MANIFEST } != 1) throw IOException("APK 必须包含唯一的 AndroidManifest.xml 清单")
        return Scan(entries, manifestBytes, names)
    }

    private fun readManifest(source: File): ByteArray {
        ZipInputStream(source.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (validateEntryName(entry.name) == MANIFEST) {
                    return readBounded(zip, MAX_MANIFEST)
                }
                zip.closeEntry()
            }
        }
        throw IOException("APK 中没有 AndroidManifest.xml")
    }

    private fun readRuntime(context: Context): RuntimePayload {
        val assets = context.assets
        val dex = assets.open("runtime.dex").use { it.readBytes() }
        val sha = assets.open("runtime.sha256").use { it.readBytes().toString(Charsets.UTF_8).trim() }
        val actual = sha256(dex)
        if (!sha.equals(actual, ignoreCase = true)) {
            throw IOException("DPI 组件校验失败，已停止制作")
        }
        return RuntimePayload(dex, sha)
    }

    private fun writeOutput(context: Context, staged: File, output: Uri) {
        val stream = context.contentResolver.openOutputStream(output, "wt")
            ?: throw IOException("无法打开输出位置")
        stream.use { destination -> staged.inputStream().use { source -> source.copyTo(destination) } }
    }

    private fun validateEntryName(name: String): String {
        if (name.isEmpty() || name.startsWith("/") || "\\" in name) throw IOException("APK 条目路径不安全")
        val parts = name.split('/')
        if (parts.any { it == ".." }) throw IOException("APK 条目路径不安全")
        return name
    }

    private fun readBounded(stream: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw IOException("APK 清单过大")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        file.inputStream().use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun pruneStaleCache(cache: File) {
        val cutoff = System.currentTimeMillis() - 30 * 60_000L
        cache.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    private fun fail(module: String, stage: String, message: String, error: Throwable): Result<String> {
        ToolboxDiagnostics.eventChain(module, stage, message, error)
        return Result.failure(error)
    }

    private data class RuntimePayload(val dex: ByteArray, val sha: String)
    private data class Scan(val entries: Int, val manifestBytes: Int, val names: Set<String>)
}
