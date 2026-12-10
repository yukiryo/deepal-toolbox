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

    @Test fun offlineAdbReconnectNeverQueriesOrExecutesUnselectedShizuku() {
        val reads = mutableListOf<PrivilegeBackend>()
        val result = AutoScaleRecoveryProbe.readOldLedger(PrivilegeBackend.LOCAL_ADB, PrivilegeBackend.LOCAL_ADB) {
            reads += it
            if (it == PrivilegeBackend.SHIZUKU) error("不得探测未选择的 Shizuku") else null
        }
        assertNull(result)
        assertEquals(listOf(PrivilegeBackend.LOCAL_ADB), reads)
    }

    @Test fun readOnlyRecoveryCanUseOnlyTheOldOrExplicitlySelectedBackendInEitherDirection() {
        PrivilegeBackend.entries.forEach { old ->
            val selected = PrivilegeBackend.entries.single { it != old }
            val reads = mutableListOf<PrivilegeBackend>()
            val clean = result("END")
            val found = AutoScaleRecoveryProbe.readOldLedger(old, selected) {
                reads += it
                if (it == selected) clean else null
            }
            assertSame(clean, found)
            assertEquals(listOf(old, selected), reads)
        }
    }

    @Test fun reachableOldBackendDoesNotProbeTheOtherBackendEvenWhenSelected() {
        val reads = mutableListOf<PrivilegeBackend>()
        val clean = result("END")
        assertSame(clean, AutoScaleRecoveryProbe.readOldLedger(PrivilegeBackend.LOCAL_ADB, PrivilegeBackend.SHIZUKU) {
            reads += it
            clean
        })
        assertEquals(listOf(PrivilegeBackend.LOCAL_ADB), reads)
    }

    private class Disconnected {
        val calls = mutableListOf<String>()
        var evidence = AutoScaleRecoveryProbe.Result.GONE_SAFE
        var canBind = true
        var canRecover = true
        var canConfirm = true
        fun state(api: Int = 34, old: PrivilegeBackend = PrivilegeBackend.SHIZUKU) =
            AutoScaleRecoveryProbe.disconnectedState(old, api,
                probe = { calls += "probe"; evidence },
                confirmGone = { calls += "confirm"; canConfirm },
                bindShizuku = { calls += "bind"; canBind },
                recoverLocalAdb = { calls += "recover_adb"; canRecover })
    }

    @Test fun unsupportedApi26And33ConfirmNoOldInstanceWithoutProbingOrStartingService() {
        listOf(26, 33).forEach { api ->
            val f = Disconnected()
            assertEquals(AutoScaleOldInstanceState.CONFIRMED_GONE, f.state(api))
            assertEquals(listOf("confirm"), f.calls)
        }
    }

    @Test fun api34CleanProbeConfirmsExitWithoutStartingShizukuService() {
        val f = Disconnected()
        assertEquals(AutoScaleOldInstanceState.CONFIRMED_GONE, f.state())
        assertEquals(listOf("probe", "confirm"), f.calls)
    }

    @Test fun api34OnlyRunningOrPendingEvidenceMayBindRecoveryServiceAfterProbing() {
        listOf(AutoScaleRecoveryProbe.Result.RUNNING, AutoScaleRecoveryProbe.Result.LEDGER_PENDING).forEach { evidence ->
            val f = Disconnected().apply { this.evidence = evidence }
            assertEquals(AutoScaleOldInstanceState.CONNECTED, f.state())
            assertEquals(listOf("probe", "bind"), f.calls)
        }
    }

    @Test fun unknownEvidenceOrUnavailableRecoveryIdentityNeverConfirmsExit() {
        val unknown = Disconnected().apply { evidence = AutoScaleRecoveryProbe.Result.UNKNOWN }
        assertEquals(AutoScaleOldInstanceState.UNKNOWN, unknown.state())
        assertEquals(listOf("probe"), unknown.calls)
        val unavailable = Disconnected().apply { evidence = AutoScaleRecoveryProbe.Result.LEDGER_PENDING; canBind = false }
        assertEquals(AutoScaleOldInstanceState.UNKNOWN, unavailable.state())
        assertEquals(listOf("probe", "bind"), unavailable.calls)
    }

    @Test fun localAdbRecoveryStartsOnlyForPendingLedgerAndNeverAlongsideALiveDaemon() {
        val pending = Disconnected().apply { evidence = AutoScaleRecoveryProbe.Result.LEDGER_PENDING }
        assertEquals(AutoScaleOldInstanceState.CONNECTED, pending.state(old = PrivilegeBackend.LOCAL_ADB))
        assertEquals(listOf("probe", "recover_adb"), pending.calls)
        val running = Disconnected().apply { evidence = AutoScaleRecoveryProbe.Result.RUNNING }
        assertEquals(AutoScaleOldInstanceState.UNKNOWN, running.state(old = PrivilegeBackend.LOCAL_ADB))
        assertEquals(listOf("probe"), running.calls)
    }

    @Test fun pendingRestorePreferenceMustBeClearedSuccessfullyBeforeConfirmingExit() {
        listOf(26, 34).forEach { api ->
            val f = Disconnected().apply { canConfirm = false }
            assertEquals(AutoScaleOldInstanceState.UNKNOWN, f.state(api))
        }
    }

    @Test fun recoveryBindingRequiresTheRecordedAndPendingLedgerIdentityToMatchTheActualUid() {
        assertFalse(AutoScaleRecoveryProbe.canRecoverShizuku(0, -1, 2000, false))
        assertFalse(AutoScaleRecoveryProbe.canRecoverShizuku(-1, 0, 2000, true))
        assertFalse(AutoScaleRecoveryProbe.canRecoverShizuku(-1, -1, 0, true))
        assertFalse(AutoScaleRecoveryProbe.canRecoverShizuku(-1, -1, -1, false))
        assertFalse(AutoScaleRecoveryProbe.canRecoverShizuku(2000, 2000, 0, true))
        assertTrue(AutoScaleRecoveryProbe.canRecoverShizuku(-1, 0, 0, true))
        assertTrue(AutoScaleRecoveryProbe.canRecoverShizuku(2000, 2000, 2000, true))
        assertFalse(AutoScaleRecoveryProbe.canRecoverShizuku(-1, -1, 2000, false))
        assertTrue(AutoScaleRecoveryProbe.canRecoverShizuku(2000, -1, 2000, false))
    }
}
