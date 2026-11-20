package dev.deepal.toolbox.update

import android.content.Context
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.installer.InstallOutcome
import dev.deepal.toolbox.installer.UpdateInstallPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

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
            ToolboxDiagnostics.event("update", "check", DiagnosticResult.START, "开始检测 GitHub Release 更新；手动=$forceManual")
            val token = UpdatePreferences.getToken(context)
            val apiUrl = "https://api.github.com/repos/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME/releases/latest"
            var conn: HttpsURLConnection? = null
            try {
                currentCoroutineContext().ensureActive()
                conn = (URL(apiUrl).openConnection() as HttpsURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github.v3+json")
                    setRequestProperty("User-Agent", "DeepalToolbox-Updater/${BuildConfig.VERSION_NAME}")
                    if (token.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer $token")
                    }
                    connectTimeout = 10000
                    readTimeout = 10000
                }

                val responseCode = conn.responseCode
                if (responseCode == 200) {
                    val responseBody = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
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
                                if (chosenAssetName.isEmpty() || assetName.contains("深蓝工具箱") || assetName.contains("toolbox")) {
                                    chosenAssetId = id
                                    chosenAssetName = assetName
                                    chosenAssetSize = size
                                    chosenAssetUrl = url
                                    if (assetName.contains("深蓝工具箱") || assetName.contains("toolbox")) break
                                }
                            }
                        }
                    }

                    if (chosenAssetName.isEmpty()) {
                        val msg = "最新 Release 未找到可安装的 APK 产物"
                        ToolboxDiagnostics.event("update", "check", DiagnosticResult.FAILURE, msg)
                        return@withContext UpdateCheckResult.Error(msg)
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

                    val hasNewer = isNewerVersion(tagName, BuildConfig.VERSION_NAME)
                    if (!hasNewer) {
                        ToolboxDiagnostics.event("update", "check", DiagnosticResult.SUCCESS, "当前已是最新版本 (${BuildConfig.VERSION_NAME})")
                        return@withContext UpdateCheckResult.NoUpdate
                    }

                    if (!forceManual) {
                        val ignored = UpdatePreferences.getIgnoredVersion(context)
                        if (isVersionIgnored(ignored, tagName)) {
                            ToolboxDiagnostics.event("update", "check", DiagnosticResult.SUCCESS, "发现新版本 $cleanVersion，但已被用户忽略")
                            return@withContext UpdateCheckResult.NoUpdate
                        }
                    }

                    ToolboxDiagnostics.event("update", "check", DiagnosticResult.SUCCESS, "发现新版本: $cleanVersion")
                    return@withContext UpdateCheckResult.HasUpdate(releaseInfo)
                } else if (responseCode == 401 || responseCode == 403 || responseCode == 404) {
                    val msg = if (token.isBlank()) {
                        "访问 GitHub 私有仓库需配置有效 Personal Access Token (PAT)"
                    } else {
                        "GitHub 访问失败 (HTTP $responseCode)，请检查 PAT 权限"
                    }
                    ToolboxDiagnostics.event("update", "check", DiagnosticResult.FAILURE, msg)
                    return@withContext UpdateCheckResult.Error(msg)
                } else {
                    val msg = "GitHub 请求失败 (HTTP $responseCode)"
                    ToolboxDiagnostics.event("update", "check", DiagnosticResult.FAILURE, msg)
                    return@withContext UpdateCheckResult.Error(msg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                ToolboxDiagnostics.eventChain("update", "check", "检查更新异常", e)
                return@withContext UpdateCheckResult.Error("无法连接到 GitHub: ${e.message ?: "网络超时"}", e)
            } finally {
                checkingInFlight.set(false)
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }

    suspend fun resolveDownloadUrl(context: Context, release: ReleaseInfo): String = withContext(Dispatchers.IO) {
        val token = UpdatePreferences.getToken(context)
        if (token.isNotBlank() && release.assetId > 0) {
            val assetUrl = "https://api.github.com/repos/$GITHUB_REPO_OWNER/$GITHUB_REPO_NAME/releases/assets/${release.assetId}"
            var conn: HttpsURLConnection? = null
            try {
                conn = (URL(assetUrl).openConnection() as HttpsURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/octet-stream")
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("User-Agent", "DeepalToolbox-Updater/${BuildConfig.VERSION_NAME}")
                    connectTimeout = 10000
                    readTimeout = 10000
                }
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                if ((code == 302 || code == 301 || code == 307) && !location.isNullOrBlank()) {
                    ToolboxDiagnostics.event("update", "resolve_asset", DiagnosticResult.SUCCESS, "成功获取 S3 预签名下载链接")
                    return@withContext location
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                ToolboxDiagnostics.eventChain("update", "resolve_asset", "获取 S3 直链异常，回退使用原始链接", e)
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }
        release.browserDownloadUrl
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
            if (file.name.startsWith("深蓝工具箱-") && (file.name.endsWith(".apk") || file.name.endsWith(".tmp"))) {
                file.delete()
            }
        }

        val targetFile = File(updatesDir, "深蓝工具箱-v${release.versionName}.apk")
        val tempFile = File(updatesDir, "深蓝工具箱-v${release.versionName}.apk.tmp")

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
        preferBuiltin: Boolean = true,
        onStage: (String) -> Unit = {}
    ): Result<InstallOutcome> {
        val apkSize = if (apkFile.isFile) apkFile.length() else 0L
        ToolboxDiagnostics.event(
            "update",
            "install",
            DiagnosticResult.START,
            "准备安装更新包；优先内置=$preferBuiltin；字节=$apkSize"
        )
        if (!apkFile.isFile || apkSize <= 0L) {
            val error = IllegalStateException("安装包文件不存在或为空")
            ToolboxDiagnostics.eventChain("update", "install", "更新安装包校验失败", error)
            return Result.failure(error)
        }
        return ApkInstaller.installFile(
            context = context,
            apkFile = apkFile,
            preferShizuku = preferBuiltin,
            onStage = onStage
        ).onSuccess { outcome ->
            ToolboxDiagnostics.event(
                "update",
                "install",
                DiagnosticResult.SUCCESS,
                UpdateInstallPolicy.formatOutcomeLogDetail(outcome)
            )
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("update", "install", "安装更新包失败", error)
        }
    }

    private fun pruneOldUpdates(updatesDir: File, keepFile: File) {
        updatesDir.listFiles()
            ?.filter { file -> file.isFile && file.name.endsWith(".apk") && file.absolutePath != keepFile.absolutePath }
            ?.forEach { stale -> runCatching { stale.delete() } }
    }
}
