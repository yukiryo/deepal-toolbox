package dev.deepal.toolbox

import dev.deepal.toolbox.update.UpdateManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManagerTest {
    @Test
    fun testVersionComparison() {
        assertTrue(UpdateManager.isNewerVersion("0.5.6", "0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("v0.5.6", "0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("v0.5.6", "v0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("1.0.0", "0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("0.5.10", "0.5.9"))
        assertTrue(UpdateManager.isNewerVersion("v0.6.0-beta", "0.5.9"))
        assertTrue(UpdateManager.isNewerVersion("0.6.0-alpha.1", "0.5.9"))

        assertFalse(UpdateManager.isNewerVersion("0.5.5", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("v0.5.5", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("0.5.5", "v0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("v0.5.5", "v0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("0.5.4", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("v0.4.24", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("0.5.5-beta", "0.5.5"))
    }

    @Test
    fun testPeriodicCheckInterval() {
        val now = 1700000000000L

        assertFalse(UpdateManager.shouldCheckPeriodic(now, now - (3 * 3600 * 1000L)))
        assertTrue(UpdateManager.shouldCheckPeriodic(now, now - (6 * 3600 * 1000L)))
        assertTrue(UpdateManager.shouldCheckPeriodic(now, now - (10 * 3600 * 1000L)))
        assertTrue(UpdateManager.shouldCheckPeriodic(now, 0L))
    }

    @Test
    fun testIgnoredVersionMatching() {
        assertTrue(UpdateManager.isVersionIgnored("0.5.6", "v0.5.6"))
        assertTrue(UpdateManager.isVersionIgnored("v0.5.6", "0.5.6"))
        assertFalse(UpdateManager.isVersionIgnored("0.5.6", "v0.5.7"))
        assertFalse(UpdateManager.isVersionIgnored("", "v0.5.7"))
    }
}
