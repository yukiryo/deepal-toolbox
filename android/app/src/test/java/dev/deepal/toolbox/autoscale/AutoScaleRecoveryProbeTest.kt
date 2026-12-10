package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.adb.LocalShellResult
import dev.deepal.toolbox.privilege.PrivilegeBackend
import org.junit.Assert.*
import org.junit.Test

class AutoScaleRecoveryProbeTest {
    private val boot = "12345678-1234-1234-1234-123456789abc"
    private fun result(body: String, code: Int = 0) =
        LocalShellResult(code, "UID=2000\nBOOT=$boot\n$body", "")

    @Test fun absentClearedAndPreviousBootLedgersAreSafeOnlyWithACompleteProbe() {
        assertEquals(AutoScaleRecoveryProbe.Result.GONE_SAFE, AutoScaleRecoveryProbe.classify(result("END")))
        assertEquals(AutoScaleRecoveryProbe.Result.GONE_SAFE,
            AutoScaleRecoveryProbe.classify(result("LEDGER=2000\n{\"version\":1,\"cleared\":true}\nEND")))
        assertEquals(AutoScaleRecoveryProbe.Result.GONE_SAFE,
            AutoScaleRecoveryProbe.classify(result("LEDGER=2000\n{\"version\":1,\"boot\":\"previous-boot\"}\nEND")))
    }

    @Test fun aliveProcessAndCurrentBootPendingLedgerNeverConfirmExit() {
        assertEquals(AutoScaleRecoveryProbe.Result.RUNNING, AutoScaleRecoveryProbe.classify(result("RUNNING")))
        assertEquals(AutoScaleRecoveryProbe.Result.LEDGER_PENDING,
            AutoScaleRecoveryProbe.classify(result("LEDGER=2000\n{\"version\":1,\"boot\":\"$boot\"}\nEND")))
        assertEquals(AutoScaleRecoveryProbe.Result.LEDGER_PENDING,
            AutoScaleRecoveryProbe.classify(result("LEDGER=2000\n{\"version\":1,\"cleared\":true}\nLEDGER=2000\n{\"version\":1,\"boot\":\"$boot\"}\nEND")))
    }

    @Test fun inaccessibleCorruptOrIncompleteProbeAlwaysPauses() {
        listOf(result("END", 46), result("UNKNOWN"), result("LEDGER=2000\nbroken\nEND"),
            result("LEDGER=2000\n{\"version\":1}\nEND"), result("LEDGER"),
            LocalShellResult(0, "", "permission denied")).forEach {
            assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN, AutoScaleRecoveryProbe.classify(it))
        }
    }

    @Test fun snapshotIdentityBindsBootBackendUidAndPidAndRejectsIncompleteMetadata() {
        fun snapshot(pid: Int = 12, uid: Int = 2000) =
            "{\"backend\":\"LOCAL_ADB\",\"pid\":$pid,\"executionUid\":$uid,\"bootId\":\"$boot\"}"
        val id = AutoScaleRecoveryProbe.instanceId(snapshot(), PrivilegeBackend.LOCAL_ADB)
        assertNotNull(id)
        assertTrue(id!!.matches(Regex("[a-f0-9]{24}")))
        assertNotEquals(id, AutoScaleRecoveryProbe.instanceId(snapshot(13), PrivilegeBackend.LOCAL_ADB))
        assertNull(AutoScaleRecoveryProbe.instanceId(snapshot(), PrivilegeBackend.SHIZUKU))
        assertNull(AutoScaleRecoveryProbe.instanceId(snapshot(uid = 1234), PrivilegeBackend.LOCAL_ADB))
        assertNull(AutoScaleRecoveryProbe.instanceId("{}", PrivilegeBackend.LOCAL_ADB))
    }

    @Test fun probeInspectsBothProcessKindsAndUsesExistingOwnerCheckedBackupFirstWithoutKilling() {
        val command = AutoScaleRecoveryProbe.command("dev.deepal.toolbox.lab", 10123, 0)
        assertTrue(command.contains("AutoScaleDaemonMain"))
        assertTrue(command.contains("dev.deepal.toolbox.lab:auto_scale"))
        assertTrue(command.contains("journal.json.bak journal.json"))
        assertTrue(command.contains("stat -c %u"))
        assertTrue(command.contains("[ ! -L"))
        assertFalse(command.contains("kill"))
        assertFalse(command.contains("chmod"))
        assertFalse(command.contains("rm "))
    }
}
