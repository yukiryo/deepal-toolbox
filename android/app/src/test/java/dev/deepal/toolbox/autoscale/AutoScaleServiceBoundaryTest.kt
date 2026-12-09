package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.privilege.PrivilegeBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AutoScaleServiceBoundaryTest {
    @Test
    fun firstStateBeforeInitializationKeepsConnectionAndLaterAcceptsReadyState() {
        var now = 1L
        val connection = ConnectionState { now }
        val attempt = connection.begin()
        assertTrue(connection.connected(attempt))
        assertEquals(
            AutoScaleBridgePolicy.StateDisposition.Retry,
            connection.observeSnapshot(attempt, PrivilegeBackend.SHIZUKU, 39,
                AutoScaleUserService.initialSnapshot(PrivilegeBackend.SHIZUKU))
        )
        now += 2_000L
        assertTrue(connection.ready(attempt))
        assertFalse(connection.canAutoRecover())
        assertEquals(
            AutoScaleBridgePolicy.StateDisposition.Accept,
            connection.observeSnapshot(attempt, PrivilegeBackend.SHIZUKU, 39,
                "{\"backend\":\"SHIZUKU\",\"serviceVersion\":39,\"pendingRestore\":false}")
        )
        assertTrue(connection.ready(attempt))
    }

    @Test
    fun rejectedProtocolLeavesConnectedPhaseAndCanReconnectAfterBackoff() {
        var now = 1L
        val connection = ConnectionState { now }
        val old = connection.begin()
        assertTrue(connection.connected(old))
        assertEquals(
            AutoScaleBridgePolicy.StateDisposition.Reject,
            connection.observeSnapshot(old, PrivilegeBackend.LOCAL_ADB, 39,
                "{\"backend\":\"LOCAL_ADB\",\"serviceVersion\":38}")
        )
        assertFalse(connection.ready(old))
        assertFalse(connection.canAutoRecover())
        now += 15_000L
        assertTrue(connection.canAutoRecover())
        val current = connection.begin()
        assertTrue(connection.connected(current))
        // 旧连接的协议错误不得使当前连接失败。
        connection.observeSnapshot(old, PrivilegeBackend.LOCAL_ADB, 39, "{}")
        assertTrue(connection.ready(current))
        assertEquals(
            AutoScaleBridgePolicy.StateDisposition.Accept,
            connection.observeSnapshot(current, PrivilegeBackend.LOCAL_ADB, 39,
                "{\"backend\":\"LOCAL_ADB\",\"serviceVersion\":39}")
        )
    }

    @Test
    fun rejectedRegistrationKeepsProcessUntilActualEngineRestores() {
        val port = RestoringPort()
        val record = TransactionEngine.Record().apply {
            taskId = 7; hash = 17; identity = "fixture"; boot = "boot-fixture"
            original = intArrayOf(0, 0, 0, 0)
            written = intArrayOf(480, 360, 640, 360)
        }
        val engine = TransactionEngine(port, record)
        var exits = 0
        val shutdown = AutoScaleServiceShutdown(restore = engine::restore, exit = { exits++ })
        shutdown.request()
        assertEquals(0, exits)
        assertTrue(engine.pending === record)
        shutdown.retry()
        assertEquals(0, exits)
        port.restoreFails = false
        shutdown.retry()
        assertEquals(1, exits)
        assertEquals(null, engine.pending)
        shutdown.retry()
        assertEquals(1, exits)
    }

    @Test
    fun unknownInitializationNeverCountsAsRestoredAndCanFinishMuchLater() {
        var initialized = false
        var exits = 0
        val shutdown = AutoScaleServiceShutdown(restore = { initialized }, exit = { exits++ })
        shutdown.request()
        repeat(10) { shutdown.retry() }
        assertEquals(0, exits)
        initialized = true
        shutdown.retry()
        assertEquals(1, exits)
    }

    @Test
    fun clientDeathWithNoPendingRecordExitsWithoutWaitingForPendingTick() {
        val engine = TransactionEngine(RestoringPort(), null)
        var exits = 0
        val shutdown = AutoScaleServiceShutdown(restore = engine::restore, exit = { exits++ })
        shutdown.retry()
        assertEquals(0, exits)
        shutdown.request()
        assertEquals(1, exits)
    }

    @Test
    fun confirmationWaitsForSameInstanceAndPersistsClearBeforeReturning() {
        var now = 0L
        var reads = 0
        var pendingPreference = true
        val waiter = AutoScaleRestoreAwaiter(
            backend = PrivilegeBackend.SHIZUKU,
            version = 39,
            current = { true },
            read = {
                reads++
                if (reads == 1) AutoScaleUserService.initialSnapshot(PrivilegeBackend.SHIZUKU)
                else "{\"backend\":\"SHIZUKU\",\"serviceVersion\":39,\"pendingRestore\":false}"
            },
            confirmed = { pendingPreference = false; true },
            now = { now },
            pause = { now += 150L }
        )
        assertTrue(waiter.await(1_000L))
        assertFalse(pendingPreference)
        assertEquals(2, reads)
    }

    @Test
    fun failedPreferenceCommitDoesNotReportRestoreConfirmation() {
        var now = 0L
        var commits = 0
        val waiter = AutoScaleRestoreAwaiter(PrivilegeBackend.SHIZUKU, 39, { true },
            { "{\"backend\":\"SHIZUKU\",\"serviceVersion\":39,\"pendingRestore\":false}" },
            { commits++; false }, { now }, { now += 150L })
        assertFalse(waiter.await(300L))
        assertEquals(1, commits)
    }

    @Test
    fun staleInstanceWrongProtocolAndMissingPendingFlagCannotClearRestore() {
        val snapshots = listOf(
            "{\"backend\":\"LOCAL_ADB\",\"serviceVersion\":39,\"pendingRestore\":false}",
            "{\"backend\":\"SHIZUKU\",\"serviceVersion\":38,\"pendingRestore\":false}",
            "{\"backend\":\"SHIZUKU\",\"serviceVersion\":39}",
            "{broken"
        )
        for (snapshot in snapshots) {
            var now = 0L
            var clears = 0
            val waiter = AutoScaleRestoreAwaiter(PrivilegeBackend.SHIZUKU, 39, { true },
                { snapshot }, { clears++; true }, { now }, { now += 150L })
            assertFalse(snapshot, waiter.await(300L))
            assertEquals(0, clears)
        }
        var sameInstance = true
        var clears = 0
        val stale = AutoScaleRestoreAwaiter(PrivilegeBackend.SHIZUKU, 39, { sameInstance },
            {
                sameInstance = false
                "{\"backend\":\"SHIZUKU\",\"serviceVersion\":39,\"pendingRestore\":false}"
            }, { clears++; true }, { 1L }, { error("stale instance must abort") })
        assertFalse(stale.await(300L))
        assertEquals(0, clears)
    }

    private class RestoringPort : TransactionEngine.Port {
        var restoreFails = true
        private val task = WmProto.Task().apply {
            id = 7; hash = 17; identity = "fixture"
            raw = intArrayOf(480, 360, 640, 360)
        }
        override fun boot() = "boot-fixture"
        override fun save(record: TransactionEngine.Record?) = Unit
        override fun read(taskId: Int) = task
        override fun conflict(record: TransactionEngine.Record, actual: IntArray) = Unit
        override fun apply(task: WmProto.Task, values: IntArray, restoring: Boolean) {
            if (restoreFails) throw IOException("restore unavailable")
            task.raw = values.copyOf()
        }
    }
}
