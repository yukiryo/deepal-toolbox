package dev.deepal.toolbox.diagnostics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.ui.home.CarHomeLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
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
    private val verificationValue = Regex("(?i)(verification|pairing[_ -]?code|shell[_ -]?password|adb[_ -]?password)\\s*[=:]\\s*\\S+")
    private val githubPat = Regex("(?i)\\b(gh[pousr]_[A-Za-z0-9_]{20,}|github_pat_[A-Za-z0-9_]{30,})\\b")
    private val bearerHeader = Regex("(?i)\\bbearer\\s+[A-Za-z0-9._~+/-]+\\b")
    private val longSecret = Regex("\\b[A-Za-z0-9+/=_-]{40,}\\b")
    private val privatePath = Regex("(?i)(/data/|/storage/|/sdcard/|/mnt/|[A-Za-z]:[\\\\/]|content://)[^\\s,;]+")
    private val uriValue = Regex("(?i)\\b[a-z][a-z0-9+.-]*://[^\\s,;]+")
    private val serial = Regex("(?i)(serial|imei|deviceid|android_id)\\s*[=:]\\s*\\S+")
    private val packageFile = Regex("(?i)\\S+\\.(apk|zip|jar|dex|p12|jks|keystore|key|pem)\\b")
    // 应用包名属于设备上的使用痕迹：只在「包= / 来源= / 跳转目标=」这类字段后脱敏，避免误伤 err=java.lang.XxxException 等诊断信息。
    private val packageName = Regex("(?i)(包|来源[^=\\s]*|跳转目标)=([a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]+)+)")
    // Android 标准安装错误码是固定诊断标识，不是密钥；先占位保护，避免被 40+ 字符长串规则误隐藏。
    private val installFailureCode = Regex("\\bINSTALL_[A-Z0-9_]+\\b")

    fun redact(value: String): String {
        val safeCodes = ArrayList<String>()
        val protected = installFailureCode.replace(value) { match ->
            safeCodes.add(match.value)
            "\u0000${safeCodes.size - 1}\u0000"
        }
        var output = protected
            .let { credential.replace(it, "$1=[已隐藏]") }
            .let { githubPat.replace(it, "[已隐藏]") }
            .let { bearerHeader.replace(it, "Bearer [已隐藏]") }
            .let { longSecret.replace(it, "[已隐藏]") }
            .let { serial.replace(it, "$1=[已隐藏]") }
            .let { privatePath.replace(it, "[私有路径]") }
            .let { uriValue.replace(it, "[地址]") }
            .let { verificationValue.replace(it, "$1=[已隐藏]") }
            .let { packageFile.replace(it, "[文件名]") }
            .let { packageName.replace(it, "$1=[应用]") }
            .lineSequence()
            .map { if (it.length > 512) it.take(512) + "…" else it }
            .joinToString("\n")
        safeCodes.forEachIndexed { index, code -> output = output.replace("\u0000$index\u0000", code) }
        return output.take(4096)
    }

    /** 把包名等标识折叠成稳定短摘要：既能在诊断里关联同一条目，又不暴露原值。 */
    fun digest(value: String): String {
        if (value.isEmpty()) return "-"
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.take(4).joinToString("") { "%02x".format(it) }
    }
}
object ToolboxDiagnostics {
    internal const val REPORT_TITLE = "深蓝L06工具箱诊断日志"
    internal const val REPORT_FILE_PREFIX = "深蓝L06工具箱-诊断-"
    internal const val LEGACY_REPORT_FILE_PREFIX = "深蓝工具箱-诊断-"

    private const val MAX_EVENT_BYTES = 128 * 1024
    private const val MAX_REPORT_BYTES = 192 * 1024
    private const val MAX_EVENTS = 600
    private const val MAX_QUEUED_EVENTS = 256
    private val mutex = Mutex()
    private val ioLock = Any()
    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).withZone(ZoneOffset.UTC)
    private val writerExecutor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(MAX_QUEUED_EVENTS),
        { runnable ->
            Thread(runnable, "deepal-diagnostics").apply { isDaemon = true }
        },
        ThreadPoolExecutor.DiscardOldestPolicy()
    )
    @Volatile
    private var initialized = false
    private lateinit var directory: File

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(ioLock) {
            if (initialized) return
            directory = File(context.applicationContext.cacheDir, "diagnostics").apply { mkdirs() }
            initialized = true
        }
        event("app", "start", DiagnosticResult.START, "深蓝L06工具箱启动")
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
            val line = formatEventLine(module, stage, result, detail, error) ?: return
            writerExecutor.execute {
                runCatching { writeEventLineLocked(line) }
                    .onFailure { Log.w("ToolboxDiagnostics", "logging write failed", it) }
            }
        }.onFailure { Log.w("ToolboxDiagnostics", "logging unavailable", it) }
    }

    fun eventSync(
        module: String,
        stage: String,
        result: DiagnosticResult,
        detail: String,
        error: Throwable? = null
    ) {
        runCatching {
            if (!initialized) return
            val line = formatEventLine(module, stage, result, detail, error) ?: return
            writeEventLineLocked(line)
        }.onFailure { Log.w("ToolboxDiagnostics", "sync logging unavailable", it) }
    }

    fun flush(timeoutMs: Long = 1500L) {
        if (!initialized) return
        runCatching {
            val latch = CountDownLatch(1)
            writerExecutor.execute { latch.countDown() }
            latch.await(timeoutMs.coerceIn(100L, 5000L), TimeUnit.MILLISECONDS)
        }
    }

    internal fun formatEventLine(
        module: String,
        stage: String,
        result: DiagnosticResult,
        detail: String,
        error: Throwable?
    ): String? {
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
        return if (line.toByteArray(Charsets.UTF_8).size > MAX_EVENT_BYTES) null else line
    }

    private fun writeEventLineLocked(line: String) {
        synchronized(ioLock) {
            if (!initialized) return
            val byteSize = line.toByteArray(Charsets.UTF_8).size
            val active = File(directory, "events.current.txt")
            val previous = File(directory, "events.previous.txt")
            if (active.exists() && active.length() + byteSize > MAX_EVENT_BYTES) {
                previous.delete()
                active.renameTo(previous)
            }
            active.appendText(line, Charsets.UTF_8)
            enforceReportLimit()
        }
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

    fun eventChainSync(module: String, stage: String, detail: String, error: Throwable) {
        val causes = generateSequence(error) { it.cause }
            .take(4)
            .joinToString(" <- ") { it.javaClass.simpleName }
        eventSync(module, stage, DiagnosticResult.FAILURE, "$detail；原因链：$causes", error)
    }

    suspend fun export(context: Context): Result<File> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val appContext = context.applicationContext
                if (!initialized) initialize(appContext)
                flush()
                val output = File(directory, "${REPORT_FILE_PREFIX}${System.currentTimeMillis()}.txt")
                val report = buildReportContent(appContext)
                synchronized(ioLock) {
                    output.writeText(report, Charsets.UTF_8)
                    enforceReportLimit()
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
            putExtra(Intent.EXTRA_SUBJECT, REPORT_TITLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = android.content.ClipData.newUri(context.contentResolver, "诊断日志", uri)
        }
    }

    fun createDocumentIntent(): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "text/plain"
        putExtra(Intent.EXTRA_TITLE, "${REPORT_FILE_PREFIX}${System.currentTimeMillis()}.txt")
    }

    suspend fun writeTo(context: Context, destination: Uri, sourceFile: File? = null): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val appContext = context.applicationContext
                if (!initialized) initialize(appContext)
                val contentBytes = if (sourceFile != null && sourceFile.isFile) {
                    sourceFile.readBytes()
                } else {
                    flush()
                    buildReportContent(appContext).toByteArray(Charsets.UTF_8)
                }
                appContext.contentResolver.openOutputStream(destination)?.use { output ->
                    output.write(contentBytes)
                } ?: throw IOException("无法打开导出位置")
                event("diagnostics", "save", DiagnosticResult.SUCCESS, "诊断日志已保存到用户选择的位置")
            }.onFailure { error -> eventChain("diagnostics", "save", "保存诊断日志失败", error) }
        }

    internal fun isReportFileName(name: String): Boolean =
        name.startsWith(REPORT_FILE_PREFIX) || name.startsWith(LEGACY_REPORT_FILE_PREFIX)

    private fun enforceReportLimit() {
        val reports = directory.listFiles()?.filter { isReportFileName(it.name) }?.sortedBy(File::lastModified) ?: return
        val totalSize = reports.sumOf(File::length)
        if (reports.size > 5 || totalSize > MAX_REPORT_BYTES * 3) {
            reports.take((reports.size - 3).coerceAtLeast(1)).forEach(File::delete)
        }
    }

    internal fun buildReportContent(context: Context): String {
        val appContext = context.applicationContext
        if (!initialized) initialize(appContext)
        val header = reportHeader(appContext)
        return synchronized(ioLock) { readReportContent(directory, header) }
    }

    internal fun readReportContent(directory: File, header: String): String {
        val events = synchronized(ioLock) {
            listOf(File(directory, "events.previous.txt"), File(directory, "events.current.txt"))
                .filter(File::exists)
                .flatMap { it.readLines(Charsets.UTF_8) }
                .takeLast(MAX_EVENTS)
        }
        val raw = header + events.joinToString("\n") + "\n"
        return if (raw.toByteArray(Charsets.UTF_8).size > MAX_REPORT_BYTES) {
            raw.takeBytes(MAX_REPORT_BYTES - 128) + "\n[日志已截断]\n"
        } else {
            raw
        }
    }

    private fun reportHeader(context: Context): String = formatReportHeader(
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        release = Build.VERSION.RELEASE,
        sdkInt = Build.VERSION.SDK_INT,
        manufacturer = Build.MANUFACTURER,
        model = Build.MODEL,
        carHomeLayout = runCatching { ToolboxPreferences.getCarHomeLayout(context).key }
            .getOrDefault(CarHomeLayout.DEFAULT.key)
    )

    internal fun formatReportHeader(
        versionName: String,
        versionCode: Int,
        release: String,
        sdkInt: Int,
        manufacturer: String,
        model: String,
        carHomeLayout: String = CarHomeLayout.DEFAULT.key
    ): String = buildString {
        appendLine(REPORT_TITLE)
        appendLine("版本：$versionName ($versionCode)")
        appendLine("环境：Android $release / API $sdkInt / $manufacturer $model")
        appendLine("界面：Material 3 原生布局；car_home_layout=${CarHomeLayout.parse(carHomeLayout).key}")
        appendLine("说明：事件按时间顺序记录，敏感字段已脱敏。")
        appendLine("────────────────────────────────")
    }

    private fun String.takeBytes(limit: Int): String {
        val bytes = toByteArray(Charsets.UTF_8)
        if (bytes.size <= limit) return this
        return String(bytes, 0, limit, Charsets.UTF_8).trimEnd('\uFFFD')
    }
}
