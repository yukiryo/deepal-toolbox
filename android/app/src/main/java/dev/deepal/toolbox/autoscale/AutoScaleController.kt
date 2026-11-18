package dev.deepal.toolbox.autoscale

import android.content.Context
import android.content.Intent
import android.os.Build
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.shizuku.ShizukuGateway
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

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
    val capabilityAvailable: Boolean
)

object AutoScaleController {
    private const val PREFS = "shizuku-auto-scale-v1"
    private const val RULES = "rulesJson"
    private const val ENABLED = "enabled"
    private const val REVISION = "revision"
    private const val PENDING_RESTORE = "pendingRestore"
    private const val BOOT_DESIRED = "boot-start.autoScaleDesired"

    fun state(context: Context): AutoScaleState {
        ToolboxDiagnostics.initialize(context.applicationContext)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val rules = readRules(context)
        val shizuku = ShizukuGateway.state(context)
        val enabled = prefs.getBoolean(ENABLED, false)
        val capability = shizuku.granted && Build.VERSION.SDK_INT >= 34
        val status = when {
            !shizuku.androidSupported -> "需要 Android 14 或更高版本"
            !shizuku.granted -> shizuku.message
            !capability -> "独立窗口事务能力尚未连接"
            enabled -> "已保存启用意图，等待目标应用进入前台"
            else -> "已停用"
        }
        val state = AutoScaleState(
            supported = shizuku.androidSupported,
            enabled = enabled,
            active = false,
            rules = rules,
            status = status,
            pendingRestore = prefs.getBoolean(PENDING_RESTORE, false),
            capabilityAvailable = capability
        )
        ToolboxDiagnostics.event(
            "autoscale", "state", DiagnosticResult.SUCCESS,
            "规则数=${rules.size} 启用=$enabled capability=$capability 状态=$status"
        )
        if (shizuku.granted && !capability) {
            ToolboxDiagnostics.event(
                "autoscale", "capability", DiagnosticResult.FAILURE,
                "Kotlin 原生版未实现隐藏窗口事务；不会假装已缩放"
            )
        }
        return state
    }

    fun launchableApps(context: Context): List<AutoScaleRule> {
        val packageManager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(intent, 0)
            .mapNotNull { info ->
                val packageName = info.activityInfo?.packageName ?: return@mapNotNull null
                if (packageName == context.packageName) return@mapNotNull null
                val label = runCatching { info.loadLabel(packageManager).toString() }.getOrDefault(packageName)
                AutoScaleRule(packageName, label, 100)
            }
            .distinctBy(AutoScaleRule::packageName)
            .sortedBy(AutoScaleRule::label)
    }

    fun setRule(context: Context, packageName: String, label: String, percent: Int): Result<Unit> = runCatching {
        require(packageName.isNotBlank()) { "请选择要缩放的应用" }
        require(packageName != context.packageName) { "不能缩放工具箱自己" }
        require(percent in 25..200) { "缩放比例需要在 25%–200%" }
        val rules = readRules(context).toMutableList()
        val index = rules.indexOfFirst { it.packageName == packageName }
        val rule = AutoScaleRule(packageName, label.ifBlank { packageName }, percent)
        if (index >= 0) rules[index] = rule else rules.add(rule)
        saveRules(context, rules, null)
        ToolboxDiagnostics.event(
            "autoscale", "rule", DiagnosticResult.SUCCESS,
            "已保存规则：应用标识长度=${packageName.length} 比例=$percent% 规则数=${rules.size}"
        )
    }.onFailure { error -> ToolboxDiagnostics.eventChain("autoscale", "rule", "保存缩放规则失败", error) }

    fun removeRule(context: Context, packageName: String): Result<Unit> = runCatching {
        val rules = readRules(context).filterNot { it.packageName == packageName }
        saveRules(context, rules, null)
        ToolboxDiagnostics.event("autoscale", "rule_remove", DiagnosticResult.SUCCESS, "剩余规则数=${rules.size}")
    }.onFailure { error -> ToolboxDiagnostics.eventChain("autoscale", "rule_remove", "移除规则失败", error) }

    fun setEnabled(context: Context, enabled: Boolean): Result<Unit> = runCatching {
        val shizuku = ShizukuGateway.state(context)
        if (enabled) {
            require(shizuku.androidSupported) { "需要 Android 14 或更高版本" }
            require(shizuku.granted) { shizuku.message }
            require(readRules(context).isNotEmpty()) { "请先添加至少一个应用" }
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val boot = context.getSharedPreferences("boot-start", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(ENABLED, enabled)
            .putBoolean(PENDING_RESTORE, enabled || prefs.getBoolean(PENDING_RESTORE, false))
            .putString(REVISION, UUID.randomUUID().toString())
            .apply()
        boot.edit().putBoolean(BOOT_DESIRED, enabled).apply()
        ToolboxDiagnostics.event(
            "autoscale", "enabled", DiagnosticResult.SUCCESS,
            "启用=$enabled；隐藏窗口事务未连接，仅保存用户意图与规则"
        )
    }.onFailure { error -> ToolboxDiagnostics.eventChain("autoscale", "enabled", "切换自动缩放失败", error) }

    fun restore(context: Context): Result<Unit> = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val boot = context.getSharedPreferences("boot-start", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(ENABLED, false)
            .putBoolean(PENDING_RESTORE, true)
            .putString(REVISION, UUID.randomUUID().toString())
            .apply()
        boot.edit().putBoolean(BOOT_DESIRED, false).apply()
        ToolboxDiagnostics.event("autoscale", "restore", DiagnosticResult.SUCCESS, "已清除启用意图，等待恢复记录")
    }.onFailure { error -> ToolboxDiagnostics.eventChain("autoscale", "restore", "停用并恢复失败", error) }

    fun noteTransientTaskLoss(context: Context): Result<Unit> = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(ENABLED, false)) return@runCatching
        prefs.edit().putBoolean(PENDING_RESTORE, true).apply()
        ToolboxDiagnostics.event(
            "autoscale", "task_transition", DiagnosticResult.START,
            "目标应用切换导致任务令牌暂时不可用；保留开关与恢复记录，不当作致命错误"
        )
    }.onFailure { error -> ToolboxDiagnostics.eventChain("autoscale", "task_transition", "记录任务切换失败", error) }

    private fun readRules(context: Context): List<AutoScaleRule> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(RULES, null)
        if (raw != null) {
            val parsed = runCatching {
                val array = JSONArray(raw)
                (0 until array.length()).mapNotNull { index ->
                    val item = array.optJSONObject(index) ?: return@mapNotNull null
                    AutoScaleRule(
                        item.optString("packageName"),
                        item.optString("appLabel", item.optString("label", item.optString("packageName"))),
                        item.optInt("scalePercent", item.optInt("percent", 100)).coerceIn(25, 200)
                    ).takeIf { it.packageName.isNotBlank() }
                }
            }.getOrDefault(emptyList())
            if (parsed.isNotEmpty() || raw == "[]") return parsed
        }
        val oldPackage = prefs.getString("packageName", null).orEmpty()
        if (oldPackage.isBlank()) return emptyList()
        val migrated = listOf(
            AutoScaleRule(
                oldPackage,
                prefs.getString("appLabel", oldPackage) ?: oldPackage,
                prefs.getInt("scalePercent", 100).coerceIn(25, 200)
            )
        )
        saveRules(context, migrated, prefs.getBoolean(ENABLED, false))
        ToolboxDiagnostics.event("autoscale", "migrate", DiagnosticResult.SUCCESS, "旧单应用配置已迁移")
        return migrated
    }

    private fun saveRules(context: Context, rules: List<AutoScaleRule>, enabled: Boolean?) {
        val array = JSONArray()
        rules.forEach { rule ->
            array.put(
                JSONObject()
                    .put("packageName", rule.packageName)
                    .put("appLabel", rule.label)
                    .put("scalePercent", rule.percent)
            )
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit().putString(RULES, array.toString())
        if (enabled != null) editor.putBoolean(ENABLED, enabled)
        editor.putString(REVISION, UUID.randomUUID().toString()).apply()
    }
}
