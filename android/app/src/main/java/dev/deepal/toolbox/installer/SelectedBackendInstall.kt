package dev.deepal.toolbox.installer

import dev.deepal.toolbox.adb.LocalAdbUnavailableException
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBackendRouter
import dev.deepal.toolbox.privilege.PrivilegeBusyException
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import kotlinx.coroutines.CancellationException

/** 本机安装共享一个操作生命周期，系统安装界面由调用方明确提供。 */
internal class SelectedBackendInstall(private val gate: PrivilegeOperationGate) {
    suspend fun install(
        operation: PrivilegeOperation = PrivilegeOperation.INSTALL,
        parent: PrivilegeOperationGate.Lease? = null,
        prepare: (PrivilegeOperationGate.Lease) -> Unit = {},
        localAdb: suspend (PrivilegeOperationGate.Lease) -> InstallOutcome,
        shizuku: suspend (PrivilegeOperationGate.Lease) -> InstallOutcome,
        systemInstaller: ((PrivilegeBackend, Throwable) -> InstallOutcome)? = null
    ): Result<InstallOutcome> = try {
        val lease = gate.tryAcquire(operation, parent) ?: throw PrivilegeBusyException()
        lease.use {
            prepare(it)
            val backend = it.session.backend
            val installed = try {
                PrivilegeBackendRouter.routeSuspending(backend, { localAdb(it) }, { shizuku(it) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val safeFallback = when (backend) {
                    PrivilegeBackend.LOCAL_ADB -> error is LocalAdbUnavailableException
                    PrivilegeBackend.SHIZUKU -> error is DirectInstallFailureException &&
                        DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(error.kind)
                }
                if (!safeFallback || systemInstaller == null) throw error
                systemInstaller(backend, error)
            }
            Result.success(installed)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }
}
