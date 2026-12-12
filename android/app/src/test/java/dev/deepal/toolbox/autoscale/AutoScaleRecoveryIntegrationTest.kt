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
        assertTrue("无屏障启动必须按命令中的当前身份核验目录", launch.contains("normalLaunch = true"))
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

    @Test fun actualProbeRoutesOnlyThroughOldOrExplicitlySelectedBackend() {
        val bridge = File(source, "autoscale/AutoScaleBridge.kt").readText()
        val probe = bridge.substringAfter("private fun probeOldLedger(").substringBefore("private fun bindRecoveryShizuku(")
        assertTrue("真实探针必须使用可测试的所选方式约束", probe.contains("AutoScaleRecoveryProbe.readOldLedger(record.oldBackend, gate.session.backend"))
        assertTrue("同方式重连的当前身份条件必须接到真实探针", probe.contains("AutoScaleRecoveryProbe.reconnectUsesCurrentIdentity(record, gate.session.backend)"))
        assertTrue(probe.contains("normalLaunch = currentIdentity"))
    }

    @Test fun actualOldStateUsesThePlatformAndReadOnlyEvidenceBeforeBinding() {
        val bridge = File(source, "autoscale/AutoScaleBridge.kt").readText()
        val state = bridge.substringAfter("override fun oldState(old: PrivilegeBackend)").substringBefore("override fun pendingRestoreFlag()")
        assertTrue("必须按实际API与只读证据分流", state.contains("AutoScaleRecoveryProbe.disconnectedState("))
        assertTrue(state.contains("Build.VERSION.SDK_INT"))
    }

    @Test fun aboutRecoveryRefreshesOldAvailabilityAndRebuildsItsChangedAction() {
        val panel = File(source, "ui/PrivilegeBackendChoicePanel.kt").readText()
        val refresh = panel.substringAfter("private fun refresh()").substringBefore("private fun render()")
        assertTrue("恢复旧方式的状态必须重新只读检测", refresh.contains("backend == selected || backend == recoveryOld"))
        assertTrue("旧方式的动作变化必须使缓存失效", panel.contains("Triple(old, oldAction, blocked)"))
        assertTrue("旧方式授权或配置结束也须刷新", panel.contains("button(activity, oldAction) { refresh() }"))
    }

    @Test fun recoveredReconnectAndShizukuDeathAreScheduledOnlyOnce() {
        val bridge = File(source, "autoscale/AutoScaleBridge.kt").readText()
        val reconnect = bridge.substringAfter("fun requestReconnect(c: Context)").substringBefore("fun bootRetry")
        val recoveredReturn = reconnect.indexOf("if (outcome == AutoScaleSwitchStatus.RECOVERED) return@execute")
        assertTrue(recoveredReturn > reconnect.indexOf("afterHandover(outcome)"))
        assertTrue(recoveredReturn < reconnect.indexOf("connectionState.reset()"))
        val connected = bridge.substringAfter("private fun shizukuConnected(").substringBefore("private fun shizukuDisconnected(")
        assertFalse(connected.contains("worker.execute { worker.execute {"))
    }
}
