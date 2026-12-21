package com.firesmasher.breachmc.server;

import com.firesmasher.breachmc.install.EndstoneRuntime;
import com.firesmasher.breachmc.install.Sandbox;
import com.firesmasher.breachmc.util.Exec;
import com.firesmasher.breachmc.util.Log;
import com.firesmasher.breachmc.web.Activity;
import com.firesmasher.breachmc.web.Hub;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ========================================================================
 * ServerRunner
 * ========================================================================
 *
 * Starts and watches the Endstone process. Does the one-time
 * bootstrap run (so Endstone installs Bedrock Dedicated Server),
 * forwards console input, and sends "stop" when the container
 * gets SIGTERM so the world is saved before shutdown.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class ServerRunner {
    private ServerRunner() {}

    private static ProcessBuilder builder(EndstoneRuntime rt) {
        ProcessBuilder pb = new ProcessBuilder(rt.command()).directory(rt.base().toFile());
        pb.environment().putAll(rt.env());
        return pb;
    }

    /**
     * First run: lets Endstone download and install BDS into the server folder, waits until the
     * server has started once, then stops it so bds/ data can be migrated over the fresh install.
     */
    public static boolean bootstrap(EndstoneRuntime rt) throws IOException, InterruptedException {
        boolean ok = bootstrapOnce(rt);
        if (!ok && Files.isRegularFile(rt.serverPath().resolve("bedrock_server"))) {
            Log.info("Server exited during bootstrap, linking libpython into the server folder and retrying ...");
            linkLibpython(rt);
            ok = bootstrapOnce(rt);
        }
        return ok && Files.isRegularFile(rt.serverPath().resolve("bedrock_server"));
    }

    /**
     * Endstone starts bedrock_server with LD_LIBRARY_PATH pointing at the server folder, which
     * hides our own LD_LIBRARY_PATH. Symlinking libpython into the server folder works either way.
     */
    public static void linkLibpython(EndstoneRuntime rt) {
        Path server = rt.serverPath();
        if (!Files.isDirectory(server)) return;
        List<Path> dirs = Sandbox.pythonLibDirs(rt.python(), rt.env());
        for (Path dir : dirs) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "libpython3*.so*")) {
                for (Path lib : ds) {
                    Path link = server.resolve(lib.getFileName().toString());
                    Files.deleteIfExists(link);
                    Files.createSymbolicLink(link, lib.toAbsolutePath());
                    Log.info("Linked " + lib.getFileName() + " into " + server.getFileName() + "/");
                }
            } catch (IOException e) {
                Log.warn("Could not link libpython: " + e.getMessage());
            }
        }
    }

    /** True if the server started (or was still running at the timeout); false if it exited early. */
    private static boolean bootstrapOnce(EndstoneRuntime rt) throws IOException, InterruptedException {
        Process p = builder(rt).redirectErrorStream(true).start();
        AtomicBoolean started = new AtomicBoolean();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    System.out.println(line);
                    Hub.get().feed(line + "\n");
                    if (line.toLowerCase().contains("server started")) started.set(true);
                }
            } catch (IOException ignored) {
                // process ended
            }
        }, "bootstrap-output");
        reader.setDaemon(true);
        reader.start();

        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(20);
        while (p.isAlive() && !started.get() && System.nanoTime() < deadline) {
            Thread.sleep(500);
        }
        boolean ok = started.get() || p.isAlive();
        if (p.isAlive()) {
            Log.info("Bootstrap finished, stopping server ...");
            stop(p, p.getOutputStream(), 45);
        }
        reader.join(3000);
        return ok;
    }

    /** Normal run: console is passed through, container stop signals trigger a clean "stop". Restarts when the web console asks. */
    public static int run(EndstoneRuntime rt) throws IOException, InterruptedException {
        Hub hub = Hub.get();
        Thread pump = new Thread(() -> {
            byte[] buf = new byte[1024];
            try {
                int n;
                while ((n = System.in.read(buf)) != -1) hub.write(buf, 0, n);
            } catch (IOException ignored) {
                // stdin closed
            }
        }, "stdin-pump");
        pump.setDaemon(true);
        pump.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Process p = hub.process();
            if (p != null && p.isAlive()) stop(p, p.getOutputStream(), 30);
        }, "shutdown-stop"));

        while (true) {
            int code = runOnce(rt, hub);
            if (!hub.consumeRestart()) return code;
            Log.info("Restarting Endstone ...");
        }
    }

    private static int runOnce(EndstoneRuntime rt, Hub hub) throws IOException, InterruptedException {
        linkLibpython(rt);
        Process p = builder(rt).redirectErrorStream(true).start();
        hub.attach(p);
        Activity.system("starting", "Server process started");
        java.io.PrintStream real = new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), false, StandardCharsets.UTF_8);
        Thread out = new Thread(() -> {
            char[] cb = new char[4096];
            try (java.io.Reader r = new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8)) {
                int n;
                while ((n = r.read(cb)) != -1) {
                    String chunk = new String(cb, 0, n);
                    real.print(chunk);
                    real.flush();
                    hub.feed(chunk);
                    if (hub.status().equals("starting") && chunk.toLowerCase().contains("server started")) {
                        hub.setStatus("running");
                        Activity.system("started", "Server is online");
                    }
                }
            } catch (IOException ignored) {
                // process ended
            }
        }, "server-output");
        out.setDaemon(true);
        out.start();

        int code = p.waitFor();
        out.join(2000);
        hub.detach();
        Activity.system("stopped", "Server exited with code " + code);
        if (code == 127) diagnose(rt);
        return code;
    }

    private static void diagnose(EndstoneRuntime rt) {
        Path bin = rt.serverPath().resolve("bedrock_server");
        Map<String, String> env = Sandbox.withLibs(rt.env(), List.of(rt.serverPath()));
        Exec.Result r = Exec.capture(List.of("ldd", bin.toString()), rt.serverPath(), env);
        if (r.code() == -1) {
            Log.warn("ldd is not available, cannot list missing libraries.");
        } else {
            r.out().lines().filter(l -> l.contains("not found"))
                    .forEach(l -> Log.error("Missing library: " + l.strip()));
        }
        Exec.Result s = Exec.capture(List.of(rt.python().toString(), "-c",
                "import sysconfig;print(sysconfig.get_config_var('LIBDIR'))"), null, rt.env());
        Log.info("Python LIBDIR = " + s.out().strip());
    }

    private static void stop(Process p, OutputStream stdin, int graceSeconds) {
        try {
            stdin.write("stop\n".getBytes(StandardCharsets.UTF_8));
            stdin.flush();
            if (p.waitFor(graceSeconds, TimeUnit.SECONDS)) return;
        } catch (IOException ignored) {
            // fall through to termination
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        p.descendants().forEach(ProcessHandle::destroy);
        p.destroy();
        try {
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
        }
    }
}
