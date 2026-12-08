package dev.deepal.toolbox.update

import android.content.Context
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.adb.AdbVerificationRejectedException
import dev.deepal.toolbox.adb.AdbVerificationRequiredException
import dev.deepal.toolbox.adb.LocalAdbInstaller
import dev.deepal.toolbox.adb.LocalAdbPackageRejectedException
import dev.deepal.toolbox.adb.LocalAdbUnavailableException
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.installer.DirectInstallFailureException
import dev.deepal.toolbox.installer.DirectInstallStatusPolicy
import dev.deepal.toolbox.installer.InstallChannel
import dev.deepal.toolbox.installer.InstallOutcome
import dev.deepal.toolbox.installer.UpdateInstallMode
import dev.deepal.toolbox.installer.UpdateInstallPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val body: String,
    val htmlUrl: String,
    val assetId: Long,
    val assetName: String,
    val assetSize: Long,
    val browserDownloadUrl: String
)

sealed class UpdateCheckResult {
    data class HasUpdate(val release: ReleaseInfo) : UpdateCheckResult()
    object NoUpdate : UpdateCheckResult()
    data class Error(val message: String, val throwable: Throwable? = null) : UpdateCheckResult()
}

data class RetryAttemptSpec(
    val attempt: Int,
    val maxAttempts: Int,
    val connectTimeoutMs: Int,
    val readTimeoutMs: Int,
    val retryDelayAfterFailureMs: Long
)

object UpdateCheckPolicy {
    const val DEFAULT_MAX_ATTEMPTS = 3

    private val CONNECT_TIMEOUTS_MS = intArrayOf(12_000, 15_000, 20_000)
    private val READ_TIMEOUTS_MS = intArrayOf(15_000, 20_000, 25_000)
    private val RETRY_DELAYS_MS = longArrayOf(400L, 800L, 0L)

    fun specForAttempt(attempt: Int, maxAttempts: Int = DEFAULT_MAX_ATTEMPTS): RetryAttemptSpec {
        val boundedMax = maxAttempts.coerceAtLeast(1)
        val boundedAttempt = attempt.coerceIn(1, boundedMax)
        val index = (boundedAttempt - 1).coerceAtMost(CONNECT_TIMEOUTS_MS.lastIndex)
        return RetryAttemptSpec(
            attempt = boundedAttempt,
            maxAttempts = boundedMax,
            connectTimeoutMs = CONNECT_TIMEOUTS_MS[index],
            readTimeoutMs = READ_TIMEOUTS_MS[index],
            retryDelayAfterFailureMs = if (boundedAttempt < boundedMax) {
                RETRY_DELAYS_MS[(boundedAttempt - 1).coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
            } else {
                0L
            }
        )
    }

    fun isRetryableHttpStatus(statusCode: Int): Boolean =
        statusCode == 408 || statusCode == 429 || statusCode in 500..599

    fun isRetryableError(error: Throwable): Boolean {
        val chain = generateSequence(error) { it.cause }.take(6).toList()
        if (chain.any { it is CancellationException }) return false
        return chain.any { it is InterruptedIOException || it is IOException }
    }

    fun describeFailureReason(error: Throwable): String {
        val chain = generateSequence(error) { it.cause }.take(6).toList()
        val timeout = chain.filterIsInstance<SocketTimeoutException>().firstOrNull()
        if (timeout != null) {
            val raw = (timeout.message ?: error.message).orEmpty()
            return when {
                raw.contains("connect", ignoreCase = true) -> "连接 GitHub 超时"
                raw.contains("read", ignoreCase = true) -> "等待 GitHub 响应超时"
                else -> "连接或读取 GitHub 超时"
            }
        }
        return when {
            chain.any { it is UnknownHostException } -> "无法解析 GitHub 域名，请检查网络"
            chain.any { it is ConnectException } -> "无法建立到 GitHub 的连接"
            chain.any { it is SSLException } -> "GitHub 安全连接握手失败"
            chain.any { it is EOFException } -> "与 GitHub 的连接意外中断"
            chain.any { it is SocketException } -> "网络连接异常中断"
            else -> {
                val rawMsg = (error.message ?: chain.last().message)?.trim().orEmpty()
                val safeMsg = DiagnosticRedactor.redact(rawMsg).take(80)
                if (safeMsg.isNotEmpty()) "连接 GitHub 失败：$safeMsg" else "网络异常"
            }
        }
    }

    fun formatCheckErrorMessage(error: Throwable, attemptsUsed: Int): String {
        val reason = describeFailureReason(error)
        return if (attemptsUsed > 1) {
            "$reason（已重试 ${attemptsUsed - 1} 次）"
        } else {
            reason
        }
    }

    fun isRateLimitResponse(statusCode: Int, rateLimitRemaining: String?, responseBody: String?): Boolean {
        if (statusCode == 429) return true
        if (statusCode != 403) return false
        return rateLimitRemaining?.trim() == "0" ||
            responseBody?.contains("rate limit", ignoreCase = true) == true
    }

    fun formatApiFailureMessage(
        statusCode: Int,
        hasToken: Boolean,
        rateLimitRemaining: String? = null,
        responseBody: String? = null
    ): String = when (statusCode) {
        403 -> if (isRateLimitResponse(statusCode, rateLimitRemaining, responseBody) || !hasToken) {
            if (hasToken) {
                "GitHub 请求触发限流（HTTP 403），请稍后再试或更换有效的 GitHub 访问令牌 (PAT)"
            } else {
                "GitHub 请求触发限流（HTTP 403），请前往「关于」页展开填写 GitHub 访问令牌 (PAT) 后重试"
            }
        } else {
            "GitHub 访问被拒绝（HTTP 403），请检查「关于」页填写的 GitHub 访问令牌 (PAT) 是否有效"
        }
        429 -> if (hasToken) {
            "GitHub 请求触发限流（HTTP 429），请稍后再试或更换有效的 GitHub 访问令牌 (PAT)"
        } else {
            "GitHub 请求触发限流（HTTP 429），请前往「关于」页展开填写 GitHub 访问令牌 (PAT) 后重试"
        }
        401 -> if (hasToken) {
            "GitHub 访问令牌 (PAT) 无效或已过期（HTTP 401），请前往「关于」页检查或清空后重试"
        } else {
            "GitHub 认证失败（HTTP 401），请稍后重试或在「关于」页填写 GitHub 访问令牌 (PAT)"
        }
        404 -> if (hasToken) {
            "未找到更新版本信息（HTTP 404），请检查网络或「关于」页的 GitHub 访问令牌 (PAT)"
        } else {
            "未找到公开的更新版本信息（HTTP 404），请稍后重试"
        }
        else -> "GitHub 请求失败 (HTTP $statusCode)"
    }

    fun formatHttpErrorMessage(statusCode: Int, attemptsUsed: Int, hasToken: Boolean = false): String {
        val retrySuffix = if (attemptsUsed > 1) "，已重试 ${attemptsUsed - 1} 次" else ""
        if (statusCode == 429) {
            return if (hasToken) {
                "GitHub 请求触发限流 (HTTP 429$retrySuffix)，请稍后再试或更换有效的 GitHub 访问令牌 (PAT)"
            } else {
                "GitHub 请求触发限流 (HTTP 429$retrySuffix)，请前往「关于」页展开填写 GitHub 访问令牌 (PAT) 后重试"
            }
        }
        return "GitHub 请求失败 (HTTP $statusCode$retrySuffix)"
    }

    fun formatRetryLogDetail(
        stageLabel: String,
        attempt: Int,
        maxAttempts: Int,
        reason: String,
        nextDelayMs: Long
    ): String = "$stageLabel 第 $attempt/$maxAttempts 次失败（$reason），${nextDelayMs}ms 后重试"
}

internal sealed class RetryStep<out T> {
    data class Success<T>(val value: T) : RetryStep<T>()
    data class Terminal<T>(val value: T) : RetryStep<T>()
    data class Retryable(
        val reason: String,
        val error: Throwable? = null,
        val httpStatus: Int = 0
    ) : RetryStep<Nothing>()
}

internal sealed class RetryOutcome<out T> {
    data class Succeeded<T>(val value: T, val attemptsUsed: Int) : RetryOutcome<T>()
    data class Terminal<T>(val value: T, val attemptsUsed: Int) : RetryOutcome<T>()
    data class Exhausted(
        val reason: String,
        val error: Throwable?,
        val httpStatus: Int,
        val attemptsUsed: Int
    ) : RetryOutcome<Nothing>()
}

object UpdateManager {
    const val GITHUB_REPO_OWNER = "yukiryo"
    const val GITHUB_REPO_NAME = "deepal-toolbox"
    const val PERIODIC_CHECK_INTERVAL_MS = 6L * 3600L * 1000L

    private val checkingInFlight = AtomicBoolean(false)

    fun shouldCheckPeriodic(
        nowMs: Long,
        lastCheckMs: Long,
        intervalMs: Long = PERIODIC_CHECK_INTERVAL_MS
    ): Boolean = lastCheckMs <= 0L || (nowMs - lastCheckMs >= intervalMs)

    fun isVersionIgnored(ignoredVersion: String, remoteTagOrVersion: String): Boolean {
        val normalizedIgnored = ignoredVersion.trim().removePrefix("v").removePrefix("V")
        if (normalizedIgnored.isEmpty()) return false
        val normalizedRemote = remoteTagOrVersion.trim().removePrefix("v").removePrefix("V")
        return normalizedIgnored.equals(normalizedRemote, ignoreCase = true)
    }

    fun buildDownloadUrl(targetUrl: String, node: ProxyNode): String =
        if (node.isRaw) targetUrl else "${node.prefix}$targetUrl"

    fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
        val remoteClean = remoteVersion.trim().removePrefix("v").removePrefix("V")
        val currentClean = currentVersion.trim().removePrefix("v").removePrefix("V")
        if (remoteClean == currentClean) return false

        val remoteParts = remoteClean.split('-', '_')[0].split('.').mapNotNull { it.toIntOrNull() }
        val currentParts = currentClean.split('-', '_')[0].split('.').mapNotNull { it.toIntOrNull() }

        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    suspend fun checkUpdate(context: Context, forceManual: Boolean = false): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            if (!checkingInFlight.compareAndSet(false, true)) {
                return@withContext UpdateCheckResult.NoUpdate
            }
            ToolboxDiagnostics.event(
                "update",
                "check",
                DiagnosticResult.START,
                "开始检测 GitHub Release 更新；手动=$forceManual；最大尝试=${UpdateCheckPolicy.DEFAULT_MAX_ATTEMPTS}"
            )
            val token = UpdatePreferences.getToken(context)
            val apiUrl = "https://api.github.com/repos/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME/releases/latest"
            try {
                val outcome = runWithRetry(
                    maxAttempts = UpdateCheckPolicy.DEFAULT_MAX_ATTEMPTS,
                    onRetry = { attempt, maxAttempts, reason, error, nextDelayMs ->
                        logRetryEvent("check_retry", "检查更新", attempt, maxAttempts, reason, error, nextDelayMs)
                    }
                ) { spec ->
                    var conn: HttpsURLConnection? = null
                    try {
                        conn = (URL(apiUrl).openConnection() as HttpsURLConnection).apply {
                            requestMethod = "GET"
                            useCaches = false
                            setRequestProperty("Accept", "application/vnd.github.v3+json")
                            setRequestProperty("User-Agent", "DeepalToolbox-Updater/${BuildConfig.VERSION_NAME}")
                            if (token.isNotBlank()) {
                                setRequestProperty("Authorization", "Bearer $token")
                            }
                            connectTimeout = spec.connectTimeoutMs
                            readTimeout = spec.readTimeoutMs
                        }

                        val responseCode = conn.responseCode
                        when {
                            responseCode == 200 -> {
                                val responseBody = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                                parseReleaseAttempt(context, responseBody, forceManual, spec.attempt)
                            }
                            responseCode == 401 || responseCode == 403 || responseCode == 404 -> {
                                val remaining = conn.getHeaderField("X-RateLimit-Remaining")
                                val errorBody = readErrorBodySnippet(conn)
                                val msg = UpdateCheckPolicy.formatApiFailureMessage(
                                    statusCode = responseCode,
                                    hasToken = token.isNotBlank(),
                                    rateLimitRemaining = remaining,
                                    responseBody = errorBody
                                )
                                ToolboxDiagnostics.event(
                                    "update",
                                    "check",
                                    DiagnosticResult.FAILURE,
                                    "$msg；已配Token=${token.isNotBlank()}；剩余配额=${remaining?.trim().orEmpty().ifEmpty { "未知" }}"
                                )
                                RetryStep.Terminal(UpdateCheckResult.Error(msg))
                            }
                            UpdateCheckPolicy.isRetryableHttpStatus(responseCode) -> {
                                RetryStep.Retryable(
                                    reason = "GitHub 返回 HTTP $responseCode",
                                    httpStatus = responseCode
                                )
                            }
                            else -> {
                                val msg = "GitHub 请求失败 (HTTP $responseCode)"
                                ToolboxDiagnostics.event("update", "check", DiagnosticResult.FAILURE, msg)
                                RetryStep.Terminal(UpdateCheckResult.Error(msg))
                            }
                        }
                    } finally {
                        runCatching { conn?.disconnect() }
                    }
                }

                when (outcome) {
                    is RetryOutcome.Succeeded -> outcome.value
                    is RetryOutcome.Terminal -> outcome.value
                    is RetryOutcome.Exhausted -> {
                        val error = outcome.error
                        if (error != null) {
                            val msg = UpdateCheckPolicy.formatCheckErrorMessage(error, outcome.attemptsUsed)
                            ToolboxDiagnostics.eventChain("update", "check", msg, error)
                            UpdateCheckResult.Error(msg, error)
                        } else {
                            val msg = UpdateCheckPolicy.formatHttpErrorMessage(
                                statusCode = outcome.httpStatus,
                                attemptsUsed = outcome.attemptsUsed,
                                hasToken = token.isNotBlank()
                            )
                            ToolboxDiagnostics.event("update", "check", DiagnosticResult.FAILURE, msg)
                            UpdateCheckResult.Error(msg)
                        }
                    }
                }
            } finally {
                checkingInFlight.set(false)
            }
        }

    suspend fun resolveDownloadUrl(context: Context, release: ReleaseInfo): String = withContext(Dispatchers.IO) {
        val token = UpdatePreferences.getToken(context)
        if (token.isNotBlank() && release.assetId > 0) {
            val assetUrl = "https://api.github.com/repos/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME/releases/assets/${release.assetId}"
            val outcome = runWithRetry(
                maxAttempts = UpdateCheckPolicy.DEFAULT_MAX_ATTEMPTS,
                onRetry = { attempt, maxAttempts, reason, error, nextDelayMs ->
                    logRetryEvent("resolve_asset_retry", "获取 S3 直链", attempt, maxAttempts, reason, error, nextDelayMs)
                }
            ) { spec ->
                var conn: HttpsURLConnection? = null
                try {
                    conn = (URL(assetUrl).openConnection() as HttpsURLConnection).apply {
                        instanceFollowRedirects = false
                        useCaches = false
                        requestMethod = "GET"
                        setRequestProperty("Accept", "application/octet-stream")
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("User-Agent", "DeepalToolbox-Updater/${BuildConfig.VERSION_NAME}")
                        connectTimeout = spec.connectTimeoutMs
                        readTimeout = spec.readTimeoutMs
                    }
                    val code = conn.responseCode
                    val location = conn.getHeaderField("Location")
                    when {
                        (code == 302 || code == 301 || code == 307) && !location.isNullOrBlank() -> {
                            val attemptSuffix = if (spec.attempt > 1) "（第 ${spec.attempt} 次尝试成功）" else ""
                            ToolboxDiagnostics.event("update", "resolve_asset", DiagnosticResult.SUCCESS, "成功获取 S3 预签名下载链接$attemptSuffix")
                            RetryStep.Success(location)
                        }
                        UpdateCheckPolicy.isRetryableHttpStatus(code) -> {
                            RetryStep.Retryable(reason = "HTTP $code", httpStatus = code)
                        }
                        else -> {
                            ToolboxDiagnostics.event("update", "resolve_asset", DiagnosticResult.FAILURE, "获取 S3 直链失败 (HTTP $code)，回退使用原始链接")
                            RetryStep.Terminal(release.browserDownloadUrl)
                        }
                    }
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }

            when (outcome) {
                is RetryOutcome.Succeeded -> return@withContext outcome.value
                is RetryOutcome.Terminal -> return@withContext outcome.value
                is RetryOutcome.Exhausted -> {
                    val detail = if (outcome.attemptsUsed > 1) {
                        "获取 S3 直链在重试后仍失败（共尝试 ${outcome.attemptsUsed} 次），回退使用原始链接"
                    } else {
                        "获取 S3 直链异常，回退使用原始链接"
                    }
                    val error = outcome.error
                    if (error != null) {
                        ToolboxDiagnostics.eventChain("update", "resolve_asset", detail, error)
                    } else {
                        ToolboxDiagnostics.event("update", "resolve_asset", DiagnosticResult.FAILURE, "$detail (HTTP ${outcome.httpStatus})")
                    }
                }
            }
        }
        release.browserDownloadUrl
    }

    internal suspend fun <T> runWithRetry(
        maxAttempts: Int = UpdateCheckPolicy.DEFAULT_MAX_ATTEMPTS,
        delayFn: suspend (Long) -> Unit = { delay(it) },
        onRetry: (attempt: Int, maxAttempts: Int, reason: String, error: Throwable?, nextDelayMs: Long) -> Unit = { _, _, _, _, _ -> },
        block: suspend (RetryAttemptSpec) -> RetryStep<T>
    ): RetryOutcome<T> {
        val boundedMax = maxAttempts.coerceAtLeast(1)
        var lastReason = "网络异常"
        var lastError: Throwable? = null
        var lastStatus = 0

        for (attempt in 1..boundedMax) {
            currentCoroutineContext().ensureActive()
            val spec = UpdateCheckPolicy.specForAttempt(attempt, boundedMax)
            val step = try {
                block(spec)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!UpdateCheckPolicy.isRetryableError(e)) {
                    return RetryOutcome.Exhausted(
                        reason = UpdateCheckPolicy.describeFailureReason(e),
                        error = e,
                        httpStatus = 0,
                        attemptsUsed = attempt
                    )
                }
                RetryStep.Retryable(
                    reason = UpdateCheckPolicy.describeFailureReason(e),
                    error = e
                )
            }

            when (step) {
                is RetryStep.Success -> return RetryOutcome.Succeeded(step.value, attempt)
                is RetryStep.Terminal -> return RetryOutcome.Terminal(step.value, attempt)
                is RetryStep.Retryable -> {
                    lastReason = step.reason
                    lastError = step.error
                    lastStatus = step.httpStatus
                    if (attempt < boundedMax) {
                        onRetry(attempt, boundedMax, step.reason, step.error, spec.retryDelayAfterFailureMs)
                        if (spec.retryDelayAfterFailureMs > 0L) {
                            delayFn(spec.retryDelayAfterFailureMs)
                        }
                    }
                }
            }
        }

        return RetryOutcome.Exhausted(
            reason = lastReason,
            error = lastError,
            httpStatus = lastStatus,
            attemptsUsed = boundedMax
        )
    }

    internal fun isPreferredApkAsset(assetName: String): Boolean =
        assetName.endsWith(".apk", ignoreCase = true) && (
            assetName.contains("深蓝L06工具箱") ||
                assetName.contains("深蓝工具箱") ||
                assetName.contains("toolbox", ignoreCase = true)
            )

    internal fun isManagedUpdateCacheFile(fileName: String): Boolean =
        (fileName.startsWith("深蓝L06工具箱-") || fileName.startsWith("深蓝工具箱-")) &&
            (fileName.endsWith(".apk") || fileName.endsWith(".tmp"))

    private fun parseReleaseAttempt(
        context: Context,
        responseBody: String,
        forceManual: Boolean,
        attempt: Int
    ): RetryStep<UpdateCheckResult> {
        val json = JSONObject(responseBody)
        val tagName = json.optString("tag_name", "")
        val name = json.optString("name", tagName)
        val body = json.optString("body", "暂无更新说明")
        val htmlUrl = json.optString("html_url", "https://github.com/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME/releases")
        val assetsArray = json.optJSONArray("assets")

        var chosenAssetId = 0L
        var chosenAssetName = ""
        var chosenAssetSize = 0L
        var chosenAssetUrl = ""

        if (assetsArray != null) {
            for (i in 0 until assetsArray.length()) {
                val asset = assetsArray.optJSONObject(i) ?: continue
                val assetName = asset.optString("name", "")
                if (assetName.endsWith(".apk", ignoreCase = true)) {
                    val id = asset.optLong("id", 0L)
                    val size = asset.optLong("size", 0L)
                    val url = asset.optString("browser_download_url", "")
                    val preferred = isPreferredApkAsset(assetName)
                    if (chosenAssetName.isEmpty() || preferred) {
                        chosenAssetId = id
                        chosenAssetName = assetName
                        chosenAssetSize = size
                        chosenAssetUrl = url
                        if (preferred) break
                    }
                }
            }
        }

        if (chosenAssetName.isEmpty()) {
            val msg = "最新 Release 未找到可安装的 APK 产物"
            ToolboxDiagnostics.event("update", "check", DiagnosticResult.FAILURE, msg)
            return RetryStep.Terminal(UpdateCheckResult.Error(msg))
        }

        val cleanVersion = tagName.removePrefix("v").removePrefix("V").trim()
        UpdatePreferences.setLastCheckTime(context, System.currentTimeMillis())
        val releaseInfo = ReleaseInfo(
            tagName = tagName,
            versionName = cleanVersion,
            title = name,
            body = body,
            htmlUrl = htmlUrl,
            assetId = chosenAssetId,
            assetName = chosenAssetName,
            assetSize = chosenAssetSize,
            browserDownloadUrl = chosenAssetUrl
        )

        val attemptSuffix = if (attempt > 1) "（第 $attempt 次尝试成功）" else ""
        val hasNewer = isNewerVersion(tagName, BuildConfig.VERSION_NAME)
        if (!hasNewer) {
            ToolboxDiagnostics.event("update", "check", DiagnosticResult.SUCCESS, "当前已是最新版本 (${BuildConfig.VERSION_NAME})$attemptSuffix")
            return RetryStep.Success(UpdateCheckResult.NoUpdate)
        }

        if (!forceManual) {
            val ignored = UpdatePreferences.getIgnoredVersion(context)
            if (isVersionIgnored(ignored, tagName)) {
                ToolboxDiagnostics.event("update", "check", DiagnosticResult.SUCCESS, "发现新版本 $cleanVersion，但已被用户忽略$attemptSuffix")
                return RetryStep.Success(UpdateCheckResult.NoUpdate)
            }
        }

        ToolboxDiagnostics.event("update", "check", DiagnosticResult.SUCCESS, "发现新版本: $cleanVersion$attemptSuffix")
        return RetryStep.Success(UpdateCheckResult.HasUpdate(releaseInfo))
    }

    private fun logRetryEvent(
        stage: String,
        stageLabel: String,
        attempt: Int,
        maxAttempts: Int,
        reason: String,
        error: Throwable?,
        nextDelayMs: Long
    ) {
        val detail = UpdateCheckPolicy.formatRetryLogDetail(stageLabel, attempt, maxAttempts, reason, nextDelayMs)
        if (error != null) {
            ToolboxDiagnostics.eventChain("update", stage, detail, error)
        } else {
            ToolboxDiagnostics.event("update", stage, DiagnosticResult.FAILURE, detail)
        }
    }

    suspend fun downloadUpdate(
        context: Context,
        release: ReleaseInfo,
        onProgress: (bytesRead: Long, totalBytes: Long, speedBps: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        ToolboxDiagnostics.event("update", "download", DiagnosticResult.START, "开始下载新版本: v${release.versionName}")
        val baseTargetUrl = resolveDownloadUrl(context, release)
        val candidateNodes = GitHubProxyManager.getCandidateNodesToTry(context)

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { file ->
            if (isManagedUpdateCacheFile(file.name)) {
                file.delete()
            }
        }

        val targetFile = File(updatesDir, "深蓝L06工具箱-v${release.versionName}.apk")
        val tempFile = File(updatesDir, "深蓝L06工具箱-v${release.versionName}.apk.tmp")

        for (node in candidateNodes) {
            currentCoroutineContext().ensureActive()
            val downloadUrl = buildDownloadUrl(baseTargetUrl, node)
            ToolboxDiagnostics.event("update", "download_try", DiagnosticResult.START, "尝试通过节点 [${node.name}] 下载")
            var conn: HttpURLConnection? = null
            var fos: FileOutputStream? = null
            try {
                if (tempFile.exists()) tempFile.delete()
                conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "DeepalToolbox-Updater/${BuildConfig.VERSION_NAME}")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IOException("HTTP $code from ${node.name}")
                }

                val contentLength = conn.contentLengthLong.let { if (it > 0) it else release.assetSize }
                val input = conn.inputStream
                fos = FileOutputStream(tempFile)

                val buffer = ByteArray(32 * 1024)
                var bytesReadTotal = 0L
                var lastTime = System.currentTimeMillis()
                var lastBytes = 0L
                var currentSpeed = 0L

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    fos.write(buffer, 0, count)
                    bytesReadTotal += count

                    val now = System.currentTimeMillis()
                    val elapsed = now - lastTime
                    if (elapsed >= 500) {
                        val bytesDelta = bytesReadTotal - lastBytes
                        currentSpeed = (bytesDelta * 1000L) / elapsed
                        lastTime = now
                        lastBytes = bytesReadTotal
                        onProgress(bytesReadTotal, contentLength, currentSpeed)
                    }
                }
                fos.flush()
                onProgress(bytesReadTotal, bytesReadTotal, currentSpeed)

                if (tempFile.length() > 0) {
                    if (targetFile.exists()) targetFile.delete()
                    if (tempFile.renameTo(targetFile)) {
                        pruneOldUpdates(updatesDir, targetFile)
                        ToolboxDiagnostics.event(
                            "update", "download", DiagnosticResult.SUCCESS,
                            "节点 [${node.name}] 下载完成: ${targetFile.length()} 字节"
                        )
                        return@withContext Result.success(targetFile)
                    }
                }
                throw IOException("下载文件写入失败")
            } catch (e: CancellationException) {
                try { tempFile.delete() } catch (_: Throwable) {}
                ToolboxDiagnostics.event("update", "download", DiagnosticResult.FAILURE, "用户取消下载")
                throw e
            } catch (e: Throwable) {
                ToolboxDiagnostics.eventChain("update", "download_try", "节点 [${node.name}] 下载失败，准备切换", e)
                try { tempFile.delete() } catch (_: Throwable) {}
            } finally {
                try { fos?.close() } catch (_: Throwable) {}
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }

        val finalErr = IOException("所有可用下载节点均失败，请检查网络或代理设置")
        ToolboxDiagnostics.eventChain("update", "download", "所有下载节点均失败", finalErr)
        Result.failure(finalErr)
    }

    suspend fun installApk(
        context: Context,
        apkFile: File,
        installMode: UpdateInstallMode = UpdatePreferences.getUpdateInstallMode(context),
        adbVerification: CharArray? = null,
        onStage: (String) -> Unit = {}
    ): Result<InstallOutcome> = withContext(Dispatchers.IO) {
        val apkSize = if (apkFile.isFile) apkFile.length() else 0L
        ToolboxDiagnostics.event(
            "update",
            "install",
            DiagnosticResult.START,
            "准备安装更新包；模式=${installMode.name}；手动密码=${adbVerification != null}；字节=$apkSize"
        )
        if (!apkFile.isFile || apkSize <= 0L) {
            adbVerification?.fill('\u0000')
            val error = IllegalStateException("安装包文件不存在或为空")
            ToolboxDiagnostics.eventChain("update", "install", "更新安装包校验失败", error)
            return@withContext Result.failure(error)
        }

        var shizukuFallbackReason: String? = null
        try {
            if (installMode == UpdateInstallMode.AUTO && adbVerification == null) {
                val state = ApkInstaller.state(context)
                if (state.directInstallCapable) {
                    onStage("下载完成，正在通过内置 Shizuku 安装器更新…")
                    val shizukuResult = ApkInstaller.installFile(
                        context = context,
                        apkFile = apkFile,
                        preferShizuku = true,
                        allowSystemFallback = false,
                        relaunchSelfOnSuccess = true,
                        onStage = onStage
                    )
                    if (shizukuResult.isSuccess) {
                        val outcome = shizukuResult.getOrThrow()
                        ToolboxDiagnostics.event(
                            "update",
                            "install",
                            DiagnosticResult.SUCCESS,
                            UpdateInstallPolicy.formatOutcomeLogDetail(outcome)
                        )
                        return@withContext Result.success(outcome)
                    }
                    val shizukuError = shizukuResult.exceptionOrNull()
                    if (shizukuError is CancellationException) throw shizukuError
                    if (shizukuError is DirectInstallFailureException &&
                        !DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(shizukuError.kind)
                    ) {
                        ToolboxDiagnostics.eventChain("update", "install", "Shizuku 安装更新失败", shizukuError)
                        return@withContext Result.failure(shizukuError)
                    }
                    shizukuFallbackReason = shizukuError?.message?.takeIf { it.isNotBlank() } ?: "Shizuku 直连失败"
                    ToolboxDiagnostics.event(
                        "update",
                        "install_fallback",
                        DiagnosticResult.FAILURE,
                        "Shizuku 安装未完成（$shizukuFallbackReason），自动回退本机 ADB"
                    )
                } else {
                    shizukuFallbackReason = state.message
                    ToolboxDiagnostics.event(
                        "update",
                        "install_fallback",
                        DiagnosticResult.FAILURE,
                        "Shizuku 未就绪（${state.message}），直接回退本机 ADB"
                    )
                }
            }

            if (installMode == UpdateInstallMode.AUTO && adbVerification == null) {
                onStage("Shizuku 不可用，正在自动回退本机 ADB 安装…")
            } else if (adbVerification == null) {
                onStage("正在通过本机 ADB 准备更新…")
            }

            val adbAttempt = runCatching {
                LocalAdbInstaller.install(
                    context = context,
                    apkFile = apkFile,
                    verification = adbVerification,
                    relaunchSelfOnSuccess = true,
                    onStage = onStage
                )
            }

            if (adbAttempt.isSuccess) {
                val adbResult = adbAttempt.getOrThrow()
                val outcome = InstallOutcome(
                    channel = InstallChannel.LOCAL_ADB,
                    confirmedInstalled = true,
                    message = adbResult.message,
                    fallbackFromShizuku = (installMode == UpdateInstallMode.AUTO),
                    fallbackReason = shizukuFallbackReason
                )
                ToolboxDiagnostics.event(
                    "update",
                    "install",
                    DiagnosticResult.SUCCESS,
                    UpdateInstallPolicy.formatOutcomeLogDetail(outcome)
                )
                return@withContext Result.success(outcome)
            }

            val adbError = adbAttempt.exceptionOrNull()!!
            if (adbError is CancellationException) throw adbError
            if (adbError is AdbVerificationRequiredException ||
                adbError is AdbVerificationRejectedException ||
                adbError is LocalAdbPackageRejectedException
            ) {
                ToolboxDiagnostics.eventChain("update", "install", "本机 ADB 安装未完成", adbError)
                return@withContext Result.failure(adbError)
            }
            if (adbError !is LocalAdbUnavailableException) {
                ToolboxDiagnostics.eventChain("update", "install", "本机 ADB 安装异常", adbError)
                return@withContext Result.failure(adbError)
            }

            val adbReason = adbError.message?.takeIf { it.isNotBlank() } ?: "本机 ADB 未就绪"
            ToolboxDiagnostics.event(
                "update",
                "install_fallback",
                DiagnosticResult.FAILURE,
                "本机 ADB 不可用（$adbReason），兜底调起系统安装界面"
            )
            onStage("本机 ADB 未就绪，正在调起系统安装界面…")
            val systemResult = ApkInstaller.installFile(
                context = context,
                apkFile = apkFile,
                preferShizuku = false,
                onStage = onStage
            )
            return@withContext systemResult.map { rawOutcome ->
                val combinedReason = listOfNotNull(shizukuFallbackReason, adbReason)
                    .distinct()
                    .joinToString("；")
                rawOutcome.copy(
                    fallbackFromShizuku = (installMode == UpdateInstallMode.AUTO),
                    fallbackReason = combinedReason.ifBlank { adbReason }
                )
            }.onSuccess { outcome ->
                ToolboxDiagnostics.event(
                    "update",
                    "install",
                    DiagnosticResult.SUCCESS,
                    UpdateInstallPolicy.formatOutcomeLogDetail(outcome)
                )
            }.onFailure { sysError ->
                ToolboxDiagnostics.eventChain("update", "install", "系统安装界面回退失败", sysError)
            }
        } finally {
            adbVerification?.fill('\u0000')
        }
    }

    private fun readErrorBodySnippet(conn: HttpURLConnection): String = runCatching {
        val stream = conn.errorStream ?: return@runCatching ""
        stream.bufferedReader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(2048)
            val count = reader.read(buffer)
            if (count > 0) String(buffer, 0, count) else ""
        }
    }.getOrDefault("")

    private fun pruneOldUpdates(updatesDir: File, keepFile: File) {
        updatesDir.listFiles()
            ?.filter { file -> file.isFile && file.name.endsWith(".apk") && file.absolutePath != keepFile.absolutePath }
            ?.forEach { stale -> runCatching { stale.delete() } }
    }
}
