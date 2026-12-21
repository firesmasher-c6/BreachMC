package com.firesmasher.breachmc.install;

import com.firesmasher.breachmc.util.Exec;
import com.firesmasher.breachmc.util.Fs;
import com.firesmasher.breachmc.util.Http;
import com.firesmasher.breachmc.util.Log;
import com.firesmasher.breachmc.util.Tar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ========================================================================
 * PythonProvisioner
 * ========================================================================
 *
 * Finds a system Python (3.11 - 3.15) or downloads a standalone
 * CPython from python-build-standalone into libs/python,
 * verifying its SHA-256 checksum.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class PythonProvisioner {
    private static final String META_URL =
            "https://raw.githubusercontent.com/astral-sh/python-build-standalone/latest-release/latest-release.json";

    private PythonProvisioner() {}

    /** A system Python (3.11 - 3.15) that can create virtualenvs, if any. */
    public static Optional<Path> findSystem() {
        for (String c : List.of("python3.13", "python3.12", "python3.14", "python3.11", "python3", "python")) {
            Exec.Result r = Exec.capture(List.of(c, "-c",
                    "import sys,venv,ensurepip;print('%d.%d'%sys.version_info[:2]);print(sys.executable)"), null, null);
            if (r.code() != 0) continue;
            String[] lines = r.out().strip().split("\\R");
            if (lines.length < 2) continue;
            Matcher m = Pattern.compile("^3\\.(\\d+)$").matcher(lines[0].trim());
            if (!m.matches()) continue;
            int minor = Integer.parseInt(m.group(1));
            if (minor < 11 || minor > 15) continue;
            Path exe = Path.of(lines[1].trim());
            if (Files.isExecutable(exe)) {
                Log.ok("System Python " + lines[0].trim() + " found: " + exe);
                return Optional.of(exe);
            }
        }
        Log.info("No usable system Python found.");
        return Optional.empty();
    }

    /** Downloads (once) a standalone CPython build into libs/python. */
    public static Path ensureBundled(Path libs, String minor) throws IOException {
        Path home = libs.resolve("python");
        Path exe = home.resolve("bin").resolve("python3");
        if (Files.isExecutable(exe) && works(exe)) {
            Log.ok("Bundled Python ready: " + home);
            repairBundled(libs);
            return exe;
        }
        Fs.deleteTree(home);

        Log.info("Resolving standalone Python " + minor + " ...");
        String meta = Http.getString(META_URL);
        Matcher pm = Pattern.compile("\"asset_url_prefix\"\\s*:\\s*\"([^\"]+)\"").matcher(meta);
        if (!pm.find()) throw new IOException("Could not read python-build-standalone release metadata");
        String prefix = pm.group(1);

        String sums = Http.getString(prefix + "/SHA256SUMS");
        Pattern p = Pattern.compile("(?m)^([0-9a-f]{64})\\s+\\*?(cpython-" + Pattern.quote(minor)
                + "\\.(\\d+)\\+\\d+-x86_64-unknown-linux-gnu-install_only_stripped\\.tar\\.gz)\\s*$");
        Matcher m = p.matcher(sums);
        String bestFile = null;
        String bestSha = null;
        int bestPatch = -1;
        while (m.find()) {
            int patch = Integer.parseInt(m.group(3));
            if (patch > bestPatch) {
                bestPatch = patch;
                bestFile = m.group(2);
                bestSha = m.group(1);
            }
        }
        if (bestFile == null) throw new IOException("No CPython " + minor + " x86_64 Linux build in latest release");

        Path dl = libs.resolve("downloads");
        Files.createDirectories(dl);
        Path archive = dl.resolve(bestFile);
        String url = prefix + "/" + bestFile.replace("+", "%2B");
        String sha = Http.download(url, archive, "Python " + minor + "." + bestPatch);
        if (!sha.equalsIgnoreCase(bestSha)) {
            Files.deleteIfExists(archive);
            throw new IOException("SHA-256 mismatch for " + bestFile);
        }
        Log.ok("Checksum verified");

        Path tmp = libs.resolve("python.tmp");
        Fs.deleteTree(tmp);
        Log.info("Extracting Python ...");
        Tar.extractTarGz(archive, tmp, 1);
        Files.move(tmp, home);
        Files.deleteIfExists(archive);

        if (!works(exe)) {
            throw new IOException("Bundled Python does not run here. Is libs/ on a noexec mount?");
        }
        repairBundled(libs);
        Log.ok("Bundled Python installed: " + home);
        return exe;
    }

    /**
     * python-build-standalone bakes the build prefix "/install" into sysconfig (LIBDIR etc.).
     * Endstone uses it to locate libpython, so rewrite it to the real location.
     */
    public static void repairBundled(Path libs) {
        Path home = libs.resolve("python");
        Path lib = home.resolve("lib");
        if (!Files.isDirectory(lib)) return;
        Pattern p = Pattern.compile("(?<![\\w./-])/install(?=[/'\"\\s,:}\\]])");
        String repl = Matcher.quoteReplacement(home.toAbsolutePath().toString());
        try (Stream<Path> walk = Files.walk(lib, 3)) {
            List<Path> files = walk.filter(x -> {
                String n = x.getFileName().toString();
                return (n.startsWith("_sysconfigdata") && n.endsWith(".py")) || n.equals("build-details.json");
            }).toList();
            for (Path f : files) {
                String t = Files.readString(f);
                String n = p.matcher(t).replaceAll(repl);
                if (n.equals(t)) continue;
                Files.writeString(f, n);
                Log.ok("Patched " + f.getFileName() + " (/install -> " + home + ")");
                Path cache = f.resolveSibling("__pycache__");
                if (Files.isDirectory(cache)) {
                    try (var ds = Files.newDirectoryStream(cache, "_sysconfigdata*")) {
                        for (Path c : ds) Files.deleteIfExists(c);
                    }
                }
            }
        } catch (IOException e) {
            Log.warn("Could not patch Python sysconfig: " + e.getMessage());
        }
    }

    private static boolean works(Path exe) {
        return Exec.capture(List.of(exe.toString(), "-c", "import venv,ensurepip"), null, null).code() == 0;
    }
}
