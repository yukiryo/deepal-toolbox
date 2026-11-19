package dev.deepal.toolbox.prefs

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.UserManager
import dev.deepal.toolbox.autoscale.AutoScaleRule
import org.json.JSONArray
import org.json.JSONObject

data class LegacySnapshot(
    val displayScalePercent: Int,
    val backgroundEnabled: Boolean,
    val bootStartEnabled: Boolean,
    val bootLastReport: String?,
    val bootLiveStatus: String?,
    val bootLastSignal: String?,
    val bootLastStage: String?,
    val bootAutoScaleDesired: Boolean,
    val landscapeEnabled: Boolean,
    val landscapeScope: Int,
    val landscapePackage: String?,
    val landscapeLabel: String?,
    val autoScaleEnabled: Boolean,
    val autoScaleRules: List<AutoScaleRule>,
    val hudLyricsEnabled: Boolean
)

object ToolboxPreferences {
    const val DISPLAY = "display"
    const val BACKGROUND_PROTECTION = "background-protection"
    const val BOOT_START = "boot-start"
    const val BOOT_START_DEVICE = "boot-start-device"
    const val FORCE_LANDSCAPE = "force-landscape"
    const val AUTO_SCALE = "shizuku-auto-scale-v1"
    const val HUD_LYRICS = "hud-lyrics-v1"

    fun display(context: Context): SharedPreferences = context.preferences(DISPLAY)
    fun background(context: Context): SharedPreferences = context.preferences(BACKGROUND_PROTECTION)
    fun boot(context: Context): SharedPreferences = context.preferences(BOOT_START)
    fun bootDevice(context: Context): SharedPreferences = deviceContext(context).preferences(BOOT_START_DEVICE)
    fun landscape(context: Context): SharedPreferences = context.preferences(FORCE_LANDSCAPE)
    fun autoScale(context: Context): SharedPreferences = context.preferences(AUTO_SCALE)
    fun hudLyrics(context: Context): SharedPreferences = context.preferences(HUD_LYRICS)

    fun isUserUnlocked(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        manager?.isUserUnlocked == true || Build.VERSION.SDK_INT < 24
    }.getOrDefault(false)

    fun readLegacySnapshot(context: Context): LegacySnapshot = runCatching {
        val displayPrefs = display(context)
        val backgroundPrefs = background(context)
        val bootPrefs = boot(context)
        val devicePrefs = bootDevice(context)
        val landscapePrefs = landscape(context)
        val autoPrefs = autoScale(context)
        val hudPrefs = hudLyrics(context)
        val signal = devicePrefs.getString("lastSignalAction", null)
        val stage = devicePrefs.getString("lastStage", null)
        val signalAt = devicePrefs.getLong("lastSignalAt", 0)
        LegacySnapshot(
            displayScalePercent = displayPrefs.getInt("scalePercent", 0),
            backgroundEnabled = backgroundPrefs.getBoolean("enabled", false),
            bootStartEnabled = bootPrefs.getBoolean("enabled", devicePrefs.getBoolean("enabled", false)),
            bootLastReport = bootPrefs.getString("lastReport", null),
            bootLiveStatus = bootPrefs.getString("liveStatus", null),
            bootLastSignal = signal?.let { "$signal @ $signalAt" },
            bootLastStage = stage,
            bootAutoScaleDesired = if (bootPrefs.contains("autoScaleDesired")) {
                bootPrefs.getBoolean("autoScaleDesired", false)
            } else {
                autoPrefs.getBoolean("enabled", false)
            },
            landscapeEnabled = landscapePrefs.getBoolean("desiredEnabled", false),
            landscapeScope = landscapePrefs.getInt("scope", 0),
            landscapePackage = landscapePrefs.getString("package", null),
            landscapeLabel = landscapePrefs.getString("label", null),
            autoScaleEnabled = autoPrefs.getBoolean("enabled", false),
            autoScaleRules = readAutoScaleRules(autoPrefs),
            hudLyricsEnabled = hudPrefs.getBoolean("enabled", false)
        )
    }.getOrElse {
        LegacySnapshot(
            displayScalePercent = 0,
            backgroundEnabled = false,
            bootStartEnabled = false,
            bootLastReport = null,
            bootLiveStatus = null,
            bootLastSignal = null,
            bootLastStage = null,
            bootAutoScaleDesired = false,
            landscapeEnabled = false,
            landscapeScope = 0,
            landscapePackage = null,
            landscapeLabel = null,
            autoScaleEnabled = false,
            autoScaleRules = emptyList(),
            hudLyricsEnabled = false
        )
    }

    fun parseRulesJson(raw: String): List<AutoScaleRule> = runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val packageName = item.optString("packageName")
            if (packageName.isBlank()) return@mapNotNull null
            AutoScaleRule(
                packageName = packageName,
                label = item.optString("appLabel", packageName),
                percent = item.optInt("scalePercent", 100).coerceIn(25, 200)
            )
        }
    }.getOrDefault(emptyList())

    fun rulesToJson(rules: List<AutoScaleRule>): String {
        val array = JSONArray()
        rules.forEach { rule ->
            array.put(
                JSONObject()
                    .put("packageName", rule.packageName)
                    .put("appLabel", rule.label)
                    .put("scalePercent", rule.percent.coerceIn(25, 200))
            )
        }
        return array.toString()
    }

    fun readAutoScaleRules(prefs: SharedPreferences): List<AutoScaleRule> = runCatching {
        val raw = prefs.getString("rulesJson", null)
        if (!raw.isNullOrBlank()) {
            val parsed = parseRulesJson(raw)
            if (parsed.isNotEmpty()) return@runCatching parsed
        }
        val packageName = prefs.getString("packageName", null).orEmpty()
        if (packageName.isNotBlank()) {
            listOf(
                AutoScaleRule(
                    packageName = packageName,
                    label = prefs.getString("appLabel", packageName) ?: packageName,
                    percent = prefs.getInt("scalePercent", 100).coerceIn(25, 200)
                )
            )
        } else {
            emptyList()
        }
    }.getOrDefault(emptyList())

    fun setBackgroundEnabled(context: Context, enabled: Boolean): Boolean =
        background(context).edit().putBoolean("enabled", enabled).commit()

    fun setBootStartEnabled(context: Context, enabled: Boolean): Boolean {
        val normalSaved = boot(context).edit().putBoolean("enabled", enabled).commit()
        val deviceSaved = bootDevice(context).edit().putBoolean("enabled", enabled).commit()
        return normalSaved && deviceSaved
    }

    fun setLandscapeEnabled(context: Context, enabled: Boolean): Boolean =
        landscape(context).edit().putBoolean("desiredEnabled", enabled).commit()

    fun setHudLyricsEnabled(context: Context, enabled: Boolean): Boolean =
        hudLyrics(context).edit().putBoolean("enabled", enabled).commit()

    fun setAutoScaleDesired(context: Context, desired: Boolean): Boolean =
        boot(context).edit().putBoolean("autoScaleDesired", desired).commit()

    fun autoScaleBootDesired(context: Context): Boolean = runCatching {
        val bootPrefs = boot(context)
        if (bootPrefs.contains("autoScaleDesired")) {
            bootPrefs.getBoolean("autoScaleDesired", false)
        } else {
            autoScale(context).getBoolean("enabled", false)
        }
    }.getOrDefault(false)

    fun writeAutoScaleRules(context: Context, rules: List<AutoScaleRule>, enabled: Boolean): Boolean {
        val arrayString = rulesToJson(rules)
        val first = rules.firstOrNull()
        return autoScale(context).edit()
            .putString("rulesJson", arrayString)
            .putString("packageName", first?.packageName.orEmpty())
            .putString("appLabel", first?.label.orEmpty())
            .putInt("scalePercent", first?.percent ?: 100)
            .putBoolean("enabled", enabled && rules.isNotEmpty())
            .putString("revision", java.util.UUID.randomUUID().toString())
            .commit()
    }

    fun recordBootSignal(context: Context, action: String) {
        runCatching {
            bootDevice(context).edit()
                .putString("lastSignalAction", action)
                .putLong("lastSignalAt", System.currentTimeMillis())
                .commit()
        }
    }

    fun recordBootStage(context: Context, stage: String) {
        runCatching {
            val prefs = bootDevice(context)
            if (prefs.getString("lastStage", null) == stage) return
            prefs.edit()
                .putString("lastStage", stage)
                .putLong("lastStageAt", System.currentTimeMillis())
                .commit()
        }
    }

    fun recordLiveStatus(context: Context, status: String) {
        runCatching { boot(context).edit().putString("liveStatus", status).commit() }
    }

    fun markCurrentBootSkipped(context: Context): Boolean = runCatching {
        val bootCount = android.provider.Settings.Global.getInt(
            context.contentResolver,
            "boot_count",
            -1
        )
        val editor = bootDevice(context).edit()
        if (bootCount >= 0) editor.putInt("stoppedBootCount", bootCount)
        else editor.putLong("stoppedElapsedRealtime", android.os.SystemClock.elapsedRealtime())
        editor.commit()
    }.getOrDefault(false)

    fun shouldStartThisBoot(context: Context): Boolean = runCatching {
        val enabled = if (isUserUnlocked(context)) {
            boot(context).getBoolean("enabled", bootDevice(context).getBoolean("enabled", false))
        } else {
            bootDevice(context).getBoolean("enabled", false)
        }
        if (!enabled) return false
        val bootCount = android.provider.Settings.Global.getInt(
            context.contentResolver,
            "boot_count",
            -1
        )
        val prefs = if (isUserUnlocked(context)) boot(context) else bootDevice(context)
        if (bootCount >= 0) prefs.getInt("stoppedBootCount", -1) != bootCount
        else {
            val stopped = prefs.getLong("stoppedElapsedRealtime", 0)
            stopped <= 0 || android.os.SystemClock.elapsedRealtime() < stopped
        }
    }.getOrDefault(false)

    private fun Context.preferences(name: String): SharedPreferences =
        getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun deviceContext(context: Context): Context =
        if (Build.VERSION.SDK_INT >= 24) context.createDeviceProtectedStorageContext() else context
}
