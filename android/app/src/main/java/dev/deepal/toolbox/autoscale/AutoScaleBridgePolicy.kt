package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeRestoreState
import org.json.JSONObject

/** 真实桥边界的纯判定，避免异步 Binder 回调把旧身份写入当前状态。 */
internal object AutoScaleBridgePolicy {
    data class ConnectionIdentity(val backend: PrivilegeBackend, val generation: Long, val binderId: String)
    data class RecoveryEvidence(val restoreState: PrivilegeRestoreState, val exitConfirmed: Boolean)
    sealed class StateDisposition { data object Retry : StateDisposition(); data object Accept : StateDisposition(); data object Reject : StateDisposition() }

    fun publishGeneration(expected: ConnectionIdentity, published: ConnectionIdentity): Long =
        if (expected == published) published.generation else 0L

    fun acceptDeath(current: ConnectionIdentity, callback: ConnectionIdentity): Boolean = current == callback

    fun stateDisposition(raw: String, backend: PrivilegeBackend, version: Int): StateDisposition = runCatching {
        val json = JSONObject(raw)
        if (json.optString("backend") != backend.name || json.optInt("serviceVersion", -1) != version) StateDisposition.Reject
        else if (json.optBoolean("initializing", false)) StateDisposition.Retry else StateDisposition.Accept
    }.getOrDefault(StateDisposition.Reject)

    fun shouldPersistStopped(recoveryOnly: Boolean, userEnabled: Boolean): Boolean = !recoveryOnly && !userEnabled

    fun canCompleteRecovery(evidence: RecoveryEvidence, pendingRestoreFlag: Boolean, oldState: AutoScaleOldInstanceState): Boolean =
        evidence.restoreState == PrivilegeRestoreState.CONFIRMED && evidence.exitConfirmed &&
            oldState == AutoScaleOldInstanceState.CONFIRMED_GONE

    fun launchAllowed(recoveryBlocks: Boolean, recordOldBackend: PrivilegeBackend?, sessionBackend: PrivilegeBackend): Boolean =
        !recoveryBlocks || recordOldBackend == sessionBackend
}
