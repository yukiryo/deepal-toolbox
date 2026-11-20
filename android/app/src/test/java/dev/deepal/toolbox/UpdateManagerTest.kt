package dev.deepal.toolbox

import android.text.InputType
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.installer.InstallChannel
import dev.deepal.toolbox.installer.InstallOutcome
import dev.deepal.toolbox.installer.UpdateInstallPlan
import dev.deepal.toolbox.installer.UpdateInstallPolicy
import dev.deepal.toolbox.tools.TokenDisplayPolicy
import dev.deepal.toolbox.update.UpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManagerTest {
    @Test
    fun testVersionComparison() {
        assertTrue(UpdateManager.isNewerVersion("0.5.6", "0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("v0.5.6", "0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("v0.5.6", "v0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("1.0.0", "0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("0.5.10", "0.5.9"))
        assertTrue(UpdateManager.isNewerVersion("v0.6.0-beta", "0.5.9"))
        assertTrue(UpdateManager.isNewerVersion("0.6.0-alpha.1", "0.5.9"))

        assertFalse(UpdateManager.isNewerVersion("0.5.5", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("v0.5.5", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("0.5.5", "v0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("v0.5.5", "v0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("0.5.4", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("v0.4.24", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("0.5.5-beta", "0.5.5"))
    }

    @Test
    fun testPeriodicCheckInterval() {
        val now = 1700000000000L

        assertFalse(UpdateManager.shouldCheckPeriodic(now, now - (3 * 3600 * 1000L)))
        assertTrue(UpdateManager.shouldCheckPeriodic(now, now - (6 * 3600 * 1000L)))
        assertTrue(UpdateManager.shouldCheckPeriodic(now, now - (10 * 3600 * 1000L)))
        assertTrue(UpdateManager.shouldCheckPeriodic(now, 0L))
    }

    @Test
    fun testIgnoredVersionMatching() {
        assertTrue(UpdateManager.isVersionIgnored("0.5.6", "v0.5.6"))
        assertTrue(UpdateManager.isVersionIgnored("v0.5.6", "0.5.6"))
        assertFalse(UpdateManager.isVersionIgnored("0.5.6", "v0.5.7"))
        assertFalse(UpdateManager.isVersionIgnored("", "v0.5.7"))
    }

    @Test
    fun testTokenDefaultsToHiddenSingleLinePassword() {
        assertTrue(TokenDisplayPolicy.DEFAULT_HIDDEN)
        assertFalse(TokenDisplayPolicy.nextHiddenState(true))
        assertTrue(TokenDisplayPolicy.nextHiddenState(false))
        assertTrue(TokenDisplayPolicy.shouldMaskTransformation(TokenDisplayPolicy.DEFAULT_HIDDEN))
        assertFalse(TokenDisplayPolicy.shouldMaskTransformation(false))

        val inputType = TokenDisplayPolicy.PASSWORD_INPUT_TYPE
        assertEquals(InputType.TYPE_CLASS_TEXT, inputType and InputType.TYPE_MASK_CLASS)
        assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD, inputType and InputType.TYPE_MASK_VARIATION)
        assertEquals(0, inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE)
    }

    @Test
    fun testTokenVisibilityLogDetailIsReadableAndSafe() {
        val initDetail = TokenDisplayPolicy.formatVisibilityLogDetail(
            hidden = true,
            configured = true,
            isInitial = true
        )
        val toggleVisible = TokenDisplayPolicy.formatVisibilityLogDetail(
            hidden = false,
            configured = true,
            isInitial = false
        )
        val toggleHidden = TokenDisplayPolicy.formatVisibilityLogDetail(
            hidden = true,
            configured = false,
            isInitial = false
        )

        assertEquals("关于页 PAT 初始化显示状态=隐藏；已配置=true", initDetail)
        assertEquals("切换 PAT 显示状态=明文；已配置=true", toggleVisible)
        assertEquals("切换 PAT 显示状态=隐藏；已配置=false", toggleHidden)
        assertEquals(initDetail, DiagnosticRedactor.redact(initDetail))
        assertEquals(toggleVisible, DiagnosticRedactor.redact(toggleVisible))
        assertEquals(toggleHidden, DiagnosticRedactor.redact(toggleHidden))
    }

    @Test
    fun testUpdateInstallPlanPrioritizesBuiltinInstaller() {
        assertEquals(
            UpdateInstallPlan.SHIZUKU_DIRECT,
            UpdateInstallPolicy.decidePlan(installed = true, running = true, granted = true, directCapable = true)
        )
        assertEquals(
            UpdateInstallPlan.REQUEST_SHIZUKU_THEN_DIRECT,
            UpdateInstallPolicy.decidePlan(installed = true, running = true, granted = false, directCapable = false)
        )
        assertEquals(
            UpdateInstallPlan.FALLBACK_SYSTEM_INSTALLER,
            UpdateInstallPolicy.decidePlan(installed = true, running = false, granted = false, directCapable = false)
        )
        assertEquals(
            UpdateInstallPlan.FALLBACK_SYSTEM_INSTALLER,
            UpdateInstallPolicy.decidePlan(installed = false, running = false, granted = false, directCapable = false)
        )
        assertEquals(
            UpdateInstallPlan.FALLBACK_SYSTEM_INSTALLER,
            UpdateInstallPolicy.decidePlan(installed = true, running = true, granted = true, directCapable = false)
        )

        assertTrue(
            UpdateInstallPolicy.dialogChannelHint(true, true, true, true).contains("内置 Shizuku")
        )
        assertTrue(
            UpdateInstallPolicy.dialogChannelHint(true, true, false, false).contains("申请 Shizuku 授权")
        )
        assertTrue(
            UpdateInstallPolicy.dialogChannelHint(true, false, false, false).contains("回退系统安装")
        )
    }

    @Test
    fun testUpdateInstallLogsAndFeedbackAreRedactionSafe() {
        val routeLog = UpdateInstallPolicy.formatRouteLogDetail(
            UpdateInstallPlan.SHIZUKU_DIRECT,
            "Shizuku 已就绪，可优先直接安装到本机"
        )
        val directOutcome = InstallOutcome(
            channel = InstallChannel.SHIZUKU_DIRECT,
            confirmedInstalled = true,
            message = "已通过内置 Shizuku 安装器完成安装"
        )
        val fallbackOutcome = InstallOutcome(
            channel = InstallChannel.SYSTEM_INSTALLER,
            confirmedInstalled = false,
            message = "已打开系统安装界面",
            fallbackFromShizuku = true,
            fallbackReason = "Shizuku 服务未启动"
        )
        val directLog = UpdateInstallPolicy.formatOutcomeLogDetail(directOutcome)
        val fallbackLog = UpdateInstallPolicy.formatOutcomeLogDetail(fallbackOutcome)

        assertEquals(routeLog, DiagnosticRedactor.redact(routeLog))
        assertEquals(directLog, DiagnosticRedactor.redact(directLog))
        assertEquals(fallbackLog, DiagnosticRedactor.redact(fallbackLog))
        assertEquals("已通过内置 Shizuku 安装器完成安装", UpdateInstallPolicy.formatUpdateCompleteMessage(directOutcome))
        assertTrue(UpdateInstallPolicy.formatUpdateCompleteMessage(fallbackOutcome).contains("Shizuku 服务未启动"))
    }
}
