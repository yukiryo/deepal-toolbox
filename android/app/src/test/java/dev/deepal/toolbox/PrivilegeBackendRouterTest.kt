package dev.deepal.toolbox

import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBackendRouter
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeSession
import dev.deepal.toolbox.privilege.PrivilegeDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class PrivilegeBackendRouterTest {
    @Test fun mediaLandscapeAndBootWorkHoldTheSameGateUntilTheNestedShellFinishes() {
        for (backend in PrivilegeBackend.entries) {
            for (operation in listOf(PrivilegeOperation.MEDIA_CARD, PrivilegeOperation.LANDSCAPE, PrivilegeOperation.BOOT_RESTORE)) {
                val gate = PrivilegeOperationGate(PrivilegeSession(backend, 6), PrivilegeDiagnostics { _, _, _, _ -> })
                gate.tryAcquire(operation)!!.use { parent ->
                    fun command(lease: PrivilegeOperationGate.Lease): String {
                        assertEquals(backend, lease.session.backend)
                        assertNull(gate.tryBeginSwitch())
                        assertEquals(operation, gate.activeOperation)
                        return "done"
                    }
                    assertEquals("done", PrivilegeBackendRouter.runSession(gate, parent,
                        localAdb = { assertEquals(PrivilegeBackend.LOCAL_ADB, backend); command(it) },
                        shizuku = { assertEquals(PrivilegeBackend.SHIZUKU, backend); command(it) }))
                    assertNull(gate.tryBeginSwitch())
                }
                gate.tryBeginSwitch()!!.close()
            }
        }
    }

    @Test fun unavailableLocalAdbNeverStartsShizukuAndReleasesTheShellGate() {
        val gate = PrivilegeOperationGate(diagnostics = PrivilegeDiagnostics { _, _, _, _ -> })
        val failure = IllegalStateException("ADB unavailable")
        val result = runCatching {
            PrivilegeBackendRouter.runSession(gate,
                localAdb = { throw failure }, shizuku = { fail("must not fall back to Shizuku") })
        }
        assertEquals(failure, result.exceptionOrNull())
        gate.tryBeginSwitch()!!.close()
    }
    @Test fun selectedBackendRunsAloneAndDoesNotFallbackWhenItFails() {
        var adbCalled = false
        var shizukuCalled = false
        try {
            PrivilegeBackendRouter.route(
                PrivilegeBackend.SHIZUKU,
                localAdb = { adbCalled = true; "adb" },
                shizuku = { shizukuCalled = true; error("Shizuku unavailable") }
            )
            fail("selected backend error should escape to the caller")
        } catch (error: IllegalStateException) {
            assertEquals("Shizuku unavailable", error.message)
        }
        assertFalse(adbCalled)
        assertEquals(true, shizukuCalled)
    }

    @Test fun suspendInstallRouteCallsOnlyTheSelectedInstaller() = runBlocking {
        var adbCalled = false
        var shizukuCalled = false
        val result = PrivilegeBackendRouter.routeSuspending(
            PrivilegeBackend.LOCAL_ADB,
            localAdb = { adbCalled = true; "local" },
            shizuku = { shizukuCalled = true; "shizuku" }
        )
        assertEquals("local", result)
        assertEquals(true, adbCalled)
        assertFalse(shizukuCalled)
    }

    @Test fun sessionUsesLeasedBackendAndHoldsGateForTheWholeStream() {
        val gate = PrivilegeOperationGate(
            PrivilegeSession(PrivilegeBackend.SHIZUKU, 7), PrivilegeDiagnostics { _, _, _, _ -> }
        )
        val output = mutableListOf<String>()
        val result = PrivilegeBackendRouter.runSession(gate,
            localAdb = { fail("Shizuku choice must never start local ADB"); -1 },
            shizuku = { lease ->
                assertEquals(PrivilegeBackend.SHIZUKU, lease.session.backend)
                assertNull(gate.tryBeginSwitch())
                output += "first chunk"
                assertNull(gate.tryBeginSwitch())
                output += "second chunk"
                17
            }
        )
        assertEquals(17, result)
        assertEquals(listOf("first chunk", "second chunk"), output)
        gate.tryBeginSwitch()!!.close()
    }

    @Test fun nestedSessionRetainsParentAndCancellationReleasesOnlyItsOwnLease() {
        val gate = PrivilegeOperationGate(diagnostics = PrivilegeDiagnostics { _, _, _, _ -> })
        val media = gate.tryAcquire(PrivilegeOperation.MEDIA_CARD)!!
        try {
            PrivilegeBackendRouter.runSession(gate, media,
                localAdb = { throw CancellationException("cancel stream") },
                shizuku = { fail("must stay on selected backend") }
            )
            fail("cancellation must propagate")
        } catch (_: CancellationException) {
            assertNull(gate.tryBeginSwitch())
        }
        media.close()
        gate.tryBeginSwitch()!!.close()
    }
}
