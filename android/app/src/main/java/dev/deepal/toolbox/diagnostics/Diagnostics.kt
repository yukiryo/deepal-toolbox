package dev.deepal.toolbox.diagnostics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import dev.deepal.toolbox.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.jvm.JvmStatic

enum class DiagnosticResult { START, SUCCESS, FAILURE }

data class DiagnosticEvent(
    val time: String,
    val module: String,
    val stage: String,
    val result: DiagnosticResult,
    val detail: String,
    val errorType: String? = null,
    val cause: String? = null
)

object DiagnosticRedactor {
    private val credential = Regex("(?i)(password|passwd|token|secret|api[_-]?key|authorization|bearer)\\s*[=:]\\s*\\S+")
    private val longSecret = Regex("\\b[A-Za-z0-9+/=_-]{40,}\\b")
    private val privatePath = Regex("(?i)(/data/|/storage/|[A-Za-z]:\\\\Users\\\\|content://)[^\\s,;]+")
    private val uriValue = Regex("(?i)\\b[a-z][a-z0-9+.-]*://[^\\s,;]+")
    private val serial = Regex("(?i)(serial|imei|deviceid|android_id)\\s*[=:]\\s*\\S+")
    private val packageFile = Regex("(?i)\\S+\\.(apk|zip|jar|dex|p12|jks|keystore|key|pem)\\b")

    fun redact(value: String): String = value
        .let { credential.replace(it, "$1=[已隐藏]") }
        .let { longSecret.replace(it, "[已隐藏]") }
        .let { serial.replace(it, "$1=[已隐藏]") }
        .let { privatePath.replace(it, "[私有路径]") }
        .let { uriValue.replace(it, "[地址]") }
        .let { packageFile.replace(it, "[文件名]") }
        .lineSequence()
        .map { if (it.length > 512) it.take(512) + "…" else it }
        .joinToString("\n")
        .take(4096)

    private fun Regex.replace(input: String, replacement: String): String =
        input.replace(this, replacement)
}

object ToolboxDiagnostics {
    private const val MAX_EVENT_BYTES = 128 * 1024
    private const val MAX_REPORT_BYTES = 192 * 1024
    private const val MAX_EVENTS = 600
    private val mutex = Mutex()
    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).withZone(ZoneOffset.UTC)
    private var initialized = false
    private lateinit var directory: File

    fun initialize(context: Context) {
        if (initialized) return
        directory = File(context.applicationContext.cacheDir, "diagnostics").apply { mkdirs() }
        initialized = true
        event("app", "start", DiagnosticResult.START, "Kotlin 原生版启动")
    }

    fun event(
        module: String,
        stage: String,
        result: DiagnosticResult,
        detail: String,
        error: Throwable? = null
    ) {
        runCatching {
            if (!initialized) return
            val event = DiagnosticEvent(
                time = formatter.format(Instant.now()),
                module = module.take(40),
                stage = stage.take(60),
                result = result,
                detail = DiagnosticRedactor.redact(detail),
                errorType = error?.javaClass?.simpleName?.take(80),
                cause = error?.cause?.javaClass?.simpleName?.take(80)
            )
            val line = JSONObject()
                .put("time", event.time)
                .put("module", event.module)
                .put("stage", event.stage)
                .put("result", event.result.name)
                .put("detail", event.detail)
                .put("errorType", event.errorType ?: JSONObject.NULL)
                .put("cause", event.cause ?: JSONObject.NULL)
                .toString() + "\n"
            if (line.toByteArray().size > MAX_EVENT_BYTES) return
            val active = File(directory, "events.current.txt")
            val previous = File(directory, "events.previous.txt")
            if (active.exists() && active.length() + line.toByteArray().size > MAX_EVENT_BYTES) {
                previous.delete()
                active.renameTo(previous)
            }
            active.appendText(line, Charsets.UTF_8)
            enforceReportLimit()
        }.onFailure { Log.w("ToolboxDiagnostics", "logging unavailable", it) }
    }

    @JvmStatic
    fun init(context: Context) = initialize(context)

    @JvmStatic
    fun event(module: String, stage: String, detail: String) =
        event(module, stage, DiagnosticResult.START, detail)

    @JvmStatic
    fun error(module: String, stage: String, error: Throwable) =
        eventChain(module, stage, "操作失败", error)

    fun eventChain(module: String, stage: String, detail: String, error: Throwable) {
        val causes = generateSequence(error) { it.cause }
            .take(4)
            .joinToString(" <- ") { it.javaClass.simpleName }
        event(module, stage, DiagnosticResult.FAILURE, "$detail；原因链：$causes", error)
    }

    suspend fun export(context: Context): Result<File> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val appContext = context.applicationContext
                if (!initialized) initialize(appContext)
                val output = File(directory, "深蓝工具箱-诊断-${System.currentTimeMillis()}.txt")
                val header = reportHeader(appContext)
                val events = listOf(File(directory, "events.previous.txt"), File(directory, "events.current.txt"))
                    .filter(File::exists)
                    .flatMap { it.readLines(Charsets.UTF_8) }
                    .takeLast(MAX_EVENTS)
                output.writeText(header + events.joinToString("\n") + "\n", Charsets.UTF_8)
                if (output.length() > MAX_REPORT_BYTES) {
                    val trimmed = output.readText(Charsets.UTF_8).takeBytes(MAX_REPORT_BYTES - 128)
                    output.writeText(trimmed + "\n[日志已截断]\n", Charsets.UTF_8)
                }
                event("diagnostics", "export", DiagnosticResult.SUCCESS, "诊断日志已生成")
                output
            }.onFailure { error -> eventChain("diagnostics", "export", "诊断日志生成失败", error) }
        }
    }

    fun shareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "深蓝工具箱诊断日志")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = android.content.ClipData.newUri(context.contentResolver, "诊断日志", uri)
        }
    }

    fun createDocumentIntent(): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "text/plain"
        putExtra(Intent.EXTRA_TITLE, "深蓝工具箱-诊断-${System.currentTimeMillis()}.txt")
    }

    fun writeTo(context: Context, destination: Uri): Result<Unit> = runCatching {
        val appContext = context.applicationContext
        if (!initialized) initialize(appContext)
        val output = File(directory, "深蓝工具箱-诊断-${System.currentTimeMillis()}.txt")
        val eventFiles = listOf(File(directory, "events.previous.txt"), File(directory, "events.current.txt"))
            .filter(File::exists)
        val header = reportHeader(appContext)
        val events = eventFiles.flatMap { it.readLines(Charsets.UTF_8) }.takeLast(MAX_EVENTS)
        output.writeText(header + events.joinToString("\n") + "\n", Charsets.UTF_8)
        enforceReportLimit()
        val report = output
        context.contentResolver.openOutputStream(destination)?.use { output ->
            report.inputStream().use { input -> input.copyTo(output) }
        } ?: throw IOException("无法打开导出位置")
        event("diagnostics", "save", DiagnosticResult.SUCCESS, "诊断日志已保存到用户选择的位置")
    }.onFailure { error -> eventChain("diagnostics", "save", "保存诊断日志失败", error) }

    private fun enforceReportLimit() {
        val total = directory.listFiles()?.filter { it.name.startsWith("events.") }?.sumOf(File::length) ?: 0
        if (total > MAX_REPORT_BYTES * 2) {
            directory.listFiles()?.filter { it.name.startsWith("深蓝工具箱-诊断-") }
                ?.sortedBy(File::lastModified)
                ?.take(3)
                ?.forEach(File::delete)
        }
    }

    private fun reportHeader(context: Context): String = buildString {
        appendLine("深蓝工具箱诊断日志")
        appendLine("版本：${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("环境：Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT} / ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("界面：旧版 Material 3 原生布局")
        appendLine("说明：事件按时间顺序记录，敏感字段已脱敏。")
        appendLine("────────────────────────────────")
    }

    private fun String.takeBytes(limit: Int): String {
        val bytes = toByteArray(Charsets.UTF_8)
        if (bytes.size <= limit) return this
        return String(bytes, 0, limit, Charsets.UTF_8).trimEnd('\uFFFD')
    }
}
