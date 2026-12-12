package dev.deepal.toolbox

import dev.deepal.toolbox.installer.*
import dev.deepal.toolbox.privilege.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import dev.deepal.toolbox.ui.LabCoexistence
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream

class SelectedInstallCoordinatorTest {
    private class Port(var status: Int? = 0, var failWrite: Boolean = false, var cancelAfterCommit: Boolean = false) : DirectInstallPort {
        var created = 0
        var abandoned = 0
        var commits = 0
        var closed = 0
        val output = ByteArrayOutputStream()
        override fun preflight() = DirectInstallPreflight.Ready(2000, 0)
        override fun createSession(expectedSize: Long): Int { created++; return 42 }
        override fun abandonSession(sessionId: Int) { abandoned++ }
        override fun openSession(sessionId: Int) = object : DirectInstallSession {
            override fun openWrite(expectedSize: Long): OutputStream {
                if (failWrite) error("write failed")
                return output
            }
            override fun fsync(output: OutputStream) {}
            override suspend fun commitAndAwait(sessionId: Int, timeoutMs: Long, onCommitStarted: () -> Unit): DirectInstallCallback? {
                onCommitStarted(); commits++
                if (cancelAfterCommit) throw CancellationException("cancel")
                return status?.let { DirectInstallCallback(sessionId, it, "system result") }
            }
            override fun close() { closed++ }
        }
    }

    @Test fun successfulInstallStreamsExactBytesAndSubmitsOnce() = runBlocking {
        val port = Port()
        val input = ByteArray(180_000) { (it % 217).toByte() }
        val outcome = DirectInstallCoordinator(port).install(input.size.toLong(), { ByteArrayInputStream(input) })
        assertArrayEquals(input, port.output.toByteArray())
        assertEquals(InstallChannel.SHIZUKU_DIRECT, outcome.channel)
        assertTrue(outcome.confirmedInstalled)
        assertEquals(1, port.created); assertEquals(1, port.commits); assertEquals(0, port.abandoned); assertEquals(1, port.closed)
    }

    @Test fun submittedTimeoutNeverAbandonsOrPermitsAutomaticFallback() = runBlocking {
        val port = Port(status = null)
        val failure = runCatching { DirectInstallCoordinator(port).install(3, { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }) }.exceptionOrNull()
        assertTrue(failure is DirectInstallFailureException)
        assertEquals(DirectInstallFailureKind.TIMEOUT, (failure as DirectInstallFailureException).kind)
        assertFalse(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(failure.kind))
        assertEquals(1, port.commits); assertEquals(0, port.abandoned); assertEquals(1, port.closed)
    }

    @Test fun failureBeforeCommitAbandonsOnlyCreatedSession() = runBlocking {
        val port = Port(failWrite = true)
        val error = runCatching { DirectInstallCoordinator(port).install(3, { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }) }.exceptionOrNull()
        assertEquals(DirectInstallFailureKind.CHANNEL_UNAVAILABLE, (error as DirectInstallFailureException).kind)
        assertEquals(0, port.commits); assertEquals(1, port.abandoned); assertEquals(1, port.closed)
    }

    @Test fun cancellationAfterCommitDoesNotCreateFallbackOrAbandonUnknownSession() = runBlocking {
        val port = Port(cancelAfterCommit = true)
        assertTrue(runCatching { DirectInstallCoordinator(port).install(3, { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }) }.exceptionOrNull() is CancellationException)
        assertEquals(1, port.created); assertEquals(1, port.commits); assertEquals(0, port.abandoned)
    }

    @Test fun pendingUserActionReleasesGateAndRejectsLateSuccess() {
        val gate = PrivilegeOperationGate(diagnostics = PrivilegeDiagnostics { _, _, _, _ -> })
        val root = gate.tryAcquire(PrivilegeOperation.INSTALL)!!
        val pending = gate.tryAcquire(PrivilegeOperation.INSTALL, root)!!
        DirectInstallResultReceiver.register(991, "matching") { pending.close() }
        root.close()
        assertTrue(DirectInstallResultReceiver.dispatch(991, "matching", -1, "pending"))
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
        assertFalse(DirectInstallResultReceiver.dispatch(991, "wrong", 0, "success"))
        assertFalse(DirectInstallResultReceiver.dispatch(991, "matching", 0, "success"))
        gate.tryBeginSwitch()!!.close()
    }

    @Test fun pendingUserActionAbandonsUnfinishedSessionWithoutResubmitting() = runBlocking {
        val port = Port(status = -1)
        val error = runCatching { DirectInstallCoordinator(port).install(3, { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }) }.exceptionOrNull()
        assertEquals(DirectInstallFailureKind.USER_ACTION_REQUIRED, (error as DirectInstallFailureException).kind)
        assertFalse(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(error.kind))
        assertEquals(1, port.created); assertEquals(1, port.commits); assertEquals(1, port.abandoned)
    }

    @Test fun actualWaiterReleasesNestedLeaseOnPendingAndDoesNotRelaunchOnLateSuccess() = runBlocking {
        val gate = PrivilegeOperationGate(diagnostics = PrivilegeDiagnostics { _, _, _, _ -> })
        var commits = 0
        var cancellations = 0
        gate.tryAcquire(PrivilegeOperation.INSTALL)!!.use { root ->
            val child = gate.tryAcquire(PrivilegeOperation.INSTALL, root)!!
            val result = DirectInstallResultReceiver.commitAndAwait(992, "pending", child, 100,
                cancelPending = { cancellations++ }) {
                commits++
                DirectInstallResultReceiver.dispatch(992, "pending", -1, "confirm")
            }
            assertEquals(-1, result!!.status)
        }
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
        assertEquals(1, commits); assertEquals(1, cancellations)
        assertFalse(DirectInstallResultReceiver.handleResult(992, "pending", 0, "late", true,
            { fail("不得消费重开标记"); false }, { false }, { fail("不得重开") }))
    }

    @Test fun actualWaiterTimeoutReleasesGateAndUnregistersWithoutAnotherCommit() = runBlocking {
        val gate = PrivilegeOperationGate(diagnostics = PrivilegeDiagnostics { _, _, _, _ -> })
        var commits = 0
        gate.tryAcquire(PrivilegeOperation.INSTALL)!!.use { root ->
            val child = gate.tryAcquire(PrivilegeOperation.INSTALL, root)!!
            assertNull(DirectInstallResultReceiver.commitAndAwait(993, "timeout", child, 10, {}) { commits++ })
        }
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
        assertEquals(1, commits)
        assertFalse(DirectInstallResultReceiver.dispatch(993, "timeout", 0, "late"))
    }

    @Test fun actualWaiterCancellationReleasesGateAndRejectsWrongAndLateTokens() = runBlocking {
        val gate = PrivilegeOperationGate(diagnostics = PrivilegeDiagnostics { _, _, _, _ -> })
        var commits = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.tryAcquire(PrivilegeOperation.INSTALL)!!.use { root ->
                val child = gate.tryAcquire(PrivilegeOperation.INSTALL, root)!!
                DirectInstallResultReceiver.commitAndAwait(994, "cancel", child, 60_000, {}) { commits++ }
            }
        }
        assertEquals(PrivilegeOperationState.OPERATING, gate.state)
        assertFalse(DirectInstallResultReceiver.dispatch(994, "wrong", 0, "wrong"))
        job.cancel(); job.join()
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
        assertEquals(1, commits)
        assertFalse(DirectInstallResultReceiver.dispatch(994, "cancel", 0, "late"))
    }

    @Test fun coexistenceConfirmationAppliesOnlyToLabWithReleaseInstalled() {
        assertTrue(LabCoexistence.requiresConfirmation("dev.deepal.toolbox.lab", true))
        assertFalse(LabCoexistence.requiresConfirmation("dev.deepal.toolbox.lab", false))
        assertFalse(LabCoexistence.requiresConfirmation("dev.deepal.toolbox", true))
    }

    @Test fun bootWaitFollowsSelectedBackendAndUsesLowFrequencyRetry() {
        assertEquals(60_000L, PrivilegeBootPolicy.waitLimitMs(PrivilegeBackend.LOCAL_ADB))
        assertEquals(300_000L, PrivilegeBootPolicy.waitLimitMs(PrivilegeBackend.SHIZUKU))
        assertEquals(3_000L, PrivilegeBootPolicy.RETRY_MS)
    }
}
