package dev.deepal.toolbox.prefs

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.UserManager
import dev.deepal.toolbox.ambient.AmbientRhythmSettings
import dev.deepal.toolbox.autoscale.AutoScaleRule
import dev.deepal.toolbox.autoscale.AutoScaleRules
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.island.SceneIslandSettings
import dev.deepal.toolbox.landscape.LandscapeApp
import dev.deepal.toolbox.landscape.LandscapeCompatRules
import dev.deepal.toolbox.landscape.LandscapeSyncPolicy
import dev.deepal.toolbox.mediacard.MediaCardSettings
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBackendPolicy
import dev.deepal.toolbox.privilege.PrivilegeMigrationEvidence
import dev.deepal.toolbox.privilege.PrivilegeDiagnostics
import dev.deepal.toolbox.privilege.PrivilegeSwitchJournal
import dev.deepal.toolbox.ui.OnboardingPolicy
import dev.deepal.toolbox.ui.home.CarHomeLayout
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Collections
import java.util.IdentityHashMap

data class ToolboxSettingsSnapshot(
    val displayScalePercent: Int,
    val backgroundEnabled: Boolean,
    val bootStartEnabled: Boolean,
    val bootLastReport: String?,
    val bootLiveStatus: String?,
    val bootLastSignal: String?,
    val bootLastStage: String?,
    val bootAutoScaleDesired: Boolean,
    val landscapeEnabled: Boolean,
    val landscapeApps: List<LandscapeApp>,
    val landscapeLedger: List<LandscapeSyncPolicy.LandscapeLedgerEntry> = emptyList(),
    val landscapePendingResetCount: Int = 0,
    val autoScaleEnabled: Boolean,
    val autoScaleRules: List<AutoScaleRule>,
    val hudLyricsEnabled: Boolean,
    val nightMode: Int = NightModePolicy.MODE_SYSTEM,
    val carHomeLayout: CarHomeLayout = CarHomeLayout.DEFAULT
)

object NightModePolicy {
    const val MODE_SYSTEM = 0
    const val MODE_LIGHT = 1
    const val MODE_DARK = 2

    fun normalize(mode: Int): Int = when (mode) {
        MODE_SYSTEM, MODE_LIGHT, MODE_DARK -> mode
        else -> MODE_SYSTEM
    }

    fun nextMode(currentMode: Int, systemCurrentlyNight: Boolean): Int = when (currentMode) {
        MODE_SYSTEM -> if (systemCurrentlyNight) MODE_LIGHT else MODE_DARK
        MODE_DARK -> if (systemCurrentlyNight) MODE_SYSTEM else MODE_LIGHT
        MODE_LIGHT -> if (systemCurrentlyNight) MODE_DARK else MODE_SYSTEM
        else -> MODE_SYSTEM
    }

    fun appCompatNightMode(mode: Int): Int = when (normalize(mode)) {
        MODE_LIGHT -> 1
        MODE_DARK -> 2
        else -> -1
    }

    fun label(mode: Int): String = when (normalize(mode)) {
        MODE_LIGHT -> "浅色模式"
        MODE_DARK -> "深色模式"
        else -> "跟随系统"
    }
}

object BootPolicy {
    private val signalTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

    fun shouldStart(
        bootEnabled: Boolean,
        currentBootCount: Int,
        stoppedBootCounts: List<Int>,
        currentElapsedRealtimeMs: Long,
        stoppedElapsedRealtimesMs: List<Long>
    ): Boolean {
        if (!bootEnabled) return false
        return if (currentBootCount >= 0) {
            stoppedBootCounts.none { it == currentBootCount }
        } else {
            stoppedElapsedRealtimesMs.none { it > 0L && currentElapsedRealtimeMs >= it }
        }
    }

    fun formatSignal(action: String?, timestampMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String? {
        val cleaned = action?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val shortAction = cleaned.substringAfterLast('.')
        return if (timestampMs > 0L) {
            val formatted = signalTimeFormatter.format(Instant.ofEpochMilli(timestampMs).atZone(zoneId))
            "$shortAction ($formatted)"
        } else {
            shortAction
        }
    }
}

object ToolboxPreferences {
    // commit(false) 已可能改变 Android 进程内存，下次迁移必须重试磁盘提交。
    private val pendingBackendCommits = Collections.newSetFromMap(IdentityHashMap<SharedPreferences, Boolean>())
    const val DISPLAY = "display"
    const val BACKGROUND_PROTECTION = "background-protection"
    const val BOOT_START = "boot-start"
    const val BOOT_START_DEVICE = "boot-start-device"
    const val FORCE_LANDSCAPE = "force-landscape"
    // 保留既有的自动缩放偏好文件名，保证从旧版本覆盖升级时无缝继承用户已保存的规则列表。
    const val AUTO_SCALE = "shizuku-auto-scale-v1"
    const val HUD_LYRICS = "hud-lyrics-v1"
    const val LOCAL_ADB = "local-adb-v1"
    /** 手机端伴侣最近设备，独立键，不能影响旧版偏好判断。 */
    const val RECENT_ADB_DEVICES = "recent-adb-devices-v1"
    const val ONBOARDING = "onboarding-v1"
    const val PRIVILEGE_BACKEND = "privilege-backend-v1"

    fun display(context: Context): SharedPreferences = context.preferences(DISPLAY)
    fun background(context: Context): SharedPreferences = context.preferences(BACKGROUND_PROTECTION)
    fun boot(context: Context): SharedPreferences = context.preferences(BOOT_START)
    fun bootDevice(context: Context): SharedPreferences = deviceContext(context).preferences(BOOT_START_DEVICE)
    fun landscape(context: Context): SharedPreferences = context.preferences(FORCE_LANDSCAPE)
    fun autoScale(context: Context): SharedPreferences = context.preferences(AUTO_SCALE)
    fun hudLyrics(context: Context): SharedPreferences = context.preferences(HUD_LYRICS)
    fun localAdb(context: Context): SharedPreferences = context.preferences(LOCAL_ADB)
    fun recentAdbDevices(context: Context): SharedPreferences = context.preferences(RECENT_ADB_DEVICES)
    fun onboarding(context: Context): SharedPreferences = context.preferences(ONBOARDING)
    fun privilegeBackend(context: Context): SharedPreferences = context.preferences(PRIVILEGE_BACKEND)
    fun privilegeSwitch(context: Context): SharedPreferences = context.preferences(PrivilegeSwitchJournal.PREFS)

    /** 默认读取不落盘；迁移由启动入口在其他能力初始化前显式调用。 */
    fun readPrivilegeBackend(prefs: SharedPreferences): PrivilegeBackend =
        PrivilegeBackend.parse(prefs.all["backend"] as? String) ?: PrivilegeBackend.LOCAL_ADB

    fun getPrivilegeBackend(context: Context): PrivilegeBackend = readPrivilegeBackend(privilegeBackend(context))

    fun capturePrivilegeMigrationEvidence(
        applicationId: String,
        stores: Map<String, Map<String, Any?>>
    ): PrivilegeMigrationEvidence {
        val auto = stores[AUTO_SCALE].orEmpty()
        val landscape = stores[FORCE_LANDSCAPE].orEmpty()
        val local = stores[LOCAL_ADB].orEmpty()
        val validAutoRules = runCatching {
            !AutoScaleRules.parse(auto["rulesJson"] as? String).apply { rejectOwner(applicationId) }.isEmpty()
        }.getOrDefault(false)
        val validLegacyAutoPackage = runCatching {
            !AutoScaleRules.single(auto["packageName"] as? String, null, 100).apply { rejectOwner(applicationId) }.isEmpty()
        }.getOrDefault(false)
        return PrivilegeMigrationEvidence(
            savedBackend = PrivilegeBackend.parse(stores[PRIVILEGE_BACKEND]?.get("backend") as? String),
            labPackage = applicationId.endsWith(".lab"),
            localAdbConfigured = setOf("port", "wireless_enabled", "wireless_connect_port", "wireless_host").any(local::containsKey),
            legacyLocalAdbInstall = stores["deepal_toolbox_update_prefs"]?.get("install_mode") == "local_adb",
            autoScaleUsed = validAutoRules || validLegacyAutoPackage || auto["enabled"] == true || auto["pendingRestore"] == true ||
                stores[BOOT_START]?.get("autoScaleDesired") == true,
            landscapeUsed = parseLandscapeAppsJson(landscape["appsJson"] as? String ?: "[]").any {
                LandscapeCompatRules.isValidPackageName(it.packageName, applicationId)
            } || LandscapeCompatRules.isValidPackageName(landscape["package"] as? String, applicationId) ||
                landscape["desiredEnabled"] == true ||
                LandscapeSyncPolicy.parseLedgerJson(landscape["ledgerJson"] as? String).isNotEmpty()
        )
    }

    fun migratePrivilegeBackend(context: Context): Boolean = runPrivilegeMigration(isUserUnlocked(context)) {
        val stores = listOf(PRIVILEGE_BACKEND, AUTO_SCALE, FORCE_LANDSCAPE, BOOT_START, LOCAL_ADB,
            "deepal_toolbox_update_prefs").associateWith { context.preferences(it).all.toMap() }
        val evidence = capturePrivilegeMigrationEvidence(context.packageName, stores)
        migratePrivilegeBackend(privilegeBackend(context), evidence)
    }

    internal fun runPrivilegeMigration(userUnlocked: Boolean,
        diagnostics: PrivilegeDiagnostics = PrivilegeDiagnostics.DEFAULT, migrate: () -> Boolean): Boolean {
        if (!userUnlocked) {
            diagnostics.event("backend_migration_deferred", DiagnosticResult.FAILURE, "reason=user_locked")
            return false
        }
        return runCatching(migrate).getOrElse {
            diagnostics.event("backend_migration", DiagnosticResult.FAILURE, "reason=exception", it)
            false
        }
    }

    @Synchronized
    fun migratePrivilegeBackend(prefs: SharedPreferences, evidence: PrivilegeMigrationEvidence,
        diagnostics: PrivilegeDiagnostics = PrivilegeDiagnostics.DEFAULT): Boolean {
        var backend = PrivilegeBackendPolicy.choose(evidence)
        val result = runCatching {
            val existing = PrivilegeBackend.parse(prefs.all["backend"] as? String)
            if (existing != null && prefs !in pendingBackendCommits) return true
            backend = existing ?: backend
            prefs.edit().putString("backend", backend.name).commit()
        }
        val saved = result.getOrDefault(false)
        if (saved) pendingBackendCommits.remove(prefs) else pendingBackendCommits.add(prefs)
        diagnostics.event("backend_migration", if (saved) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "backend=$backend lab=${evidence.labPackage} local_config=${evidence.localAdbConfigured} " +
                "legacy_scale=${evidence.autoScaleUsed} legacy_landscape=${evidence.landscapeUsed} " +
                "legacy_local_adb_install=${evidence.legacyLocalAdbInstall} " +
                "reason=${if (result.isFailure) "exception" else if (saved) "none" else "commit_false"}", result.exceptionOrNull())
        return saved
    }

    fun hasExistingUserPreferenceKeys(keysByStore: Map<String, Set<String>>): Boolean =
        OnboardingPolicy.hasLegacyPreferenceKeys(keysByStore.filterKeys {
            it != PRIVILEGE_BACKEND && it != PrivilegeSwitchJournal.PREFS
        })

    fun isOnboardingCompleted(context: Context): Boolean = runCatching {
        onboarding(context).getBoolean("completed", false)
    }.getOrDefault(false)

    fun markOnboardingCompleted(context: Context, versionCode: Int, reason: String): Boolean = runCatching {
        onboarding(context).edit()
            .putBoolean("completed", true)
            .putInt("completedVersion", versionCode)
            .putString("reason", reason)
            .putLong("completedAt", System.currentTimeMillis())
            .commit()
    }.getOrDefault(false)

    fun hasExistingUserPreferences(context: Context): Boolean = runCatching {
        val stores = listOf(
            DISPLAY to display(context),
            BACKGROUND_PROTECTION to background(context),
            BOOT_START to boot(context),
            FORCE_LANDSCAPE to landscape(context),
            AUTO_SCALE to autoScale(context),
            HUD_LYRICS to hudLyrics(context),
            LOCAL_ADB to localAdb(context),
            MediaCardSettings.PREFS to context.preferences(MediaCardSettings.PREFS),
            SceneIslandSettings.PREFS to context.preferences(SceneIslandSettings.PREFS),
            AmbientRhythmSettings.PREFS to context.preferences(AmbientRhythmSettings.PREFS),
            "deepal_toolbox_update_prefs" to context.preferences("deepal_toolbox_update_prefs"),
            BOOT_START_DEVICE to bootDevice(context)
        )
        val keysMap = stores.associate { (name, prefs) -> name to prefs.all.keys.toSet() }
        hasExistingUserPreferenceKeys(keysMap)
    }.getOrDefault(false)

    fun isUserUnlocked(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        manager?.isUserUnlocked == true || Build.VERSION.SDK_INT < 24
    }.getOrDefault(false)

    fun getDisplayScalePercent(context: Context): Int = runCatching {
        display(context).getInt("scalePercent", 0)
    }.getOrDefault(0)

    fun setDisplayScalePercent(context: Context, scalePercent: Int) {
        display(context).edit().putInt("scalePercent", scalePercent).apply()
    }

    fun getNightMode(context: Context): Int = runCatching {
        NightModePolicy.normalize(
            display(context).getInt("nightMode", NightModePolicy.MODE_SYSTEM)
        )
    }.getOrDefault(NightModePolicy.MODE_SYSTEM)

    fun setNightMode(context: Context, mode: Int) {
        val normalized = NightModePolicy.normalize(mode)
        display(context).edit().putInt("nightMode", normalized).apply()
    }

    fun readCarHomeLayout(prefs: SharedPreferences): CarHomeLayout =
        CarHomeLayout.parse(prefs.getString(CarHomeLayout.PREF_KEY, null))

    fun getCarHomeLayout(context: Context): CarHomeLayout = runCatching {
        readCarHomeLayout(display(context))
    }.getOrDefault(CarHomeLayout.DEFAULT)

    fun setCarHomeLayout(context: Context, layout: CarHomeLayout): Boolean = runCatching {
        display(context).edit().putString(CarHomeLayout.PREF_KEY, layout.key).commit()
    }.getOrDefault(false)

    fun readSnapshot(context: Context): ToolboxSettingsSnapshot = runCatching {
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
            val parsedLedger = readLandscapeLedger(landscapePrefs)
            val pendingResets = parsedLedger.count {
                it.status == LandscapeSyncPolicy.LedgerStatus.PENDING_RESET ||
                    it.status == LandscapeSyncPolicy.LedgerStatus.PARTIAL
            }
            ToolboxSettingsSnapshot(
                displayScalePercent = displayPrefs.getInt("scalePercent", 0),
                backgroundEnabled = backgroundPrefs.getBoolean("enabled", false),
                bootStartEnabled = bootPrefs.getBoolean("enabled", devicePrefs.getBoolean("enabled", false)),
                bootLastReport = bootPrefs.getString("lastReport", null),
                bootLiveStatus = bootPrefs.getString("liveStatus", null),
                bootLastSignal = BootPolicy.formatSignal(signal, signalAt),
                bootLastStage = stage,
                bootAutoScaleDesired = if (bootPrefs.contains("autoScaleDesired")) {
                    bootPrefs.getBoolean("autoScaleDesired", false)
                } else {
                    autoPrefs.getBoolean("enabled", false)
                },
                landscapeEnabled = landscapePrefs.getBoolean("desiredEnabled", false),
                landscapeApps = readLandscapeApps(landscapePrefs),
                landscapeLedger = parsedLedger,
                landscapePendingResetCount = pendingResets,
                autoScaleEnabled = autoPrefs.getBoolean("enabled", false),
                autoScaleRules = readAutoScaleRules(autoPrefs),
                hudLyricsEnabled = hudPrefs.getBoolean("enabled", false),
                nightMode = NightModePolicy.normalize(
                    displayPrefs.getInt("nightMode", NightModePolicy.MODE_SYSTEM)
                ),
                carHomeLayout = readCarHomeLayout(displayPrefs)
            )
    }.getOrElse {
        ToolboxSettingsSnapshot(
            displayScalePercent = 0,
            backgroundEnabled = false,
            bootStartEnabled = false,
            bootLastReport = null,
            bootLiveStatus = null,
            bootLastSignal = null,
            bootLastStage = null,
            bootAutoScaleDesired = false,
            landscapeEnabled = false,
            landscapeApps = emptyList(),
            landscapeLedger = emptyList(),
            landscapePendingResetCount = 0,
            autoScaleEnabled = false,
            autoScaleRules = emptyList(),
            hudLyricsEnabled = false,
            nightMode = NightModePolicy.MODE_SYSTEM,
            carHomeLayout = CarHomeLayout.DEFAULT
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

    fun parseLandscapeAppsJson(raw: String): List<LandscapeApp> = runCatching {
        val array = JSONArray(raw)
        val seen = HashSet<String>()
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val packageName = if (item.isNull("packageName")) "" else item.optString("packageName", "").trim()
            if (packageName.isEmpty() || !seen.add(packageName)) return@mapNotNull null
            val rawLabel = if (item.isNull("appLabel")) "" else item.optString("appLabel", "")
            val label = rawLabel.trim().ifEmpty { packageName }
            LandscapeApp(packageName = packageName, label = label)
        }
    }.getOrDefault(emptyList())

    fun landscapeAppsToJson(apps: List<LandscapeApp>): String {
        val array = JSONArray()
        val seen = HashSet<String>()
        apps.forEach { app ->
            val packageName = app.packageName.trim()
            if (packageName.isEmpty() || !seen.add(packageName)) return@forEach
            val label = app.label.trim().ifEmpty { packageName }
            array.put(
                JSONObject()
                    .put("packageName", packageName)
                    .put("appLabel", label)
            )
        }
        return array.toString()
    }

    fun readLandscapeApps(prefs: SharedPreferences): List<LandscapeApp> = runCatching {
        val raw = prefs.getString("appsJson", null)
        if (raw.isNullOrBlank()) emptyList() else parseLandscapeAppsJson(raw)
    }.getOrDefault(emptyList())

    fun setLandscapeApps(context: Context, apps: List<LandscapeApp>): Boolean =
        landscape(context).edit()
            .putString("appsJson", landscapeAppsToJson(apps))
            .remove("scope")
            .remove("package")
            .remove("label")
            .commit()

    fun readLandscapeLedger(prefs: SharedPreferences): List<LandscapeSyncPolicy.LandscapeLedgerEntry> = runCatching {
        val raw = prefs.getString("ledgerJson", null)
        if (raw.isNullOrBlank()) emptyList() else LandscapeSyncPolicy.parseLedgerJson(raw)
    }.getOrDefault(emptyList())

    fun writeLandscapeLedger(context: Context, entries: List<LandscapeSyncPolicy.LandscapeLedgerEntry>): Boolean =
        landscape(context).edit()
            .putString("ledgerJson", LandscapeSyncPolicy.ledgerToJson(entries))
            .commit()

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
        val elapsed = android.os.SystemClock.elapsedRealtime()
        val writeMarker: (SharedPreferences) -> Boolean = { prefs ->
            val editor = prefs.edit()
            if (bootCount >= 0) editor.putInt("stoppedBootCount", bootCount)
            else editor.putLong("stoppedElapsedRealtime", elapsed)
            editor.commit()
        }
        val deviceSaved = writeMarker(bootDevice(context))
        val userSaved = if (isUserUnlocked(context)) writeMarker(boot(context)) else true
        deviceSaved && userSaved
    }.getOrDefault(false)

    fun shouldStartThisBoot(context: Context): Boolean = runCatching {
        val unlocked = isUserUnlocked(context)
        val enabled = if (unlocked) {
            boot(context).getBoolean("enabled", bootDevice(context).getBoolean("enabled", false))
        } else {
            bootDevice(context).getBoolean("enabled", false)
        }
        val bootCount = android.provider.Settings.Global.getInt(
            context.contentResolver,
            "boot_count",
            -1
        )
        val sources = if (unlocked) listOf(boot(context), bootDevice(context)) else listOf(bootDevice(context))
        BootPolicy.shouldStart(
            bootEnabled = enabled,
            currentBootCount = bootCount,
            stoppedBootCounts = sources.map { it.getInt("stoppedBootCount", -1) },
            currentElapsedRealtimeMs = android.os.SystemClock.elapsedRealtime(),
            stoppedElapsedRealtimesMs = sources.map { it.getLong("stoppedElapsedRealtime", 0L) }
        )
    }.getOrDefault(false)

    private fun Context.preferences(name: String): SharedPreferences =
        getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun deviceContext(context: Context): Context =
        if (Build.VERSION.SDK_INT >= 24) context.createDeviceProtectedStorageContext() else context
}
