package com.firesmasher.breachmc.install;

import com.firesmasher.breachmc.util.Exec;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * ========================================================================
 * Sandbox
 * ========================================================================
 *
 * Environment that keeps everything (home, caches, temp) inside
 * libs/ so BreachMC works in rootless containers. Also finds
 * libpython and sets LD_LIBRARY_PATH.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Sandbox {
    private Sandbox() {}

    public static Map<String, String> env(Path libs) throws IOException {
        Path home = libs.resolve("home");
        Path tmp = libs.resolve("tmp");
        Path cache = libs.resolve("cache");
        Files.createDirectories(home);
        Files.createDirectories(tmp);
        Files.createDirectories(cache.resolve("pip"));

        Map<String, String> e = new HashMap<>();
        e.put("HOME", home.toString());
        e.put("TMPDIR", tmp.toString());
        e.put("XDG_CACHE_HOME", cache.toString());
        e.put("PIP_CACHE_DIR", cache.resolve("pip").toString());
        e.put("PIP_DISABLE_PIP_VERSION_CHECK", "1");
        e.put("PIP_NO_INPUT", "1");
        e.put("PYTHONUNBUFFERED", "1");
        e.put("PYTHONNOUSERSITE", "1");

        Path nativeDir = libs.resolve("native");
        if (Files.isDirectory(nativeDir)) {
            String existing = System.getenv("LD_LIBRARY_PATH");
            e.put("LD_LIBRARY_PATH", nativeDir + (existing == null || existing.isBlank() ? "" : ":" + existing));
        }
        return e;
    }

    /** Directories holding libpython3*.so for this interpreter (bedrock_server links against it). */
    public static List<Path> pythonLibDirs(Path python, Map<String, String> env) {
        Exec.Result r = Exec.capture(List.of(python.toString(), "-c",
                "import sys,sysconfig;print(sys.base_prefix+'/lib');print(sysconfig.get_config_var('LIBDIR') or '')"),
                null, env);
        Set<Path> found = new LinkedHashSet<>();
        if (r.code() != 0) return new ArrayList<>();
        for (String line : r.out().strip().split("\\R")) {
            if (line.isBlank()) continue;
            Path d = Path.of(line.trim());
            if (!Files.isDirectory(d)) continue;
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(d, "libpython3*.so*")) {
                if (ds.iterator().hasNext()) found.add(d);
            } catch (IOException ignored) {
                // skip
            }
        }
        return new ArrayList<>(found);
    }

    public static Map<String, String> withLibs(Map<String, String> env, List<Path> dirs) {
        Map<String, String> e = new HashMap<>(env);
        StringBuilder sb = new StringBuilder();
        for (Path d : dirs) sb.append(d).append(':');
        String existing = e.get("LD_LIBRARY_PATH");
        if (existing == null) existing = System.getenv("LD_LIBRARY_PATH");
        if (existing != null && !existing.isBlank()) sb.append(existing);
        else if (sb.length() > 0) sb.setLength(sb.length() - 1);
        e.put("LD_LIBRARY_PATH", sb.toString());
        return e;
    }
}
