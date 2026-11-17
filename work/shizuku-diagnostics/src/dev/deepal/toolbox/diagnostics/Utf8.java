package dev.deepal.toolbox.diagnostics;

import java.nio.charset.StandardCharsets;

final class Utf8 {
    private Utf8() { }

    static String head(String value, int bytes) {
        if (value == null || bytes <= 0) return "";
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        return decode(encoded, Math.min(bytes, encoded.length));
    }

    static String decode(byte[] encoded, int length) {
        int safe = Math.min(length, encoded.length);
        if (safe > 0) {
            int lead = safe - 1;
            while (lead > 0 && (encoded[lead] & 0xc0) == 0x80) lead--;
            int first = encoded[lead] & 0xff;
            int width = first < 0x80 ? 1 : first >= 0xf0 ? 4 : first >= 0xe0 ? 3 : first >= 0xc0 ? 2 : 1;
            if (lead + width > safe) safe = lead;
        }
        return new String(encoded, 0, safe, StandardCharsets.UTF_8);
    }

    static String tail(String value, int bytes) {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        if (encoded.length <= bytes) return value;
        int start = encoded.length - Math.max(0, bytes);
        while (start < encoded.length && (encoded[start] & 0xc0) == 0x80) start++;
        String result = new String(encoded, start, encoded.length - start, StandardCharsets.UTF_8);
        int newline = result.indexOf('\n');
        return newline < 0 ? result : result.substring(newline + 1);
    }
}
