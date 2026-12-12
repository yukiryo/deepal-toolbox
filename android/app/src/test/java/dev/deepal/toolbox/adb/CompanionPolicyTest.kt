package dev.deepal.toolbox.adb

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionPolicyTest {
    @Test fun recentDevicesAreDeduplicatedAndCappedAtSix() {
        val store = RecentAdbDeviceStore()
        repeat(8) { index -> store.record(RecentAdbDevice("192.168.1.$index", 5555, AdbMode.STANDARD, "d$index", index + 1L)) }
        assertEquals(6, store.list().size)
        store.record(RecentAdbDevice("192.168.1.7", 5555, AdbMode.STANDARD, "new", 100L))
        assertEquals(1, store.list().count { it.host == "192.168.1.7" })
    }

    @Test fun recentStoreDoesNotContainPasswordFields() {
        val store = RecentAdbDeviceStore()
        store.record(RecentAdbDevice("10.0.0.2", 5555, AdbMode.L06_COMPATIBLE, "车机", 10L))
        assertFalse(store.list().toString().contains("password", true))
        assertFalse(store.list().toString().contains("token", true))
    }

    @Test fun reconnectWindowIsExactlyThirtyMinutes() {
        assertTrue(SessionReconnectPolicy.isEligible(1_000L, 1_000L + SessionReconnectPolicy.WINDOW_MS))
        assertFalse(SessionReconnectPolicy.isEligible(1_000L, 1_001L + SessionReconnectPolicy.WINDOW_MS))
        assertFalse(SessionReconnectPolicy.isEligible(2_000L, 1_000L))
    }

    @Test fun packageValidationRejectsShellInjection() {
        assertTrue(CarAppManagementPolicy.validatePackageName("com.example.player_2"))
        assertFalse(CarAppManagementPolicy.validatePackageName("com.example; rm -rf /"))
        assertFalse(CarAppManagementPolicy.validatePackageName("com.example/Activity"))
    }

    @Test fun appCommandsUseSafePackage() {
        assertEquals("am force-stop com.example.app", CarAppManagementPolicy.forceStopCommand("com.example.app"))
        assertEquals("pm uninstall com.example.app", CarAppManagementPolicy.uninstallCommand("com.example.app"))
        assertTrue(CarAppManagementPolicy.openCommand("com.example.app").contains("LAUNCHER"))
    }

    @Test fun fileConflictCanKeepBothWithIncrementingName() {
        assertEquals("song (3).mp3", FilePushConflictPolicy.keepBothName("song.mp3", setOf("song.mp3", "song (2).mp3")))
        assertEquals("readme (2)", FilePushConflictPolicy.keepBothName("readme", setOf("readme")))
    }

    @Test fun screenshotRequiresPngMagicAndRejectsOtherFile() {
        assertTrue(ScreenshotPolicy.isValidPng(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)))
        assertFalse(ScreenshotPolicy.isValidPng("not-png".toByteArray()))
    }

    @Test fun splitInstallCommandsContainPreflightAndAbandon() {
        assertTrue(MultiApkInstallPolicy.createCommand().contains("setprop vecentek.model 1"))
        assertEquals("pm install-abandon 42", MultiApkInstallPolicy.abandonCommand("42"))
        assertEquals("pm install-commit 42", MultiApkInstallPolicy.commitCommand("42"))
    }

    @Test fun shizukuPolicyUsesExpectedPackageAndCommands() {
        assertEquals("pm path moe.shizuku.privileged.api", ShizukuActivationPolicy.pathCommand())
        assertEquals("pidof shizuku_server", ShizukuActivationPolicy.verifyCommand())
        assertEquals("'/data/app/shizuku/lib/arm64/libshizuku.so' --apk='/data/app/shizuku/base.apk'",
            ShizukuActivationPolicy.starterCommand("/data/app/shizuku/lib/arm64/libshizuku.so", "/data/app/shizuku/base.apk"))
    }

    @Test fun splitSessionIdMustContainAsciiDigitsAndCannotBeEmpty() {
        listOf("", "42; echo unsafe", "１２").forEach { session ->
            try { MultiApkInstallPolicy.commitCommand(session); throw AssertionError("接受了无效会话编号") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun failureCodeMapsUpdateIncompatibleToActionableMessage() {
        assertTrue(AdbFailureCodeMapper.describe("INSTALL_FAILED_UPDATE_INCOMPATIBLE").contains("卸载"))
        assertTrue(AdbFailureCodeMapper.describe("INSTALL_FAILED_INSUFFICIENT_STORAGE").contains("空间"))
    }

    @Test fun invalidSplitFileIsRejected() {
        val result = MultiApkInstallPolicy.validatePieces(listOf(File("does-not-exist.apk")))
        assertTrue(result.isFailure)
    }
}
