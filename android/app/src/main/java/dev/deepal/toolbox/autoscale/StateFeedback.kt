package dev.deepal.toolbox.autoscale

/** Chooses UI feedback without presenting an old revision's completed failure as a new failure. */
internal class StateFeedback private constructor(val status: String, val error: String) {
    companion object {
        fun select(
            connected: Boolean,
            acknowledged: Boolean,
            runtimeReady: Boolean,
            pendingRestore: Boolean,
            requestedEnabled: Boolean,
            serviceStatus: String,
            serviceError: String,
            localError: String
        ): StateFeedback {
            val awaiting = connected && !acknowledged && runtimeReady
            val unresolvedRestore = pendingRestore && serviceError.isNotEmpty()
            val updating = awaiting && !unresolvedRestore
            val status = if (updating) {
                if (requestedEnabled) "正在应用设置" else "正在停用并恢复"
            } else {
                serviceStatus
            }
            val error = when {
                localError.isNotEmpty() -> localError
                connected && !updating -> serviceError
                else -> ""
            }
            return StateFeedback(status, error)
        }
    }
}
