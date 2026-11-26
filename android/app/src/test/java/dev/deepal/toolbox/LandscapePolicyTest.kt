package dev.deepal.toolbox

import dev.deepal.toolbox.landscape.ForceLandscapeService
import dev.deepal.toolbox.landscape.LandscapeApp
import dev.deepal.toolbox.landscape.LandscapePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapePolicyTest {
    @Test
    fun globalModeAppliesOnlyWhenScreenUsableAndOverlayGranted() {
        assertTrue(
            LandscapePolicy.shouldApplyOverlay(
                scope = 0,
                overlayGranted = true,
                usageGranted = false,
                screenUsable = true,
                targetPackages = emptySet(),
                foregroundPackage = null
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 0,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = false,
                targetPackages = emptySet(),
                foregroundPackage = null
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 0,
                overlayGranted = false,
                usageGranted = true,
                screenUsable = true,
                targetPackages = emptySet(),
                foregroundPackage = null
            )
        )
    }

    @Test
    fun selectedAppModeAppliesWhenForegroundMatchesAnyTargetPackage() {
        val targets = setOf("com.example.video", "com.example.reader", "com.example.map")
        assertTrue(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = true,
                targetPackages = targets,
                foregroundPackage = "com.example.video"
            )
        )
        assertTrue(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = true,
                targetPackages = targets,
                foregroundPackage = "com.example.map"
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = true,
                targetPackages = targets,
                foregroundPackage = "com.other.app"
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = true,
                targetPackages = targets,
                foregroundPackage = null
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = true,
                targetPackages = targets,
                foregroundPackage = "   "
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = true,
                targetPackages = emptySet(),
                foregroundPackage = "com.example.video"
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = false,
                targetPackages = targets,
                foregroundPackage = "com.example.video"
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = false,
                screenUsable = true,
                targetPackages = targets,
                foregroundPackage = "com.example.video"
            )
        )
    }

    @Test
    fun normalizeTargetPackagesTrimsFiltersAndDeduplicates() {
        val normalized = ForceLandscapeService.normalizeTargetPackages(
            listOf(" com.example.video ", "", "   ", "com.example.reader", "com.example.video", "com.example.map ")
        )
        assertEquals(
            listOf("com.example.video", "com.example.reader", "com.example.map"),
            normalized
        )
        assertEquals(emptyList<String>(), ForceLandscapeService.normalizeTargetPackages(null))
    }

    @Test
    fun pruneInstalledAppsSeparatesInstalledAndUninstalledPreservingOrder() {
        val emptyResult = LandscapePolicy.pruneInstalledApps(emptyList()) { true }
        assertEquals(emptyList<LandscapeApp>(), emptyResult.first)
        assertEquals(emptyList<LandscapeApp>(), emptyResult.second)

        val apps = listOf(
            LandscapeApp("com.example.video", "视频"),
            LandscapeApp("com.example.gone1", "已卸载一"),
            LandscapeApp("com.example.reader", "阅读"),
            LandscapeApp("com.example.gone2", "已卸载二")
        )
        val installed = setOf("com.example.video", "com.example.reader")
        val (kept, removed) = LandscapePolicy.pruneInstalledApps(apps) { it in installed }
        assertEquals(
            listOf(
                LandscapeApp("com.example.video", "视频"),
                LandscapeApp("com.example.reader", "阅读")
            ),
            kept
        )
        assertEquals(
            listOf(
                LandscapeApp("com.example.gone1", "已卸载一"),
                LandscapeApp("com.example.gone2", "已卸载二")
            ),
            removed
        )

        val (allKept, noneRemoved) = LandscapePolicy.pruneInstalledApps(apps) { true }
        assertEquals(apps, allKept)
        assertTrue(noneRemoved.isEmpty())

        val (noneKept, allRemoved) = LandscapePolicy.pruneInstalledApps(apps) { false }
        assertTrue(noneKept.isEmpty())
        assertEquals(apps, allRemoved)
    }

    @Test
    fun resolvePruneOutcomeHandlesStopHotUpdateAndGlobalModeSafely() {
        val apps = listOf(
            LandscapeApp("com.example.video", "视频"),
            LandscapeApp("com.example.reader", "阅读")
        )

        val runningAllRemoved = LandscapePolicy.resolvePruneOutcome(
            apps = apps,
            scope = 1,
            serviceRunning = true,
            desiredEnabled = true,
            isInstalled = { false }
        )
        assertTrue(runningAllRemoved.kept.isEmpty())
        assertEquals(apps, runningAllRemoved.removed)
        assertEquals(LandscapePolicy.PruneServiceAction.STOP, runningAllRemoved.serviceAction)

        val desiredOnlyAllRemoved = LandscapePolicy.resolvePruneOutcome(
            apps = apps,
            scope = 1,
            serviceRunning = false,
            desiredEnabled = true,
            isInstalled = { false }
        )
        assertEquals(LandscapePolicy.PruneServiceAction.STOP, desiredOnlyAllRemoved.serviceAction)

        val runningPartialRemoved = LandscapePolicy.resolvePruneOutcome(
            apps = apps,
            scope = 1,
            serviceRunning = true,
            desiredEnabled = true,
            isInstalled = { it == "com.example.reader" }
        )
        assertEquals(listOf(apps[1]), runningPartialRemoved.kept)
        assertEquals(listOf(apps[0]), runningPartialRemoved.removed)
        assertEquals(LandscapePolicy.PruneServiceAction.HOT_UPDATE, runningPartialRemoved.serviceAction)

        val stoppedAllRemoved = LandscapePolicy.resolvePruneOutcome(
            apps = apps,
            scope = 1,
            serviceRunning = false,
            desiredEnabled = false,
            isInstalled = { false }
        )
        assertEquals(LandscapePolicy.PruneServiceAction.NONE, stoppedAllRemoved.serviceAction)

        val runningNoneRemoved = LandscapePolicy.resolvePruneOutcome(
            apps = apps,
            scope = 1,
            serviceRunning = true,
            desiredEnabled = true,
            isInstalled = { true }
        )
        assertEquals(LandscapePolicy.PruneServiceAction.NONE, runningNoneRemoved.serviceAction)

        val globalModeRunningAllRemoved = LandscapePolicy.resolvePruneOutcome(
            apps = apps,
            scope = 0,
            serviceRunning = true,
            desiredEnabled = true,
            isInstalled = { false }
        )
        assertTrue(globalModeRunningAllRemoved.kept.isEmpty())
        assertEquals(apps, globalModeRunningAllRemoved.removed)
        assertEquals(LandscapePolicy.PruneServiceAction.NONE, globalModeRunningAllRemoved.serviceAction)

        val originallyEmpty = LandscapePolicy.resolvePruneOutcome(
            apps = emptyList(),
            scope = 1,
            serviceRunning = true,
            desiredEnabled = true,
            isInstalled = { false }
        )
        assertEquals(LandscapePolicy.PruneServiceAction.NONE, originallyEmpty.serviceAction)
    }
}
