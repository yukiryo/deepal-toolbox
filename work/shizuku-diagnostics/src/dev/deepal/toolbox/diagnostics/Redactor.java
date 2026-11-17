package dev.deepal.toolbox.diagnostics;

import java.util.regex.Pattern;

final class Redactor {
    private static final Pattern PEM = Pattern.compile("(?s)-----BEGIN [^\\r\\n-]*(?:KEY|CERTIFICATE)[^\\r\\n-]*-----.*?(?:-----END [^\\r\\n-]+-----|$)");
    private static final Pattern AUTH_SCHEME = Pattern.compile("(?i)\\b(?:Bearer|Basic)\\s+[^\\s,;\\\"'<>]+");
    private static final Pattern TOKEN_ARGUMENT = Pattern.compile("(?i)(--token\\s+)(?:\\\"(?:\\\\.|[^\\\"\\\\])*\\\"|'(?:\\\\.|[^'\\\\])*'|[^\\s,;]+)");
    private static final Pattern SECRETS = Pattern.compile("(?i)(\\b(?:password|passwd|pwd|passphrase|token|access[_-]?token|refresh[_-]?token|secret|api[_-]?key|authorization|adbkey|keystore|storepass|keypass|apk[_ -]?(?:content|bytes|payload))[\\\"']?\\s*[:=]\\s*)(?:\\\"(?:\\\\.|[^\\\"\\\\])*\\\"|'(?:\\\\.|[^'\\\\])*'|[^\\s,;]+)");
    private static final Pattern URI = Pattern.compile("\\b[a-zA-Z][a-zA-Z0-9+.-]{1,20}://[^\\s\\]\\\"'<>]+");
    private static final Pattern WINDOWS_PATH = Pattern.compile("(?i)(?<![\\w])[a-z]:[\\\\/][^\\s\\]\\\"'<>]*");
    private static final Pattern PRIVATE_PATH = Pattern.compile("(?i)(?<![\\w])(?:[a-z]:[\\\\/]|/)[^\\r\\n\\\"'<>]*");
    private static final Pattern UNIX_PATH = Pattern.compile("(?<![\\w])/(?:[^\\s\\]\\\"'<>]*)");
    private static final Pattern LONG_KEY = Pattern.compile("(?<![A-Za-z0-9+/=_-])[A-Za-z0-9+/=_-]{96,}(?![A-Za-z0-9+/=_-])");
    private static final Pattern APK_XML = Pattern.compile("(?is)<(?:\\?xml|manifest\\b).*?(?:</manifest>|$)");

    private Redactor() { }

    static String clean(String value) {
        if (value == null) return "";
        String clean = value.length() > 32768 ? value.substring(0, 32768) : value;
        clean = clean.replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", "?");
        clean = PEM.matcher(clean).replaceAll("[KEY REDACTED]");
        clean = AUTH_SCHEME.matcher(clean).replaceAll("[AUTH REDACTED]");
        clean = URI.matcher(clean).replaceAll("[URI REDACTED]");
        clean = PRIVATE_PATH.matcher(clean).replaceAll("[PRIVATE PATH REDACTED]");
        clean = WINDOWS_PATH.matcher(clean).replaceAll("[PATH REDACTED]");
        clean = UNIX_PATH.matcher(clean).replaceAll("[PATH REDACTED]");
        clean = TOKEN_ARGUMENT.matcher(clean).replaceAll("$1[REDACTED]");
        clean = SECRETS.matcher(clean).replaceAll("$1[REDACTED]");
        clean = LONG_KEY.matcher(clean).replaceAll("[KEY OR CONTENT REDACTED]");
        return APK_XML.matcher(clean).replaceAll("[APK CONTENT REDACTED]");
    }
}
