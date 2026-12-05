package dev.deepal.toolbox.adb

internal interface L06ShellAuthorizationPort {
    fun submitVerification(value: CharArray): String
    fun proveShellAuthorization(): Boolean
}

internal object AdbShellProof {
    fun isSuccessful(output: String, expectedMarker: String): Boolean =
        Regex("(?m)^${Regex.escape(expectedMarker)}:0\\r?$").containsMatchIn(output)
}

internal data class AdbShellCommandResult(val marker: String, val output: String)

internal class L06AuthorizationGate(
    private val defaultCandidate: (promptObserved: Boolean) -> CharArray?
) {
    fun <T> authorizeThen(
        promptText: String,
        selectedDevice: Boolean,
        connectedSession: Boolean,
        selectedSessionId: Long,
        currentSessionId: Long,
        port: L06ShellAuthorizationPort,
        previousPromptObserved: Boolean = false,
        suppliedVerification: CharArray? = null,
        afterAuthorization: () -> T
    ): T {
        authorize(
            promptText,
            selectedDevice,
            connectedSession,
            selectedSessionId,
            currentSessionId,
            port,
            previousPromptObserved,
            suppliedVerification
        )
        return afterAuthorization()
    }

    fun authorize(
        promptText: String,
        selectedDevice: Boolean,
        connectedSession: Boolean,
        selectedSessionId: Long,
        currentSessionId: Long,
        port: L06ShellAuthorizationPort,
        previousPromptObserved: Boolean = false,
        suppliedVerification: CharArray? = null
    ) {
        if (!selectedDevice || !connectedSession || selectedSessionId != currentSessionId) {
            suppliedVerification?.fill('\u0000')
            throw IllegalStateException("所选设备连接已失效，未上传 APK。")
        }
        val promptObserved = previousPromptObserved || AdbPasswordPrompt.isPrompt(promptText)
        val manualVerification = suppliedVerification?.takeIf { it.isNotEmpty() }
        val candidate = if (manualVerification != null) manualVerification
            else if (promptObserved) defaultCandidate(true) else null
        try {
            if (promptObserved) {
                if (candidate == null || candidate.isEmpty()) {
                    throw AdbVerificationRequiredException(promptObserved = true)
                }
                val response = port.submitVerification(candidate)
                if (AdbPasswordPrompt.isPrompt(response)) {
                    if (manualVerification == null) throw AdbVerificationRequiredException(promptObserved = true)
                    throw AdbVerificationRejectedException()
                }
            }
            try {
                if (!port.proveShellAuthorization()) throw IllegalStateException("所选设备尚未确认调试权限，未上传 APK。")
            } catch (error: AdbVerificationRequiredException) {
                if (manualVerification == null) throw AdbVerificationRequiredException(promptObserved = true)
                if (promptObserved) throw AdbVerificationRejectedException()
                throw error
            }
        } finally {
            if (candidate !== suppliedVerification) candidate?.fill('\u0000')
            suppliedVerification?.fill('\u0000')
        }
    }
}
