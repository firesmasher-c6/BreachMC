package com.firesmasher.breachmc.util;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ========================================================================
 * Platform
 * ========================================================================
 *
 * Preflight checks for the container: Linux, x86_64, no musl
 * (Alpine), glibc 2.31 or newer, required native libraries,
 * and a writable working folder.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Platform {
    private Platform() {}

    /** Returns false when the environment cannot run Endstone at all. */
    public static boolean preflight(Path base) {
        boolean ok = true;

        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("linux")) {
            Log.error("BreachMC targets Linux containers (found: " + os + ").");
            ok = false;
        }

        String arch = System.getProperty("os.arch", "").toLowerCase();
        if (!arch.equals("amd64") && !arch.equals("x86_64")) {
            Log.error("Endstone only ships x86_64 Linux builds (found: " + arch + ").");
            ok = false;
        }

        if (Files.exists(Path.of("/lib/ld-musl-x86_64.so.1")) || Files.exists(Path.of("/lib64/ld-musl-x86_64.so.1"))) {
            Log.error("musl libc (Alpine) detected. Bedrock Dedicated Server needs glibc.");
            ok = false;
        }

        Exec.Result ldd = Exec.capture(List.of("ldd", "--version"), null, null);
        if (ldd.code() == 0) {
            String first = ldd.out().lines().findFirst().orElse("");
            Matcher m = Pattern.compile("(\\d+)\\.(\\d+)\\s*$").matcher(first.trim());
            if (m.find()) {
                int major = Integer.parseInt(m.group(1));
                int minor = Integer.parseInt(m.group(2));
                if (major == 2 && minor < 31) {
                    Log.error("glibc " + major + "." + minor + " found, Endstone needs 2.31 or newer.");
                    ok = false;
                } else {
                    Log.ok("glibc " + major + "." + minor);
                }
            }
        }

        for (String lib : new String[]{"libstdc++.so.6", "libcurl.so.4"}) {
            if (!hasLib(lib)) {
                Log.warn(lib + " not found. If the server fails to start, ask your host to install it "
                        + "or drop it into libs/native/ (added to LD_LIBRARY_PATH automatically).");
            }
        }

        try {
            Path probe = Files.createTempFile(base, ".breachmc-write-test", ".tmp");
            Files.deleteIfExists(probe);
            Log.ok("Working directory is writable: " + base);
        } catch (IOException e) {
            Log.error("Cannot write to " + base + ": " + e.getMessage());
            ok = false;
        }
        return ok;
    }

    private static boolean hasLib(String soname) {
        List<Path> dirs = new ArrayList<>();
        for (String d : new String[]{"/lib/x86_64-linux-gnu", "/usr/lib/x86_64-linux-gnu", "/lib64",
                "/usr/lib64", "/lib", "/usr/lib", "/usr/local/lib"}) {
            dirs.add(Path.of(d));
        }
        String ld = System.getenv("LD_LIBRARY_PATH");
        if (ld != null) {
            for (String d : ld.split(":")) if (!d.isBlank()) dirs.add(Path.of(d));
        }
        dirs.add(Path.of("libs", "native").toAbsolutePath());
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) continue;
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, soname + "*")) {
                if (ds.iterator().hasNext()) return true;
            } catch (IOException ignored) {
                // try next
            }
        }
        return false;
    }
}
