package dev.deepal.toolbox.hud

internal object HudDiagnostics {
    fun interface Sink {
        fun onEvent(stage: String?, result: String?, detail: String?)
    }

    @Volatile
    private var sink: Sink? = null

    fun setSink(nextSink: Sink?) {
        sink = nextSink
    }

    fun emit(stage: String?, result: String?, detail: String?) {
        val current = sink ?: return
        try {
            current.onEvent(
                stage ?: "hud",
                result ?: "SUCCESS",
                detail ?: ""
            )
        } catch (_: Throwable) {
        }
    }
}
