package com.firesmasher.breachmc.web;

import com.firesmasher.breachmc.Options;
import com.firesmasher.breachmc.util.Json;
import com.firesmasher.breachmc.util.Log;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * ========================================================================
 * WebServer
 * ========================================================================
 *
 * Password-protected browser console. Built on the JDK's own HTTP
 * server (no extra libraries). Login gives a random session cookie,
 * console output is streamed with server-sent events, and wrong
 * passwords are rate limited per address.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class WebServer {
    private static final String COOKIE = "bmc_session";
    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8", "css", "text/css; charset=utf-8",
            "js", "text/javascript; charset=utf-8", "svg", "image/svg+xml");

    private final Options o;
    private final String hash;
    private final String version;
    private final Map<String, Long> sessions = new ConcurrentHashMap<>();
    private final Map<String, long[]> fails = new ConcurrentHashMap<>();

    private WebServer(Options o, String hash, String version) {
        this.o = o;
        this.hash = hash;
        this.version = version;
    }

    /** Resolves the password (hashing a new one if needed) and starts listening. Never throws. */
    public static void start(Path base, Options o, String version) {
        try {
            String hash = resolveHash(base, o);
            WebServer w = new WebServer(o, hash, version);
            w.listen(base);
        } catch (IOException | RuntimeException e) {
            Log.error("Web console could not start: " + e.getMessage());
        }
    }

    private static String resolveHash(Path base, Options o) throws IOException {
        String env = System.getenv("BREACHMC_WEB_PASSWORD");
        if (env != null && !env.isBlank()) return Passwords.hash(env.strip());
        if (!o.webPassword.isEmpty()) {
            String h = Passwords.hash(o.webPassword);
            Options.setProperty(base, "web-password-hash", h);
            Options.setProperty(base, "web-password", "");
            Log.ok("Web password hashed and saved. The plain text was removed from " + Options.FILE);
            Activity.system("password", "Web password changed");
            return h;
        }
        if (Passwords.isHash(o.webPasswordHash)) return o.webPasswordHash;
        String pw = Passwords.random(16);
        String h = Passwords.hash(pw);
        Options.setProperty(base, "web-password-hash", h);
        Log.warn("No web password set. Generated one (shown only now): " + pw);
        Log.warn("Change it any time with web-password= in " + Options.FILE);
        return h;
    }

    private void listen(Path base) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress(o.webHost, o.webPort), 64);
        s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        s.createContext("/api/", this::api);
        s.createContext("/", this::asset);
        s.start();
        Stats.start(base, o.serverDir);
        Log.ok("Web console on http://" + (o.webHost.equals("0.0.0.0") ? "<server-ip>" : o.webHost) + ":" + o.webPort + "/");
        Activity.system("panel", "Web console started on port " + o.webPort);
    }

    // ---- static files ----

    private void asset(HttpExchange x) throws IOException {
        try (x) {
            String path = x.getRequestURI().getPath();
            if (path.equals("/")) path = "/index.html";
            if (!path.matches("/[a-z0-9._-]+")) { send(x, 404, "text/plain", "Not found".getBytes()); return; }
            try (InputStream in = WebServer.class.getResourceAsStream("/web" + path)) {
                if (in == null) { send(x, 404, "text/plain", "Not found".getBytes()); return; }
                String ext = path.substring(path.lastIndexOf('.') + 1);
                send(x, 200, TYPES.getOrDefault(ext, "application/octet-stream"), in.readAllBytes());
            }
        }
    }

    // ---- API ----

    private void api(HttpExchange x) throws IOException {
        try (x) {
            String p = x.getRequestURI().getPath();
            String m = x.getRequestMethod();
            String ip = ip(x);
            boolean post = m.equals("POST");
            if (post && !sameOrigin(x)) { json(x, 403, Map.of("error", "Bad origin")); return; }
            if (post && !String.valueOf(x.getRequestHeaders().getFirst("Content-Type")).startsWith("application/json")) {
                json(x, 415, Map.of("error", "JSON required"));
                return;
            }

            if (p.equals("/api/login") && post) { login(x, ip); return; }
            if (p.equals("/api/session")) {
                json(x, 200, Map.of("authed", session(x) != null, "version", version));
                return;
            }
            String tok = session(x);
            if (tok == null) { json(x, 401, Map.of("error", "Not signed in")); return; }

            switch (p) {
                case "/api/logout" -> {
                    sessions.remove(tok);
                    Activity.add("logout", "Admin", ip, "");
                    x.getResponseHeaders().add("Set-Cookie", cookie(x, "", 0));
                    json(x, 200, Map.of("ok", true));
                }
                case "/api/console/stream" -> stream(x);
                case "/api/console/download" -> {
                    String t = Hub.get().snapshot().replaceAll("\u001b\\[[0-9;?]*[A-Za-z]", "").replace("\r\n", "\n");
                    x.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"console.log\"");
                    send(x, 200, "text/plain; charset=utf-8", t.getBytes(StandardCharsets.UTF_8));
                }
                case "/api/console/command" -> {
                    if (!post) { json(x, 405, Map.of("error", "POST only")); return; }
                    String cmd = str(body(x), "command").strip();
                    if (cmd.isEmpty() || cmd.length() > 1000 || cmd.contains("\n")) { json(x, 400, Map.of("error", "Bad command")); return; }
                    if (!Hub.get().command(cmd)) { json(x, 409, Map.of("error", "The server is not running.")); return; }
                    Activity.add("command", "Admin", ip, cmd);
                    json(x, 200, Map.of("ok", true));
                }
                case "/api/power" -> {
                    if (!post) { json(x, 405, Map.of("error", "POST only")); return; }
                    power(x, str(body(x), "action"), ip);
                }
                case "/api/resources" -> json(x, 200, Stats.resources());
                case "/api/activity" -> {
                    int limit = 200;
                    String q = x.getRequestURI().getQuery();
                    if (q != null && q.matches("limit=\\d{1,3}")) limit = Integer.parseInt(q.substring(6));
                    json(x, 200, Activity.list(limit));
                }
                default -> json(x, 404, Map.of("error", "Not found"));
            }
        }
    }

    private void power(HttpExchange x, String action, String ip) throws IOException {
        Hub h = Hub.get();
        if (!h.running()) { json(x, 409, Map.of("error", "The server is not running.")); return; }
        Process pr = h.process();
        switch (action) {
            case "stop" -> {
                h.setStatus("stopping");
                h.command("stop");
            }
            case "restart" -> {
                h.requestRestart();
                h.setStatus("stopping");
                h.command("stop");
            }
            case "kill" -> {
                h.setStatus("stopping");
                pr.descendants().forEach(ProcessHandle::destroyForcibly);
                pr.destroyForcibly();
            }
            default -> { json(x, 400, Map.of("error", "Unknown action")); return; }
        }
        Activity.add("power", "Admin", ip, action);
        json(x, 200, Map.of("ok", true));
    }

    private void login(HttpExchange x, String ip) throws IOException {
        long[] f = fails.computeIfAbsent(ip, k -> new long[2]);
        long now = System.currentTimeMillis();
        if (f[1] > now) {
            json(x, 429, Map.of("error", "Too many attempts. Try again in " + ((f[1] - now) / 1000 + 1) + " seconds."));
            return;
        }
        String pw = str(body(x), "password");
        if (!pw.isEmpty() && pw.length() <= 256 && Passwords.verify(pw, hash)) {
            fails.remove(ip);
            String tok = Passwords.token();
            sessions.put(tok, now + o.webSessionHours * 3_600_000L);
            x.getResponseHeaders().add("Set-Cookie", cookie(x, tok, o.webSessionHours * 3600));
            Activity.add("login", "Admin", ip, "");
            json(x, 200, Map.of("ok", true));
            return;
        }
        synchronized (f) {
            f[0]++;
            if (f[0] >= 5) f[1] = now + Math.min(900_000L, 30_000L << Math.min(f[0] - 5, 5));
        }
        Activity.add("login_failed", null, ip, "Wrong password");
        try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        json(x, 401, Map.of("error", "Wrong password."));
    }

    private void stream(HttpExchange x) throws IOException {
        Headers h = x.getResponseHeaders();
        h.add("Content-Type", "text/event-stream; charset=utf-8");
        h.add("Cache-Control", "no-store");
        h.add("X-Accel-Buffering", "no");
        x.sendResponseHeaders(200, 0);
        Hub.Sub sub = Hub.get().subscribe();
        try (OutputStream out = x.getResponseBody()) {
            long lastCheck = System.currentTimeMillis();
            while (!sub.dead.get()) {
                Hub.Event e = sub.queue.poll(15, java.util.concurrent.TimeUnit.SECONDS);
                String chunk = e == null ? ": ping\n\n" : "event: " + e.name() + "\ndata: " + e.data() + "\n\n";
                out.write(chunk.getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (System.currentTimeMillis() - lastCheck > 60_000) {
                    lastCheck = System.currentTimeMillis();
                    String tok = session(x);
                    if (tok == null) break;
                }
            }
        } catch (IOException | InterruptedException ignored) {
            // browser went away
        } finally {
            Hub.get().unsubscribe(sub);
        }
    }

    // ---- helpers ----

    private String session(HttpExchange x) {
        String c = x.getRequestHeaders().getFirst("Cookie");
        if (c == null) return null;
        for (String part : c.split(";")) {
            String t = part.strip();
            if (t.startsWith(COOKIE + "=")) {
                String tok = t.substring(COOKIE.length() + 1);
                Long exp = sessions.get(tok);
                if (exp == null) return null;
                if (exp < System.currentTimeMillis()) { sessions.remove(tok); return null; }
                sessions.put(tok, System.currentTimeMillis() + o.webSessionHours * 3_600_000L);
                return tok;
            }
        }
        return null;
    }

    private String cookie(HttpExchange x, String value, int maxAge) {
        boolean https = o.webTrustProxy && "https".equalsIgnoreCase(x.getRequestHeaders().getFirst("X-Forwarded-Proto"));
        return COOKIE + "=" + value + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + maxAge + (https ? "; Secure" : "");
    }

    private String ip(HttpExchange x) {
        if (o.webTrustProxy) {
            String f = x.getRequestHeaders().getFirst("X-Forwarded-For");
            if (f != null && !f.isBlank()) return f.split(",")[0].strip();
        }
        return x.getRemoteAddress().getAddress().getHostAddress();
    }

    /** Proxies rewrite Host, so a strict Origin match breaks logins. JSON content type + SameSite=Strict cookies already block cross-site posts; only a clearly different host is refused when no proxy is trusted. */
    private boolean sameOrigin(HttpExchange x) {
        if (o.webTrustProxy) return true;
        String origin = x.getRequestHeaders().getFirst("Origin");
        if (origin == null || origin.equals("null")) return true;
        try {
            String a = java.net.URI.create(origin).getHost();
            String host = x.getRequestHeaders().getFirst("Host");
            String fwd = x.getRequestHeaders().getFirst("X-Forwarded-Host");
            if (a == null) return true;
            for (String h : new String[]{host, fwd}) {
                if (h != null && h.split(":")[0].equalsIgnoreCase(a)) return true;
            }
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> body(HttpExchange x) throws IOException {
        byte[] b = x.getRequestBody().readNBytes(8193);
        if (b.length > 8192) return Map.of();
        try {
            Object v = Json.parse(new String(b, StandardCharsets.UTF_8));
            return v instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        } catch (IllegalArgumentException e) {
            return Map.of();
        }
    }

    private static String str(Map<String, Object> m, String k) {
        return m.get(k) instanceof String s ? s : "";
    }

    private void json(HttpExchange x, int code, Object v) throws IOException {
        send(x, code, "application/json; charset=utf-8", Json.write(v instanceof List<?> || v instanceof Map<?, ?> ? v : Map.of(), false).getBytes(StandardCharsets.UTF_8));
    }

    private void send(HttpExchange x, int code, String type, byte[] data) throws IOException {
        Headers h = x.getResponseHeaders();
        h.set("Content-Type", type);
        h.set("Cache-Control", "no-store");
        h.set("X-Content-Type-Options", "nosniff");
        h.set("X-Frame-Options", "DENY");
        h.set("Referrer-Policy", "no-referrer");
        h.set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
        x.sendResponseHeaders(code, data.length == 0 ? -1 : data.length);
        if (data.length > 0) try (OutputStream o = x.getResponseBody()) { o.write(data); }
    }
}
