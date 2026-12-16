package dev.deepal.toolbox.apk

import android.content.Context
import android.net.Uri
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipException
import kotlin.coroutines.coroutineContext

data class ApkOptions(
    val enableSplit: Boolean = false,
    val dpi: Int? = null
)

data class ApkInspection(
    val entries: Int,
    val manifestCount: Int,
    val manifestBytes: Int,
    val hasRuntimeDex: Boolean,
    val normalizedLfhEntries: Int = 0
)

data class ApkRepackageResult(
    val templatePackage: String,
    val targetPackage: String,
    val certificateSha256: String
)

internal fun interface ApkEventLogger {
    fun log(module: String, stage: String, result: DiagnosticResult, detail: String, error: Throwable?)
}

/** 面向用户的明确受控中文错误：与外部未知 IO/系统异常严格隔离，绝不放行底层原文或路径。 */
internal class ApkUserMessageException(
    val reasonCode: String,
    userMessage: String,
    cause: Throwable? = null
) : IOException(userMessage, cause)

object ApkModifier {
    private const val MANIFEST = ApkArchive.MANIFEST
    private const val RUNTIME_DEX = "assets/runtime.dex"
    private const val RUNTIME_SHA256 = "assets/runtime.sha256"
    private const val MAX_INPUT = 512L * 1024 * 1024
    private const val DEFAULT_ERROR_MESSAGE = "读取或处理安装包失败，请检查所选 APK 后重试，并可导出诊断日志。"
    private const val DEFAULT_MANIFEST_ERROR_MESSAGE =
        "安装包清单格式不受支持或包含无法安全处理的配置，原文件未改变，请更换完整安装包后重试。"
    private val SAFE_MANIFEST_MESSAGES = setOf(
        "这是拆分安装包（split APK），请使用包含完整程序的独立 APK。",
        "安装包没有可配置的 Activity 页面。",
        "安装包清单缺少 application 节点。",
        "清单缺少应用包名。",
        "清单必须包含且仅包含一个 application 节点。",
        "清单缺少标准 Android 命名空间，无法安全修改。",
        "仅支持标准 Android 二进制清单；不支持文本 XML、AAB 或损坏文件。",
        "修改后的清单验证失败，已停止制作。"
    )
    private val opSequence = AtomicInteger()

    private val defaultLogger = ApkEventLogger { module, stage, result, detail, error ->
        ToolboxDiagnostics.event(module, stage, result, detail, error)
    }

    suspend fun modify(
        context: Context,
        input: Uri,
        output: Uri,
        options: ApkOptions
    ): Result<String> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val opId = newOpId()
        val startNs = System.nanoTime()
        ToolboxDiagnostics.event("apk", "modify", DiagnosticResult.START, "开始处理安装包 op=$opId")
        val cache = File(appContext.cacheDir, "apk-modifier")
        if (!cache.exists() && !cache.mkdirs()) {
            val error = ApkUserMessageException("cache_unavailable", "无法创建私有工作目录，请清理存储空间后重试。")
            logFailure(defaultLogger, "modify", "处理安装包失败", opId, 0L, error)
            return@withContext Result.failure(error)
        }
        pruneStaleCache(cache)
        val source = File(cache, "input-${System.currentTimeMillis()}.apk")
        val staged = File(cache, "staged-${System.currentTimeMillis()}.apk")
        val ctx = coroutineContext
        val checkCancelled: () -> Unit = { ctx.ensureActive() }
        try {
            validateOptions(options)
            copyInputStream(
                openInput = { appContext.contentResolver.openInputStream(input) },
                target = source,
                maxInputBytes = MAX_INPUT,
                checkCancelled = checkCancelled
            )
            val (archive, originalManifest) = RandomAccessFile(source, "r").use { raf ->
                val scanned = ApkArchive.read(raf, checkCancelled)
                val manifestBytes = ApkArchive.readManifest(raf, scanned, checkCancelled)
                scanned to manifestBytes
            }
            val entryNames = archive.entries.mapTo(HashSet()) { it.name }
            ToolboxDiagnostics.event(
                "apk", "inspect", DiagnosticResult.SUCCESS,
                "op=$opId 清单数量=1 清单大小=${originalManifest.size} 条目=${archive.entries.size} lfh_norm=${archive.normalizedLfhCount}"
            )
            val beforeInfo = BinaryManifest.read(originalManifest)
            var manifest = originalManifest
            var splitChangesCount = 0
            if (options.enableSplit) {
                val split = BinaryManifest.enableL06Split(manifest)
                manifest = split.bytes
                splitChangesCount = split.changes.size
                ToolboxDiagnostics.event(
                    "apk", "split", DiagnosticResult.SUCCESS,
                    "op=$opId 分屏清单改写完成 变更项=$splitChangesCount"
                )
            }
            val payloads = runtimePayloads(appContext, entryNames, options)
            ToolboxDiagnostics.event("apk", "sign", DiagnosticResult.START, "op=$opId 使用本机签名身份重写并重签")
            val signed = ApkSigningService.rewriteAndSign(
                source = source,
                destination = staged,
                manifestBytes = manifest,
                payloads = payloads,
                keyDirectory = keyDirectory(appContext),
                checkCancelled = checkCancelled
            )
            val resultManifest = ApkArchive.readManifest(staged, checkCancelled)
            val afterInfo = BinaryManifest.read(resultManifest)
            if (afterInfo.packageName != beforeInfo.packageName ||
                afterInfo.activityCount != beforeInfo.activityCount ||
                afterInfo.versionCode != beforeInfo.versionCode ||
                (options.enableSplit && afterInfo.configuredActivityCount != afterInfo.activityCount) ||
                !resultManifest.contentEquals(manifest)
            ) {
                throw ApkUserMessageException("output_verify_failed", "结果检查未通过，已停止保存。原 APK 没有改变。")
            }
            ToolboxDiagnostics.event(
                "apk", "sign", DiagnosticResult.SUCCESS,
                "op=$opId 本机签名完成 证书=${signed.certificateSha256.take(16)}…"
            )
            ToolboxDiagnostics.event(
                "apk", "rewrite", DiagnosticResult.SUCCESS,
                "op=$opId 输出条目=${signed.entries} 移除旧签名=${signed.removedSignatures} lfh_norm=${signed.normalizedLfhEntries} " +
                    "分屏兼容=${options.enableSplit}(变更=$splitChangesCount) 应用内DPI=${options.dpi ?: "未启用"}"
            )
            writeOutput(appContext, staged, output, checkCancelled)
            val digest = sha256File(staged, checkCancelled)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            val message = "已完成本机重签名：条目=${signed.entries} 证书=${signed.certificateSha256.take(16)}… SHA256=${digest.take(16)}…"
            ToolboxDiagnostics.event("apk", "modify", DiagnosticResult.SUCCESS, "op=$opId $message elapsed_ms=$elapsedMs")
            Result.success(message)
        } catch (error: CancellationException) {
            runCatching { appContext.contentResolver.delete(output, null, null) }
            throw error
        } catch (error: Throwable) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            logFailure(defaultLogger, "modify", "处理安装包失败", opId, elapsedMs, error)
            runCatching { appContext.contentResolver.delete(output, null, null) }
            Result.failure(error)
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
        val opId = newOpId()
        val startNs = System.nanoTime()
        ToolboxDiagnostics.event("apk", "repackage", DiagnosticResult.START, "开始改包名 op=$opId")
        val ctx = coroutineContext
        try {
            val result = repackageCore(templateApk, targetPackage, outFile, keyDirectory(appContext)) {
                ctx.ensureActive()
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            val message = "改包名完成：${result.templatePackage} → ${result.targetPackage} 证书=${result.certificateSha256.take(16)}…"
            ToolboxDiagnostics.event("apk", "repackage", DiagnosticResult.SUCCESS, "op=$opId $message elapsed_ms=$elapsedMs")
            Result.success(message)
        } catch (error: CancellationException) {
            runCatching { if (outFile.exists()) outFile.delete() }
            throw error
        } catch (error: Throwable) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            logFailure(defaultLogger, "repackage", "改包名失败", opId, elapsedMs, error)
            runCatching { if (outFile.exists()) outFile.delete() }
            Result.failure(error)
        }
    }

    /** 改包名的纯逻辑核心：读模板清单 → 改包名 → 重签，宿主 JVM 可直接调用。 */
    internal fun repackageCore(
        templateApk: File,
        targetPackage: String,
        outFile: File,
        keyDirectory: File,
        checkCancelled: () -> Unit = {}
    ): ApkRepackageResult {
        if (!templateApk.isFile) throw ApkUserMessageException("template_missing", "模板 APK 不存在")
        if (templateApk.canonicalFile == outFile.canonicalFile) {
            throw ApkUserMessageException("template_overwrite", "输出文件不能覆盖模板 APK")
        }
        val manifest = ApkArchive.readManifest(templateApk, checkCancelled)
        val templatePackage = BinaryManifest.read(manifest).packageName
        val rewritten = BinaryManifest.setPackageName(manifest, targetPackage)
        val signed = ApkSigningService.rewriteAndSign(
            source = templateApk,
            destination = outFile,
            manifestBytes = rewritten,
            payloads = emptyList(),
            keyDirectory = keyDirectory,
            checkCancelled = checkCancelled
        )
        return ApkRepackageResult(templatePackage, targetPackage, signed.certificateSha256)
    }

    suspend fun inspect(context: Context, input: Uri): Result<ApkInspection> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        val cache = File(appContext.cacheDir, "apk-modifier")
        if (!cache.exists() && !cache.mkdirs()) {
            val error = ApkUserMessageException("cache_unavailable", "无法创建私有工作目录，请清理存储空间后重试。")
            logFailure(defaultLogger, "inspect", "读取安装包失败", newOpId(), 0L, error)
            return@withContext Result.failure(error)
        }
        val source = File(cache, "inspect-${System.currentTimeMillis()}.apk")
        val ctx = coroutineContext
        val checkCancelled: () -> Unit = { ctx.ensureActive() }
        try {
            val inspection = inspectStreamCore(
                openInput = { appContext.contentResolver.openInputStream(input) },
                tempFile = source,
                checkCancelled = checkCancelled
            )
            Result.success(inspection)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Result.failure(error)
        }
    }

    /**
     * 完整的流式复制 + 预检入口：保证打开流失败、读取中 IO 错误、空文件、超限与结构失败
     * 均写入唯一 1 条业务脱敏失败日志，取消时不记录失败且清理临时文件。
     */
    internal fun inspectStreamCore(
        openInput: () -> InputStream?,
        tempFile: File,
        maxInputBytes: Long = MAX_INPUT,
        maxUncompressedTotal: Long = ApkArchive.DEFAULT_MAX_UNCOMPRESSED_TOTAL,
        checkCancelled: () -> Unit = {},
        logger: ApkEventLogger = defaultLogger
    ): ApkInspection {
        val startNs = System.nanoTime()
        val opId = newOpId()
        try {
            copyInputStream(openInput, tempFile, maxInputBytes, checkCancelled)
            val (inspection, payloadCount) = inspectFileInternal(tempFile, maxUncompressedTotal, checkCancelled)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            logger.log(
                "apk",
                "inspect",
                DiagnosticResult.SUCCESS,
                "读取安装包完成 op=$opId entries=${inspection.entries} payload=$payloadCount manifest=${inspection.manifestBytes} lfh_norm=${inspection.normalizedLfhEntries} elapsed_ms=$elapsedMs",
                null
            )
            return inspection
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            logFailure(logger, "inspect", "读取安装包失败", opId, elapsedMs, error)
            throw error
        } finally {
            tempFile.delete()
        }
    }

    internal fun inspectCore(
        source: File,
        maxUncompressedTotal: Long = ApkArchive.DEFAULT_MAX_UNCOMPRESSED_TOTAL,
        checkCancelled: () -> Unit = {},
        logger: ApkEventLogger = defaultLogger
    ): ApkInspection {
        val startNs = System.nanoTime()
        val opId = newOpId()
        try {
            val (inspection, payloadCount) = inspectFileInternal(source, maxUncompressedTotal, checkCancelled)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            logger.log(
                "apk",
                "inspect",
                DiagnosticResult.SUCCESS,
                "读取安装包完成 op=$opId entries=${inspection.entries} payload=$payloadCount manifest=${inspection.manifestBytes} lfh_norm=${inspection.normalizedLfhEntries} elapsed_ms=$elapsedMs",
                null
            )
            return inspection
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            logFailure(logger, "inspect", "读取安装包失败", opId, elapsedMs, error)
            throw error
        }
    }

    private fun inspectFileInternal(
        source: File,
        maxUncompressedTotal: Long,
        checkCancelled: () -> Unit
    ): Pair<ApkInspection, Int> {
        return RandomAccessFile(source, "r").use { raf ->
            val archive = ApkArchive.read(raf, checkCancelled)
            val manifestEntry = ApkArchive.findUniqueManifest(archive)
            if (manifestEntry.uncompressedSize > ApkArchive.MAX_MANIFEST_BYTES) {
                throw ApkArchiveException(
                    ApkArchiveFailureDetail(
                        reason = ApkArchiveReason.MANIFEST_TOO_LARGE,
                        stage = ApkArchiveStage.READ_MANIFEST,
                        entryIndex = manifestEntry.index,
                        entryKind = ApkArchive.entryKind(manifestEntry.name),
                        entryDigest = ApkArchive.entryDigest(manifestEntry.name),
                        method = manifestEntry.method,
                        flags = manifestEntry.flags,
                        cdUncompSize = manifestEntry.uncompressedSize,
                        actualSize = manifestEntry.uncompressedSize
                    )
                )
            }
            val buffer = ByteArray(64 * 1024)
            val budget = ApkArchive.UncompressedBudget(maxUncompressedTotal)
            var manifestBytes = 0
            var hasRuntimeDex = false
            var payloadCount = 0
            for (entry in archive.entries) {
                checkCancelled()
                if (entry.name == RUNTIME_DEX) hasRuntimeDex = true
                if (ApkArchive.isOldSignature(entry.name)) continue
                payloadCount++
                val limit = if (entry.name == MANIFEST) ApkArchive.MAX_MANIFEST_BYTES else null
                val verified = ApkArchive.verifyAndDigestEntry(
                    source = raf,
                    entry = entry,
                    buffer = buffer,
                    budget = budget,
                    captureLimit = limit,
                    checkCancelled = checkCancelled
                )
                if (entry.name == MANIFEST) {
                    manifestBytes = verified.bytes?.size ?: 0
                    if (manifestBytes < 4) {
                        throw ApkArchiveException(
                            ApkArchiveFailureDetail(
                                reason = ApkArchiveReason.MALFORMED_STRUCTURE,
                                stage = ApkArchiveStage.READ_MANIFEST,
                                entryIndex = entry.index,
                                entryKind = "manifest",
                                entryDigest = ApkArchive.entryDigest(entry.name),
                                actualSize = manifestBytes.toLong()
                            )
                        )
                    }
                }
            }
            ApkInspection(
                entries = archive.entries.size,
                manifestCount = 1,
                manifestBytes = manifestBytes,
                hasRuntimeDex = hasRuntimeDex,
                normalizedLfhEntries = archive.normalizedLfhCount
            ) to payloadCount
        }
    }

    internal fun userFacingMessage(error: Throwable): String = when (error) {
        is ApkArchiveException -> error.detail.reason.userMessage
        is ApkUserMessageException -> error.message?.takeIf { it.isNotBlank() } ?: DEFAULT_ERROR_MESSAGE
        is BinaryManifestException -> {
            val msg = error.message?.trim()
            if (msg != null && msg in SAFE_MANIFEST_MESSAGES) msg
            else DEFAULT_MANIFEST_ERROR_MESSAGE
        }
        is ZipException -> "安装包压缩格式异常或文件已损坏，暂不能安全修改。原文件未改变，请重新获取完整 APK 后重试。"
        else -> DEFAULT_ERROR_MESSAGE
    }

    private fun logFailure(
        logger: ApkEventLogger,
        stage: String,
        prefix: String,
        opId: String,
        elapsedMs: Long,
        error: Throwable
    ) {
        when (error) {
            is ApkArchiveException -> logger.log(
                "apk",
                stage,
                DiagnosticResult.FAILURE,
                "$prefix op=$opId ${error.detail.toDiagnosticFields()} elapsed_ms=$elapsedMs",
                error
            )
            is ApkUserMessageException -> logger.log(
                "apk",
                stage,
                DiagnosticResult.FAILURE,
                "$prefix op=$opId reason=${error.reasonCode} elapsed_ms=$elapsedMs；原因链：${causeChain(error)}",
                error
            )
            else -> logger.log(
                "apk",
                stage,
                DiagnosticResult.FAILURE,
                "$prefix op=$opId elapsed_ms=$elapsedMs；原因链：${causeChain(error)}",
                error
            )
        }
    }

    private fun causeChain(error: Throwable): String = generateSequence<Throwable>(error) { it.cause }
        .take(4)
        .joinToString(" <- ") { it.javaClass.simpleName }

    private fun newOpId(): String = "%08x".format(
        (System.nanoTime().toInt() xor opSequence.incrementAndGet())
    )

    /** 沿用 C# 版 `LocalApplicationData/DeepalToolbox/signing` 在 Android 上的落点。 */
    private fun keyDirectory(context: Context): File =
        File(context.applicationContext.filesDir, ".local/share/DeepalToolbox/signing")

    private fun validateOptions(options: ApkOptions) {
        if (!options.enableSplit && options.dpi == null) {
            throw ApkUserMessageException("invalid_options", "请至少选择一项 APK 修改。")
        }
        val dpi = options.dpi
        if (dpi != null && dpi != 0 && dpi !in 80..1280) {
            throw ApkUserMessageException("invalid_dpi", "DPI 需要是 0（跟随系统）或 80–1280。")
        }
    }

    internal fun copyInputStream(
        openInput: () -> InputStream?,
        target: File,
        maxInputBytes: Long = MAX_INPUT,
        checkCancelled: () -> Unit = {}
    ) {
        val inputStream = try {
            openInput()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw ApkUserMessageException("input_open_failed", "无法读取所选 APK，请检查文件权限后重试。", error)
        } ?: throw ApkUserMessageException("input_unreadable", "无法读取所选 APK，请重新选择安装包。")

        try {
            inputStream.use { source ->
                target.outputStream().use { destination ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        checkCancelled()
                        val read = source.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxInputBytes) {
                            throw ApkUserMessageException("input_too_large", "APK 超过 512 MiB 安全限额，暂不支持修改。")
                        }
                        destination.write(buffer, 0, read)
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: ApkUserMessageException) {
            throw error
        } catch (error: Throwable) {
            throw ApkUserMessageException("input_read_failed", "读取所选 APK 失败，请检查文件是否完整或更换存储位置后重试。", error)
        }

        if (target.length() == 0L) {
            throw ApkUserMessageException("input_empty", "所选 APK 是空文件，无法修改。")
        }
    }

    private fun runtimePayloads(context: Context, names: Set<String>, options: ApkOptions): List<ApkPayloadChange> {
        if (options.dpi == null) return emptyList()
        val runtime = readRuntime(context)
        return listOf(
            ApkPayloadChange(RUNTIME_DEX, runtime.dex, names.contains(RUNTIME_DEX)),
            ApkPayloadChange(RUNTIME_SHA256, runtime.sha.toByteArray(Charsets.UTF_8), names.contains(RUNTIME_SHA256))
        )
    }

    private fun readRuntime(context: Context): RuntimePayload {
        val assets = context.assets
        val dex = assets.open("runtime.dex").use { it.readBytes() }
        val sha = assets.open("runtime.sha256").use { it.readBytes().toString(Charsets.UTF_8).trim() }
        val actual = sha256(dex)
        if (!sha.equals(actual, ignoreCase = true)) {
            throw ApkUserMessageException("runtime_checksum_failed", "DPI 组件校验失败，已停止制作。")
        }
        return RuntimePayload(dex, sha)
    }

    private fun writeOutput(context: Context, staged: File, output: Uri, checkCancelled: () -> Unit) {
        val stream = context.contentResolver.openOutputStream(output, "wt")
            ?: throw ApkUserMessageException("output_open_failed", "无法打开输出位置，请重新选择保存路径。")
        stream.use { destination ->
            staged.inputStream().use { source ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled()
                    val read = source.read(buffer)
                    if (read < 0) break
                    destination.write(buffer, 0, read)
                }
            }
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256File(file: File, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        file.inputStream().use { stream ->
            while (true) {
                checkCancelled()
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

    private data class RuntimePayload(val dex: ByteArray, val sha: String)
}
