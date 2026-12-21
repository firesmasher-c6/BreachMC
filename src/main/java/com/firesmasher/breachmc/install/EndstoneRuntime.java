package com.firesmasher.breachmc.install;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * ========================================================================
 * EndstoneRuntime
 * ========================================================================
 *
 * Everything needed to start Endstone: base folder, venv,
 * server folder name and the process environment.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public record EndstoneRuntime(Path base, Path venv, String serverDir, Map<String, String> env) {

    public Path python() {
        return venv.resolve("bin").resolve("python");
    }

    public Path serverPath() {
        return base.resolve(serverDir);
    }

    public List<String> command() {
        List<String> c = new ArrayList<>();
        Path launcher = venv.resolve("bin").resolve("endstone");
        if (Files.isExecutable(launcher)) {
            c.add(launcher.toString());
        } else {
            c.add(python().toString());
            c.add("-m");
            c.add("endstone");
        }
        c.add("-s");
        c.add(serverDir);
        c.add("-y");
        return c;
    }
}
