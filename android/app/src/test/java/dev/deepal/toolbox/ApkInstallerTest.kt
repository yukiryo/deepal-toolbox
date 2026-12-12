package dev.deepal.toolbox

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.installer.InstallChannel
import dev.deepal.toolbox.installer.InstallOutcome
import dev.deepal.toolbox.installer.SelfRelaunchPolicy
import dev.deepal.toolbox.installer.SystemInstallerUnavailableException
import dev.deepal.toolbox.installer.UpdateInstallPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.deepal.toolbox.privilege.PrivilegeBackend

class ApkInstallerTest {
    @Test
    fun sanitizeMessageCollapsesNewlinesAndCapsLength() {
        val raw = "  第一行错误\r\n第二行详情 " + "x".repeat(300)
        val clean = UpdateInstallPolicy.sanitizeMessage(raw)
        assertFalse(clean.contains('\r'))
        assertFalse(clean.contains('\n'))
        assertEquals(240, clean.length)
        assertTrue(clean.startsWith("第一行错误  第二行详情"))
    }

    @Test
    fun dialogChannelHintAndRouteLogReflectLocalAdbStateSafely() {
        val readyHint = UpdateInstallPolicy.dialogChannelHint(
            backend = PrivilegeBackend.LOCAL_ADB, ready = true,
            statusMessage = "本机 ADB 已就绪（直连端口 5555）"
        )
        assertTrue(readyHint.contains("本机 ADB"))
        assertTrue(readyHint.contains("系统安装界面"))

        val fallbackHint = UpdateInstallPolicy.dialogChannelHint(
            backend = PrivilegeBackend.LOCAL_ADB, ready = false,
            statusMessage = "未检测到本机 5555\n或无线调试"
        )
        assertTrue(fallbackHint.contains("未检测到本机 5555 或无线调试"))

        val routeLog = UpdateInstallPolicy.formatRouteLogDetail(
            backend = PrivilegeBackend.LOCAL_ADB, ready = false,
            statusMessage = "line1\r\nline2"
        )
        assertEquals("更新安装通道检查；backend=LOCAL_ADB；ready=false；状态=line1  line2", routeLog)
        assertEquals(routeLog, DiagnosticRedactor.redact(routeLog))
    }

    @Test
    fun outcomeFormattingAndSystemFallbackKeepExplicitReason() {
        val adbSuccess = InstallOutcome(
            channel = InstallChannel.LOCAL_ADB,
            confirmedInstalled = true,
            message = "已通过本机 ADB 完成更新"
        )
        assertEquals("已通过本机 ADB 完成更新", UpdateInstallPolicy.formatUpdateCompleteMessage(adbSuccess))
        assertEquals(
            "更新安装通道=LOCAL_ADB；确认完成=true；发生回退=false",
            UpdateInstallPolicy.formatOutcomeLogDetail(adbSuccess)
        )

        val systemFallback = InstallOutcome(
            channel = InstallChannel.SYSTEM_INSTALLER,
            confirmedInstalled = false,
            message = "本机 ADB暂不可用（端口未响应），已打开系统安装界面",
            fallbackFrom = PrivilegeBackend.LOCAL_ADB,
            fallbackReason = "端口未响应"
        )
        val completed = UpdateInstallPolicy.formatUpdateCompleteMessage(systemFallback)
        assertTrue(completed.contains("本机 ADB暂不可用"))
        assertTrue(completed.contains("端口未响应"))
        assertTrue(completed.contains("系统安装界面"))

        val logDetail = UpdateInstallPolicy.formatOutcomeLogDetail(systemFallback)
        assertTrue(logDetail.contains("SYSTEM_INSTALLER"))
        assertTrue(logDetail.contains("发生回退=true"))
        assertEquals(logDetail, DiagnosticRedactor.redact(logDetail))

        val noFallback = InstallOutcome(
            channel = InstallChannel.SYSTEM_INSTALLER,
            confirmedInstalled = false,
            message = "已打开系统安装界面"
        )
        assertEquals("已打开系统安装界面", UpdateInstallPolicy.formatUpdateCompleteMessage(noFallback))
    }

    @Test
    fun selfRelaunchPolicyValidatesWindowAndExceptionPreservesCause() {
        val now = 1_700_000_200_000L
        assertFalse(SelfRelaunchPolicy.isPendingMarkerValid(0L, now))
        assertFalse(SelfRelaunchPolicy.isPendingMarkerValid(now + 1L, now))
        assertTrue(SelfRelaunchPolicy.isPendingMarkerValid(now - 5_000L, now))
        assertTrue(SelfRelaunchPolicy.isPendingMarkerValid(now - SelfRelaunchPolicy.MAX_PENDING_AGE_MS, now))
        assertFalse(SelfRelaunchPolicy.isPendingMarkerValid(now - SelfRelaunchPolicy.MAX_PENDING_AGE_MS - 1L, now))

        val cause = IllegalStateException("no activity")
        val error = SystemInstallerUnavailableException("无法打开系统安装界面", cause)
        assertEquals("无法打开系统安装界面", error.message)
        assertEquals(cause, error.cause)
    }
}
