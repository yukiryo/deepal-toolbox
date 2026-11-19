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
        val intervalMillis = 6 * 3600 * 1000L
        val now = 1700000000000L

        val recentCheck = now - (3 * 3600 * 1000L) // 3 hours ago
        assertFalse(now - recentCheck >= intervalMillis)

        val pastCheck = now - (6 * 3600 * 1000L) // exactly 6 hours ago
        assertTrue(now - pastCheck >= intervalMillis)

        val oldCheck = now - (10 * 3600 * 1000L) // 10 hours ago
        assertTrue(now - oldCheck >= intervalMillis)

        val zeroCheck = 0L // Never checked
        assertTrue(now - zeroCheck >= intervalMillis)
    }

    @Test
    fun testIgnoredVersionMatching() {
        val ignored = "0.5.6"
        val remoteTag1 = "v0.5.6"
        val remoteClean1 = remoteTag1.removePrefix("v").removePrefix("V").trim()
        assertTrue(ignored == remoteClean1 || ignored == remoteTag1)

        val remoteTag2 = "v0.5.7"
        val remoteClean2 = remoteTag2.removePrefix("v").removePrefix("V").trim()
        assertFalse(ignored == remoteClean2 || ignored == remoteTag2)
    }
}
