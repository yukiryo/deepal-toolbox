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
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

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
                val inspection = inspect(source)
                ToolboxDiagnostics.event(
                    "apk", "inspect", DiagnosticResult.SUCCESS,
                    "清单数量=${inspection.manifestCount} 清单大小=${inspection.manifestBytes} 条目=${inspection.entries}"
                )
                val runtime = if (options.dpi != null) readRuntime(appContext) else null
                val manifest = readManifest(source)
                val rewritten = rewrite(source, staged, manifest, runtime, options)
                val signed = signWithConfiguredTool(appContext, staged)
                if (!signed) {
                    staged.delete()
                    throw IOException("已生成未签名中间包，但本机没有可用的签名工具；没有写回成品，原 APK 未改变。")
                }
                writeOutput(appContext, staged, output)
                val digest = sha256File(staged)
                val message = "已完成结构处理并签名：条目=${rewritten.entries} SHA256=${digest.take(16)}…"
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

    fun inspect(context: Context, input: Uri): Result<ApkInspection> = runCatching {
        val cache = File(context.applicationContext.cacheDir, "apk-modifier")
        if (!cache.exists() && !cache.mkdirs()) throw IOException("cache directory unavailable")
        val source = File(cache, "inspect-${System.currentTimeMillis()}.apk")
        try {
            copyInput(context.applicationContext, input, source)
            inspect(source)
        } finally {
            source.delete()
        }
    }.onFailure { error -> ToolboxDiagnostics.eventChain("apk", "inspect", "读取安装包失败", error) }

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

    private fun inspect(source: File): ApkInspection {
        var manifestCount = 0
        var manifestBytes = 0
        var entries = 0
        var hasRuntimeDex = false
        ZipInputStream(source.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries++
                val safeName = validateEntryName(entry.name)
                if (safeName == MANIFEST) {
                    manifestCount++
                    val bytes = readBounded(zip, MAX_MANIFEST)
                    manifestBytes = bytes.size
                    if (bytes.size < 4) throw IOException("APK 清单内容异常")
                }
                if (safeName == RUNTIME_DEX) hasRuntimeDex = true
                zip.closeEntry()
            }
        }
        if (manifestCount != 1) throw IOException("APK 必须包含唯一的 AndroidManifest.xml 清单")
        return ApkInspection(entries, manifestCount, manifestBytes, hasRuntimeDex)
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

    private fun rewrite(
        source: File,
        staged: File,
        manifest: ByteArray,
        runtime: RuntimePayload?,
        options: ApkOptions
    ): RewriteResult {
        var written = 0
        var removedSignatures = 0
        ZipInputStream(source.inputStream()).use { input ->
            ZipOutputStream(staged.outputStream()).use { output ->
                val names = HashSet<String>()
                while (true) {
                    val entry = input.nextEntry ?: break
                    val name = validateEntryName(entry.name)
                    if (!names.add(name)) throw IOException("APK 中存在重复条目：$name")
                    if (isOldSignature(name)) {
                        removedSignatures++
                        input.closeEntry()
                        continue
                    }
                    if (name == RUNTIME_DEX || name == RUNTIME_SHA256) {
                        input.closeEntry()
                        continue
                    }
                    val copy = ZipEntry(name).apply {
                        time = 0L
                        method = ZipEntry.DEFLATED
                    }
                    output.putNextEntry(copy)
                    if (name == MANIFEST) {
                        output.write(manifest)
                    } else {
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                    output.closeEntry()
                    written++
                    input.closeEntry()
                }
                if (runtime != null) {
                    output.putNextEntry(ZipEntry(RUNTIME_DEX).apply { time = 0L; method = ZipEntry.DEFLATED })
                    output.write(runtime.dex)
                    output.closeEntry()
                    output.putNextEntry(ZipEntry(RUNTIME_SHA256).apply { time = 0L; method = ZipEntry.DEFLATED })
                    output.write(runtime.sha.toByteArray(Charsets.UTF_8))
                    output.closeEntry()
                    written += 2
                }
            }
        }
        ToolboxDiagnostics.event(
            "apk", "rewrite", DiagnosticResult.SUCCESS,
            "保留条目=$written 移除旧签名=$removedSignatures 分屏兼容=${options.enableSplit} 应用内DPI=${options.dpi ?: "未启用"}"
        )
        return RewriteResult(written, removedSignatures)
    }

    private fun signWithConfiguredTool(context: Context, staged: File): Boolean {
        val program = System.getenv("DEEPAL_APKSIGNER")?.let(::File)
        if (program == null || !program.isFile) {
            ToolboxDiagnostics.event(
                "apk", "sign", DiagnosticResult.FAILURE,
                "未配置可用的 apksigner；中间包已丢弃，未生成未签名成品"
            )
            return false
        }
        val process = runCatching {
            ProcessBuilder(program.absolutePath, "sign", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true", staged.absolutePath)
                .directory(context.applicationContext.cacheDir)
                .redirectErrorStream(true)
                .start()
        }.getOrElse { error ->
            ToolboxDiagnostics.eventChain("apk", "sign", "无法启动签名工具", error)
            return false
        }
        val output = process.inputStream.bufferedReader().use { it.readText().take(2048) }
        val exit = process.waitFor()
        if (exit != 0) {
            ToolboxDiagnostics.event("apk", "sign", DiagnosticResult.FAILURE, "签名工具返回 $exit：${output.lineSequence().firstOrNull().orEmpty()}")
            return false
        }
        ToolboxDiagnostics.event("apk", "sign", DiagnosticResult.SUCCESS, "签名工具已完成")
        return true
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

    private fun isOldSignature(name: String): Boolean {
        if (name.equals("META-INF/MANIFEST.MF", ignoreCase = true)) return true
        if (!name.startsWith("META-INF/", ignoreCase = true)) return false
        val leaf = name.removePrefix("META-INF/")
        if (leaf.contains('/')) return false
        return leaf.startsWith("SIG-", ignoreCase = true) ||
            listOf(".SF", ".RSA", ".DSA", ".EC").any { leaf.endsWith(it, ignoreCase = true) }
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
    private data class RewriteResult(val entries: Int, val removedSignatures: Int)
}
