package dev.deepal.apk.dpi.v1;

import java.io.BufferedReader;
import java.io.IOException;

/** Immutable page sizing settings, shared by storage, lifecycle and the draft UI. */
final class DpiSettings {
    private static final String MAGIC = "deepal-dpi-v1";
    final int dpi;
    final int scalePercent;

    DpiSettings(int dpi, int scalePercent) {
        if (dpi != 0 && (dpi < 80 || dpi > 1280)) throw new IllegalArgumentException("DPI");
        if (scalePercent < 100 || scalePercent > 200) throw new IllegalArgumentException("Page scale");
        this.dpi = dpi;
        this.scalePercent = scalePercent;
    }

    int effectiveDensity(int systemDensity) {
        // Always multiply the saved baseline, never an already overridden Resources density.
        return Math.round((dpi == 0 ? systemDensity : dpi) * scalePercent / 100f);
    }

    boolean followsSystem() { return dpi == 0 && scalePercent == 100; }

    int desiredDensity(int systemDensity, int contextDensity, boolean hasAppliedOverride) {
        // A fresh unscaled system mode deliberately respects the app's own Context setup.
        return followsSystem() && !hasAppliedOverride ? contextDensity : effectiveDensity(systemDensity);
    }

    String encode() { return MAGIC + "\n" + dpi + "\n" + scalePercent + "\n"; }

    static DpiSettings read(BufferedReader reader) throws IOException {
        if (!MAGIC.equals(reader.readLine())) throw new IOException("Unknown settings format");
        int dpi = Integer.parseInt(reader.readLine());
        String percent = reader.readLine();
        // Previously released components stored only the first two lines.
        return new DpiSettings(dpi, percent == null ? 100 : Integer.parseInt(percent));
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof DpiSettings)) return false;
        DpiSettings value = (DpiSettings) other;
        return dpi == value.dpi && scalePercent == value.scalePercent;
    }

    @Override public int hashCode() { return dpi * 31 + scalePercent; }
}
