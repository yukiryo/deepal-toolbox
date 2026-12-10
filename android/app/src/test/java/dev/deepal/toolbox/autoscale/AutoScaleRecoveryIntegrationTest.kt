package dev.deepal.toolbox.autoscale

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 核对实际入口接线，防止纯协调器通过而 requestReconnect / beginConnection 仍绕过屏障。 */
class AutoScaleRecoveryIntegrationTest {
    private val source = File("src/main/java/dev/deepal/toolbox")

    @Test fun actualReconnectAndLaunchEntrypointsCannotDestroyThenLaunch() {
        val bridge = File(source, "autoscale/AutoScaleBridge.kt").readText()
        val reconnect = bridge.substringAfter("fun requestReconnect(c: Context)").substringBefore("fun bootRetry")
        assertTrue("真实重连入口必须先走恢复退出屏障", reconnect.contains("handover(app).reconnect()"))
        assertFalse(reconnect.contains("clearRemote(destroyPrevious = true)"))
        val launch = bridge.substringAfter("private fun beginLocalAdbConnection(").substringBefore("private fun beginShizukuConnection(")
        assertFalse(launch.contains("destroyPrevious = true"))
        assertTrue("实际启动入口必须检查仍存活的旧句柄", launch.contains("hasLiveRemote()"))
    }

    @Test fun aboutAndBackgroundUseTheSameReachableRecovery() {
        val panel = File(source, "ui/PrivilegeBackendChoicePanel.kt").readText()
        assertTrue(panel.contains("恢复旧执行方式"))
        assertTrue(panel.contains("PrivilegeRuntime.recoverAsync("))
        listOf("BackgroundProtectionService", "BootRestoreService").forEach { file ->
            assertTrue(File(source, "background/$file.kt").readText().contains("AutoScaleBridge.retryRecovery("))
        }
    }

    @Test fun recoveryPersistsAnInstanceIdentityAndBootCountAndDoesNotRequireTheSelectedOldBackend() {
        val handover = File(source, "autoscale/AutoScaleHandover.kt").readText()
        assertFalse(handover.contains("oldInstanceId = null"))
        val journal = File(source, "privilege/PrivilegeSwitchJournal.kt").readText()
        assertTrue(journal.contains("bootCount"))
        val bridge = File(source, "autoscale/AutoScaleBridge.kt").readText()
        val recovery = bridge.substringAfter("private fun handoverPort(")
        assertFalse(recovery.contains("session.backend == old"))
        assertFalse(recovery.contains("oldBackendForRestore(): PrivilegeBackend = gate.session.backend"))
        val service = File(source, "autoscale/AutoScaleUserService.kt").readText()
        listOf("pid", "executionUid", "bootId").forEach { assertTrue(service.contains(".put(\"$it\"")) }
    }
}
