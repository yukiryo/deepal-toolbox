package dev.deepal.toolbox.companion

import dev.deepal.toolbox.adb.AdbMode
import dev.deepal.toolbox.adb.CarInstalledApp
import dev.deepal.toolbox.adb.LocalInstalledApp
import dev.deepal.toolbox.adb.RecentAdbDevice
import dev.deepal.toolbox.adb.RemoteAdbSessionSnapshot
import dev.deepal.toolbox.adb.RemoteSessionPhase
import org.junit.Assert.*
import org.junit.Test

class CompanionUiPolicyTest {
    @Test fun compactPortraitUsesCompanion() {
        assertTrue(CompanionUiPolicy.useCompanion(393, 851, 393, 440, false))
        assertTrue(CompanionUiPolicy.useCompanion(599, 900, 599, 320, false))
    }

    @Test fun landscapeAndSquareKeepToolbox() {
        assertFalse(CompanionUiPolicy.useCompanion(851, 393, 393, 440, false))
        assertFalse(CompanionUiPolicy.useCompanion(393, 393, 393, 440, false))
    }

    @Test fun largeScreensAndNarrowTabletWindowsKeepToolbox() {
        assertFalse(CompanionUiPolicy.useCompanion(600, 960, 600, 320, false))
        assertFalse(CompanionUiPolicy.useCompanion(400, 900, 800, 320, false))
    }

    @Test fun vehicleAndHighDpiAlwaysKeepToolbox() {
        assertFalse(CompanionUiPolicy.useCompanion(180, 320, 180, 1280, false))
        assertFalse(CompanionUiPolicy.useCompanion(393, 851, 393, 440, true))
        assertFalse(CompanionUiPolicy.useCompanion(393, 851, 393, 960, false))
    }

    @Test fun unknownWindowDoesNotBecomeCompanion() {
        assertFalse(CompanionUiPolicy.useCompanion(0, 851, 393, 440, false))
        assertFalse(CompanionUiPolicy.useCompanion(393, 851, 0, 440, false))
    }

    @Test fun everyPhaseHasReadableStateAndFallback() {
        val titles = listOf("未连接", "正在连接", "已连接", "正在重连", "连接异常")
        RemoteSessionPhase.entries.forEachIndexed { index, phase ->
            val ui = CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(phase))
            assertEquals(titles[index], ui.title)
            assertTrue(ui.message.isNotBlank())
            assertEquals(phase == RemoteSessionPhase.CONNECTED, ui.canOperate)
        }
    }

    @Test fun sessionMessageIsShownUnchanged() {
        val message = "等待车机确认调试授权…"
        assertEquals(message, CompanionUiPolicy.connection(
            RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTING, message = message)).message)
    }

    @Test fun busySessionDisablesOperationsButAllowsDisconnect() {
        val ui = CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(RemoteSessionPhase.CONNECTED, operationBusy = true))
        assertFalse(ui.canOperate)
        assertFalse(ui.canConnect)
        assertTrue(ui.canDisconnect)
    }

    @Test fun connectingCannotStartAnotherConnection() {
        listOf(RemoteSessionPhase.CONNECTING, RemoteSessionPhase.RECONNECTING).forEach {
            val ui = CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(it))
            assertFalse(ui.canConnect)
            assertTrue(ui.canDisconnect)
        }
    }

    @Test fun disconnectedAndErrorCanRetry() {
        assertTrue(CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(RemoteSessionPhase.ERROR)).canConnect)
        assertFalse(CompanionUiPolicy.connection(RemoteAdbSessionSnapshot(RemoteSessionPhase.DISCONNECTED)).canDisconnect)
    }

    @Test fun localAppsSortByNameThenPackageAndRemoveDuplicates() {
        val apps = listOf(app("Zebra", "org.z"), app("Alpha", "org.b"), app("alpha", "org.a"), app("Alpha", "org.b"))
        assertEquals(listOf("org.a", "org.b", "org.z"), CompanionUiPolicy.localApps(apps, "", false).map { it.packageName })
    }

    @Test fun localSearchMatchesNameOrPackageIgnoringCaseAndWhitespace() {
        val apps = listOf(app("音乐", "org.music"), app("地图", "org.map"))
        assertEquals(listOf("org.music"), CompanionUiPolicy.localApps(apps, " MUSIC ", false).map { it.packageName })
        assertEquals("地图", CompanionUiPolicy.localApps(apps, "地", false).single().name)
        assertTrue(CompanionUiPolicy.localApps(apps, "missing", false).isEmpty())
    }

    @Test fun systemAppsAreOptIn() {
        val apps = listOf(app("用户", "org.user"), app("系统", "org.system", true))
        assertEquals(1, CompanionUiPolicy.localApps(apps, "", false).size)
        assertEquals(2, CompanionUiPolicy.localApps(apps, "", true).size)
    }

    @Test fun carAppsSortFilterAndDeduplicate() {
        val apps = listOf(CarInstalledApp("org.z", "音乐"), CarInstalledApp("org.a", "地图"), CarInstalledApp("org.z"))
        assertEquals(listOf("org.a", "org.z"), CompanionUiPolicy.carApps(apps, "").map { it.packageName })
        assertEquals("org.z", CompanionUiPolicy.carApps(apps, "音乐").single().packageName)
        assertEquals("org.a", CompanionUiPolicy.carApps(apps, " ORG.A ").single().packageName)
    }

    @Test fun recentDevicesPreferLatestAndKeepDifferentModes() {
        val apps = listOf(recent("10.0.0.1", 1), recent("10.0.0.2", 4), recent("10.0.0.1", 3),
            RecentAdbDevice("10.0.0.1", 5555, AdbMode.STANDARD, lastConnectedAt = 2))
        val actual = CompanionUiPolicy.recentDevices(apps)
        assertEquals(listOf(4L, 3L, 2L), actual.map { it.lastConnectedAt })
    }

    @Test fun recentDevicesLimitSix() {
        assertEquals(listOf(8L, 7L, 6L, 5L, 4L, 3L), CompanionUiPolicy.recentDevices(
            (1L..8L).map { recent("10.0.0.$it", it) }).map { it.lastConnectedAt })
    }

    @Test fun unknownTotalShowsIndeterminateProgress() {
        assertNull(CompanionUiPolicy.progress(100, null))
        assertNull(CompanionUiPolicy.progress(100, 0))
    }

    @Test fun progressHandlesLargeFilesAndBounds() {
        assertEquals(50, CompanionUiPolicy.progress(4_000_000_000, 8_000_000_000))
        assertEquals(100, CompanionUiPolicy.progress(Long.MAX_VALUE, 1))
        assertEquals(0, CompanionUiPolicy.progress(-1, 100))
    }

    private fun app(name: String, pkg: String, system: Boolean = false) =
        LocalInstalledApp(name, pkg, "/private/base.apk", emptyList(), 100, false, system)

    private fun recent(host: String, time: Long) = RecentAdbDevice(host, 5555, AdbMode.L06_COMPATIBLE, lastConnectedAt = time)
}
