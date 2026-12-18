package dev.deepal.toolbox.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.min

/**
 * 更新通道地址与低层 HTTP 读取工具。
 *
 * 阶段一（无需任何外部账号）：
 * 1. 更新清单 `update.json`：随每个 GitHub Release 作为资产上传，
 *    通过 `releases/latest/download/update.json` 读取，不经过 `api.github.com`，不受匿名 API 频控。
 * 2. Atom 备用：`releases.atom` 只读网页订阅源，取最新正式版 tag/说明，再尝试该 tag 的 update.json 或按命名约定拼下载地址。
 * 3. `api.github.com/repos/.../releases/latest`：最后兜底（带 Token/ETag 缓存）。
 * 阶段二接入国内更新源时，只需把国内地址插到这些常量前面。
 */
object UpdateSources {
    const val GITHUB_WEB_BASE = "https://github.com/yukiryo/deepal-toolbox"
    const val GITHUB_RELEASES_WEB = "$GITHUB_WEB_BASE/releases"
    const val LATEST_MANIFEST_URL = "$GITHUB_WEB_BASE/releases/latest/download/update.json"
    const val ATOM_URL = "$GITHUB_WEB_BASE/releases.atom"
    const val PROXY_LIST_URL = "$GITHUB_WEB_BASE/releases/latest/download/proxy-nodes.json"
    const val LATEST_API_URL =
        "https://api.github.com/repos/${UpdateManager.GITHUB_REPO_OWNER}/${UpdateManager.GITHUB_REPO_NAME}/releases/latest"
    const val API_BASE_URL =
        "https://api.github.com/repos/${UpdateManager.GITHUB_REPO_OWNER}/${UpdateManager.GITHUB_REPO_NAME}"
    const val APK_ASSET_PREFIX = "deepal-l06-toolbox-"

    /** 更新清单/Atom 等网页小请求的单次超时（短超时，失败尽快进入下一条通道）。 */
    const val META_CONNECT_TIMEOUT_MS = 8_000
    const val META_READ_TIMEOUT_MS = 10_000
    const val META_MAX_CHARS = 256 * 1024

    /**
     * 测速样本地址：正常用最新清单里的 APK 直链；清单取不到时退回这个历史正式版资产
     * （已发布资产长期保留，真实走 github.com → objects.githubusercontent.com 下载链路，仅用于吞吐探针）。
     */
    const val FALLBACK_SPEED_TEST_URL =
        "$GITHUB_WEB_BASE/releases/download/v2.2.0/deepal-l06-toolbox-2.2.0.apk"

    fun tagManifestUrl(tag: String): String = "$GITHUB_WEB_BASE/releases/download/$tag/update.json"

    fun conventionalAssetName(version: String): String = "$APK_ASSET_PREFIX$version.apk"

    fun conventionalApkUrl(tag: String, version: String): String =
        "$GITHUB_WEB_BASE/releases/download/$tag/${conventionalAssetName(version)}"

    fun userAgent(versionName: String): String = "DeepalToolbox-Updater/$versionName"
}

class HttpStatusException(val statusCode: Int) : IOException("HTTP $statusCode")

/** 通道失败时携带给用户看的安全文案，底层异常保留在 cause。 */
class UpdateChannelException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** 依次尝试更新通道，返回第一个成功结果；全部失败时返回每个通道的错误。 */
internal suspend fun firstChannelSuccess(
    channels: List<Pair<String, suspend () -> ReleaseInfo?>>,
    onFailure: (channel: String, error: Throwable) -> Unit = { _, _ -> }
): Pair<Pair<String, ReleaseInfo>?, List<Pair<String, Throwable>>> {
    val failures = mutableListOf<Pair<String, Throwable>>()
    for ((name, fetch) in channels) {
        currentCoroutineContext().ensureActive()
        try {
            val release = fetch()
            if (release != null) return (name to release) to failures
            throw UpdateChannelException("通道未返回版本信息")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failures += name to e
            onFailure(name, e)
        }
    }
    return null to failures
}

internal object UpdateHttp {
    fun getText(
        url: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        maxChars: Int = UpdateSources.META_MAX_CHARS,
        accept: String? = null,
        userAgent: String
    ): String {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                useCaches = false
                instanceFollowRedirects = true
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", userAgent)
                if (!accept.isNullOrBlank()) setRequestProperty("Accept", accept)
            }
            val code = conn.responseCode
            if (code !in 200..299) throw HttpStatusException(code)
            val reader = conn.inputStream.bufferedReader(Charsets.UTF_8)
            return reader.use { input ->
                val builder = StringBuilder()
                val buffer = CharArray(8 * 1024)
                while (builder.length < maxChars) {
                    val count = input.read(buffer, 0, min(buffer.size, maxChars - builder.length))
                    if (count <= 0) break
                    builder.append(buffer, 0, count)
                }
                builder.toString()
            }
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }
}

/** GitHub Releases Atom 订阅源解析（纯字符串解析，宿主单测可直接覆盖）。 */
object ReleaseAtomParser {
    data class AtomRelease(
        val tagName: String,
        val title: String,
        val body: String,
        val htmlUrl: String
    )

    private val ENTRY_REGEX = Regex("<entry\\b[\\s\\S]*?</entry>", RegexOption.IGNORE_CASE)
    private val LINK_HREF_REGEX =
        Regex("<link\\b[^>]*href\\s*=\\s*\"([^\"]*?/releases/tag/[^\"]+)\"[^>]*>", RegexOption.IGNORE_CASE)
    private val TAG_IN_URL_REGEX = Regex("/releases/tag/([^\"&#\\s/?#]+)", RegexOption.IGNORE_CASE)
    private val ID_REGEX = Regex("<id>\\s*([^<]+?)\\s*</id>", RegexOption.IGNORE_CASE)
    private val TITLE_REGEX = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
    private val CONTENT_REGEX = Regex("<content[^>]*>([\\s\\S]*?)</content>", RegexOption.IGNORE_CASE)

    fun parseLatestStable(xml: String): AtomRelease? {
        for (entry in ENTRY_REGEX.findAll(xml).map { it.value }.take(20)) {
            val release = parseEntry(entry) ?: continue
            val cleanVersion = release.tagName.removePrefix("v").removePrefix("V")
            if (cleanVersion.contains('-')) continue
            if (!cleanVersion.matches(Regex("\\d+(\\.\\d+)*"))) continue
            return release
        }
        return null
    }

    internal fun parseEntry(entry: String): AtomRelease? {
        var href = LINK_HREF_REGEX.find(entry)?.groupValues?.get(1)
        var tag = href?.let { TAG_IN_URL_REGEX.find(it)?.groupValues?.get(1) }?.let(::decodeXmlEntities)?.trim()
        if (tag.isNullOrBlank()) {
            val id = ID_REGEX.find(entry)?.groupValues?.get(1).orEmpty()
            val candidate = id.substringAfterLast('/')
            if (candidate.isNotBlank()) tag = decodeXmlEntities(candidate).trim()
        }
        if (tag.isNullOrBlank()) return null
        if (href.isNullOrBlank()) {
            href = "${UpdateSources.GITHUB_RELEASES_WEB}/tag/$tag"
        } else {
            href = decodeXmlEntities(href)
            if (href.startsWith("/")) href = "https://github.com$href"
        }
        val title = TITLE_REGEX.find(entry)?.groupValues?.get(1)
            ?.let(::decodeXmlEntities)?.let(::stripHtmlTags)?.trim().orEmpty()
            .ifBlank { tag }
        val body = CONTENT_REGEX.find(entry)?.groupValues?.get(1)
            ?.let(::decodeXmlEntities)?.let(::htmlToText).orEmpty()
        return AtomRelease(tagName = tag, title = title, body = body, htmlUrl = href)
    }

    internal fun decodeXmlEntities(raw: String): String {
        var text = Regex("&#(x?)([0-9a-fA-F]+);").replace(raw) { match ->
            val isHex = match.groupValues[1].equals("x", ignoreCase = true)
            val code = match.groupValues[2].let { if (isHex) it.toIntOrNull(16) else it.toIntOrNull() }
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else match.value
        }
        text = text
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
        return text
    }

    internal fun stripHtmlTags(html: String): String = html.replace(Regex("<[^>]+>"), "")

    internal fun htmlToText(html: String): String {
        var text = html
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</p\\s*>"), "\n")
            .replace(Regex("(?i)</li\\s*>"), "\n")
            .replace(Regex("(?i)<li[^>]*>"), "- ")
            .replace(Regex("(?i)</h[1-6]\\s*>"), "\n")
            .replace(Regex("(?i)<h[1-6][^>]*>"), "\n")
        text = stripHtmlTags(text)
        text = decodeXmlEntities(text)
        return text.lines()
            .joinToString("\n") { it.trimEnd() }
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }
}

/** 测速结果与下载进度的速度文案（英文小数点，避免地区格式化差异）。 */
object SpeedTextPolicy {
    private fun formatter(): DecimalFormat =
        DecimalFormat("#.#", DecimalFormatSymbols(Locale.US))

    fun formatSpeed(bps: Long): String {
        if (bps <= 0L) return "0 KB/s"
        val df = formatter()
        return when {
            bps >= 1024L * 1024L -> "${df.format(bps / (1024.0 * 1024.0))} MB/s"
            bps >= 1024L -> "${df.format(bps / 1024.0)} KB/s"
            else -> "$bps B/s"
        }
    }

    fun formatSpeedDetail(speedBps: Long, latencyMs: Long): String = when {
        speedBps > 0L && latencyMs > 0L -> "${formatSpeed(speedBps)} · ${latencyMs}ms"
        speedBps > 0L -> formatSpeed(speedBps)
        latencyMs > 0L -> "${latencyMs}ms"
        else -> "超时"
    }
}
