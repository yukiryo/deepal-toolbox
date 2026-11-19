package dev.deepal.toolbox

import dev.deepal.toolbox.autoscale.AutoScaleRule
import dev.deepal.toolbox.autoscale.LegacyAutoScaleRule
import dev.deepal.toolbox.prefs.ToolboxPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferencesRuleTest {
    @Test
    fun ruleModelPropertiesAndAlias() {
        val rule = AutoScaleRule("com.example.app", "示例应用", 120)
        assertEquals(120, rule.percent)
        assertEquals(120, rule.scalePercent)
        val legacyRule: LegacyAutoScaleRule = rule
        assertEquals("com.example.app", legacyRule.packageName)
    }

    @Test
    fun parseAndSerializeRules() {
        val json = """[{"packageName":"com.app.one","appLabel":"应用一","scalePercent":150},{"packageName":"com.app.two","appLabel":"应用二","scalePercent":300}]"""
        val parsed = ToolboxPreferences.parseRulesJson(json)
        assertEquals(2, parsed.size)
        assertEquals("com.app.one", parsed[0].packageName)
        assertEquals("应用一", parsed[0].label)
        assertEquals(150, parsed[0].percent)
        assertEquals(200, parsed[1].percent) // clamped to 200

        val serialized = ToolboxPreferences.rulesToJson(parsed)
        assertTrue(serialized.contains("com.app.one"))
        assertTrue(serialized.contains("com.app.two"))
    }
}
