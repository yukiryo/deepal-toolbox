package dev.deepal.toolbox

import dev.deepal.toolbox.landscape.LandscapePolicy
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
                targetPackage = null,
                foregroundPackage = null
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 0,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = false,
                targetPackage = null,
                foregroundPackage = null
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 0,
                overlayGranted = false,
                usageGranted = true,
                screenUsable = true,
                targetPackage = null,
                foregroundPackage = null
            )
        )
    }

    @Test
    fun selectedAppModeRequiresMatchUsageAndUsableScreen() {
        assertTrue(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = true,
                targetPackage = "com.example.video",
                foregroundPackage = "com.example.video"
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = false,
                targetPackage = "com.example.video",
                foregroundPackage = "com.example.video"
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = true,
                screenUsable = true,
                targetPackage = "com.example.video",
                foregroundPackage = "com.other.app"
            )
        )
        assertFalse(
            LandscapePolicy.shouldApplyOverlay(
                scope = 1,
                overlayGranted = true,
                usageGranted = false,
                screenUsable = true,
                targetPackage = "com.example.video",
                foregroundPackage = "com.example.video"
            )
        )
    }
}
