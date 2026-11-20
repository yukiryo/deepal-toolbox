package dev.deepal.toolbox.hud;

final class HudDiagnostics {
    interface Sink {
        void onEvent(String stage, String result, String detail);
    }

    private static volatile Sink sink;

    private HudDiagnostics() {
    }

    static void setSink(Sink nextSink) {
        sink = nextSink;
    }

    static void emit(String stage, String result, String detail) {
        Sink current = sink;
        if (current == null) return;
        try {
            current.onEvent(
                    stage == null ? "hud" : stage,
                    result == null ? "SUCCESS" : result,
                    detail == null ? "" : detail);
        } catch (Throwable ignored) {
        }
    }
}
