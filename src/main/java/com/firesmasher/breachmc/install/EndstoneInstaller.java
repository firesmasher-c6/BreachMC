package com.firesmasher.breachmc.install;

import com.firesmasher.breachmc.Options;
import com.firesmasher.breachmc.util.Exec;
import com.firesmasher.breachmc.util.Fs;
import com.firesmasher.breachmc.util.Log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ========================================================================
 * EndstoneInstaller
 * ========================================================================
 *
 * Installs Endstone from PyPI into libs/venv. Prefers a system
 * Python, falls back to the bundled one, and handles updates,
 * version pinning and full reinstalls.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class EndstoneInstaller {
    private EndstoneInstaller() {}

    public static Optional<EndstoneRuntime> ensure(Path base, Path libs, Options o, Map<String, String> env) {
        Path venv = libs.resolve("venv");
        EndstoneRuntime rt = new EndstoneRuntime(base, venv, o.serverDir, env);
        try {
            if (o.reinstall) {
                Log.info("Removing libs/venv ...");
                Fs.deleteTree(venv);
            }

            PythonProvisioner.repairBundled(libs);
            Optional<String> current = installedVersion(rt);
            if (current.isPresent()) {
                Log.ok("Endstone " + current.get() + " installed");
                if (o.update || o.endstoneVersion != null) {
                    Log.info(o.endstoneVersion != null ? "Applying pinned version ..." : "Checking for updates ...");
                    if (pip(rt, o, true) != 0) Log.warn("pip upgrade failed, keeping the installed version.");
                    installedVersion(rt).ifPresent(v -> Log.ok("Endstone " + v));
                }
                return Optional.of(withLibs(rt, false));
            }

            Fs.deleteTree(venv);
            List<String> order = new ArrayList<>();
            if (!o.bundledPython) order.add("system");
            order.add("bundled");

            for (String source : order) {
                try {
                    Path py;
                    if (source.equals("system")) {
                        Optional<Path> sys = PythonProvisioner.findSystem();
                        if (sys.isEmpty()) continue;
                        py = sys.get();
                    } else {
                        py = PythonProvisioner.ensureBundled(libs, o.pythonVersion);
                    }

                    Log.info("Creating virtualenv (" + source + " Python) ...");
                    Fs.deleteTree(venv);
                    int c = Exec.inherit(List.of(py.toString(), "-m", "venv", "--clear", venv.toString()), base, env);
                    if (c != 0) throw new IOException("venv creation failed (exit " + c + ")");

                    Log.info("Installing Endstone from PyPI ...");
                    if (pip(rt, o, false) != 0) throw new IOException("pip install failed");

                    Optional<String> v = installedVersion(rt);
                    if (v.isPresent()) {
                        Log.ok("Endstone " + v.get() + " installed");
                        return Optional.of(withLibs(rt, true));
                    }
                    throw new IOException("Endstone not importable after install");
                } catch (IOException e) {
                    Log.warn(source + " Python path failed: " + e.getMessage());
                }
            }
            Log.error("Could not install Endstone. Check outbound access to pypi.org, files.pythonhosted.org and github.com.");
            return Optional.empty();
        } catch (IOException e) {
            Log.error("Install failed: " + e.getMessage());
            return Optional.empty();
        }
    }

    private static EndstoneRuntime withLibs(EndstoneRuntime rt, boolean strict) throws IOException {
        List<Path> dirs = Sandbox.pythonLibDirs(rt.python(), rt.env());
        if (dirs.isEmpty()) {
            if (strict) throw new IOException("this Python has no shared libpython (required by Endstone)");
            Log.warn("No shared libpython found for the venv Python; the server may fail to start. "
                    + "Set reinstall=true once, or bundled-python=true.");
            return rt;
        }
        Log.ok("libpython: " + dirs.get(0));
        return new EndstoneRuntime(rt.base(), rt.venv(), rt.serverDir(), Sandbox.withLibs(rt.env(), dirs));
    }

    private static int pip(EndstoneRuntime rt, Options o, boolean upgrade) throws IOException {
        List<String> cmd = new ArrayList<>(List.of(rt.python().toString(), "-m", "pip", "install",
                "--progress-bar", "off"));
        if (upgrade) cmd.add("--upgrade");
        cmd.add(o.endstoneVersion == null ? "endstone" : "endstone==" + o.endstoneVersion);
        return Exec.inherit(cmd, rt.base(), rt.env());
    }

    public static Optional<String> installedVersion(EndstoneRuntime rt) {
        if (!java.nio.file.Files.isExecutable(rt.python())) return Optional.empty();
        Exec.Result r = Exec.capture(List.of(rt.python().toString(), "-m", "pip", "show", "endstone"),
                rt.base(), rt.env());
        if (r.code() != 0) return Optional.empty();
        Matcher m = Pattern.compile("(?m)^Version:\\s*(\\S+)").matcher(r.out());
        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }
}
