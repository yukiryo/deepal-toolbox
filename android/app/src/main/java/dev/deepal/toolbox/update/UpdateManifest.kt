package dev.deepal.toolbox.update

import org.json.JSONObject

/**
 * 更新清单 `update.json`（作为 GitHub Release 资产随每个正式版上传）。
 * App 通过 `releases/latest/download/update.json` 读取，不经过 `api.github.com`。
 */
data class UpdateManifest(
    val schema: Int,
    val tagName: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val assetName: String,
    val assetSize: Long,
    val sha256: String?,
    val downloadUrls: List<String>
) {
    fun toReleaseInfo(): ReleaseInfo = ReleaseInfo(
        tagName = tagName,
        versionName = versionName,
        title = title.ifBlank { tagName },
        body = notes,
        htmlUrl = htmlUrl,
        assetId = 0L,
        assetName = assetName,
        assetSize = assetSize,
        browserDownloadUrl = downloadUrls.first(),
        assetSha256 = sha256
    )

    companion object {
        const val SCHEMA_VERSION = 1
        private const val MAX_DOWNLOAD_URLS = 5
        private val SHA256_REGEX = Regex("[0-9a-fA-F]{64}")

        /** 解析失败或字段不合法返回 null，调用方继续尝试 Atom/API 通道。 */
        fun parse(jsonText: String): UpdateManifest? {
            if (jsonText.isBlank()) return null
            return try {
                val json = JSONObject(jsonText)
                val schema = json.optInt("schema", SCHEMA_VERSION)
                if (schema != SCHEMA_VERSION) return null
                var tag = json.optString("tag", "").trim()
                var version = json.optString("version", "").trim()
                if (version.startsWith("v") || version.startsWith("V")) version = version.substring(1)
                if (tag.isBlank() && version.isNotBlank()) tag = "v$version"
                if (version.isBlank() && tag.isNotBlank()) version = tag.removePrefix("v").removePrefix("V").trim()
                if (tag.isBlank() || version.isBlank()) return null
                if (!version.matches(Regex("\\d+(\\.\\d+)*([-+][0-9A-Za-z.-]+)?"))) return null

                val assetName = json.optString("assetName", "").trim()
                if (assetName.isEmpty() || !assetName.endsWith(".apk", ignoreCase = true)) return null
                if (!UpdateManager.isPreferredApkAsset(assetName)) return null

                val assetSize = json.optLong("assetSize", 0L)
                if (assetSize <= 0L) return null

                val rawSha = json.optString("sha256", "").trim()
                val sha256 = if (rawSha.isEmpty()) {
                    null
                } else {
                    val normalized = rawSha.removePrefix("sha256:").trim()
                    if (!SHA256_REGEX.matches(normalized)) return null
                    normalized
                }

                val urls = mutableListOf<String>()
                val array = json.optJSONArray("downloadUrls") ?: return null
                for (i in 0 until array.length()) {
                    if (urls.size >= MAX_DOWNLOAD_URLS) break
                    val url = array.optString(i, "").trim()
                    if (url.startsWith("https://", ignoreCase = true) && url.length > "https://".length) {
                        urls.add(url)
                    }
                }
                if (urls.isEmpty()) return null

                val htmlUrl = json.optString("htmlUrl", "")
                    .trim()
                    .ifBlank { "${UpdateSources.GITHUB_RELEASES_WEB}/tag/$tag" }
                    .takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: "${UpdateSources.GITHUB_RELEASES_WEB}/tag/$tag"
                val title = json.optString("title", "").trim().ifBlank { tag }
                val notes = json.optString("notes", "")

                UpdateManifest(
                    schema = schema,
                    tagName = tag,
                    versionName = version,
                    title = title,
                    notes = notes,
                    htmlUrl = htmlUrl,
                    assetName = assetName,
                    assetSize = assetSize,
                    sha256 = sha256,
                    downloadUrls = urls
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}
