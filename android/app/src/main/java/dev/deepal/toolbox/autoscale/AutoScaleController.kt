package dev.deepal.toolbox.autoscale

import android.app.Activity
import android.content.Context
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.json.JSONArray
import org.json.JSONObject

data class AutoScaleRule(
    val packageName: String,
    val label: String,
    val percent: Int
)

data class AutoScaleState(
    val supported: Boolean,
    val enabled: Boolean,
    val active: Boolean,
    val rules: List<AutoScaleRule>,
    val status: String,
    val pendingRestore: Boolean,
    val capabilityAvailable: Boolean,
    val error: String = "",
    val hasSettings: Boolean = true,
    val acknowledged: Boolean = false
)

object AutoScaleController {
    private const val MODULE = "autoscale"
    private const val PREFS = "shizuku-auto-scale-v1"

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

    fun setRule(context: Context, packageName: String, label: String, percent: Int): Result<Unit> = runCatching {
        require(packageName.isNotBlank()) { "请选择要缩放的应用" }
        require(packageName != context.packageName) { "不能缩放工具箱自己" }
        require(percent in 25..200) { "缩放比例需要在 25%–200%" }
        val current = state(context)
        val rules = current.rules.toMutableList()
        val index = rules.indexOfFirst { it.packageName == packageName }
        val rule = AutoScaleRule(packageName, label.ifBlank { packageName }, percent)
        if (index >= 0) rules[index] = rule else rules.add(rule)
        val next = applyRules(context, rules, current.enabled)
        if (next.error.isNotBlank()) throw IllegalStateException(next.error)
        if (current.enabled && !next.enabled) {
            throw IllegalStateException(next.status.ifBlank { "自动缩放未能保持启用，请重试。" })
        }
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "rule", "保存缩放规则失败", error)
    }

    fun removeRule(context: Context, packageName: String): Result<Unit> = runCatching {
        val current = state(context)
        val rules = current.rules.filterNot { it.packageName == packageName }
        val next = applyRules(context, rules, current.enabled && rules.isNotEmpty())
        if (next.error.isNotBlank()) throw IllegalStateException(next.error)
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain(MODULE, "rule_remove", "移除缩放规则失败", error)
    }

    fun setEnabled(context: Context, enabled: Boolean): Result<Unit> = runCatching {
        val current = state(context)
        if (enabled) {
            require(Build.VERSION.SDK_INT >= 34) { "需要 Android 14 或更高版本" }
            require(current.rules.isNotEmpty()) { "请先添加至少一个应用" }
        }
        val next = applyRules(context, current.rules, enabled)
        if (next.error.isNotBlank()) throw IllegalStateException(next.error)
        if (enabled && !next.enabled) {
            throw IllegalStateException(next.status.ifBlank { "自动缩放未启用，请检查 Shizuku 后重试。" })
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

    fun requestPermission(activity: Activity) {
        runCatching {
            AutoScaleBridge.requestPermission(activity)
            ToolboxDiagnostics.event(MODULE, "permission", DiagnosticResult.SUCCESS, "已请求 Shizuku 授权或重连")
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain(MODULE, "permission", "请求 Shizuku 授权失败", error)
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
            error = json.optString("error"),
            hasSettings = json.has("rules") || json.has("packageName"),
            acknowledged = json.optBoolean("acknowledged", false)
        )
    }

    private fun parseRules(array: JSONArray): List<AutoScaleRule> =
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val packageName = item.optString("packageName").trim()
            if (packageName.isEmpty()) return@mapNotNull null
            AutoScaleRule(
                packageName = packageName,
                label = item.optString("appLabel", packageName).ifBlank { packageName },
                percent = item.optInt("scalePercent", 100).coerceIn(25, 200)
            )
        }

    private fun rulesJson(rules: List<AutoScaleRule>): String {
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

    private fun readSavedRules(context: Context): List<AutoScaleRule> = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString("rulesJson", null) ?: return@runCatching emptyList()
        parseRules(JSONArray(raw))
    }.getOrDefault(emptyList())
}
