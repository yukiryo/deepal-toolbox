package dev.deepal.toolbox.mediacard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCardInstallPolicyTest {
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
    fun installResultNeverDependsOnPackageLookupWhenShizukuConfirmed() {
        // 实车现象：Shizuku 已确认安装完成，但 getPackageInfo 因包可见性查不到，旧实现因此报错。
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
