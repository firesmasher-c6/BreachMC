package com.firesmasher.breachmc;

import com.firesmasher.breachmc.install.EndstoneInstaller;
import com.firesmasher.breachmc.install.EndstoneRuntime;
import com.firesmasher.breachmc.install.Sandbox;
import com.firesmasher.breachmc.server.Migrator;
import com.firesmasher.breachmc.server.ServerProps;
import com.firesmasher.breachmc.server.ServerRunner;
import com.firesmasher.breachmc.todo.Todo;
import com.firesmasher.breachmc.util.Log;
import com.firesmasher.breachmc.util.Platform;
import com.firesmasher.breachmc.web.Activity;
import com.firesmasher.breachmc.web.Hub;
import com.firesmasher.breachmc.web.WebServer;
import org.fusesource.jansi.Ansi;
import org.fusesource.jansi.AnsiConsole;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * ========================================================================
 * Main
 * ========================================================================
 *
 * Entry point. Runs the whole startup in five steps:
 * check the container, prepare libs/, install Python + Endstone,
 * import server data, start Endstone.
 *
 * Startup command: java -jar BreachMC.jar
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Main {
    private static final int STEPS = 5;

    private Main() {}

    static String version() {
        return Optional.ofNullable(Main.class.getPackage().getImplementationVersion()).orElse("dev");
    }

    public static void main(String[] args) {
        AnsiConsole.systemInstall();
        if (System.getenv("NO_COLOR") != null) Ansi.setEnabled(false);
        int code;
        try {
            code = run();
        } catch (Exception e) {
            Log.error("Fatal: " + e);
            e.printStackTrace();
            code = 1;
        }
        System.exit(code);
    }

    private static int run() throws IOException, InterruptedException {
        Path base = Path.of("").toAbsolutePath();
        Options o;
        try {
            o = Options.load(base);
        } catch (IllegalArgumentException e) {
            Log.error("Invalid " + Options.FILE + ": " + e.getMessage());
            return 2;
        }

        Log.sink(Hub.get()::feed);
        Log.banner(version());
        if (o.webEnabled) {
            Activity.init(base);
            WebServer.start(base, o, version());
        }

        Path libs = base.resolve("libs");
        Path bds = base.resolve(o.bdsDir);
        Path server = base.resolve(o.serverDir);

        Log.step(1, STEPS, "Checking environment");
        com.firesmasher.breachmc.util.SysInfo.print();
        if (!Platform.preflight(base)) return 1;

        Log.step(2, STEPS, "Preparing libs/");
        Files.createDirectories(libs);
        Map<String, String> env = Sandbox.env(libs);
        Log.ok("All downloads go to " + libs);

        Log.step(3, STEPS, "Python + Endstone");
        Optional<EndstoneRuntime> maybe = EndstoneInstaller.ensure(base, libs, o, env);
        if (maybe.isEmpty()) return 1;
        EndstoneRuntime rt = maybe.get();

        Log.step(4, STEPS, "Server data");
        if (!prepareServer(o, rt, bds, server)) return 1;
        if (o.todo && !runTodo(base, libs, server, rt, o)) return 1;
        ServerProps.apply(server.resolve("server.properties"), o.serverProps);

        Activity.system("setup", "Setup finished");
        if (o.setupOnly) {
            Log.ok("Setup complete (setup-only=true). Not starting the server.");
            return 0;
        }

        Log.step(5, STEPS, "Starting Endstone");
        Log.info("Folder: " + server);
        int code = ServerRunner.run(rt);
        Log.info("Endstone exited with code " + code);
        return code;
    }

    private static boolean runTodo(Path base, Path libs, Path server, EndstoneRuntime rt, Options o)
            throws IOException, InterruptedException {
        Todo.ensureLayout(base);
        if (Todo.pending(base) == 0) return true;
        if (!Files.isRegularFile(server.resolve("bedrock_server"))) {
            Log.info("Installing Endstone's Bedrock server before importing todo/ tasks ...");
            if (!ServerRunner.bootstrap(rt)) {
                Log.error("Endstone did not install BDS into " + server.getFileName() + "/.");
                return false;
            }
            Log.ok("Endstone server installed");
        }
        Todo.run(base, libs, server, o.serverProps);
        return true;
    }

    private static boolean prepareServer(Options o, EndstoneRuntime rt, Path bds, Path server)
            throws IOException, InterruptedException {
        boolean hasBinary = Files.isRegularFile(server.resolve("bedrock_server"));
        boolean migrated = Files.exists(server.resolve(Migrator.MARKER));
        boolean bdsPresent = Files.isDirectory(bds)
                && (Files.exists(bds.resolve("server.properties")) || Files.isDirectory(bds.resolve("worlds"))
                || Files.exists(bds.resolve("bedrock_server")));
        boolean fresh = !hasBinary;

        boolean migrate = bdsPresent && !migrated && !o.noMigrate;
        if (migrated) {
            Log.ok("Server folder already migrated from " + bds.getFileName());
        } else if (!bdsPresent) {
            Log.info(Files.isDirectory(bds) ? bds.getFileName() + "/ has no server data."
                    : "No " + bds.getFileName() + "/ folder found.");
        } else if (o.noMigrate) {
            Log.info("Migration disabled (migrate=false).");
        } else if (!fresh && !o.forceMigrate) {
            Log.warn(server.getFileName() + "/ already exists but was not created by a migration. "
                    + "Skipping. Set force-migrate=true to import " + bds.getFileName() + "/ anyway.");
            migrate = false;
        }

        // Install BDS now when we need to touch files in it before the first real start.
        if (fresh && (migrate || !o.serverProps.isEmpty())) {
            Log.info("Installing Endstone's Bedrock server first ...");
            if (!ServerRunner.bootstrap(rt)) {
                Log.error("Endstone did not install BDS into " + server.getFileName()
                        + "/. Check the output above (network access, missing libraries).");
                return false;
            }
            Log.ok("Endstone server installed");
        } else if (fresh) {
            Log.info("A fresh Endstone server will be created.");
        }

        if (migrate) {
            Migrator.migrate(bds, server, o.move, fresh);
            Log.ok("Migration complete. " + bds.getFileName() + "/ was "
                    + (o.move ? "emptied of worlds (moved)." : "left untouched as a backup."));
        }
        return true;
    }
}
