package dev.deepal.toolbox.adb

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList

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

    @Test fun aWrongOwnerCannotReleaseAnotherOperationsGate() {
        val owner = Any()
        val other = Any()
        assertTrue(AdbCompanionOperationGate.tryBegin(owner))
        try {
            AdbCompanionOperationGate.end(other)
            assertFalse(AdbCompanionOperationGate.tryBegin(other))
        } finally { AdbCompanionOperationGate.end(owner) }
        assertTrue(AdbCompanionOperationGate.tryBegin(other))
        AdbCompanionOperationGate.end(other)
    }

    @Test fun concurrentPersistentStoresRetainAllSixDevices() {
        val values = ConcurrentHashMap<String, String>()
        val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "putString" -> { values[args!![0] as String] = args[1] as String; proxy }
                "commit" -> true
                else -> null
            }
        } as SharedPreferences.Editor
        val preferences = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> values[args!![0] as String] ?: args[1]
                "edit" -> editor
                else -> null
            }
        } as SharedPreferences
        val stores = List(6) { RecentAdbDeviceStore(preferences) }
        val start = CountDownLatch(1)
        val done = CountDownLatch(6)
        val failures = CopyOnWriteArrayList<Throwable>()
        stores.forEachIndexed { index, store ->
            Thread {
                try {
                    start.await()
                    repeat(30) { store.record(RecentAdbDevice("192.0.2.${index + 1}", 5555, AdbMode.L06_COMPATIBLE, "", index + 1L)) }
                } catch (error: Throwable) { failures += error }
                finally { done.countDown() }
            }.apply { isDaemon = true; start() }
        }
        start.countDown()
        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertTrue(failures.isEmpty())
        val restored = RecentAdbDeviceStore(preferences).list()
        assertEquals(6, restored.size)
        assertEquals((1..6).map { "192.0.2.$it" }.toSet(), restored.map { it.host }.toSet())
    }
}
