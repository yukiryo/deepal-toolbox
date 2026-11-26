package dev.deepal.toolbox.autoscale

import org.json.JSONArray
import org.json.JSONObject

private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

/** Immutable, validated per-package settings. A missing list and an explicitly empty list differ. */
internal class AutoScaleRules private constructor(val values: List<Rule>) {

    class Rule(pkg: String?, label: String?, percent: Int) {
        val packageName: String
        val appLabel: String
        val scalePercent: Int

        init {
            if (pkg == null || !PACKAGE_NAME.matches(pkg)) {
                throw IllegalArgumentException("应用包名无效")
            }
            if (percent < 25 || percent > 200) {
                throw IllegalArgumentException("缩放范围为 25%–200%，请使用整数")
            }
            if (label != null && label.length > 512) {
                throw IllegalArgumentException("应用名称过长")
            }
            packageName = pkg
            appLabel = if (label.isNullOrEmpty()) pkg else label
            scalePercent = percent
        }
    }

    companion object {
        fun empty(): AutoScaleRules = AutoScaleRules(emptyList())

        fun single(pkg: String?, label: String?, percent: Int): AutoScaleRules {
            if (percent < 25 || percent > 200) {
                throw IllegalArgumentException("缩放范围为 25%–200%")
            }
            return if (pkg.isNullOrEmpty()) empty() else AutoScaleRules(listOf(Rule(pkg, label, percent)))
        }

        fun parse(json: String?): AutoScaleRules {
            if (json == null || json.length > 262144) {
                throw IllegalArgumentException("应用缩放列表无效或过长")
            }
            val array = JSONArray(json)
            if (array.length() > 512) {
                throw IllegalArgumentException("应用缩放列表过长")
            }
            val rules = ArrayList<Rule>()
            val packages = HashSet<String>()
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val pkg = item.get("packageName")
                if (pkg !is String) {
                    throw IllegalArgumentException("应用包名无效")
                }
                val percent: Any = if (item.has("scalePercent")) item.get("scalePercent") else 100
                if (percent !is Number || percent.toDouble() != percent.toInt().toDouble()) {
                    throw IllegalArgumentException("缩放比例必须是整数")
                }
                val label: Any = if (item.has("appLabel")) item.get("appLabel") else pkg
                if (label !is String) {
                    throw IllegalArgumentException("应用名称无效")
                }
                val rule = Rule(pkg, label, percent.toInt())
                if (!packages.add(rule.packageName)) {
                    throw IllegalArgumentException("应用列表不能重复")
                }
                rules.add(rule)
            }
            return AutoScaleRules(rules)
        }
    }

    fun rejectOwner(owner: String) {
        for (rule in values) {
            if (rule.packageName == owner) throw IllegalArgumentException("请选择其他应用")
        }
    }

    fun isEmpty(): Boolean = values.isEmpty()

    fun first(): Rule? = if (values.isEmpty()) null else values[0]

    fun find(pkg: String): Rule? {
        for (rule in values) {
            if (rule.packageName == pkg) return rule
        }
        return null
    }

    fun filterInstalled(isInstalled: (String) -> Boolean): Pair<AutoScaleRules, List<Rule>> {
        val kept = ArrayList<Rule>(values.size)
        val removed = ArrayList<Rule>()
        for (rule in values) {
            if (isInstalled(rule.packageName)) kept.add(rule) else removed.add(rule)
        }
        return AutoScaleRules(kept) to removed
    }

    fun json(): JSONArray {
        val array = JSONArray()
        for (rule in values) {
            array.put(
                JSONObject()
                    .put("packageName", rule.packageName)
                    .put("appLabel", rule.appLabel)
                    .put("scalePercent", rule.scalePercent)
            )
        }
        return array
    }
}
