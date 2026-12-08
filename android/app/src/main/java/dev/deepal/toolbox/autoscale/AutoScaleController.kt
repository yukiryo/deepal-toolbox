package dev.deepal.toolbox.autoscale

import android.content.Context
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import org.json.JSONArray
import org.json.JSONObject

data class AutoScaleRule(
    val packageName: String,
    val label: String,
    val percent: Int
)

fun pruneInstalledRules(
    rules: List<AutoScaleRule>,
    isInstalled: (String) -> Boolean
): Pair<List<AutoScaleRule>, List<AutoScaleRule>> {
    val kept = ArrayList<AutoScaleRule>(rules.size)
    val removed = ArrayList<AutoScaleRule>()
    for (rule in rules) {
        if (isInstalled(rule.packageName)) kept.add(rule) else removed.add(rule)
    }
    return kept to removed
}

internal data class AutoScalePruneOutcome(
    val kept: List<AutoScaleRule>,
    val removed: List<AutoScaleRule>,
    val nextEnabled: Boolean,
    val shouldClearBootDesired: Boolean
)

internal fun resolveAutoScalePruneOutcome(
    rules: List<AutoScaleRule>,
    currentEnabled: Boolean,
    isInstalled: (String) -> Boolean
): AutoScalePruneOutcome {
    val (kept, removed) = pruneInstalledRules(rules, isInstalled)
    val nextEnabled = currentEnabled && kept.isNotEmpty()
    val shouldClearBootDesired = removed.isNotEmpty() && kept.isEmpty()
    return AutoScalePruneOutcome(
        kept = kept,
        removed = removed,
        nextEnabled = nextEnabled,
        shouldClearBootDesired = shouldClearBootDesired
    )
}

internal fun isPackageInstalled(context: Context, packageName: String): Boolean =
    runCatching {
        context.packageManager.getApplicationInfo(packageName, 0)
    }.isSuccess

data class AutoScaleState(
    val supported: Boolean,
    val enabled: Boolean,
    val active: Boolean,
    val rules: List<AutoScaleRule>,
    val status: String,
    val pendingRestore: Boolean,
    val capabilityAvailable: Boolean,
    val localAdbReady: Boolean = false,
    val localAdbTransport: String = "NONE",
    val localAdbMessage: String = "",
    val localAdbPort: Int = 5555,
    val error: String = "",
    val hasSettings: Boolean = true,
    val acknowledged: Boolean = false
)

object AutoScaleController {
    private const val MODULE = "autoscale"

    fun state(context: Context): AutoScaleState {
        ToolboxDiagnostics.initialize(context.applicationContext)
        return runCatching {
            parseState(AutoScaleBridge.state(context.applicationContext))
        }.getOrElse { error ->
            ToolboxDiagnostics.eventChain(MODULE, "state", "读取自动缩放状态失败", error)
            AutoScaleState(
                supported = Build.VERSION.SDK_INT >= 34,
                enabled = false,
                active = false,
                rules = readSavedRules(context),
                status = "状态读取失败，请重试",
                pendingRestore = true,
                capabilityAvailable = false,
                error = "状态读取失败，请重试",
                hasSettings = false,
                acknowledged = false
            )
        }
    }

    fun launchableApps(context: Context): List<AutoScaleRule> = runCatching {
        val array = JSONArray(AutoScaleBridge.apps(context.applicationContext))
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val packageName = item.optString("packageName").trim()
            if (packageName.isEmpty()) return@mapNotNull null
            AutoScaleRule(
                packageName = packageName,
                label = item.optString("label", packageName).ifBlank { packageName },
                percent = 100
            )
        }.distinctBy(AutoScaleRule::packageName).sortedBy { it.label }
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "apps", "读取可添加应用失败", error)
    }.getOrDefault(emptyList())

    fun pruneUninstalledRules(context: Context): List<AutoScaleRule> {
        val appContext = context.applicationContext
        ToolboxDiagnostics.initialize(appContext)
        return runCatching {
            val currentRules = AutoScaleBridge.readRules(appContext)
            if (currentRules.isEmpty()) return@runCatching emptyList()
            val (_, removed) = pruneInstalledRules(currentRules) { pkg ->
                isPackageInstalled(appContext, pkg)
            }
            if (removed.isEmpty()) return@runCatching emptyList()
            val removedPackages = removed.map(AutoScaleRule::packageName).toSet()
            val persisted = AutoScaleBridge.prunePersistedRules(appContext, removedPackages)
            if (persisted.removed.isEmpty()) return@runCatching emptyList()
            if (persisted.shouldClearBootDesired) {
                ToolboxPreferences.setAutoScaleDesired(appContext, false)
            }
            logPrunedRules(
                removed = persisted.removed,
                keptCount = persisted.kept.size,
                disabledByEmpty = persisted.shouldClearBootDesired
            )
            persisted.removed
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "prune_uninstalled", "清理未安装自动缩放应用失败", error)
        }.getOrDefault(emptyList())
    }

    fun setRule(context: Context, packageName: String, label: String, percent: Int): Result<Unit> = runCatching {
        require(packageName.isNotBlank()) { "请选择要缩放的应用" }
        require(packageName != context.packageName) { "不能缩放工具箱自己" }
        require(percent in 25..200) { "缩放比例需要在 25%–200%" }
        val appContext = context.applicationContext
        val current = state(appContext)
        val (keptExisting, removedExisting) = pruneInstalledRules(current.rules) { pkg ->
            isPackageInstalled(appContext, pkg)
        }
        if (!isPackageInstalled(appContext, packageName)) {
            if (removedExisting.isNotEmpty()) {
                val persisted = AutoScaleBridge.prunePersistedRules(
                    appContext,
                    removedExisting.map(AutoScaleRule::packageName).toSet()
                )
                if (persisted.shouldClearBootDesired) {
                    ToolboxPreferences.setAutoScaleDesired(appContext, false)
                }
                if (persisted.removed.isNotEmpty()) {
                    logPrunedRules(
                        removed = persisted.removed,
                        keptCount = persisted.kept.size,
                        disabledByEmpty = persisted.shouldClearBootDesired
                    )
                }
            }
            throw IllegalStateException("该应用已卸载，已从列表自动移除")
        }
        val rules = keptExisting.toMutableList()
        val index = rules.indexOfFirst { it.packageName == packageName }
        val rule = AutoScaleRule(packageName, label.ifBlank { packageName }, percent)
        if (index >= 0) rules[index] = rule else rules.add(rule)
        val next = applyRules(appContext, rules, current.enabled)
        if (next.error.isNotBlank()) throw IllegalStateException(next.error)
        if (current.enabled && !next.enabled) {
            throw IllegalStateException(next.status.ifBlank { "自动缩放未能保持启用，请重试。" })
        }
        if (removedExisting.isNotEmpty()) {
            logPrunedRules(
                removed = removedExisting,
                keptCount = rules.size,
                disabledByEmpty = false
            )
        }
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "rule", "保存缩放规则失败", error)
    }

    fun removeRule(context: Context, packageName: String): Result<Unit> = runCatching {
        val appContext = context.applicationContext
        val current = state(appContext)
        val remaining = current.rules.filterNot { it.packageName == packageName }
        val (kept, removedUninstalled) = pruneInstalledRules(remaining) { pkg ->
            isPackageInstalled(appContext, pkg)
        }
        val next = applyRules(appContext, kept, current.enabled && kept.isNotEmpty())
        if (next.error.isNotBlank()) throw IllegalStateException(next.error)
        if (kept.isEmpty()) {
            ToolboxPreferences.setAutoScaleDesired(appContext, false)
        }
        if (removedUninstalled.isNotEmpty()) {
            logPrunedRules(
                removed = removedUninstalled,
                keptCount = kept.size,
                disabledByEmpty = kept.isEmpty()
            )
        }
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "rule_remove", "移除缩放规则失败", error)
    }

    fun setEnabled(context: Context, enabled: Boolean): Result<Unit> = runCatching {
        val appContext = context.applicationContext
        val current = state(appContext)
        if (enabled) {
            require(Build.VERSION.SDK_INT >= 34) { "需要 Android 14 或更高版本" }
            require(current.rules.isNotEmpty()) { "请先添加至少一个应用" }
        }
        val (kept, removed) = pruneInstalledRules(current.rules) { pkg ->
            isPackageInstalled(appContext, pkg)
        }
        if (enabled && kept.isEmpty()) {
            if (removed.isNotEmpty()) {
                val persisted = AutoScaleBridge.prunePersistedRules(
                    appContext,
                    removed.map(AutoScaleRule::packageName).toSet()
                )
                ToolboxPreferences.setAutoScaleDesired(appContext, false)
                if (persisted.removed.isNotEmpty()) {
                    logPrunedRules(
                        removed = persisted.removed,
                        keptCount = persisted.kept.size,
                        disabledByEmpty = true
                    )
                }
            } else {
                ToolboxPreferences.setAutoScaleDesired(appContext, false)
            }
            throw IllegalStateException("原已保存的应用均已卸载，请重新添加应用")
        }
        val next = applyRules(appContext, kept, enabled && kept.isNotEmpty())
        if (next.error.isNotBlank()) throw IllegalStateException(next.error)
        if (enabled && !next.enabled) {
            throw IllegalStateException(next.status.ifBlank { "自动缩放未启用，请检查本机 ADB 后重试。" })
        }
        if (removed.isNotEmpty()) {
            if (kept.isEmpty()) {
                ToolboxPreferences.setAutoScaleDesired(appContext, false)
            }
            logPrunedRules(
                removed = removed,
                keptCount = kept.size,
                disabledByEmpty = kept.isEmpty()
            )
        }
        ToolboxDiagnostics.event(
            MODULE, "enabled", DiagnosticResult.SUCCESS,
            "启用=$enabled；规则数=${next.rules.size}；状态=${next.status}"
        )
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "enabled", "切换自动缩放失败", error)
    }

    fun restore(context: Context): Result<Unit> = runCatching {
        val next = parseState(AutoScaleBridge.restore(context.applicationContext))
        if (next.error.isNotBlank()) throw IllegalStateException(next.error)
        ToolboxDiagnostics.event(MODULE, "restore", DiagnosticResult.SUCCESS, "已请求恢复并停止监测；状态=${next.status}")
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "restore", "停用并恢复失败", error)
    }

    fun reconnect(context: Context) {
        runCatching {
            AutoScaleBridge.requestReconnect(context)
            ToolboxDiagnostics.event(MODULE, "reconnect", DiagnosticResult.SUCCESS, "已发起本机 ADB 检测与监测服务重连")
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "reconnect", "发起监测服务重连失败", error)
        }
    }

    fun bootRetry(context: Context) {
        runCatching {
            AutoScaleBridge.bootRetry(context.applicationContext)
            ToolboxDiagnostics.event(MODULE, "boot_retry", DiagnosticResult.START, "开机后请求自动缩放重连")
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "boot_retry", "开机自动缩放重连失败", error)
        }
    }

    private fun applyRules(context: Context, rules: List<AutoScaleRule>, enabled: Boolean): AutoScaleState {
        val response = AutoScaleBridge.configureRules(context.applicationContext, rulesJson(rules), enabled)
        val next = parseState(response)
        ToolboxDiagnostics.event(
            MODULE, "configure", DiagnosticResult.SUCCESS,
            "规则数=${rules.size} 请求启用=$enabled 返回启用=${next.enabled} 状态=${next.status}"
        )
        return next
    }

    private fun parseState(raw: String): AutoScaleState {
        val json = JSONObject(raw)
        val rules = json.optJSONArray("rules")?.let(::parseRules).orEmpty()
        return AutoScaleState(
            supported = json.optBoolean("supported", Build.VERSION.SDK_INT >= 34),
            enabled = json.optBoolean("enabled", false),
            active = json.optBoolean("active", false),
            rules = rules,
            status = json.optString("status"),
            pendingRestore = json.optBoolean("pendingRestore", true),
            capabilityAvailable = json.optBoolean("connected", false),
            localAdbReady = json.optBoolean("localAdbReady", false),
            localAdbTransport = json.optString("localAdbTransport", "NONE"),
            localAdbMessage = json.optString("localAdbMessage", ""),
            localAdbPort = json.optInt("localAdbPort", 5555),
            error = json.optString("error"),
            hasSettings = json.has("rules") || json.has("packageName"),
            acknowledged = json.optBoolean("acknowledged", false)
        )
    }

    private fun parseRules(array: JSONArray): List<AutoScaleRule> =
        ToolboxPreferences.parseRulesJson(array.toString())

    private fun rulesJson(rules: List<AutoScaleRule>): String =
        ToolboxPreferences.rulesToJson(rules)

    private fun logPrunedRules(removed: List<AutoScaleRule>, keptCount: Int, disabledByEmpty: Boolean) {
        val packages = removed.joinToString(",") { it.packageName }
        ToolboxDiagnostics.event(
            MODULE,
            "prune_uninstalled",
            DiagnosticResult.SUCCESS,
            "已自动移除未安装应用：移除数=${removed.size}；保留数=$keptCount；包名=$packages；空列表停用=$disabledByEmpty"
        )
    }

    private fun readSavedRules(context: Context): List<AutoScaleRule> =
        ToolboxPreferences.readAutoScaleRules(ToolboxPreferences.autoScale(context))
}
