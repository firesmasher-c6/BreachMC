package com.firesmasher.breachmc.server;

import com.firesmasher.breachmc.util.Log;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ========================================================================
 * ServerProps
 * ========================================================================
 *
 * Writes the server.<name> overrides from breachmc.properties (and
 * BREACHMC_PROP_<NAME> variables) into server.properties.
 * Every other line and comment in the file is kept as it is.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class ServerProps {
    private ServerProps() {}

    public static void apply(Path file, Map<String, String> overrides) throws IOException {
        if (overrides.isEmpty()) return;
        if (!Files.isRegularFile(file)) {
            Log.warn(file.getFileName() + " does not exist yet, overrides will apply on the next start.");
            return;
        }
        List<String> out = new ArrayList<>();
        Set<String> done = new HashSet<>();
        boolean changed = false;
        for (String line : Files.readAllLines(file)) {
            String t = line.strip();
            int eq = t.indexOf('=');
            if (t.isEmpty() || t.startsWith("#") || eq <= 0) {
                out.add(line);
                continue;
            }
            String key = t.substring(0, eq).strip();
            String want = overrides.get(key);
            if (want == null) {
                out.add(line);
                continue;
            }
            done.add(key);
            String have = t.substring(eq + 1).strip();
            if (have.equals(want)) {
                out.add(line);
            } else {
                out.add(key + "=" + want);
                Log.info("server.properties: " + key + " = " + want);
                changed = true;
            }
        }
        for (Map.Entry<String, String> e : overrides.entrySet()) {
            if (done.contains(e.getKey())) continue;
            out.add(e.getKey() + "=" + e.getValue());
            Log.info("server.properties: " + e.getKey() + " = " + e.getValue() + " (added)");
            changed = true;
        }
        if (changed) Files.write(file, out);
    }
}
