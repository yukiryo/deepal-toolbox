package dev.deepal.toolbox

import dev.deepal.toolbox.landscape.ForceLandscapeService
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
}
