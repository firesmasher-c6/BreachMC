package com.firesmasher.breachmc.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * ========================================================================
 * SysInfo
 * ========================================================================
 *
 * Prints a short system summary at startup: CPU, cores, memory
 * and container limits (cgroup aware).
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class SysInfo {
    private SysInfo() {}

    public static void print() {
        Log.info("CPU model:  " + cpuModel());
        Log.info("CPU arch:   " + System.getProperty("os.arch", "?"));
        Log.info("CPU cores:  " + cores());
        long total = memLimit();
        long used = memUsed();
        Log.info("RAM:        " + (total > 0 ? fmt(total) : "unknown")
                + (used > 0 ? " (" + fmt(used) + " used)" : "")
                + (inContainer() ? "  [container limit]" : ""));
    }

    private static boolean inContainer() {
        return Files.exists(Path.of("/.dockerenv")) || Files.exists(Path.of("/run/.containerenv"))
                || cgroupMemLimit() > 0;
    }

    private static String cpuModel() {
        for (String f : new String[]{"model name", "Hardware", "Processor", "cpu model"}) {
            for (String l : read("/proc/cpuinfo")) {
                int i = l.indexOf(':');
                if (i > 0 && l.substring(0, i).trim().equalsIgnoreCase(f)) {
                    String v = l.substring(i + 1).trim();
                    if (!v.isEmpty()) return v;
                }
            }
        }
        return "unknown";
    }

    private static String cores() {
        int host = Runtime.getRuntime().availableProcessors();
        double q = cgroupCpuLimit();
        if (q > 0) {
            String s = q == Math.floor(q) ? String.valueOf((long) q) : String.format(Locale.ROOT, "%.2f", q);
            return s + " (container limit)";
        }
        return String.valueOf(host);
    }

    private static double cgroupCpuLimit() {
        List<String> v2 = read("/sys/fs/cgroup/cpu.max");
        if (!v2.isEmpty()) {
            String[] p = v2.get(0).trim().split("\\s+");
            if (p.length == 2 && !p[0].equals("max")) {
                try { return Double.parseDouble(p[0]) / Double.parseDouble(p[1]); } catch (NumberFormatException ignored) { }
            }
            return -1;
        }
        long quota = num(first("/sys/fs/cgroup/cpu/cpu.cfs_quota_us"));
        long period = num(first("/sys/fs/cgroup/cpu/cpu.cfs_period_us"));
        return quota > 0 && period > 0 ? (double) quota / period : -1;
    }

    private static long cgroupMemLimit() {
        long v = num(first("/sys/fs/cgroup/memory.max"));
        if (v <= 0) v = num(first("/sys/fs/cgroup/memory/memory.limit_in_bytes"));
        return v > 0 && v < (1L << 52) ? v : -1;
    }

    private static long memLimit() {
        long c = cgroupMemLimit();
        long host = hostMem();
        if (c > 0) return host > 0 ? Math.min(c, host) : c;
        return host;
    }

    private static long hostMem() {
        for (String l : read("/proc/meminfo")) {
            if (l.startsWith("MemTotal:")) return num(l.replaceAll("[^0-9]", "")) * 1024;
        }
        return -1;
    }

    private static long memUsed() {
        long v = num(first("/sys/fs/cgroup/memory.current"));
        if (v <= 0) v = num(first("/sys/fs/cgroup/memory/memory.usage_in_bytes"));
        return v;
    }

    private static String fmt(long b) {
        double g = b / (1024.0 * 1024 * 1024);
        return g >= 1 ? String.format(Locale.ROOT, "%.2f GiB", g) : String.format(Locale.ROOT, "%d MiB", b / (1024 * 1024));
    }

    private static String first(String p) {
        List<String> l = read(p);
        return l.isEmpty() ? "" : l.get(0).trim();
    }

    private static long num(String s) {
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return -1; }
    }

    private static List<String> read(String p) {
        try { return Files.readAllLines(Path.of(p)); } catch (IOException | RuntimeException e) { return List.of(); }
    }
}
