package dev.deepal.toolbox

import android.content.SharedPreferences
import dev.deepal.toolbox.autoscale.AutoScaleDaemonProtocol
import dev.deepal.toolbox.autoscale.AutoScaleDaemonMain
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.privilege.PrivilegeDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.privilege.AutoScaleDirectoryPolicy
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBackendPolicy
import dev.deepal.toolbox.privilege.PrivilegeBackendState
import dev.deepal.toolbox.privilege.PrivilegeAvailability
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeRestoreState
import dev.deepal.toolbox.privilege.PrivilegeSwitchJournal
import dev.deepal.toolbox.privilege.PrivilegeSwitchRecord
import dev.deepal.toolbox.privilege.PrivilegeSwitchStatus
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

class PrivilegeBackendPolicyTest {
    private val formal = "dev.deepal.toolbox"
    private val rules = """[{"packageName":"com.example.music","appLabel":"音乐","scalePercent":150}]"""
    private val apps = """[{"packageName":"com.example.video","appLabel":"视频"}]"""

    private fun choose(
        stores: Map<String, Map<String, Any?>> = emptyMap(),
        applicationId: String = formal
    ): PrivilegeBackend = PrivilegeBackendPolicy.choose(
        ToolboxPreferences.capturePrivilegeMigrationEvidence(applicationId, stores)
    )

    @Test fun newInstallAndOrdinaryPreferencesDefaultToLocalAdb() {
        assertEquals(PrivilegeBackend.LOCAL_ADB, choose())
        listOf("display", "hud-lyrics-v1", "mediacard-v1", "shizuku").forEach { store ->
            assertEquals(PrivilegeBackend.LOCAL_ADB, choose(mapOf(store to mapOf("enabled" to true))))
        }
        assertEquals(PrivilegeBackend.LOCAL_ADB, choose(mapOf(
            "shizuku-auto-scale-v1" to mapOf("rulesJson" to "[{},null]", "enabled" to false),
            "force-landscape" to mapOf("appsJson" to "[]", "ledgerJson" to "not-json")
        )))
    }

    @Test fun formalShizukuMigrationRequiresActualPrivilegeEvidence() {
        val cases = listOf(
            "shizuku-auto-scale-v1" to mapOf("rulesJson" to rules),
            "shizuku-auto-scale-v1" to mapOf("packageName" to "com.example.legacy"),
            "shizuku-auto-scale-v1" to mapOf("enabled" to true),
            "shizuku-auto-scale-v1" to mapOf("pendingRestore" to true),
            "boot-start" to mapOf("autoScaleDesired" to true),
            "force-landscape" to mapOf("appsJson" to apps),
            "force-landscape" to mapOf("package" to "com.example.legacy"),
            "force-landscape" to mapOf("desiredEnabled" to true),
            "force-landscape" to mapOf("ledgerJson" to
                """[{"packageName":"com.example.video","status":"APPLIED","updatedAtMs":1}]""")
        )
        cases.forEach { (store, values) ->
            assertEquals("store=$store keys=${values.keys}", PrivilegeBackend.SHIZUKU, choose(mapOf(store to values)))
        }
    }

    @Test fun labAndActualLocalAdbKeysOverrideLegacyShizukuEvidence() {
        val legacy = mapOf("shizuku-auto-scale-v1" to mapOf("rulesJson" to rules))
        assertEquals(PrivilegeBackend.LOCAL_ADB, choose(legacy, "$formal.lab"))
        listOf("port", "wireless_enabled", "wireless_connect_port", "wireless_host").forEach { key ->
            assertEquals(PrivilegeBackend.LOCAL_ADB, choose(legacy + ("local-adb-v1" to mapOf(key to 0))))
        }
        assertEquals(PrivilegeBackend.SHIZUKU, choose(legacy + ("local-adb-v1" to emptyMap())))
        assertEquals(PrivilegeBackend.SHIZUKU, choose(legacy + ("local-adb-v1" to mapOf("lastProbeAt" to 1L))))
        assertEquals(PrivilegeBackend.LOCAL_ADB, choose(legacy +
            ("deepal_toolbox_update_prefs" to mapOf("install_mode" to "local_adb"))))
        assertEquals(PrivilegeBackend.SHIZUKU, choose(legacy +
            ("deepal_toolbox_update_prefs" to mapOf("install_mode" to "auto"))))
    }

    @Test fun savedBackendHasHighestPriorityAndInvalidKeyUsesMigration() {
        assertEquals(PrivilegeBackend.SHIZUKU, choose(mapOf(
            "privilege-backend-v1" to mapOf("backend" to "SHIZUKU"),
            "local-adb-v1" to mapOf("port" to 5555)
        ), "$formal.lab"))
        assertEquals(PrivilegeBackend.LOCAL_ADB, choose(mapOf(
            "privilege-backend-v1" to mapOf("backend" to "LOCAL_ADB"),
            "shizuku-auto-scale-v1" to mapOf("enabled" to true)
        )))
        assertEquals(PrivilegeBackend.SHIZUKU, choose(mapOf(
            "privilege-backend-v1" to mapOf("backend" to "invalid"),
            "shizuku-auto-scale-v1" to mapOf("enabled" to true)
        )))
    }

    @Test fun malformedRulesAndInvalidLegacyPackagesAreNotUsageEvidence() {
        listOf(
            """[{"packageName":"invalid"}]""",
            """[{"packageName":"com.example.app","scalePercent":-1}]""",
            """[{"packageName":"com.example.app","scalePercent":"150"}]"""
        ).forEach { raw ->
            assertEquals(raw, PrivilegeBackend.LOCAL_ADB,
                choose(mapOf("shizuku-auto-scale-v1" to mapOf("rulesJson" to raw))))
        }
        assertEquals(PrivilegeBackend.LOCAL_ADB, choose(mapOf(
            "shizuku-auto-scale-v1" to mapOf("packageName" to "invalid"),
            "force-landscape" to mapOf("package" to "invalid", "appsJson" to """[{"packageName":"invalid"}]""")
        )))
    }

    @Test fun evidenceIsFrozenAndMigrationPreservesOriginalRules() {
        val original = mutableMapOf<String, Any?>("rulesJson" to rules)
        val evidence = ToolboxPreferences.capturePrivilegeMigrationEvidence(formal,
            mapOf("shizuku-auto-scale-v1" to original))
        original.clear()
        val backend = MemoryPreferences()
        assertTrue(ToolboxPreferences.migratePrivilegeBackend(backend.prefs, evidence))
        assertEquals("SHIZUKU", backend.values["backend"])
        assertEquals(1, backend.commits)
        assertTrue(ToolboxPreferences.migratePrivilegeBackend(backend.prefs, evidence))
        assertEquals(1, backend.commits)
        assertEquals(emptySet<String>(), original.keys)
    }

    @Test fun readingDefaultDoesNotWriteAndFailedMigrationIsReported() {
        val store = MemoryPreferences()
        assertEquals(PrivilegeBackend.LOCAL_ADB, ToolboxPreferences.readPrivilegeBackend(store.prefs))
        assertEquals(0, store.commits)
        assertTrue(store.values.isEmpty())
        store.commitSucceeds = false
        val evidence = ToolboxPreferences.capturePrivilegeMigrationEvidence(formal, emptyMap())
        assertFalse(ToolboxPreferences.migratePrivilegeBackend(store.prefs, evidence))
        assertEquals(1, store.commits)
        assertEquals(0, store.applies)
    }

    @Test fun failedMigrationMustRetryDiskCommitEvenWhenAndroidMemoryAlreadyChanged() {
        val store = MemoryPreferences().apply { commitSucceeds = false }
        val evidence = ToolboxPreferences.capturePrivilegeMigrationEvidence(formal, emptyMap())
        assertFalse(ToolboxPreferences.migratePrivilegeBackend(store.prefs, evidence))
        assertEquals("LOCAL_ADB", store.values["backend"])
        assertFalse(ToolboxPreferences.migratePrivilegeBackend(store.prefs, evidence))
        assertEquals(2, store.commits)
        store.commitSucceeds = true
        assertTrue(ToolboxPreferences.migratePrivilegeBackend(store.prefs, evidence))
        assertEquals(3, store.commits)
    }

    @Test fun backendAndRecoveryMetadataDoNotSkipFirstOnboarding() {
        assertFalse(ToolboxPreferences.hasExistingUserPreferenceKeys(mapOf(
            "privilege-backend-v1" to setOf("backend"),
            "privilege-switch-v1" to setOf("entry", "generation"),
            "boot-start-device" to setOf("lastStage", "lastStageAt")
        )))
        assertTrue(ToolboxPreferences.hasExistingUserPreferenceKeys(mapOf(
            "privilege-backend-v1" to setOf("backend"), "display" to setOf("nightMode")
        )))
    }

    @Test fun selectionAndAvailabilityAreIndependent() {
        val state = PrivilegeBackendState(PrivilegeBackend.SHIZUKU, PrivilegeAvailability.NOT_STARTED)
        assertEquals(PrivilegeBackend.SHIZUKU, state.backend)
        assertFalse(state.ready)
        assertTrue(state.copy(availability = PrivilegeAvailability.READY).ready)
        assertFalse(state.copy(availability = PrivilegeAvailability.READY, recoveryPending = true).canAutoScale)
    }

    @Test fun nestedLeasesKeepGateBusyUntilEveryLeaseCloses() {
        val gate = PrivilegeOperationGate()
        val outer = gate.tryAcquire(PrivilegeOperation.INSTALL)!!
        val inner = gate.tryAcquire(PrivilegeOperation.UPDATE, outer)!!
        outer.close()
        outer.close()
        assertEquals(PrivilegeOperationState.OPERATING, gate.state)
        assertNull(gate.tryBeginSwitch())
        inner.close()
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
        gate.tryBeginSwitch()!!.use { assertEquals(PrivilegeOperationState.SWITCHING, gate.state) }
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
    }

    @Test fun switchAndRecoveryExcludeFreshOperationsButAllowOwnedNestedCleanup() {
        val gate = PrivilegeOperationGate()
        gate.tryBeginSwitch()!!.use { switching ->
            assertNull(gate.tryAcquire(PrivilegeOperation.BOOT_RESTORE))
            assertNull(gate.tryBeginRecovery())
            gate.tryAcquire(PrivilegeOperation.AUTO_SCALE, switching)!!.close()
        }
        gate.tryBeginRecovery()!!.use {
            assertEquals(PrivilegeOperationState.RECOVERING, gate.state)
            assertNull(gate.tryAcquire(PrivilegeOperation.LANDSCAPE))
            assertNull(gate.tryBeginSwitch())
        }
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
    }

    @Test fun failureAndCancellationReleaseGate() {
        val gate = PrivilegeOperationGate()
        listOf(IllegalStateException("test"), CancellationException("cancel")).forEach { failure ->
            val thrown = runCatching { gate.tryAcquire(PrivilegeOperation.MEDIA_CARD)!!.use { throw failure } }.exceptionOrNull()
            assertSame(failure, thrown)
            assertEquals(PrivilegeOperationState.IDLE, gate.state)
        }
    }

    @Test fun closedOrForeignContextCannotReenterOrReleaseAnotherOperation() {
        val gate = PrivilegeOperationGate()
        val other = PrivilegeOperationGate()
        val old = gate.tryAcquire(PrivilegeOperation.INSTALL)!!
        assertNull(other.tryAcquire(PrivilegeOperation.UPDATE, old))
        old.close()
        assertNull(gate.tryAcquire(PrivilegeOperation.UPDATE, old))
        gate.tryBeginSwitch()!!.use {
            old.close()
            assertEquals(PrivilegeOperationState.SWITCHING, gate.state)
        }
    }

    @Test fun backendGenerationRejectsOldCallbacksAcrossSwitchAndRecovery() {
        val gate = PrivilegeOperationGate()
        val old = gate.session
        assertTrue(gate.isCurrent(old))
        gate.tryBeginSwitch()!!.use {
            assertFalse(gate.isCurrent(old))
            gate.commitBackend(it, PrivilegeBackend.SHIZUKU)
        }
        val current = gate.session
        assertEquals(old.generation + 1, current.generation)
        assertEquals(PrivilegeBackend.SHIZUKU, current.backend)
        assertFalse(gate.isCurrent(old))
        assertTrue(gate.isCurrent(current))
        gate.tryBeginRecovery()!!.use { assertFalse(gate.isCurrent(current)) }
        assertTrue(gate.isCurrent(current))
    }

    @Test fun crashRecoveryCanRestoreSavedSessionOnlyWhileRecoveryOwnsGate() {
        val gate = PrivilegeOperationGate()
        val restored = dev.deepal.toolbox.privilege.PrivilegeSession(PrivilegeBackend.SHIZUKU, 7L)
        gate.tryAcquire(PrivilegeOperation.INSTALL)!!.use {
            assertThrows(IllegalStateException::class.java) { gate.restoreSession(it, restored) }
        }
        gate.tryBeginRecovery()!!.use {
            gate.restoreSession(it, restored)
            assertFalse(gate.isCurrent(restored))
            assertThrows(IllegalStateException::class.java) {
                gate.restoreSession(it, restored.copy(generation = 6L))
            }
        }
        assertEquals(restored, gate.session)
        assertTrue(gate.isCurrent(restored))
    }

    @Test fun childLeasesCannotCommitOrRestoreEvenAfterRootCloses() {
        val switching = PrivilegeOperationGate()
        val root = switching.tryBeginSwitch()!!
        val child = switching.tryAcquire(PrivilegeOperation.AUTO_SCALE, root)!!
        assertThrows(IllegalStateException::class.java) { switching.commitBackend(child, PrivilegeBackend.SHIZUKU) }
        root.close()
        assertThrows(IllegalStateException::class.java) { switching.commitBackend(child, PrivilegeBackend.SHIZUKU) }
        child.close()
        val gate = PrivilegeOperationGate()
        gate.tryBeginRecovery()!!.use { recovery ->
            gate.tryAcquire(PrivilegeOperation.AUTO_SCALE, recovery)!!.use { nested ->
                assertThrows(IllegalStateException::class.java) {
                    gate.restoreSession(nested, gate.session.copy(backend = PrivilegeBackend.SHIZUKU, generation = 7))
                }
            }
        }
    }

    @Test fun everyLeaseInContextSeesNewSessionAfterSwitchAndRestore() {
        val gate = PrivilegeOperationGate()
        gate.tryBeginSwitch()!!.use { root ->
            gate.tryAcquire(PrivilegeOperation.AUTO_SCALE, root)!!.use { existingChild ->
                val committed = gate.commitBackend(root, PrivilegeBackend.SHIZUKU)
                assertEquals(committed, root.session)
                assertEquals(committed, existingChild.session)
                gate.tryAcquire(PrivilegeOperation.SHELL, existingChild)!!.use { assertEquals(committed, it.session) }
            }
        }
        gate.tryBeginRecovery()!!.use { root ->
            val restored = gate.session.copy(generation = 7)
            gate.restoreSession(root, restored)
            assertEquals(restored, root.session)
            gate.tryAcquire(PrivilegeOperation.AUTO_SCALE, root)!!.use { assertEquals(restored, it.session) }
        }
    }

    @Test fun sameBackendSwitchAndSameGenerationCrossBackendRestoreAreRejected() {
        val gate = PrivilegeOperationGate()
        gate.tryBeginSwitch()!!.use {
            assertThrows(IllegalStateException::class.java) { gate.commitBackend(it, PrivilegeBackend.LOCAL_ADB) }
            gate.commitBackend(it, PrivilegeBackend.SHIZUKU)
        }
        gate.tryBeginRecovery()!!.use {
            assertThrows(IllegalStateException::class.java) {
                gate.restoreSession(it, gate.session.copy(backend = PrivilegeBackend.LOCAL_ADB))
            }
            assertEquals(PrivilegeBackend.SHIZUKU, gate.session.backend)
        }
    }

    @Test fun concurrentEntrantsCannotCreateTwoOwners() {
        val gate = PrivilegeOperationGate()
        val workers = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val acquired = CountDownLatch(8)
        val release = CountDownLatch(1)
        try {
            val results = (1..8).map {
                workers.submit<Boolean> {
                    check(start.await(5, TimeUnit.SECONDS))
                    val lease = gate.tryAcquire(PrivilegeOperation.INSTALL)
                    acquired.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    lease?.close()
                    lease != null
                }
            }
            start.countDown()
            assertTrue(acquired.await(5, TimeUnit.SECONDS))
            assertNull(gate.tryBeginSwitch())
            release.countDown()
            assertEquals(1, results.count { it.get(5, TimeUnit.SECONDS) })
            assertEquals(PrivilegeOperationState.IDLE, gate.state)
        } finally {
            release.countDown()
            workers.shutdownNow()
        }
    }

    private fun record() = PrivilegeSwitchRecord(
        oldBackend = PrivilegeBackend.SHIZUKU,
        targetBackend = PrivilegeBackend.LOCAL_ADB,
        generation = 1L,
        oldInstanceId = PrivilegeSwitchJournal.instanceId("boot-instance:/data/private/old:pid=999"),
        restoreState = PrivilegeRestoreState.UNKNOWN
    )

    @Test fun switchBarrierSurvivesCrashAndUnknownOldInstanceBlocksAutoScale() {
        val store = MemoryPreferences()
        val record = record()
        assertTrue(PrivilegeSwitchJournal(store.prefs).begin(record))
        val afterRestart = PrivilegeSwitchJournal(store.prefs).read()
        assertEquals(PrivilegeSwitchStatus.PENDING, afterRestart.status)
        assertEquals(record, afterRestart.record)
        assertTrue(afterRestart.blocksAutoScale)
        assertFalse(store.values.toString().contains("/data/private"))
        assertFalse(store.values.toString().contains("pid=999"))
    }

    @Test fun restoreAndExitAreBothRequiredBeforeClearingBarrier() {
        val store = MemoryPreferences()
        val journal = PrivilegeSwitchJournal(store.prefs)
        val record = record()
        assertTrue(journal.begin(record))
        assertFalse(journal.complete(record.generation))
        assertTrue(journal.update(record.copy(exitConfirmed = true)))
        assertFalse(journal.complete(record.generation))
        assertTrue(journal.update(record.copy(restoreState = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)))
        assertFalse(journal.complete(record.generation + 1))
        assertTrue(journal.complete(record.generation))
        assertFalse(PrivilegeSwitchJournal(store.prefs).read().blocksAutoScale)
        assertEquals(1L, journal.generation)
        assertFalse(journal.begin(record))
    }

    @Test fun confirmedRestoreAloneDoesNotMeanProcessHasExited() {
        val journal = PrivilegeSwitchJournal(MemoryPreferences().prefs)
        assertTrue(journal.begin(record().copy(restoreState = PrivilegeRestoreState.CONFIRMED)))
        assertFalse(journal.complete(1L))
        assertTrue(journal.read().blocksAutoScale)
    }

    @Test fun pendingBarrierCannotBeOverwrittenOrRegressedByStaleResults() {
        val journal = PrivilegeSwitchJournal(MemoryPreferences().prefs)
        val record = record()
        assertTrue(journal.begin(record))
        assertFalse(journal.begin(record.copy(generation = 2L)))
        assertFalse(journal.update(record.copy(generation = 2L)))
        assertFalse(journal.update(record.copy(oldInstanceId = null)))
        val restored = record.copy(restoreState = PrivilegeRestoreState.CONFIRMED)
        assertTrue(journal.update(restored))
        assertFalse(journal.update(record))
        assertEquals(restored, journal.read().record)
    }

    @Test fun corruptOrFutureJournalIsNeverTreatedAsNoRecoveryNeeded() {
        listOf("{broken", "{}", "{\"schema\":2}").forEach { raw ->
            val store = MemoryPreferences(mapOf("entry" to raw))
            val journal = PrivilegeSwitchJournal(store.prefs)
            assertEquals(PrivilegeSwitchStatus.CORRUPT, journal.read().status)
            assertTrue(journal.read().blocksAutoScale)
            assertFalse(journal.begin(record()))
            assertFalse(journal.complete(1L))
            assertEquals(raw, store.values["entry"])
        }
    }

    @Test fun corruptGenerationWithoutEntryStillPreservesRecoveryBarrier() {
        listOf<Any>(-1L, "invalid").forEach { generation ->
            val journal = PrivilegeSwitchJournal(MemoryPreferences(mapOf("generation" to generation)).prefs)
            assertEquals(PrivilegeSwitchStatus.CORRUPT, journal.read().status)
            assertTrue(journal.read().blocksAutoScale)
            assertFalse(journal.begin(record()))
        }
    }

    @Test fun journalCommitFailuresAreReportedAndRawIdentitiesRejected() {
        val store = MemoryPreferences().apply { commitSucceeds = false }
        assertFalse(PrivilegeSwitchJournal(store.prefs).begin(record()))
        assertEquals(0, store.applies)
        assertThrows(IllegalArgumentException::class.java) { record().copy(oldInstanceId = "/private/path") }
    }

    @Test fun failedBarrierClearDoesNotOpenGateThroughChangedAndroidMemory() {
        val store = MemoryPreferences()
        val journal = PrivilegeSwitchJournal(store.prefs)
        val record = record().copy(restoreState = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
        assertTrue(journal.begin(record))
        store.commitSucceeds = false
        assertFalse(journal.complete(record.generation))
        assertFalse(store.values.containsKey("entry"))
        val retry = PrivilegeSwitchJournal(store.prefs)
        assertTrue(retry.read().blocksAutoScale)
        store.commitSucceeds = true
        assertTrue(retry.complete(record.generation))
        assertFalse(retry.read().blocksAutoScale)
    }

    @Test fun failedBeginRollsBackBeforeAllowingRetryAndNeverPublishesPendingRecord() {
        val store = MemoryPreferences(mapOf("generation" to 3L))
        store.commitOutcomes.addAll(listOf(false, true))
        val journal = PrivilegeSwitchJournal(store.prefs)
        val next = record().copy(generation = 4)
        assertFalse(journal.begin(next))
        assertEquals(PrivilegeSwitchStatus.CLEAR, journal.read().status)
        assertNull(journal.read().record)
        assertEquals(3L, journal.generation)
        assertEquals(store.diskValues, store.values)
        assertTrue(PrivilegeSwitchJournal(store.prefs).begin(next))
        assertEquals(next, journal.read().record)
    }

    @Test fun failedBeginRollbackIsExplicitAndCanRetryWithoutRestart() {
        val store = MemoryPreferences().apply { commitSucceeds = false }
        val journal = PrivilegeSwitchJournal(store.prefs)
        assertFalse(journal.begin(record()))
        assertNotEquals(PrivilegeSwitchStatus.PENDING, journal.read().status)
        assertNull(journal.read().record)
        assertEquals(0L, journal.generation)
        store.commitSucceeds = true
        assertTrue(PrivilegeSwitchJournal(store.prefs).begin(record()))
    }

    @Test fun failedUpdateKeepsLastPersistedRestoreStateAndCanRetry() {
        val store = MemoryPreferences()
        val journal = PrivilegeSwitchJournal(store.prefs)
        val old = record()
        assertTrue(journal.begin(old))
        val next = old.copy(restoreState = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
        store.commitSucceeds = false
        assertFalse(journal.update(next))
        assertEquals(old, PrivilegeSwitchJournal(store.prefs).read().record)
        assertFalse(journal.complete(old.generation))
        assertEquals(0, store.applies)
        store.commitSucceeds = true
        assertTrue(journal.update(next))
        assertEquals(next, journal.read().record)
        assertTrue(journal.complete(old.generation))
    }

    @Test fun generationReadsSafelyWithoutTreatingCorruptionAsZero() {
        listOf<Any>(-1L, "invalid", 1).forEach { invalid ->
            val journal = PrivilegeSwitchJournal(MemoryPreferences(mapOf("generation" to invalid)).prefs)
            assertNull(journal.generation)
            assertTrue(journal.read().blocksAutoScale)
        }
    }

    @Test fun autoScaleMigrationIgnoresOwnPackageRulesAndLegacyPackage() {
        assertEquals(PrivilegeBackend.LOCAL_ADB, choose(mapOf("shizuku-auto-scale-v1" to mapOf(
            "rulesJson" to """[{"packageName":"dev.deepal.toolbox","scalePercent":150}]""",
            "packageName" to formal
        ))))
    }

    @Test fun shellDirectoryRemainsCompatibleAndRootDirectoryIsIsolatedPerOwner() {
        assertEquals("/data/local/tmp/deepal-autoscale-10123", AutoScaleDirectoryPolicy.path(10123, 2000))
        assertEquals("/data/local/tmp/deepal-autoscale-10123-root", AutoScaleDirectoryPolicy.path(10123, 0))
        assertNotEquals(AutoScaleDirectoryPolicy.path(10123, 0), AutoScaleDirectoryPolicy.path(10124, 0))
        assertEquals(448, AutoScaleDirectoryPolicy.PRIVATE_MODE)
    }

    @Test fun directoryValidationRejectsCrossIdentityAndNonDirectoryWithoutMutation() {
        AutoScaleDirectoryPolicy.validateOwner(2000, 2000, true)
        AutoScaleDirectoryPolicy.validateOwner(0, 0, true)
        assertThrows(java.io.IOException::class.java) { AutoScaleDirectoryPolicy.validateOwner(2000, 0, true) }
        assertThrows(java.io.IOException::class.java) { AutoScaleDirectoryPolicy.validateOwner(0, 2000, true) }
        assertThrows(java.io.IOException::class.java) { AutoScaleDirectoryPolicy.validateOwner(2000, 2000, false) }
        assertThrows(IllegalArgumentException::class.java) { AutoScaleDirectoryPolicy.path(10123, 10123) }
        assertThrows(IllegalArgumentException::class.java) { AutoScaleDirectoryPolicy.path(-1, 2000) }
    }

    @Test fun adbLaunchChecksOwnerAndSymlinksBeforeChangingPermissionsOrWritingOutput() {
        val command = AutoScaleDaemonProtocol.buildLaunchCommand(formal, 10123,
            "$formal.autoscale.daemon", "abcdef12-3456-7890-abcd-ef1234567890", 38)
        val ownerCheck = command.indexOf("stat -c %u")
        assertTrue("launch must check directory owner", ownerCheck >= 0)
        assertTrue("launch must reject symlink directory", command.contains("! -L"))
        assertTrue("owner check must precede chmod", ownerCheck < command.indexOf("chmod 700"))
        assertTrue("owner check must precede output", ownerCheck < command.indexOf("daemon.out"))
        assertTrue("root launch needs isolated output", command.contains("deepal-autoscale-10123-root"))
    }

    @Test fun daemonNeverSignalsPidFromLockFileAndUsesIdentityAwareAttribution() {
        val source = File("src/main/java/dev/deepal/toolbox/autoscale/AutoScaleDaemonMain.kt").readText()
        assertFalse("unverified PID must never be signalled", source.contains("Os.kill("))
        assertFalse("PID file is only written", source.contains("pidTarget.readText"))
        assertFalse("provider identity must be resolved from runtime UID", source.contains("invoke(provider, \"com.android.shell\""))
        assertFalse(source.contains("invoke(builder, \"com.android.shell\""))
    }

    @Test fun daemonLaunchCreatesPrivateDirectoryAndRejectsUnsafeOutputFile() {
        val command = AutoScaleDirectoryPolicy.prepareShellCommand(10123)
        assertTrue(command.contains("mkdir -m 700"))
        assertTrue(command.contains("[ ! -L \"\$autoscale_dir/daemon.out\" ]"))
    }

    private data class CapturedEvent(val stage: String, val result: DiagnosticResult, val detail: String, val error: Throwable?)
    private class Capture {
        val events = mutableListOf<CapturedEvent>()
        val diagnostics = PrivilegeDiagnostics { stage, result, detail, error -> events += CapturedEvent(stage, result, detail, error) }
    }

    @Test fun busyAndInvalidParentDiagnosticsIdentifyBothRequestedAndHoldingOperation() {
        val capture = Capture()
        val gate = PrivilegeOperationGate(diagnostics = capture.diagnostics)
        gate.tryAcquire(PrivilegeOperation.INSTALL)!!.use {
            assertNull(gate.tryBeginSwitch())
            val busy = capture.events.last()
            assertEquals(DiagnosticResult.FAILURE, busy.result)
            assertTrue(busy.detail.contains("requested=BACKEND_SWITCH"))
            assertTrue(busy.detail.contains("holder=INSTALL"))
            assertNull(PrivilegeOperationGate(diagnostics = capture.diagnostics).tryAcquire(PrivilegeOperation.UPDATE, it))
            assertTrue(capture.events.last().detail.contains("reason=invalid_parent"))
        }
    }

    @Test fun corruptAndRejectedJournalEventsKeepErrorTypeWithoutLeakingRawInput() {
        val capture = Capture()
        val sensitive = "{broken /data/private/record password=test-secret-value"
        val journal = PrivilegeSwitchJournal(MemoryPreferences(mapOf("entry" to sensitive)).prefs, capture.diagnostics)
        assertEquals(PrivilegeSwitchStatus.CORRUPT, journal.read().status)
        assertNotNull(capture.events.last().error)
        assertFalse(journal.begin(record()))
        assertTrue(capture.events.last().detail.contains("reason="))
        val format = ToolboxDiagnostics::class.java.getDeclaredMethod("formatEventLine", String::class.java,
            String::class.java, DiagnosticResult::class.java, String::class.java, Throwable::class.java).apply { isAccessible = true }
        capture.events.forEach {
            val rendered = format.invoke(ToolboxDiagnostics, "privilege", it.stage, it.result, it.detail, it.error) as String
            assertFalse(rendered.contains("test-secret-value"))
            assertFalse(rendered.contains("/data/private/record"))
        }
    }

    @Test fun failedJournalWritesCarryThrowableAndPreserveLastPersistedState() {
        val capture = Capture()
        val store = MemoryPreferences()
        val journal = PrivilegeSwitchJournal(store.prefs, capture.diagnostics)
        assertTrue(journal.begin(record()))
        val failure = java.io.IOException("/data/private/record", IllegalStateException("disk"))
        store.commitError = failure
        assertFalse(journal.update(record().copy(restoreState = PrivilegeRestoreState.CONFIRMED)))
        assertEquals(record(), journal.read().record)
        assertTrue(generateSequence(capture.events.last().error) { it.cause }.any { it === failure })
        assertEquals(DiagnosticResult.FAILURE, capture.events.last().result)
        store.commitError = null
        val restored = record().copy(restoreState = PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
        assertTrue(journal.update(restored))
        store.commitError = failure
        assertFalse(journal.complete(1L))
        assertTrue(journal.read().blocksAutoScale)
        assertTrue(generateSequence(capture.events.last().error) { it.cause }.any { it === failure })
    }

    @Test fun migrationDiagnosticsIncludeLegacyInstallAndFailureReasonChain() {
        val capture = Capture()
        val evidence = ToolboxPreferences.capturePrivilegeMigrationEvidence(formal,
            mapOf("deepal_toolbox_update_prefs" to mapOf("install_mode" to "local_adb")))
        val store = MemoryPreferences().apply { commitSucceeds = false }
        assertFalse(ToolboxPreferences.migratePrivilegeBackend(store.prefs, evidence, capture.diagnostics))
        assertTrue(capture.events.last().detail.contains("legacy_local_adb_install=true"))
        assertTrue(capture.events.last().detail.contains("reason=commit_false"))
        val failure = IllegalStateException("no write", java.io.IOException("disk"))
        store.commitError = failure
        assertFalse(ToolboxPreferences.migratePrivilegeBackend(store.prefs, evidence, capture.diagnostics))
        assertSame(failure, capture.events.last().error)
        assertTrue(capture.events.last().detail.contains("reason=exception"))
    }

    @Test fun migrationEntryDefersLockedUserAndContainsReadFailures() {
        val capture = Capture()
        var accessed = false
        assertFalse(ToolboxPreferences.runPrivilegeMigration(false, capture.diagnostics) { accessed = true; true })
        assertFalse(accessed)
        assertTrue(capture.events.last().detail.contains("reason=user_locked"))
        val failure = IllegalStateException("credential storage locked")
        assertFalse(ToolboxPreferences.runPrivilegeMigration(true, capture.diagnostics) { throw failure })
        assertSame(failure, capture.events.last().error)
    }

    @Test fun diagnosticSinkFailureDoesNotChangeGateOrJournalResults() {
        val diagnostics = PrivilegeDiagnostics { _, _, _, _ -> throw IllegalStateException("logging unavailable") }
        val gate = PrivilegeOperationGate(diagnostics = diagnostics)
        gate.tryAcquire(PrivilegeOperation.INSTALL)!!.close()
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
        assertTrue(PrivilegeSwitchJournal(MemoryPreferences().prefs, diagnostics).begin(record()))
    }

    @Test fun providerPackageMatchesRootAndShellUidWithoutImpersonatingOtherPackage() {
        assertEquals("com.android.shell", AutoScaleDaemonProtocol.callingPackageForUid(2000))
        assertNull(AutoScaleDaemonProtocol.callingPackageForUid(0))
        assertThrows(IllegalArgumentException::class.java) { AutoScaleDaemonProtocol.callingPackageForUid(10123) }
    }

    @Test fun heldSingletonLockFailsWithoutReadingOrChangingPidFile() {
        val directory = Files.createTempDirectory("privilege-lock-test").toFile()
        try {
            val pidFile = File(directory, "daemon.pid").apply { writeText("untrusted-pid") }
            RandomAccessFile(File(directory, "daemon.lock"), "rw").use { lockFile ->
                lockFile.channel.lock().use {
                    assertFalse(AutoScaleDaemonMain.acquireSingletonLock(directory, 12345))
                    assertEquals("untrusted-pid", pidFile.readText())
                }
            }
        } finally {
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
        }
    }

    /** Android 接口的内存实现；无需创建 Android Context，也不会访问本机用户配置。 */
    private class MemoryPreferences(initial: Map<String, Any?> = emptyMap()) {
        val values = initial.toMutableMap()
        val diskValues = initial.toMutableMap()
        val commitOutcomes = java.util.ArrayDeque<Boolean>()
        var commits = 0
        var applies = 0
        var commitSucceeds = true
        var commitError: Throwable? = null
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
                    "putString", "putLong", "putInt", "putBoolean" -> { changes[args[0] as String] = args[1]; editor }
                    "remove" -> { removed.add(args[0] as String); editor }
                    "commit" -> {
                        commits++
                        // Android 先更新进程内存，再尝试磁盘提交；false 并不撤销内存。
                        removed.forEach(values::remove)
                        values.putAll(changes)
                        commitError?.let { throw it }
                        val saved = if (commitOutcomes.isEmpty()) commitSucceeds else commitOutcomes.removeFirst()
                        if (saved) { diskValues.clear(); diskValues.putAll(values) }
                        saved
                    }
                    "apply" -> { applies++; error("Writes must use synchronous commit") }
                    else -> error("Unsupported Editor call: $name")
                }
            }
            return editor
        }

        private fun <T> proxy(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T = requireNotNull(type.cast(
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args -> call(method.name, args ?: emptyArray()) }
        ))
    }
}
