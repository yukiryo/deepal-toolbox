package dev.deepal.toolbox.autoscale

import android.content.SharedPreferences
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeRestoreState
import dev.deepal.toolbox.privilege.PrivilegeSession
import dev.deepal.toolbox.privilege.PrivilegeSwitchJournal
import dev.deepal.toolbox.privilege.PrivilegeSwitchRecovery
import dev.deepal.toolbox.privilege.PrivilegeSwitchRecord
import dev.deepal.toolbox.privilege.PrivilegeSwitchStatus
import dev.deepal.toolbox.privilege.PrivilegeDiagnostics
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class AutoScaleHandoverTest {
    private val shizukuSession = PrivilegeSession(PrivilegeBackend.SHIZUKU, 4L)

    private fun record(
        old: PrivilegeBackend = PrivilegeBackend.SHIZUKU,
        target: PrivilegeBackend = PrivilegeBackend.LOCAL_ADB,
        generation: Long = 5L,
        restore: PrivilegeRestoreState = PrivilegeRestoreState.UNKNOWN,
        exitConfirmed: Boolean = false
    ) = PrivilegeSwitchRecord(old, target, generation, null, restore, exitConfirmed)

    private class FakePort(
        var state: AutoScaleOldInstanceState = AutoScaleOldInstanceState.CONNECTED,
        var pendingRestore: Boolean = false,
        var restoreAccepted: Boolean = true,
        var restored: Boolean = true,
        var exitAccepted: Boolean = true,
        var exited: Boolean = true
    ) : AutoScaleHandover.Port {
        val calls = mutableListOf<String>()
        var currentBootCount = -1
        var identity: String? = null
        var serviceUid = 2000
        var stateProbe: ((PrivilegeBackend) -> AutoScaleOldInstanceState)? = null
        override fun bootCount(): Int = currentBootCount
        override fun instanceId(old: PrivilegeBackend): String? = identity
        override fun executionUid(old: PrivilegeBackend): Int = serviceUid
        override fun oldState(old: PrivilegeBackend): AutoScaleOldInstanceState {
            calls += "oldState:${old.name}"
            return stateProbe?.invoke(old) ?: state
        }
        override fun pendingRestoreFlag(): Boolean {
            calls += "pendingRestoreFlag"
            return pendingRestore
        }
        override fun sendRestore(): Boolean {
            calls += "sendRestore"
            return restoreAccepted
        }
        override fun awaitRestored(timeoutMs: Long): Boolean {
            calls += "awaitRestored"
            return restored
        }
        override fun requestExit(old: PrivilegeBackend): Boolean {
            calls += "requestExit:${old.name}"
            return exitAccepted
        }
        override fun awaitExit(old: PrivilegeBackend, timeoutMs: Long): Boolean {
            calls += "awaitExit:${old.name}"
            return exited
        }
    }

    private class Harness(
        initial: PrivilegeSession = PrivilegeSession(PrivilegeBackend.SHIZUKU, 4L),
        val port: FakePort = FakePort(),
        diagnostics: PrivilegeDiagnostics = PrivilegeDiagnostics.DEFAULT
    ) {
        val store = MemoryPreferences()
        val journal = PrivilegeSwitchJournal(store.prefs)
        val gate = PrivilegeOperationGate(initialSession = initial)
        val savedChoices = mutableListOf<PrivilegeBackend>()
        var choiceSaves = true
        val handover = AutoScaleHandover(
            journal = journal,
            gate = gate,
            port = port,
            saveChoice = { backend ->
                if (choiceSaves) savedChoices += backend
                choiceSaves
            },
            diagnostics = diagnostics,
            restoreTimeoutMs = 50L,
            exitTimeoutMs = 50L
        )
    }

    @Test
    fun onlineSwitchRestoresAndConfirmsExitBeforeCommittingNewBackend() {
        val h = Harness()
        assertEquals(AutoScaleSwitchStatus.COMPLETED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertEquals(
            listOf(
                "oldState:SHIZUKU",
                "sendRestore",
                "awaitRestored",
                "requestExit:SHIZUKU",
                "awaitExit:SHIZUKU"
            ),
            h.port.calls
        )
        assertEquals(listOf(PrivilegeBackend.LOCAL_ADB), h.savedChoices)
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
        assertEquals(5L, h.gate.session.generation)
        assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
        assertEquals(5L, h.journal.generation)
        assertEquals(PrivilegeOperationState.IDLE, h.gate.state)
    }

    @Test fun switchingPersistsVerifiedIdentityAndBootCountBeforeContactingOldInstance() {
        val h = Harness(port = FakePort(state = AutoScaleOldInstanceState.UNKNOWN))
        h.port.currentBootCount = 9
        h.port.identity = PrivilegeSwitchJournal.instanceId("boot|SHIZUKU|2000|123")
        assertEquals(AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        val saved = h.journal.read().record!!
        assertEquals(h.port.identity, saved.oldInstanceId)
        assertEquals(9, saved.bootCount)
        assertEquals(2000, saved.oldExecutionUid)
    }

    @Test fun changedBootCountConfirmsOldProcessAndWindowGoneEvenWhenOldBackendIsUnavailable() {
        val h = Harness(port = FakePort(state = AutoScaleOldInstanceState.UNKNOWN, pendingRestore = true))
        h.port.currentBootCount = 10
        assertTrue(h.journal.begin(record().copy(bootCount = 9)))
        assertEquals(AutoScaleSwitchStatus.RECOVERED, h.handover.recover())
        assertTrue(h.port.calls.isEmpty())
        assertFalse(h.journal.read().blocksAutoScale)
    }

    @Test fun unknownBootCountsCannotBeUsedAsExitEvidence() {
        listOf(-1 to 10, 9 to -1, 0 to 10, 9 to 9).forEach { (saved, current) ->
            val h = Harness(port = FakePort(state = AutoScaleOldInstanceState.UNKNOWN))
            h.port.currentBootCount = current
            assertTrue(h.journal.begin(record().copy(bootCount = saved)))
            assertEquals(AutoScaleSwitchStatus.PAUSED, h.handover.recover())
            assertTrue(h.journal.read().blocksAutoScale)
        }
    }

    @Test fun recoveryUsesRecordedOldBackendAfterOfflineChoiceWasCommitted() {
        val h = Harness(port = FakePort(state = AutoScaleOldInstanceState.UNKNOWN))
        assertEquals(AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        h.port.state = AutoScaleOldInstanceState.CONNECTED
        h.port.calls.clear()
        assertEquals(AutoScaleSwitchStatus.RECOVERED, h.handover.recover())
        assertEquals("oldState:SHIZUKU", h.port.calls.first())
        assertTrue(h.port.calls.contains("awaitExit:SHIZUKU"))
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
    }

    @Test fun reconnectRestoresAndConfirmsExitWithoutChangingBackend() {
        val h = Harness()
        assertEquals(AutoScaleSwitchStatus.RECOVERED, h.handover.reconnect())
        assertEquals(listOf("oldState:SHIZUKU", "sendRestore", "awaitRestored", "requestExit:SHIZUKU", "awaitExit:SHIZUKU"), h.port.calls)
        assertEquals(shizukuSession, h.gate.session)
        assertTrue(h.savedChoices.isEmpty())
        assertFalse(h.journal.read().blocksAutoScale)
    }

    @Test fun reconnectTimeoutKeepsDurableBarrierAndRecoversOnRetry() {
        val h = Harness(port = FakePort(exited = false))
        assertEquals(AutoScaleSwitchStatus.EXIT_TIMEOUT, h.handover.reconnect())
        assertTrue(h.journal.read().record!!.reconnect)
        assertEquals(PrivilegeOperationState.IDLE, h.gate.state)
        h.port.exited = true
        h.port.calls.clear()
        assertEquals(AutoScaleSwitchStatus.RECOVERED, h.handover.reconnect())
        assertFalse(h.port.calls.contains("sendRestore"))
        assertTrue(h.port.calls.contains("awaitExit:SHIZUKU"))
    }

    @Test fun reconnectWithExistingOfflineBarrierRecoversRecordedOldBackend() {
        val h = Harness(initial = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 5))
        assertTrue(h.journal.begin(record()))
        assertEquals(AutoScaleSwitchStatus.RECOVERED, h.handover.reconnect())
        assertEquals("oldState:SHIZUKU", h.port.calls.first())
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
    }

    @Test fun legacyRecordWithoutBootMetadataStaysReadableAndConservative() {
        val h = Harness(port = FakePort(state = AutoScaleOldInstanceState.UNKNOWN))
        assertTrue(h.journal.begin(record()))
        val raw = h.store.values["entry"] as String
        h.store.values["entry"] = org.json.JSONObject(raw).apply { remove("bootCount"); remove("oldExecutionUid"); remove("reconnect") }.toString()
        assertEquals(-1, h.journal.read().record!!.bootCount)
        assertEquals(AutoScaleSwitchStatus.PAUSED, h.handover.recover())
    }

    @Test fun realOfflineAndRebootRecoveryEventsExportWithoutRawInstanceMetadata() {
        val directory = java.nio.file.Files.createTempDirectory("recovery-export").toFile()
        try {
            val log = java.io.File(directory, "events.current.txt")
            val diagnostics = PrivilegeDiagnostics { stage, result, detail, error ->
                log.appendText(ToolboxDiagnostics.formatEventLine("privilege", stage, result, detail, error)!!)
            }
            val h = Harness(port = FakePort(state = AutoScaleOldInstanceState.UNKNOWN), diagnostics = diagnostics)
            h.port.currentBootCount = 9
            val rawIdentity = "private-boot-value|SHIZUKU|2000|123456"
            h.port.identity = PrivilegeSwitchJournal.instanceId(rawIdentity)
            assertEquals(AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
            h.port.currentBootCount = 10
            assertEquals(AutoScaleSwitchStatus.RECOVERED, h.handover.recover())
            val report = ToolboxDiagnostics.readReportContent(directory, "version=2.0.0-alpha.2\n")
            listOf("switch_paused", "recover_boot_changed", "recover_completed", "old=SHIZUKU", "target=LOCAL_ADB").forEach {
                assertTrue("导出遗漏恢复事件 $it", report.contains(it))
            }
            assertFalse(report.contains(rawIdentity))
            assertFalse(report.contains("private-boot-value"))
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun restoreFailureKeepsBarrierAndOriginalChoiceWithoutRequestingExit() {
        val h = Harness(port = FakePort(restored = false))
        assertEquals(AutoScaleSwitchStatus.RESTORE_FAILED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertFalse(h.port.calls.any { it.startsWith("requestExit") })
        assertTrue(h.savedChoices.isEmpty())
        val recovery = h.journal.read()
        assertEquals(PrivilegeSwitchStatus.PENDING, recovery.status)
        assertEquals(PrivilegeRestoreState.UNKNOWN, recovery.record!!.restoreState)
        assertEquals(shizukuSession, h.gate.session)
        assertEquals(PrivilegeOperationState.IDLE, h.gate.state)
        assertTrue(AutoScaleFreeze.frozen(h.gate.state, recovery))
    }

    @Test
    fun restoreRequestRejectionAlsoKeepsBarrier() {
        val h = Harness(port = FakePort(restoreAccepted = false))
        assertEquals(AutoScaleSwitchStatus.RESTORE_FAILED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertFalse(h.port.calls.contains("awaitRestored"))
        assertTrue(h.journal.read().blocksAutoScale)
        assertTrue(h.savedChoices.isEmpty())
    }

    @Test
    fun exitTimeoutKeepsConfirmedRestoreBarrierForRetry() {
        val h = Harness(port = FakePort(exited = false))
        assertEquals(AutoScaleSwitchStatus.EXIT_TIMEOUT, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        val recovery = h.journal.read()
        assertEquals(PrivilegeSwitchStatus.PENDING, recovery.status)
        assertEquals(PrivilegeRestoreState.CONFIRMED, recovery.record!!.restoreState)
        assertFalse(recovery.record!!.exitConfirmed)
        assertTrue(h.savedChoices.isEmpty())
        assertEquals(shizukuSession, h.gate.session)
    }

    @Test
    fun retryAfterExitTimeoutOnlyRequestsExitAgain() {
        val h = Harness(port = FakePort(exited = false))
        assertEquals(AutoScaleSwitchStatus.EXIT_TIMEOUT, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        h.port.calls.clear()
        h.port.exited = true
        assertEquals(AutoScaleSwitchStatus.COMPLETED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertEquals(
            listOf("oldState:SHIZUKU", "requestExit:SHIZUKU", "awaitExit:SHIZUKU"),
            h.port.calls
        )
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
        assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
    }

    @Test
    fun delayedDeathAfterConfirmedRestoreIgnoresStalePendingPreference() {
        val h = Harness(port = FakePort(exited = false, pendingRestore = true))
        assertEquals(AutoScaleSwitchStatus.EXIT_TIMEOUT, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        h.port.state = AutoScaleOldInstanceState.CONFIRMED_GONE
        h.port.calls.clear()
        assertEquals(AutoScaleSwitchStatus.COMPLETED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertEquals(listOf("oldState:SHIZUKU"), h.port.calls)
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
        assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
    }

    @Test
    fun recoveryAfterDelayedDeathUsesDurableRestoreConfirmation() {
        val h = Harness(port = FakePort(exited = false, pendingRestore = true))
        assertEquals(AutoScaleSwitchStatus.EXIT_TIMEOUT, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        h.port.state = AutoScaleOldInstanceState.CONFIRMED_GONE
        h.port.calls.clear()
        assertEquals(AutoScaleSwitchStatus.RECOVERED, h.handover.recover())
        assertEquals(listOf("oldState:SHIZUKU"), h.port.calls)
        assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
        assertEquals(shizukuSession, h.gate.session)
    }

    @Test
    fun unknownLivenessStillBlocksEvenWithConfirmedRestoreAndStalePreference() {
        val h = Harness(port = FakePort(exited = false, pendingRestore = true))
        assertEquals(AutoScaleSwitchStatus.EXIT_TIMEOUT, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        h.port.state = AutoScaleOldInstanceState.UNKNOWN
        assertEquals(AutoScaleSwitchStatus.PAUSED, h.handover.recover())
        assertTrue(h.journal.read().blocksAutoScale)
    }

    @Test
    fun offlineUnknownLivenessSavesChoiceButKeepsBarrierAndPausesAutoScale() {
        val h = Harness(port = FakePort(state = AutoScaleOldInstanceState.UNKNOWN))
        assertEquals(
            AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED,
            h.handover.switchTo(PrivilegeBackend.LOCAL_ADB)
        )
        assertEquals(listOf(PrivilegeBackend.LOCAL_ADB), h.savedChoices)
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
        assertEquals(5L, h.gate.session.generation)
        val recovery = h.journal.read()
        assertEquals(PrivilegeSwitchStatus.PENDING, recovery.status)
        assertEquals(PrivilegeRestoreState.UNKNOWN, recovery.record!!.restoreState)
        assertTrue(AutoScaleFreeze.frozen(h.gate.state, recovery))
        assertFalse(h.port.calls.contains("sendRestore"))
    }

    @Test
    fun offlinePendingRestoreForbidsSecondDaemonEvenWhenOldInstanceIsGone() {
        val h = Harness(
            port = FakePort(state = AutoScaleOldInstanceState.CONFIRMED_GONE, pendingRestore = true)
        )
        assertEquals(
            AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED,
            h.handover.switchTo(PrivilegeBackend.LOCAL_ADB)
        )
        assertEquals(listOf(PrivilegeBackend.LOCAL_ADB), h.savedChoices)
        val recovery = h.journal.read()
        assertEquals(PrivilegeSwitchStatus.PENDING, recovery.status)
        assertEquals(PrivilegeRestoreState.UNKNOWN, recovery.record!!.restoreState)
        assertTrue(AutoScaleFreeze.frozen(h.gate.state, recovery))
        assertFalse(h.port.calls.contains("requestExit:SHIZUKU"))
    }

    @Test
    fun offlineConfirmedGoneWithoutPendingRestoreCompletesAndAllowsStart() {
        val h = Harness(port = FakePort(state = AutoScaleOldInstanceState.CONFIRMED_GONE))
        assertEquals(AutoScaleSwitchStatus.COMPLETED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertEquals(listOf(PrivilegeBackend.LOCAL_ADB), h.savedChoices)
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
        assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
        assertFalse(AutoScaleFreeze.frozen(h.gate.state, h.journal.read()))
    }

    @Test
    fun fullyConfirmedBarrierResumesWithoutTouchingTheOldInstanceAgain() {
        val h = Harness()
        assertTrue(
            h.journal.begin(
                record(restore = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
            )
        )
        assertEquals(AutoScaleSwitchStatus.COMPLETED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertTrue("双确认落盘后不得再触碰旧实例", h.port.calls.isEmpty())
        assertEquals(listOf(PrivilegeBackend.LOCAL_ADB), h.savedChoices)
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
    }

    @Test
    fun fullyConfirmedBarrierCompletesEvenWhenLivenessIsUnknownAfterRestart() {
        val h = Harness(port = FakePort(state = AutoScaleOldInstanceState.UNKNOWN))
        assertTrue(
            h.journal.begin(
                record(restore = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
            )
        )
        assertEquals(AutoScaleSwitchStatus.COMPLETED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertTrue(h.port.calls.isEmpty())
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
        assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
    }

    @Test
    fun barrierWriteFailureLeavesChoiceAndSessionUntouched() {
        val h = Harness()
        h.store.commitSucceeds = false
        assertEquals(
            AutoScaleSwitchStatus.BARRIER_WRITE_FAILED,
            h.handover.switchTo(PrivilegeBackend.LOCAL_ADB)
        )
        assertTrue(h.savedChoices.isEmpty())
        assertEquals(shizukuSession, h.gate.session)
        assertEquals(PrivilegeOperationState.IDLE, h.gate.state)
    }

    @Test
    fun busyGateRejectsSwitchWithoutWritingBarrierOrChoice() {
        val h = Harness()
        h.gate.tryAcquire(PrivilegeOperation.INSTALL)!!.use {
            assertEquals(AutoScaleSwitchStatus.BUSY, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        }
        assertTrue(h.savedChoices.isEmpty())
        assertTrue(h.store.values.isEmpty())
        assertEquals(shizukuSession, h.gate.session)
    }

    @Test
    fun corruptBarrierBlocksSwitchAndKeepsState() {
        val h = Harness()
        h.store.values["entry"] = "{broken"
        assertEquals(AutoScaleSwitchStatus.BLOCKED_CORRUPT, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertTrue(h.savedChoices.isEmpty())
        assertEquals("{broken", h.store.values["entry"])
        assertEquals(shizukuSession, h.gate.session)
    }

    @Test
    fun pendingBarrierForAnotherPairIsNeverOverwritten() {
        val h = Harness(initial = PrivilegeSession(PrivilegeBackend.SHIZUKU, 5L))
        assertTrue(h.journal.begin(record(old = PrivilegeBackend.LOCAL_ADB, target = PrivilegeBackend.SHIZUKU)))
        assertEquals(
            AutoScaleSwitchStatus.BLOCKED_OTHER_BARRIER,
            h.handover.switchTo(PrivilegeBackend.LOCAL_ADB)
        )
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.journal.read().record!!.oldBackend)
        assertTrue(h.savedChoices.isEmpty())
    }

    @Test
    fun sameBackendWithClearJournalIsAlreadyTarget() {
        val h = Harness(initial = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 2L))
        assertEquals(AutoScaleSwitchStatus.ALREADY_TARGET, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertTrue(h.port.calls.isEmpty())
        assertTrue(h.savedChoices.isEmpty())
    }

    @Test
    fun choiceSaveFailureKeepsConfirmedBarrierForRetry() {
        val h = Harness()
        h.choiceSaves = false
        assertEquals(AutoScaleSwitchStatus.CHOICE_SAVE_FAILED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        val recovery = h.journal.read()
        assertEquals(PrivilegeSwitchStatus.PENDING, recovery.status)
        assertEquals(PrivilegeRestoreState.CONFIRMED, recovery.record!!.restoreState)
        assertTrue(recovery.record!!.exitConfirmed)
        assertEquals(shizukuSession, h.gate.session)
        h.choiceSaves = true
        assertEquals(AutoScaleSwitchStatus.COMPLETED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
        assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
    }

    @Test
    fun recoverCompletesFullyConfirmedBarrierAfterOfflineCommit() {
        val h = Harness(initial = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 5L))
        assertTrue(
            h.journal.begin(
                record(restore = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
            )
        )
        assertEquals(AutoScaleSwitchStatus.RECOVERED, h.handover.recover())
        assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
    }

    @Test
    fun recoverPausesWhileOldInstanceLivenessIsUnknown() {
        val h = Harness(
            initial = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 5L),
            port = FakePort(state = AutoScaleOldInstanceState.UNKNOWN)
        )
        assertTrue(h.journal.begin(record()))
        assertEquals(AutoScaleSwitchStatus.PAUSED, h.handover.recover())
        assertTrue(h.journal.read().blocksAutoScale)
    }

    @Test
    fun recoverRefusesWhenAnotherOperationHoldsTheGate() {
        val h = Harness(initial = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 5L))
        assertTrue(h.journal.begin(record()))
        h.gate.tryAcquire(PrivilegeOperation.MEDIA_CARD)!!.use {
            assertEquals(AutoScaleSwitchStatus.BUSY, h.handover.recover())
        }
        assertTrue(h.journal.read().blocksAutoScale)
    }

    @Test
    fun freezePolicyPausesOnSwitchingRecoveringAndAnyBarrier() {
        assertFalse(
            AutoScaleFreeze.frozen(
                PrivilegeOperationState.IDLE,
                PrivilegeSwitchRecovery(PrivilegeSwitchStatus.CLEAR)
            )
        )
        assertTrue(
            AutoScaleFreeze.frozen(
                PrivilegeOperationState.SWITCHING,
                PrivilegeSwitchRecovery(PrivilegeSwitchStatus.CLEAR)
            )
        )
        assertTrue(
            AutoScaleFreeze.frozen(
                PrivilegeOperationState.RECOVERING,
                PrivilegeSwitchRecovery(PrivilegeSwitchStatus.CLEAR)
            )
        )
        listOf(
            PrivilegeSwitchStatus.PENDING,
            PrivilegeSwitchStatus.CORRUPT,
            PrivilegeSwitchStatus.WRITE_FAILED
        ).forEach { status ->
            assertTrue(
                AutoScaleFreeze.frozen(
                    PrivilegeOperationState.IDLE,
                    PrivilegeSwitchRecovery(status)
                )
            )
        }
    }

    @Test
    fun switchIsRefusedWhileGateIsRecovering() {
        val h = Harness()
        h.gate.tryBeginRecovery()!!.use {
            assertEquals(AutoScaleSwitchStatus.BUSY, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
        }
        assertTrue(h.savedChoices.isEmpty())
        assertNull(h.journal.read().record)
    }

    @Test fun disconnectedLocalAdbReconnectCreatesAnUnknownUidRecordThatUsesTheCurrentAdbIdentity() {
        val h = Harness(initial = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 4L))
        h.port.serviceUid = -1
        h.port.stateProbe = {
            val record = h.journal.read().record!!
            if (AutoScaleRecoveryProbe.reconnectUsesCurrentIdentity(record, h.gate.session.backend))
                AutoScaleOldInstanceState.CONFIRMED_GONE else AutoScaleOldInstanceState.UNKNOWN
        }
        assertEquals(AutoScaleSwitchStatus.RECOVERED, h.handover.reconnect())
        assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
        assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
        assertTrue(h.savedChoices.isEmpty())
    }

    @Test fun unsupportedPlatformsSwitchWithoutCreatingServicesOrRetainingStalePendingRestore() {
        listOf(26, 33).forEach { api ->
            val h = Harness(port = FakePort(pendingRestore = true))
            h.port.stateProbe = { old ->
                AutoScaleRecoveryProbe.disconnectedState(old, api,
                    probe = { error("不支持缩放的系统不应查询旧实例") },
                    confirmGone = { h.port.pendingRestore = false; true },
                    bindShizuku = { error("不应创建必失败的服务") },
                    recoverLocalAdb = { error("不应启动 ADB 守护") })
            }
            assertEquals(AutoScaleSwitchStatus.COMPLETED, h.handover.switchTo(PrivilegeBackend.LOCAL_ADB))
            assertEquals(PrivilegeBackend.LOCAL_ADB, h.gate.session.backend)
            assertEquals(PrivilegeSwitchStatus.CLEAR, h.journal.read().status)
            assertFalse(h.port.pendingRestore)
            assertEquals(listOf("oldState:SHIZUKU", "pendingRestoreFlag"), h.port.calls)
        }
    }

    @Test fun disconnectedApi34SwitchProbesFirstAndOnlyRestoresInstancesThatActuallyNeedRecovery() {
        AutoScaleRecoveryProbe.Result.entries.forEach { evidence ->
            val h = Harness()
            val reads = mutableListOf<String>()
            h.port.stateProbe = { old ->
                AutoScaleRecoveryProbe.disconnectedState(old, 34,
                    probe = { reads += "probe"; evidence },
                    confirmGone = { reads += "confirm"; h.port.pendingRestore = false; true },
                    bindShizuku = { reads += "bind"; true },
                    recoverLocalAdb = { error("旧后端不是 ADB") })
            }
            val status = h.handover.switchTo(PrivilegeBackend.LOCAL_ADB)
            when (evidence) {
                AutoScaleRecoveryProbe.Result.GONE_SAFE -> {
                    assertEquals(AutoScaleSwitchStatus.COMPLETED, status)
                    assertEquals(listOf("probe", "confirm"), reads)
                    assertEquals(listOf("oldState:SHIZUKU", "pendingRestoreFlag"), h.port.calls)
                }
                AutoScaleRecoveryProbe.Result.RUNNING, AutoScaleRecoveryProbe.Result.LEDGER_PENDING -> {
                    assertEquals(AutoScaleSwitchStatus.COMPLETED, status)
                    assertEquals(listOf("probe", "bind"), reads)
                    assertEquals(listOf("oldState:SHIZUKU", "sendRestore", "awaitRestored", "requestExit:SHIZUKU", "awaitExit:SHIZUKU"), h.port.calls)
                }
                AutoScaleRecoveryProbe.Result.UNKNOWN -> {
                    assertEquals(AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED, status)
                    assertEquals(listOf("probe"), reads)
                    assertEquals(listOf("oldState:SHIZUKU"), h.port.calls)
                    assertTrue(h.journal.read().blocksAutoScale)
                }
            }
        }
    }

    /** Android 接口的内存实现；模拟先改内存、再返回磁盘结果的真实行为。 */
    private class MemoryPreferences(initial: Map<String, Any?> = emptyMap()) {
        val values = initial.toMutableMap()
        val commitOutcomes = java.util.ArrayDeque<Boolean>()
        var commitSucceeds = true
        val prefs: SharedPreferences = proxy(SharedPreferences::class.java) { name, args ->
            when (name) {
                "getAll" -> values.toMap()
                "contains" -> values.containsKey(args[0])
                "getString", "getBoolean", "getLong", "getInt" -> values[args[0]] ?: args[1]
                "edit" -> editor()
                else -> error("Unsupported SharedPreferences call: $name")
            }
        }

        private fun editor(): SharedPreferences.Editor {
            val changes = mutableMapOf<String, Any?>()
            val removed = mutableSetOf<String>()
            lateinit var editor: SharedPreferences.Editor
            editor = proxy(SharedPreferences.Editor::class.java) { name, args ->
                when (name) {
                    "putString", "putLong", "putInt", "putBoolean" -> {
                        changes[args[0] as String] = args[1]
                        editor
                    }
                    "remove" -> {
                        removed.add(args[0] as String)
                        editor
                    }
                    "commit" -> {
                        removed.forEach(values::remove)
                        values.putAll(changes)
                        if (commitOutcomes.isEmpty()) commitSucceeds else commitOutcomes.removeFirst()
                    }
                    "apply" -> error("Writes must use synchronous commit")
                    else -> error("Unsupported Editor call: $name")
                }
            }
            return editor
        }

        private fun <T> proxy(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
            requireNotNull(
                type.cast(
                    Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                        call(method.name, args ?: emptyArray())
                    }
                )
            )
    }
}
