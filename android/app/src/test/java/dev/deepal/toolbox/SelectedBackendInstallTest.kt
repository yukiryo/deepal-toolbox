package dev.deepal.toolbox

import dev.deepal.toolbox.adb.LocalAdbUnavailableException
import dev.deepal.toolbox.installer.*
import dev.deepal.toolbox.privilege.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SelectedBackendInstallTest {
    private fun gate(backend: PrivilegeBackend) = PrivilegeOperationGate(
        PrivilegeSession(backend, 9), PrivilegeDiagnostics { _, _, _, _ -> })
    private fun outcome(backend: PrivilegeBackend) = InstallOutcome(
        if (backend == PrivilegeBackend.LOCAL_ADB) InstallChannel.LOCAL_ADB else InstallChannel.SHIZUKU_DIRECT, true, "installed")

    @Test fun eachBackendInstallsThroughOnlyItsSelectedPortAndHoldsTheGateUntilReturn() = runBlocking {
        PrivilegeBackend.entries.forEach { backend ->
            val gate = gate(backend)
            val calls = mutableListOf<PrivilegeBackend>()
            suspend fun install(lease: PrivilegeOperationGate.Lease, actual: PrivilegeBackend): InstallOutcome {
                calls += actual
                assertEquals(backend, lease.session.backend)
                assertNull(gate.tryBeginSwitch())
                return outcome(actual)
            }
            val result = SelectedBackendInstall(gate).install(
                localAdb = { install(it, PrivilegeBackend.LOCAL_ADB) },
                shizuku = { install(it, PrivilegeBackend.SHIZUKU) })
            assertEquals(outcome(backend), result.getOrThrow())
            assertEquals(listOf(backend), calls)
            assertEquals(PrivilegeOperationState.IDLE, gate.state)
        }
    }

    @Test fun busyGateReturnsFailureBeforePreparingOrSubmittingTheApk() = runBlocking {
        val gate = gate(PrivilegeBackend.SHIZUKU)
        gate.tryBeginSwitch()!!.use {
            val result = SelectedBackendInstall(gate).install(
                prepare = { fail("busy must not read or stage the package") },
                localAdb = { fail("must not invoke ADB"); outcome(PrivilegeBackend.LOCAL_ADB) },
                shizuku = { fail("must not invoke Shizuku"); outcome(PrivilegeBackend.SHIZUKU) })
            assertTrue(result.exceptionOrNull() is PrivilegeBusyException)
        }
    }

    @Test fun unavailableSelectedBackendCanOnlyOpenExplicitSystemFallback() = runBlocking {
        PrivilegeBackend.entries.forEach { backend ->
            val gate = gate(backend)
            val unavailable = if (backend == PrivilegeBackend.LOCAL_ADB) LocalAdbUnavailableException("offline")
                else DirectInstallFailureException(DirectInstallFailureKind.SHIZUKU_NOT_RUNNING, "offline")
            var fallback = 0
            val result = SelectedBackendInstall(gate).install(
                localAdb = { if (backend != PrivilegeBackend.LOCAL_ADB) fail("cross backend"); throw unavailable },
                shizuku = { if (backend != PrivilegeBackend.SHIZUKU) fail("cross backend"); throw unavailable },
                systemInstaller = { actual, error ->
                    assertEquals(backend, actual)
                    assertTrue(error === unavailable)
                    assertNull(gate.tryBeginSwitch())
                    fallback++
                    InstallOutcome(InstallChannel.SYSTEM_INSTALLER, false, "system", backend)
                })
            assertEquals(InstallChannel.SYSTEM_INSTALLER, result.getOrThrow().channel)
            assertEquals(1, fallback)
            assertEquals(PrivilegeOperationState.IDLE, gate.state)
        }
    }

    @Test fun unknownSubmittedResultPackageRejectionAndUserActionNeverCreateASecondInstall() = runBlocking {
        listOf(DirectInstallFailureKind.TIMEOUT, DirectInstallFailureKind.PACKAGE_REJECTED,
            DirectInstallFailureKind.USER_ACTION_REQUIRED, DirectInstallFailureKind.CANCELLED).forEach { kind ->
            val gate = gate(PrivilegeBackend.SHIZUKU)
            val failure = DirectInstallFailureException(kind, "selected failure")
            val result = SelectedBackendInstall(gate).install(
                localAdb = { fail("must not retry on ADB"); outcome(PrivilegeBackend.LOCAL_ADB) },
                shizuku = { throw failure },
                systemInstaller = { _, _ -> fail("must not resubmit"); outcome(PrivilegeBackend.LOCAL_ADB) })
            assertTrue(result.exceptionOrNull() === failure)
            assertEquals(PrivilegeOperationState.IDLE, gate.state)
        }
    }

    @Test fun nestedMediaInstallAndCancellationReleaseOnlyTheirOwnLeases() = runBlocking {
        val gate = gate(PrivilegeBackend.LOCAL_ADB)
        val media = gate.tryAcquire(PrivilegeOperation.MEDIA_CARD)!!
        val cancel = CancellationException("cancel")
        val error = runCatching {
            SelectedBackendInstall(gate).install(parent = media,
                localAdb = { throw cancel }, shizuku = { fail("cross backend"); outcome(PrivilegeBackend.SHIZUKU) })
        }.exceptionOrNull()
        assertTrue(error === cancel)
        assertNull(gate.tryBeginSwitch())
        media.close()
        assertEquals(PrivilegeOperationState.IDLE, gate.state)
    }
}
