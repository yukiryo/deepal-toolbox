package dev.deepal.toolbox.diagnostics;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** App-private, bounded recent events. No APK contents or raw logcat are persisted. */
final class EventStore {
    private static final int FILE_BYTES = 128 * 1024;
    private static final int ENTRY_BYTES = 4 * 1024;
    private final File directory;
    private final File current;
    private final File previous;

    EventStore(File root) {
        directory = root;
        current = new File(root, "events-current.log");
        previous = new File(root, "events-previous.log");
    }

    synchronized void append(String component, String event, String detail) {
        try {
            if (!directory.isDirectory() && !directory.mkdirs()) return;
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            String body = format.format(new Date()) + " " + label(component) + " " + label(event) + " " +
                Redactor.clean(detail == null ? "" : detail).replace("\r", "").replace("\n", " | ");
            String entry = Utf8.head(body, ENTRY_BYTES - 32) + (body.getBytes(StandardCharsets.UTF_8).length >= ENTRY_BYTES - 32 ? " [truncated]" : "") + "\n";
            byte[] encoded = entry.getBytes(StandardCharsets.UTF_8);
            if (current.length() + encoded.length > FILE_BYTES) {
                if (previous.exists() && !previous.delete()) return;
                if (current.exists() && !current.renameTo(previous)) return;
            }
            try (FileOutputStream output = new FileOutputStream(current, true)) {
                output.write(encoded);
            }
        } catch (Throwable ignored) {
            // Diagnostics must never change the caller's success or failure behavior.
        }
    }

    synchronized String readRecent(int limit) {
        StringBuilder text = new StringBuilder();
        for (File file : new File[]{previous, current}) {
            if (!file.isFile()) continue;
            try (FileInputStream input = new FileInputStream(file)) {
                byte[] bytes = new byte[(int) Math.min(FILE_BYTES, file.length())];
                int count = 0;
                while (count < bytes.length) {
                    int read = input.read(bytes, count, bytes.length - count);
                    if (read < 0) break;
                    count += read;
                }
                text.append(Utf8.decode(bytes, count));
            } catch (IOException failure) {
                text.append("[local event file unreadable: ").append(failure.getClass().getSimpleName()).append("]\n");
            }
        }
        return Utf8.tail(text.toString(), Math.max(0, limit));
    }

    private static String label(String value) {
        return Utf8.head(Redactor.clean(value == null ? "unknown" : value).replaceAll("[\\r\\n\\t ]+", "_"), 96);
    }
}
