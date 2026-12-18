package dev.deepal.toolbox.update

import android.content.Context
import android.content.SharedPreferences
import dev.deepal.toolbox.installer.SelfRelaunchPolicy
import org.json.JSONObject

object UpdatePreferences {
    private const val PREFS_NAME = "deepal_toolbox_update_prefs"

    const val PROXY_MODE_AUTO = "auto"
    const val PROXY_MODE_RAW = "raw"
    const val PROXY_MODE_CUSTOM = "custom"
    const val PROXY_MODE_SPECIFIC = "specific"

    private const val KEY_TOKEN = "github_token"
    private const val KEY_PROXY_MODE = "proxy_mode"
    private const val KEY_SELECTED_PROXY_ID = "selected_proxy_id"
    private const val KEY_CUSTOM_PROXY_URL = "custom_proxy_url"
    private const val KEY_PENDING_SELF_RELAUNCH_AT = "pending_self_relaunch_at"
    private const val KEY_CHECK_ON_STARTUP = "check_on_startup"
    private const val KEY_CHECK_PERIODIC = "check_periodic"
    private const val KEY_LAST_CHECK_TIME = "last_check_time"
    private const val KEY_IGNORED_VERSION = "ignored_version"
    private const val KEY_SPEEDTEST_TIME = "speedtest_time"
    private const val KEY_SPEEDTEST_BEST_PREFIX = "speedtest_best_prefix"
    private const val KEY_SPEEDTEST_BEST_NAME = "speedtest_best_name"
    private const val KEY_SPEEDTEST_BEST_LATENCY = "speedtest_best_latency"
    private const val KEY_SPEEDTEST_LATENCIES_JSON = "speedtest_latencies_json"
    private const val KEY_SPEEDTEST_SPEEDS_JSON = "speedtest_speeds_json"
    private const val KEY_SPEEDTEST_BEST_SPEED = "speedtest_best_speed"
    private const val KEY_REMOTE_PROXIES_JSON = "remote_proxies_json"
    private const val KEY_REMOTE_PROXIES_FETCHED_AT = "remote_proxies_fetched_at"
    private const val KEY_API_ETAG = "api_etag"
    private const val KEY_API_CACHED_BODY = "api_cached_body"
    private const val KEY_LAST_MANIFEST = "last_update_manifest"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getToken(context: Context): String =
        prefs(context).getString(KEY_TOKEN, "").orEmpty()

    fun setToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_TOKEN, token.trim()).apply()
    }

    fun getProxyMode(context: Context): String =
        prefs(context).getString(KEY_PROXY_MODE, PROXY_MODE_AUTO).orEmpty().ifEmpty { PROXY_MODE_AUTO }

    fun setProxyMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_PROXY_MODE, mode).apply()
    }

    fun getSelectedProxyId(context: Context): String =
        prefs(context).getString(KEY_SELECTED_PROXY_ID, "").orEmpty()

    fun setSelectedProxyId(context: Context, id: String) {
        prefs(context).edit().putString(KEY_SELECTED_PROXY_ID, id).apply()
    }

    fun getCustomProxyUrl(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_PROXY_URL, "").orEmpty()

    fun setCustomProxyUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_CUSTOM_PROXY_URL, url.trim()).apply()
    }

    fun markPendingSelfRelaunch(context: Context, nowMs: Long = System.currentTimeMillis()) {
        synchronized(this) {
            runCatching {
                prefs(context).edit().putLong(KEY_PENDING_SELF_RELAUNCH_AT, nowMs).commit()
            }
        }
    }

    fun consumePendingSelfRelaunch(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        synchronized(this) {
            return runCatching {
                val p = prefs(context)
                val markedAt = p.getLong(KEY_PENDING_SELF_RELAUNCH_AT, 0L)
                if (markedAt != 0L || p.contains(KEY_PENDING_SELF_RELAUNCH_AT)) {
                    p.edit().remove(KEY_PENDING_SELF_RELAUNCH_AT).commit()
                }
                SelfRelaunchPolicy.isPendingMarkerValid(markedAt, nowMs)
            }.getOrDefault(false)
        }
    }

    fun isCheckOnStartup(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CHECK_ON_STARTUP, true)

    fun setCheckOnStartup(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CHECK_ON_STARTUP, enabled).apply()
    }

    fun isCheckPeriodic(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CHECK_PERIODIC, true)

    fun setCheckPeriodic(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CHECK_PERIODIC, enabled).apply()
    }

    fun getLastCheckTime(context: Context): Long =
        prefs(context).getLong(KEY_LAST_CHECK_TIME, 0L)

    fun setLastCheckTime(context: Context, timestamp: Long) {
        prefs(context).edit().putLong(KEY_LAST_CHECK_TIME, timestamp).apply()
    }

    fun getIgnoredVersion(context: Context): String =
        prefs(context).getString(KEY_IGNORED_VERSION, "").orEmpty()

    fun setIgnoredVersion(context: Context, version: String) {
        prefs(context).edit().putString(KEY_IGNORED_VERSION, version.trim()).apply()
    }

    fun getCachedSpeedTest(context: Context): CachedSpeedTest? {
        val p = prefs(context)
        val timestamp = p.getLong(KEY_SPEEDTEST_TIME, 0L)
        if (timestamp == 0L || System.currentTimeMillis() - timestamp > 30 * 60 * 1000L) {
            return null
        }
        val bestPrefix = p.getString(KEY_SPEEDTEST_BEST_PREFIX, null) ?: return null
        val bestName = p.getString(KEY_SPEEDTEST_BEST_NAME, "") ?: ""
        val bestLatency = p.getLong(KEY_SPEEDTEST_BEST_LATENCY, -1L)
        val bestSpeed = p.getLong(KEY_SPEEDTEST_BEST_SPEED, 0L)
        val latenciesJson = p.getString(KEY_SPEEDTEST_LATENCIES_JSON, "{}") ?: "{}"
        val speedsJson = p.getString(KEY_SPEEDTEST_SPEEDS_JSON, "{}") ?: "{}"
        val map = mutableMapOf<String, Long>()
        runCatching {
            val obj = JSONObject(latenciesJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                map[key] = obj.optLong(key, -1L)
            }
        }
        val speeds = mutableMapOf<String, Long>()
        runCatching {
            val obj = JSONObject(speedsJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                speeds[key] = obj.optLong(key, 0L)
            }
        }
        return CachedSpeedTest(
            timestamp = timestamp,
            bestPrefix = bestPrefix,
            bestName = bestName,
            bestLatency = bestLatency,
            latencies = map,
            speeds = speeds,
            bestSpeed = bestSpeed
        )
    }

    fun saveSpeedTest(
        context: Context,
        bestPrefix: String,
        bestName: String,
        bestLatency: Long,
        latencies: Map<String, Long>,
        speeds: Map<String, Long> = emptyMap(),
        bestSpeed: Long = 0L
    ) {
        val obj = JSONObject()
        latencies.forEach { (k, v) -> obj.put(k, v) }
        val speedObj = JSONObject()
        speeds.forEach { (k, v) -> speedObj.put(k, v) }
        prefs(context).edit()
            .putLong(KEY_SPEEDTEST_TIME, System.currentTimeMillis())
            .putString(KEY_SPEEDTEST_BEST_PREFIX, bestPrefix)
            .putString(KEY_SPEEDTEST_BEST_NAME, bestName)
            .putLong(KEY_SPEEDTEST_BEST_LATENCY, bestLatency)
            .putLong(KEY_SPEEDTEST_BEST_SPEED, bestSpeed)
            .putString(KEY_SPEEDTEST_LATENCIES_JSON, obj.toString())
            .putString(KEY_SPEEDTEST_SPEEDS_JSON, speedObj.toString())
            .apply()
    }

    fun getRemoteProxyNodesJson(context: Context): String =
        prefs(context).getString(KEY_REMOTE_PROXIES_JSON, "").orEmpty()

    fun getRemoteProxyFetchedAt(context: Context): Long =
        prefs(context).getLong(KEY_REMOTE_PROXIES_FETCHED_AT, 0L)

    fun setRemoteProxyNodes(context: Context, json: String, fetchedAtMs: Long) {
        prefs(context).edit()
            .putString(KEY_REMOTE_PROXIES_JSON, json)
            .putLong(KEY_REMOTE_PROXIES_FETCHED_AT, fetchedAtMs)
            .apply()
    }

    fun getApiEtag(context: Context): String =
        prefs(context).getString(KEY_API_ETAG, "").orEmpty()

    fun getApiCachedBody(context: Context): String =
        prefs(context).getString(KEY_API_CACHED_BODY, "").orEmpty()

    fun setApiCache(context: Context, etag: String, body: String) {
        prefs(context).edit()
            .putString(KEY_API_ETAG, etag)
            .putString(KEY_API_CACHED_BODY, body)
            .apply()
    }

    fun getLastManifest(context: Context): String =
        prefs(context).getString(KEY_LAST_MANIFEST, "").orEmpty()

    fun setLastManifest(context: Context, json: String) {
        prefs(context).edit().putString(KEY_LAST_MANIFEST, json).apply()
    }
}

data class CachedSpeedTest(
    val timestamp: Long,
    val bestPrefix: String,
    val bestName: String,
    val bestLatency: Long,
    val latencies: Map<String, Long>,
    val speeds: Map<String, Long> = emptyMap(),
    val bestSpeed: Long = 0L
)
