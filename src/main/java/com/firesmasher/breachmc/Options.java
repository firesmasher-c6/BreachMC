package com.firesmasher.breachmc;

import com.firesmasher.breachmc.util.Log;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * ========================================================================
 * Options
 * ========================================================================
 *
 * Settings. Read from breachmc.properties (created with defaults on
 * first run). Environment variables override it: BREACHMC_<KEY>
 * (e.g. BREACHMC_UPDATE=true), which fits Pterodactyl egg variables.
 * Also collects the server.<name> lines that end up in server.properties.
 * No command-line flags are needed.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Options {
    public static final String FILE = "breachmc.properties";

    private static final String WEB_TEMPLATE = """
            # ---- Web console ----
            # Browser console protected by a password. Open http://<host>:<web-port>/
            web-enabled=true
            # TCP port (empty = the panel's SERVER_PORT, or 8080 if there is none)
            web-port=
            web-host=0.0.0.0
            # Put a new password here. On the next start it is hashed (PBKDF2),
            # saved to web-password-hash and this line is cleared.
            # Leave both empty to get a random password printed once in the console.
            web-password=
            web-password-hash=
            # Hours until a login expires
            web-session-hours=12
            # Trust X-Forwarded-For / X-Forwarded-Proto (only behind a reverse proxy)
            web-trust-proxy=false
            """;

    private static final String TEMPLATE = """
            # BreachMC settings. Environment variables BREACHMC_<KEY> override these
            # (key uppercased, '-' -> '_'), e.g. BREACHMC_UPDATE=true

            # Upgrade Endstone with pip on every start
            update=false
            # Pin an Endstone version (empty = whatever pip installs / is installed)
            endstone-version=
            # Wipe libs/venv and reinstall Endstone on every start (set back to false afterwards!)
            reinstall=false
            # Install/migrate only, do not start the server
            setup-only=false
            # Import the vanilla bds/ folder on first run
            migrate=true
            # Import bds/ even if the server folder already exists
            force-migrate=false
            # Move worlds out of bds/ instead of copying (saves disk, no backup)
            move-worlds=false
            # Always use the downloaded Python instead of a system one
            bundled-python=false
            # Minor version of the downloaded Python
            python-version=3.13
            # Import addons/packs/worlds listed in todo/tasks.json
            todo=true
            # Folder names
            server-dir=server
            bds-dir=bds

            # ---- server.properties ----
            # Use the panel's allocated port automatically (Pterodactyl SERVER_PORT)
            auto-port=true
            # Any key written as server.<name> is written into <server-dir>/server.properties
            # on every start. Uncomment what you need. Env override: BREACHMC_PROP_<NAME>
            # (e.g. BREACHMC_PROP_MAX_PLAYERS=50).
            #server.server-name=My Server
            #server.server-port=19132
            #server.server-portv6=19133
            #server.max-players=20
            #server.gamemode=survival
            #server.difficulty=normal
            #server.level-name=Bedrock level
            #server.level-seed=
            #server.online-mode=true
            #server.allow-list=false
            #server.allow-cheats=false
            #server.view-distance=32
            #server.tick-distance=4
            #server.default-player-permission-level=member
            """ + "\n" + WEB_TEMPLATE;

    public boolean update;
    public String endstoneVersion;
    public boolean reinstall;
    public boolean setupOnly;
    public boolean noMigrate;
    public boolean forceMigrate;
    public boolean move;
    public boolean todo;
    public boolean bundledPython;
    public String pythonVersion;
    public String serverDir;
    public String bdsDir;
    public final Map<String, String> serverProps = new LinkedHashMap<>();
    public boolean webEnabled;
    public int webPort;
    public String webHost;
    public String webPassword;
    public String webPasswordHash;
    public int webSessionHours;
    public boolean webTrustProxy;

    private Options() {}

    public static Options load(Path base) throws IOException {
        Path file = base.resolve(FILE);
        Properties p = new Properties();
        if (Files.isRegularFile(file)) {
            try (Reader r = Files.newBufferedReader(file)) {
                p.load(r);
            }
            String text = Files.readString(file);
            if (!text.contains("web-enabled")) {
                Files.writeString(file, text + (text.endsWith("\n") ? "" : "\n") + "\n" + WEB_TEMPLATE);
                try (Reader r = Files.newBufferedReader(file)) {
                    p.clear();
                    p.load(r);
                }
                Log.info("Added the web console section to " + FILE);
            }
        } else {
            Files.writeString(file, TEMPLATE);
            Log.info("Created " + FILE + " with defaults");
            try (Reader r = Files.newBufferedReader(file)) {
                p.load(r);
            }
        }

        Options o = new Options();
        o.update = bool(p, "update", false);
        String es = str(p, "endstone-version", "");
        o.endstoneVersion = es.isEmpty() ? null : es;
        o.reinstall = bool(p, "reinstall", false);
        o.setupOnly = bool(p, "setup-only", false);
        o.noMigrate = !bool(p, "migrate", true);
        o.forceMigrate = bool(p, "force-migrate", false);
        o.move = bool(p, "move-worlds", false);
        o.todo = bool(p, "todo", true);
        o.bundledPython = bool(p, "bundled-python", false);
        o.pythonVersion = str(p, "python-version", "3.13");
        o.serverDir = str(p, "server-dir", "server");
        o.bdsDir = str(p, "bds-dir", "bds");
        o.webEnabled = bool(p, "web-enabled", true);
        String wp = str(p, "web-port", "");
        String sp = System.getenv("SERVER_PORT");
        o.webPort = wp.matches("\\d{1,5}") ? Integer.parseInt(wp)
                : sp != null && sp.matches("\\d{1,5}") ? Integer.parseInt(sp) : 8080;
        o.webHost = str(p, "web-host", "0.0.0.0");
        o.webPassword = str(p, "web-password", "");
        o.webPasswordHash = str(p, "web-password-hash", "");
        o.webSessionHours = Math.max(1, Math.min(720, Integer.parseInt(str(p, "web-session-hours", "12").matches("\\d{1,3}") ? str(p, "web-session-hours", "12") : "12")));
        o.webTrustProxy = bool(p, "web-trust-proxy", false);
        o.validate();

        for (String name : p.stringPropertyNames()) {
            if (name.startsWith("server.") && name.length() > 7) {
                String v = p.getProperty(name).strip();
                o.serverProps.put(name.substring(7), v);
            }
        }
        for (Map.Entry<String, String> e : System.getenv().entrySet()) {
            if (e.getKey().startsWith("BREACHMC_PROP_") && !e.getValue().isBlank()) {
                String key = e.getKey().substring(14).toLowerCase(Locale.ROOT).replace('_', '-');
                o.serverProps.put(key, e.getValue().strip());
            }
        }
        String port = System.getenv("SERVER_PORT");
        if (bool(p, "auto-port", true) && port != null && port.matches("\\d{1,5}")
                && !o.serverProps.containsKey("server-port")) {
            o.serverProps.put("server-port", port);
        }
        return o;
    }

    /** Sets key=value in breachmc.properties, keeping every other line and comment. */
    public static void setProperty(Path base, String key, String value) throws IOException {
        Path file = base.resolve(FILE);
        java.util.List<String> out = new java.util.ArrayList<>();
        boolean done = false;
        for (String line : Files.readAllLines(file)) {
            String t = line.strip();
            int eq = t.indexOf('=');
            if (!t.startsWith("#") && eq > 0 && t.substring(0, eq).strip().equals(key)) {
                out.add(key + "=" + value);
                done = true;
            } else {
                out.add(line);
            }
        }
        if (!done) out.add(key + "=" + value);
        Files.write(file, out);
    }

    private static String str(Properties p, String key, String def) {
        String env = System.getenv("BREACHMC_" + key.toUpperCase(Locale.ROOT).replace('-', '_'));
        if (env != null && !env.isBlank()) return env.strip();
        return p.getProperty(key, def).strip();
    }

    private static boolean bool(Properties p, String key, boolean def) {
        return Boolean.parseBoolean(str(p, key, Boolean.toString(def)));
    }

    private void validate() {
        if (!pythonVersion.matches("3\\.\\d{1,2}")) throw new IllegalArgumentException("python-version must look like 3.13");
        if (endstoneVersion != null && !endstoneVersion.matches("[0-9A-Za-z.+!_-]+"))
            throw new IllegalArgumentException("Bad endstone-version");
        for (String d : new String[]{serverDir, bdsDir}) {
            if (d.isBlank() || d.contains("/") || d.contains("\\") || d.contains(".."))
                throw new IllegalArgumentException("Folder names must be plain names, got: " + d);
        }
        if (serverDir.equals(bdsDir)) throw new IllegalArgumentException("server-dir and bds-dir must differ");
    }
}
