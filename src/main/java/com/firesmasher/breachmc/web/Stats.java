package com.firesmasher.breachmc.web;

import com.firesmasher.breachmc.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * ========================================================================
 * Stats
 * ========================================================================
 *
 * Resource sampling every two seconds, in three scopes:
 *  - BreachMC: the BreachMC JVM plus the Endstone/Bedrock process tree
 *  - Container: the cgroup this container runs in (usage and limits)
 *  - Host: the machine outside the container (/proc/stat, /proc/meminfo)
 * Keeps the last 150 samples so the Resources graphs are filled
 * as soon as the page opens. Also reports static specs.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Stats {
    private static final int KEEP = 150;
    private static final ArrayDeque<Map<String, Object>> HISTORY = new ArrayDeque<>();
    private static final AtomicLong diskServer = new AtomicLong(-1);
    private static volatile Path serverDir;
    private static Map<String, Object> specs;

    private Stats() {}

    public static void start(Path base, String serverDirName) {
        serverDir = base.resolve(serverDirName);
        specs = buildSpecs(base);
        Thread t = new Thread(Stats::loop, "web-stats");
        t.setDaemon(true);
        t.start();
        Thread d = new Thread(Stats::diskLoop, "web-disk");
        d.setDaemon(true);
        d.start();
    }

    public static synchronized Map<String, Object> resources() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("specs", specs);
        m.put("history", new ArrayList<>(HISTORY));
        return m;
    }

    // ---- sampling ----

    private static void loop() {
        long lastSrv = -1, lastJvm = -1, lastCt = -1, lastAt = 0;
        long[] lastHost = null;
        long[] lastNet = null;
        while (true) {
            try {
                Thread.sleep(2000);
                Hub hub = Hub.get();
                long now = System.nanoTime();
                double dt = lastAt == 0 ? 0 : (now - lastAt) / 1e9;

                // BreachMC: server tree
                long srvTicks = 0, srvRss = 0;
                Process p = hub.process();
                boolean up = p != null && p.isAlive();
                if (up) {
                    for (ProcessHandle h : (Iterable<ProcessHandle>) Stream.concat(Stream.of(p.toHandle()), p.descendants())::iterator) {
                        long[] v = readProc(h.pid());
                        srvTicks += v[0];
                        srvRss += v[1];
                    }
                }
                // BreachMC: its own JVM
                long[] jv = readProc(ProcessHandle.current().pid());

                double srvCpu = dt > 0 && lastSrv >= 0 && up ? (srvTicks - lastSrv) / 100.0 / dt * 100 : 0;
                double jvmCpu = dt > 0 && lastJvm >= 0 ? (jv[0] - lastJvm) / 100.0 / dt * 100 : 0;
                lastSrv = up ? srvTicks : -1;
                lastJvm = jv[0];

                // Container (cgroup)
                long ctMem = cg("memory.current", "memory/memory.usage_in_bytes");
                long ctLim = cg("memory.max", "memory/memory.limit_in_bytes");
                if (ctMem <= 0) ctMem = srvRss + jv[1];
                if (ctLim <= 0 || ctLim > (1L << 50)) ctLim = 0;
                long ctUsec = cgCpuUsec();
                double ctCpu = dt > 0 && lastCt >= 0 && ctUsec >= 0 ? (ctUsec - lastCt) / 1e6 / dt * 100 : srvCpu + jvmCpu;
                lastCt = ctUsec;

                // Host (outside the container)
                long[] host = hostCpu();
                double hostCpuPct = 0;
                if (host != null && lastHost != null && host[1] > lastHost[1]) {
                    hostCpuPct = 100.0 * (1 - (double) (host[0] - lastHost[0]) / (host[1] - lastHost[1]));
                }
                lastHost = host;
                long[] mem = hostMem();

                // Network (container's interfaces)
                long[] net = net();
                double rx = 0, tx = 0;
                if (net != null && lastNet != null && dt > 0) {
                    rx = Math.max(0, (net[0] - lastNet[0]) / dt);
                    tx = Math.max(0, (net[1] - lastNet[1]) / dt);
                }
                lastNet = net;
                lastAt = now;

                Map<String, Object> s = new LinkedHashMap<>();
                s.put("t", System.currentTimeMillis());
                s.put("startedAt", hub.startedAt());
                s.put("cpu", r1(srvCpu + jvmCpu));
                s.put("mem", srvRss + jv[1]);
                s.put("memLimit", ctLim);
                s.put("srvCpu", r1(srvCpu));
                s.put("srvMem", srvRss);
                s.put("jvmCpu", r1(jvmCpu));
                s.put("jvmMem", jv[1]);
                s.put("ctCpu", r1(Math.max(0, ctCpu)));
                s.put("ctMem", ctMem);
                s.put("ctMemLimit", ctLim);
                s.put("hostCpu", r1(Math.max(0, Math.min(100, hostCpuPct))));
                s.put("hostMemUsed", mem[0]);
                s.put("hostMemTotal", mem[1]);
                s.put("rx", Math.round(rx));
                s.put("tx", Math.round(tx));
                s.put("diskServer", diskServer.get());
                synchronized (Stats.class) {
                    HISTORY.addLast(s);
                    while (HISTORY.size() > KEEP) HISTORY.removeFirst();
                }
                hub.publish(new Hub.Event("stats", Json.write(s, false)));
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException ignored) {
                // keep sampling
            }
        }
    }

    private static double r1(double v) { return Math.round(Math.max(0, v) * 10) / 10.0; }

    private static void diskLoop() {
        while (true) {
            try {
                Path d = serverDir;
                long total = 0;
                if (d != null && Files.isDirectory(d)) {
                    try (Stream<Path> w = Files.walk(d)) {
                        total = w.filter(Files::isRegularFile).mapToLong(f -> {
                            try { return Files.size(f); } catch (IOException e) { return 0; }
                        }).sum();
                    }
                }
                diskServer.set(total);
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return;
            } catch (IOException | RuntimeException e) {
                try { Thread.sleep(60_000); } catch (InterruptedException ie) { return; }
            }
        }
    }

    // ---- /proc and cgroup readers ----

    /** {cpu ticks (utime+stime), resident bytes}; zeros if the pid is gone. */
    private static long[] readProc(long pid) {
        try {
            String s = Files.readString(Path.of("/proc/" + pid + "/stat"));
            String[] f = s.substring(s.lastIndexOf(')') + 2).split(" ");
            long ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]);
            String[] m = Files.readString(Path.of("/proc/" + pid + "/statm")).trim().split(" ");
            return new long[]{ticks, Long.parseLong(m[1]) * 4096L};
        } catch (IOException | RuntimeException e) {
            return new long[]{0, 0};
        }
    }

    private static long cg(String v2, String v1) {
        for (String f : new String[]{"/sys/fs/cgroup/" + v2, "/sys/fs/cgroup/" + v1}) {
            try {
                String t = Files.readString(Path.of(f)).trim();
                if (t.matches("\\d+")) return Long.parseLong(t);
            } catch (IOException | RuntimeException ignored) {
                // next
            }
        }
        return -1;
    }

    private static long cgCpuUsec() {
        try {
            for (String l : Files.readAllLines(Path.of("/sys/fs/cgroup/cpu.stat"))) {
                if (l.startsWith("usage_usec ")) return Long.parseLong(l.substring(11).trim());
            }
        } catch (IOException | RuntimeException ignored) {
            // cgroup v1 or unreadable
        }
        long ns = cg("cpuacct.usage", "cpuacct/cpuacct.usage");
        return ns >= 0 ? ns / 1000 : -1;
    }

    /** {idle jiffies, total jiffies} of the whole machine. */
    private static long[] hostCpu() {
        try {
            String l = Files.readAllLines(Path.of("/proc/stat")).get(0);
            String[] f = l.trim().split("\\s+");
            long total = 0;
            for (int i = 1; i < f.length && i <= 8; i++) total += Long.parseLong(f[i]);
            return new long[]{Long.parseLong(f[4]) + Long.parseLong(f[5]), total};
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** {used, total} bytes of the machine's RAM. */
    private static long[] hostMem() {
        long total = 0, avail = 0;
        try {
            for (String l : Files.readAllLines(Path.of("/proc/meminfo"))) {
                if (l.startsWith("MemTotal:")) total = kb(l);
                else if (l.startsWith("MemAvailable:")) avail = kb(l);
            }
        } catch (IOException | RuntimeException ignored) {
            // unknown
        }
        return new long[]{Math.max(0, total - avail), total};
    }

    private static long kb(String l) { return Long.parseLong(l.replaceAll("[^0-9]", "")) * 1024; }

    /** {rx bytes, tx bytes} summed over all non-loopback interfaces. */
    private static long[] net() {
        try {
            long rx = 0, tx = 0;
            for (String l : Files.readAllLines(Path.of("/proc/net/dev"))) {
                int c = l.indexOf(':');
                if (c < 0 || l.substring(0, c).strip().equals("lo")) continue;
                String[] f = l.substring(c + 1).trim().split("\\s+");
                rx += Long.parseLong(f[0]);
                tx += Long.parseLong(f[8]);
            }
            return new long[]{rx, tx};
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // ---- static specs ----

    private static Map<String, Object> buildSpecs(Path base) {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> host = new LinkedHashMap<>();
        host.put("cpuModel", cpuModel());
        host.put("cores", hostCores());
        host.put("memTotal", hostMem()[1]);
        host.put("os", osName());
        host.put("kernel", read("/proc/sys/kernel/osrelease", System.getProperty("os.version")));
        host.put("arch", System.getProperty("os.arch"));
        host.put("load", read("/proc/loadavg", "").split(" ").length >= 3
                ? String.join(" ", java.util.Arrays.copyOf(read("/proc/loadavg", "").split(" "), 3)) : "");

        Map<String, Object> ct = new LinkedHashMap<>();
        ct.put("cpuLimitCores", cpuLimit());
        long lim = cg("memory.max", "memory/memory.limit_in_bytes");
        ct.put("memLimit", lim <= 0 || lim > (1L << 50) ? 0 : lim);
        ct.put("hostname", read("/etc/hostname", "").strip());
        try {
            var fs = Files.getFileStore(base);
            ct.put("diskTotal", fs.getTotalSpace());
            ct.put("diskFree", fs.getUsableSpace());
        } catch (IOException ignored) {
            // unknown
        }

        Map<String, Object> bm = new LinkedHashMap<>();
        bm.put("java", System.getProperty("java.vendor") + " " + System.getProperty("java.version"));
        bm.put("heapMax", Runtime.getRuntime().maxMemory());
        bm.put("threads", Runtime.getRuntime().availableProcessors());
        bm.put("folder", base.toString());

        m.put("host", host);
        m.put("container", ct);
        m.put("breachmc", bm);
        return m;
    }

    private static String read(String f, String def) {
        try { return Files.readString(Path.of(f)).trim(); } catch (IOException e) { return def; }
    }

    private static String cpuModel() {
        try {
            for (String l : Files.readAllLines(Path.of("/proc/cpuinfo"))) {
                if (l.startsWith("model name") || l.startsWith("Model") || l.startsWith("Hardware")) {
                    return l.substring(l.indexOf(':') + 1).strip();
                }
            }
        } catch (IOException ignored) {
            // unknown
        }
        return "Unknown";
    }

    private static int hostCores() {
        try {
            long n = Files.readAllLines(Path.of("/proc/cpuinfo")).stream().filter(l -> l.startsWith("processor")).count();
            if (n > 0) return (int) n;
        } catch (IOException ignored) {
            // fall back
        }
        return Runtime.getRuntime().availableProcessors();
    }

    private static String osName() {
        try {
            for (String l : Files.readAllLines(Path.of("/etc/os-release"))) {
                if (l.startsWith("PRETTY_NAME=")) return l.substring(12).replace("\"", "");
            }
        } catch (IOException ignored) {
            // fall back
        }
        return System.getProperty("os.name");
    }

    /** CPU cores the container may use (cgroup quota), 0 = unlimited / unknown. */
    private static double cpuLimit() {
        try {
            String[] f = Files.readString(Path.of("/sys/fs/cgroup/cpu.max")).trim().split(" ");
            if (!f[0].equals("max")) return Math.round(Double.parseDouble(f[0]) / Double.parseDouble(f[1]) * 100) / 100.0;
            return 0;
        } catch (IOException | RuntimeException ignored) {
            long q = cg("cpu.cfs_quota_us", "cpu/cpu.cfs_quota_us");
            long p = cg("cpu.cfs_period_us", "cpu/cpu.cfs_period_us");
            return q > 0 && p > 0 ? Math.round((double) q / p * 100) / 100.0 : 0;
        }
    }
}
