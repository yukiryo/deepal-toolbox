package dev.deepal.toolbox.mediacard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import dev.deepal.toolbox.privilege.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class MediaCardInstallPolicyTest {
    @Test fun rejectedAcquisitionNeverRunsMediaMutationAndReturnsTheOriginalError() = runBlocking {
        val gate = PrivilegeOperationGate(diagnostics = PrivilegeDiagnostics { _, _, _, _ -> })
        val switching = gate.tryBeginSwitch()!!
        val failure = PrivilegeBusyException()
        var mutated = false
        val result = MediaCardInstallPolicy.withOperation(
            acquire = { gate.tryAcquire(PrivilegeOperation.MEDIA_CARD) ?: throw failure }
        ) { mutated = true }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() === failure)
        assertFalse(mutated)
        switching.close()
    }

    @Test fun mediaOperationKeepsTheGateAcrossNestedWorkAndReleasesAfterFailure() = runBlocking {
        val gate = PrivilegeOperationGate(diagnostics = PrivilegeDiagnostics { _, _, _, _ -> })
        val result = MediaCardInstallPolicy.withOperation(
            acquire = { gate.tryAcquire(PrivilegeOperation.MEDIA_CARD)!! }
        ) { lease ->
            assertEquals(PrivilegeOperation.MEDIA_CARD, gate.activeOperation)
            assertTrue(gate.tryBeginSwitch() == null)
            gate.tryAcquire(PrivilegeOperation.INSTALL, lease)!!.use {
                assertTrue(gate.tryBeginSwitch() == null)
            }
            error("media failure")
        }
        assertEquals("media failure", result.exceptionOrNull()?.message)
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
    }

    @Test fun cancellingMediaOperationPropagatesCancellationAndReleasesTheGate() = runBlocking {
        val gate = PrivilegeOperationGate(diagnostics = PrivilegeDiagnostics { _, _, _, _ -> })
        val cancellation = CancellationException("cancel media")
        val thrown = runCatching {
            MediaCardInstallPolicy.withOperation(
                acquire = { gate.tryAcquire(PrivilegeOperation.MEDIA_CARD)!! }
            ) { throw cancellation }
        }.exceptionOrNull()
        assertTrue("取消必须传播给协程调用方", thrown === cancellation)
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
    }

    @Test
    fun privilegeGateFailureCanBeReturnedWithoutEscaping() {
        val gate = dev.deepal.toolbox.privilege.PrivilegeOperationGate(
            diagnostics = dev.deepal.toolbox.privilege.PrivilegeDiagnostics { _, _, _, _ -> }
        )
        val install = gate.tryAcquire(dev.deepal.toolbox.privilege.PrivilegeOperation.INSTALL)!!
        val result = MediaCardInstallPolicy.captureAcquisition {
            gate.tryAcquire(dev.deepal.toolbox.privilege.PrivilegeOperation.MEDIA_CARD)
                ?: throw dev.deepal.toolbox.privilege.PrivilegeBusyException()
        }

        assertTrue("繁忙门禁应成为失败 Result", result.isFailure)
        assertTrue(result.exceptionOrNull() is dev.deepal.toolbox.privilege.PrivilegeBusyException)
        assertEquals(dev.deepal.toolbox.privilege.PrivilegeOperationState.OPERATING, gate.state)

        install.close()
        assertEquals(dev.deepal.toolbox.privilege.PrivilegeOperationState.IDLE, gate.state)
    }

    @Test
    fun isInstalledStillTrueWhenPackageManagerCannotSeeIt() {
        // 实车现象：桥装好了，但 PackageManager 受包可见性限制查不到；pm path 能查到。
        val installed = MediaCardInstallPolicy.isInstalled(
            packageVisible = { false },
            shellInstalled = { true }
        )
        assertTrue(installed)
    }

    @Test
    fun isInstalledTrustsVisiblePackageWithoutStartingShell() {
        val installed = MediaCardInstallPolicy.isInstalled(
            packageVisible = { true },
            shellInstalled = { throw AssertionError("可见时不应再起 shell 进程") }
        )
        assertTrue(installed)
    }

    @Test
    fun isInstalledFallsBackToPackageManagerWhenShellUnavailable() {
        assertTrue(
            MediaCardInstallPolicy.isInstalled(
                packageVisible = { true },
                shellInstalled = { null }
            )
        )
        assertFalse(
            MediaCardInstallPolicy.isInstalled(
                packageVisible = { false },
                shellInstalled = { null }
            )
        )
        assertFalse(
            MediaCardInstallPolicy.isInstalled(
                packageVisible = { false },
                shellInstalled = { false }
            )
        )
    }

    @Test
    fun installResultNeverDependsOnPackageLookupWhenLocalAdbConfirmed() {
        // 实车现象：本机 ADB 已确认安装完成，但 getPackageInfo 因包可见性查不到，旧实现因此报错。
        assertFalse(MediaCardInstallPolicy.needsInstallWait(confirmedInstalled = true))
        assertTrue(MediaCardInstallPolicy.installReached(confirmedInstalled = true, waited = false))
        assertTrue(MediaCardInstallPolicy.installReached(confirmedInstalled = true, waited = true))
    }

    @Test
    fun installReachedOnlyWaitsWhenInstallIsUnconfirmed() {
        assertTrue(MediaCardInstallPolicy.needsInstallWait(confirmedInstalled = false))
        assertTrue(MediaCardInstallPolicy.installReached(confirmedInstalled = false, waited = true))
        assertFalse(MediaCardInstallPolicy.installReached(confirmedInstalled = false, waited = false))
    }

    @Test
    fun visibilityBlockedOnlyWhenShellSeesHiddenPackage() {
        assertTrue(MediaCardInstallPolicy.visibilityBlocked(packageVisible = false, shellInstalled = true))
        assertFalse(MediaCardInstallPolicy.visibilityBlocked(packageVisible = true, shellInstalled = true))
        assertFalse(MediaCardInstallPolicy.visibilityBlocked(packageVisible = false, shellInstalled = false))
        assertFalse(MediaCardInstallPolicy.visibilityBlocked(packageVisible = false, shellInstalled = null))
    }

    @Test
    fun shellLabelDescribesChannelResult() {
        assertEquals("存在", MediaCardInstallPolicy.shellLabel(true))
        assertEquals("不存在", MediaCardInstallPolicy.shellLabel(false))
        assertEquals("不可用", MediaCardInstallPolicy.shellLabel(null))
    }
}
