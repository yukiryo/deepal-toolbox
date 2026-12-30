package dev.deepal.toolbox.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import dev.deepal.toolbox.ambient.AmbientRhythmSettings
import dev.deepal.toolbox.background.BackgroundProtectionService
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.island.SceneIslandSettings
import dev.deepal.toolbox.landscape.LandscapeSyncPolicy.LedgerStatus
import dev.deepal.toolbox.mediacard.MediaCardSettings
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBackendState
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import org.json.JSONArray

internal enum class RailDestination(val label: String, val glyph: Glyph, val tools: List<String> = emptyList()) {
    HOME("总览", Glyph.HOME),
    APPS("应用", Glyph.APP, listOf("split-apk", "adb-install", "auto-scale", "force-landscape")),
    MEDIA("媒体", Glyph.MUSIC, listOf("hud-lyrics")),
    BACKGROUND("后台", Glyph.BOOT, listOf("background-boot")),
    ABOUT("关于", Glyph.INFO)
}

internal enum class MediaTab(val label: String) {
    HUD("HUD 歌词"), CARD("主页卡片"), ISLAND("灵动岛"), AMBIENT("氛围灯")
}

internal fun canHandOff(busy: Boolean, owner: String?, fromSplit: Boolean) =
    !busy || (fromSplit && owner == "split-apk")

// 仅在关于页确实探测过且方式未改变时创建，随当前界面会话失效。
internal data class BackendSample(val state: PrivilegeBackendState, val checkedAt: Long) {
    fun describe(selected: PrivilegeBackend?, now: Long, current: PrivilegeBackendState? = state): String = when {
        current == null || current.session != state.session || current.recoveryPending ||
            current.availability != state.availability -> "待检测"
        selected != state.backend || state.recoveryPending || now - checkedAt !in 0L..30_000L -> "待检测"
        state.ready -> "上次检测已就绪"
        else -> "上次检测未就绪"
    }
}

internal fun Boolean?.switchLabel() = when (this) { true -> "已开启"; false -> "已关闭"; null -> "状态未知" }

internal fun Boolean?.switchShortLabel() = when (this) { true -> "开启"; false -> "关闭"; null -> "未知" }

internal fun Boolean?.switchTinyLabel() = when (this) { true -> "开"; false -> "关"; null -> "未知" }

private fun List<Boolean?>.anyEnabled(): Boolean? = when {
    true in this -> true
    null in this -> null
    else -> false
}

internal data class OverviewState(
    val auto: Boolean?, val landscape: Boolean?, val media: List<Boolean?>,
    val background: Boolean?, val boot: Boolean?,
    val autoDesired: Boolean? = false, val autoPending: Boolean? = false,
    val percents: List<Int>? = emptyList(), val landscapeCount: Int? = 0,
    val partial: Int? = 0, val pending: Int? = 0, val residual: Int? = 0,
    val cardInstalled: Boolean? = null, val running: Boolean = false,
    val backend: String = "执行方式未知", val detection: String = "待检测"
) {
    val groups = listOf(auto, landscape, media.anyEnabled(), listOf(background, boot).anyEnabled())
    val count = groups.takeUnless { null in it }?.count { it == true }
    val knownGroupCount = groups.count { it == true }
    val mediaCount = media.takeUnless { null in it }?.count { it == true }
    val featureFlags = listOf(auto, landscape) + media + listOf(background, boot)
    val activeFeatures = featureFlags.takeUnless { null in it }?.count { it == true }
    val knownActiveFeatures = featureFlags.count { it == true }
    val appActiveCount = listOf(auto, landscape).takeUnless { null in it }?.count { it == true }
    val appSummary = appActiveCount?.let { "$it 项开启" } ?: "部分状态未知"
    val mediaSummary = mediaCount?.let { if (it == 0) "全部关闭" else "$it 项已开启" } ?: "部分状态未知"
    val isBackendReady = detection == "上次检测已就绪"
    val backendShortStatus = when (detection) {
        "上次检测已就绪" -> "已就绪"
        "上次检测未就绪" -> "未就绪"
        else -> "待检测"
    }
    val autoText = buildList {
        add(when {
            percents == null -> "应用数量未知"
            percents.isEmpty() -> "未选择应用"
            else -> "${percents.size} 个应用 · " + if (percents.distinct().size == 1) "${percents.first()}%"
                else "${percents.min()}%–${percents.max()}%"
        })
        if (autoPending == true) add("待还原")
        if (auto == false && autoDesired == true) add("待恢复")
        if (autoPending == null || autoDesired == null) add("恢复状态未知")
    }.joinToString(" · ")
    val landscapeText = buildList {
        add(when (landscapeCount) { null -> "应用数量未知"; 0 -> "未选择应用"; else -> "$landscapeCount 个应用" })
        if (partial == null || pending == null || residual == null) add("写入状态未知")
        if ((partial ?: 0) > 0) add("$partial 项部分写入")
        if ((pending ?: 0) > 0) add("$pending 项待还原")
        if ((residual ?: 0) > 0) add("$residual 项残留")
    }.joinToString(" · ")
    val backgroundText = when {
        running -> "保护运行中"
        background == true -> "保护未运行"
        else -> "保护未启动"
    }

    fun needsBackgroundSync(runningNow: Boolean, backgroundEnabledNow: Boolean? = background): Boolean =
        running != runningNow || background != backgroundEnabledNow

    fun mediaText(tab: MediaTab): String {
        val enabled = media[tab.ordinal]
        return if (tab == MediaTab.CARD && enabled == true && cardInstalled != true)
            if (cardInstalled == false) "已开 · 未安装" else "已开 · 安装未知"
        else enabled.switchLabel()
    }

    fun mediaTileStatus(tab: MediaTab): String {
        val enabled = media[tab.ordinal]
        return when {
            tab == MediaTab.CARD && enabled == true && cardInstalled == false -> "待安装"
            tab == MediaTab.CARD && enabled == true && cardInstalled == null -> "待确认"
            enabled == true -> "已开启"
            enabled == false -> "未开启"
            else -> "状态未知"
        }
    }

    fun mediaCompactStatus(tab: MediaTab): String {
        val enabled = media[tab.ordinal]
        return when {
            tab == MediaTab.CARD && enabled == true && cardInstalled == false -> "待装"
            tab == MediaTab.CARD && enabled == true && cardInstalled == null -> "待查"
            enabled == true -> "开"
            enabled == false -> "关"
            else -> "未知"
        }
    }
}

// 分项读取，某个配置损坏时仍保留其余已知状态。沿用原读取器的默认值，不触发初始化、探测或修复。
internal fun readOverview(context: Context, sample: BackendSample?): OverviewState {
    var failed = false
    fun <T> read(part: String, block: () -> T): T? = runCatching(block).onFailure {
        failed = true
        ToolboxDiagnostics.event("overview", "read", DiagnosticResult.FAILURE, "part=$part type=${it.javaClass.simpleName}")
    }.getOrNull()
    fun auto() = ToolboxPreferences.autoScale(context)
    fun landscape() = ToolboxPreferences.landscape(context)
    fun verifyArray(raw: String?, count: Int) {
        if (!raw.isNullOrBlank()) require(JSONArray(raw).length() == count)
    }
    val rules = read("rules") {
        val prefs = auto()
        val raw = prefs.getString("rulesJson", null)
        val expected = if (raw.isNullOrBlank()) 0 else JSONArray(raw).length()
        if (expected > 0 && raw != null) {
            val parsed = ToolboxPreferences.parseRulesJson(raw)
            require(parsed.size == expected)
            return@read parsed.map { it.percent }
        }
        if (!prefs.getString("packageName", null).isNullOrBlank()) {
            prefs.getInt("scalePercent", 100)
            prefs.getString("appLabel", null)
        }
        ToolboxPreferences.readAutoScaleRules(prefs).map { it.percent }
    }
    val apps = read("landscape_apps") {
        val prefs = landscape()
        ToolboxPreferences.readLandscapeApps(prefs).also { verifyArray(prefs.getString("appsJson", null), it.size) }
    }
    val ledger = read("ledger") {
        val prefs = landscape()
        ToolboxPreferences.readLandscapeLedger(prefs).also { verifyArray(prefs.getString("ledgerJson", null), it.size) }
    }
    val autoEnabled = read("auto") { auto().getBoolean("enabled", false) }
    val wide = read("landscape") { landscape().getBoolean("desiredEnabled", false) }
    val selected = read("backend") {
        val prefs = ToolboxPreferences.privilegeBackend(context)
        if (prefs.contains("backend")) requireNotNull(PrivilegeBackend.parse(prefs.getString("backend", null)))
        else ToolboxPreferences.readPrivilegeBackend(prefs)
    }
    val card = read("card") { MediaCardSettings.enabled(context) }
    val installed = if (card == true) read("card_source") {
        val name = MediaCardSettings.state(context).installedPackage
        // 只读已登记来源。系统明确报告不存在才显示未安装，查询失败保留未知。
        name.isNotBlank() && try {
            context.packageManager.getApplicationInfo(name, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    } else null
    val cached = if (sample != null && selected != null) read("backend_cache") {
        PrivilegeRuntime.cachedState(context, selected)
    } else null
    val result = OverviewState(autoEnabled, wide, listOf(
        read("hud") { ToolboxPreferences.hudLyrics(context).getBoolean("enabled", false) }, card,
        read("island") { SceneIslandSettings.enabled(context) }, read("ambient") { AmbientRhythmSettings.enabled(context) }
    ), read("background") { ToolboxPreferences.background(context).getBoolean("enabled", false) },
        read("boot") {
            val prefs = ToolboxPreferences.boot(context)
            if (prefs.contains("enabled")) prefs.getBoolean("enabled", false)
            else ToolboxPreferences.bootDevice(context).getBoolean("enabled", false)
        },
        autoDesired = read("desired") { ToolboxPreferences.boot(context).getBoolean("autoScaleDesired", autoEnabled == true) },
        autoPending = read("pending") { auto().getBoolean("pendingRestore", false) },
        percents = rules, landscapeCount = apps?.size,
        partial = ledger?.count { it.status == LedgerStatus.PARTIAL },
        pending = ledger?.count { it.status == LedgerStatus.PENDING_RESET },
        residual = ledger?.count { entry -> entry.status == LedgerStatus.APPLIED &&
            (wide == false || apps?.none { it.packageName == entry.packageName } == true) },
        cardInstalled = installed,
        running = BackgroundProtectionService.isRunning,
        backend = selected?.label ?: "执行方式未知",
        detection = sample?.describe(selected, SystemClock.elapsedRealtime(), cached) ?: "待检测"
    )
    val homeLayout = read("home_layout") { ToolboxPreferences.getCarHomeLayout(context).key } ?: dev.deepal.toolbox.ui.home.CarHomeLayout.DEFAULT.key
    ToolboxDiagnostics.event("overview", "snapshot", if (failed) DiagnosticResult.FAILURE else DiagnosticResult.SUCCESS,
        "page=home car_home_layout=$homeLayout groups=${result.groups.joinToString()} media=${result.mediaCount} running=${result.running} backend=$selected")
    return result
}
