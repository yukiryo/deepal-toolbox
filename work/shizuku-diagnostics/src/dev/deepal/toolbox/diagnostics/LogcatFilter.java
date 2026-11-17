package dev.deepal.toolbox.diagnostics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LogcatFilter {
    private static final Pattern RECORD = Pattern.compile("^\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d+\\s+(\\d+)\\s+(\\d+)\\s+[VDIWEFAS]\\s+([^:]+): ?(.*)$");
    private static final Pattern OWN = Pattern.compile("(?<![A-Za-z0-9_.])dev\\.deepal\\.toolbox(?=$|[\\s/:$]|\\.(?:autoscale|installer)(?:[.\\s/:$]|$))");
    private static final Pattern TRACE = Pattern.compile("^(?:\\s+at\\s|Caused by:|Suppressed:|\\s*\\.\\.\\. \\d+ more|[A-Za-z_$][\\w.$]*(?:Exception|Error|Throwable)(?::|$))");

    private LogcatFilter() { }

    static String filter(String raw, int limit) {
        Map<String, Block> active = new HashMap<>();
        Set<String> ownStarterPids = new HashSet<>();
        List<Block> blocks = new ArrayList<>();
        for (String line : Utf8.head(raw, 320 * 1024).split("\n")) {
            Matcher record = RECORD.matcher(line);
            if (!record.matches()) continue;
            String pid = record.group(1), tag = record.group(3).trim(), message = record.group(4);
            if (!knownTag(tag)) continue;
            String key = pid + ":" + record.group(2) + ":" + tag;
            boolean own = OWN.matcher(message).find();
            boolean starter = tag.equals("ShizukuServiceStarter") || tag.equals("UserServiceStarter");
            boolean serviceContext = message.contains("starting service ") || message.contains("unable to start service ");
            if (starter && serviceContext) {
                if (own) ownStarterPids.add(pid); else ownStarterPids.remove(pid);
            }
            boolean stack = TRACE.matcher(message).find();
            boolean process = message.startsWith("Process: ");
            Block current = active.get(key);
            boolean rootException = stack && !message.startsWith("Caused by:") && !message.startsWith("Suppressed:") && !message.startsWith("\t") && !message.startsWith(" ");
            boolean continuation = stack && current != null && !(rootException && current.hasTrace);
            if (process && current != null && current.fatalHeader && !current.hasTrace) continuation = true;
            if (!continuation) {
                current = new Block();
                current.own = own || (starter && ownStarterPids.contains(pid));
                current.fatalHeader = message.startsWith("FATAL EXCEPTION");
                active.put(key, current);
                blocks.add(current);
            }
            if (process && !own) { current.own = false; current.foreignProcess = true; }
            if (!current.foreignProcess) current.own |= own;
            current.hasTrace |= stack;
            if (current.text.length() < 24576) current.text.append(line).append('\n');
        }
        StringBuilder selected = new StringBuilder();
        for (int index = blocks.size() - 1; index >= 0; index--) {
            Block block = blocks.get(index);
            if (!block.own) continue;
            String clean = Redactor.clean(block.text.toString());
            if (selected.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length +
                clean.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > limit) continue;
            selected.append(clean);
        }
        return Utf8.head(selected.toString(), Math.max(0, limit));
    }

    private static boolean knownTag(String tag) {
        return tag.equals("ShizukuServiceStarter") || tag.equals("UserServiceStarter") ||
            tag.equals("UserServiceManager") || tag.equals("ShizukuUserServiceManager") || tag.equals("AndroidRuntime");
    }

    private static final class Block {
        final StringBuilder text = new StringBuilder();
        boolean own;
        boolean hasTrace;
        boolean fatalHeader;
        boolean foreignProcess;
    }
}
