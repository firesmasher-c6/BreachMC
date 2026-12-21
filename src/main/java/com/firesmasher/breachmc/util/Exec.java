package com.firesmasher.breachmc.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * ========================================================================
 * Exec
 * ========================================================================
 *
 * Runs external commands. capture() collects output and never
 * throws, inherit() streams output live to the console.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Exec {
    private Exec() {}

    public record Result(int code, String out) {}

    /** Runs a command, captures merged stdout/stderr. Never throws. */
    public static Result capture(List<String> cmd, Path dir, Map<String, String> env) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
            if (dir != null) pb.directory(dir.toFile());
            if (env != null) pb.environment().putAll(env);
            Process p = pb.start();
            p.getOutputStream().close();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new Result(p.waitFor(), out);
        } catch (IOException e) {
            return new Result(-1, String.valueOf(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, "interrupted");
        }
    }

    /** Runs a command with output shown live. */
    public static int inherit(List<String> cmd, Path dir, Map<String, String> env) throws IOException {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).inheritIO();
            if (dir != null) pb.directory(dir.toFile());
            if (env != null) pb.environment().putAll(env);
            return pb.start().waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }
}
