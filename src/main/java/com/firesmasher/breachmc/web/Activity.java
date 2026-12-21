package com.firesmasher.breachmc.web;

import com.firesmasher.breachmc.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ========================================================================
 * Activity
 * ========================================================================
 *
 * Event log shown on the Activity page. Stored as JSON lines in
 * breachmc-activity.jsonl, the last 500 events are kept.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Activity {
    private static final int KEEP = 500;
    private static Path file;
    private static final List<Map<String, Object>> rows = new ArrayList<>();
    private static long seq;

    private Activity() {}

    @SuppressWarnings("unchecked")
    public static synchronized void init(Path base) {
        file = base.resolve("breachmc-activity.jsonl");
        rows.clear();
        try {
            if (Files.isRegularFile(file)) {
                for (String line : Files.readAllLines(file)) {
                    if (line.isBlank()) continue;
                    try {
                        rows.add((Map<String, Object>) Json.parse(line));
                    } catch (IllegalArgumentException ignored) {
                        // skip a damaged line
                    }
                }
                if (rows.size() > KEEP) {
                    rows.subList(0, rows.size() - KEEP).clear();
                    rewrite();
                }
            }
        } catch (IOException ignored) {
            // start with an empty log
        }
        for (Map<String, Object> r : rows) seq = Math.max(seq, ((Number) r.get("id")).longValue());
    }

    public static synchronized void add(String kind, String actor, String ip, String note) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", ++seq);
        r.put("at", System.currentTimeMillis());
        r.put("kind", kind);
        r.put("actor", actor);
        r.put("ip", ip);
        r.put("note", note == null ? "" : (note.length() > 300 ? note.substring(0, 300) + "…" : note));
        rows.add(r);
        try {
            if (file != null) {
                Files.writeString(file, Json.write(r, false) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                if (rows.size() > KEEP + 100) {
                    rows.subList(0, rows.size() - KEEP).clear();
                    rewrite();
                }
            }
        } catch (IOException ignored) {
            // activity is best effort
        }
    }

    public static void system(String kind, String note) { add(kind, null, null, note); }

    public static synchronized List<Map<String, Object>> list(int limit) {
        int n = Math.min(Math.max(limit, 1), KEEP);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = rows.size() - 1; i >= 0 && out.size() < n; i--) out.add(rows.get(i));
        return out;
    }

    private static void rewrite() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> r : rows) sb.append(Json.write(r, false)).append('\n');
        Files.writeString(file, sb.toString());
    }
}
