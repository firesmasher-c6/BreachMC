package com.firesmasher.breachmc.todo;

import com.firesmasher.breachmc.util.Fs;
import com.firesmasher.breachmc.util.Json;
import com.firesmasher.breachmc.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ========================================================================
 * Todo
 * ========================================================================
 *
 * The todo/ folder. Drop addons, packs and worlds into todo/import/ and
 * list them in todo/tasks.json. Only files listed there are imported.
 * Each task says what to do with the file once it is imported
 * (delete, move to todo/done/, or keep) and is marked done afterwards.
 * Tasks can also remove things: {"type": "remove", "target": "world",
 * "name": "..."} (see the README).
 *
 * todo/
 *   import/addons/          .zip / .mcaddon
 *   import/resourcespacks/  .mcpack
 *   import/behaviourpacks/  .zip
 *   import/world/           .mcworld
 *   tasks.json
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Todo {
    public static final String DIR = "todo";
    public static final String TASKS = "tasks.json";

    private static final String TEMPLATE = """
            {
              "tasks": []
            }
            """;

    private static final Map<String, String> FOLDERS = Map.of(
            "addon", "addons",
            "resourcepack", "resourcespacks",
            "behaviourpack", "behaviourpacks",
            "world", "world");

    private static final long MAX_UNPACKED = 8L * 1024 * 1024 * 1024;

    private final Path root;
    private final Path tasksFile;
    private final Path tmp;
    private final Path server;
    private final Map<String, String> props;
    private Map<String, Object> doc;
    private List<Map<String, Object>> tasks = new ArrayList<>();

    private Todo(Path base, Path libs, Path server, Map<String, String> props) {
        this.root = base.resolve(DIR);
        this.tasksFile = root.resolve(TASKS);
        this.tmp = libs.resolve("tmp").resolve("todo");
        this.server = server;
        this.props = props;
    }

    /** Creates the folder layout and tasks.json when missing. */
    public static void ensureLayout(Path base) throws IOException {
        Path root = base.resolve(DIR);
        for (String f : FOLDERS.values()) Files.createDirectories(root.resolve("import").resolve(f));
        if (!Files.isRegularFile(root.resolve(TASKS))) {
            Files.writeString(root.resolve(TASKS), TEMPLATE);
            Log.info("Created " + DIR + "/ (import folders and " + TASKS + ")");
        }
    }

    /** Number of tasks that still have to run. */
    public static int pending(Path base) {
        try {
            Todo t = new Todo(base, base.resolve("libs"), base, Map.of());
            t.load();
            return (int) t.tasks.stream().filter(m -> !Boolean.TRUE.equals(m.get("done"))).count();
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** Runs every task that is not done yet. Problems are logged and stored in tasks.json. */
    public static void run(Path base, Path libs, Path server, Map<String, String> props) throws IOException {
        ensureLayout(base);
        Todo t = new Todo(base, libs, server, props);
        try {
            t.load();
        } catch (IllegalArgumentException e) {
            Log.error(DIR + "/" + TASKS + " is invalid: " + e.getMessage());
            return;
        }
        t.execute();
    }

    @SuppressWarnings("unchecked")
    private void load() throws IOException {
        Object parsed = Json.parse(Files.readString(tasksFile, StandardCharsets.UTF_8).replace("\uFEFF", ""));
        if (parsed instanceof List<?> l) {
            doc = new LinkedHashMap<>();
            doc.put("tasks", l);
        } else if (parsed instanceof Map<?, ?> m) {
            doc = (Map<String, Object>) m;
        } else {
            throw new IllegalArgumentException("expected an object with a \"tasks\" list");
        }
        Object list = doc.get("tasks");
        tasks = new ArrayList<>();
        if (list == null) return;
        if (!(list instanceof List<?> l)) throw new IllegalArgumentException("\"tasks\" must be a list");
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> m)) throw new IllegalArgumentException("every task must be an object");
            tasks.add((Map<String, Object>) m);
        }
        doc.put("tasks", tasks);
    }

    private void save() throws IOException {
        Files.writeString(tasksFile, Json.write(doc, true) + "\n", StandardCharsets.UTF_8);
    }

    private void execute() throws IOException {
        int pending = 0;
        for (Map<String, Object> t : tasks) if (!Boolean.TRUE.equals(t.get("done"))) pending++;
        if (pending == 0) {
            Log.ok("No pending tasks in " + DIR + "/" + TASKS);
            return;
        }
        Log.info(pending + " pending task(s) in " + DIR + "/" + TASKS);
        warnUnlisted();

        for (Map<String, Object> t : tasks) {
            if (Boolean.TRUE.equals(t.get("done"))) continue;
            String label = String.valueOf(t.get("type")) + " "
                    + (t.get("file") != null ? t.get("file") : t.get("name") != null ? t.get("name") : t.get("uuid"));
            try {
                Files.createDirectories(tmp);
                Fs.deleteTree(tmp);
                Files.createDirectories(tmp);
                runTask(t, label);
                t.remove("error");
                t.put("done", true);
                t.put("done-at", Instant.now().toString());
            } catch (IOException | RuntimeException e) {
                Log.error("Task failed (" + label + "): " + e.getMessage());
                t.put("error", String.valueOf(e.getMessage()));
            } finally {
                Fs.deleteTree(tmp);
                save();
            }
        }
    }

    private void warnUnlisted() {
        Set<String> listed = new java.util.HashSet<>();
        for (Map<String, Object> t : tasks) {
            String type = norm(String.valueOf(t.get("type")));
            if (FOLDERS.containsKey(type)) listed.add(FOLDERS.get(type) + "/" + t.get("file"));
        }
        for (String folder : FOLDERS.values()) {
            Path dir = root.resolve("import").resolve(folder);
            try (var ds = Files.newDirectoryStream(dir)) {
                for (Path p : ds) {
                    if (!listed.contains(folder + "/" + p.getFileName())) {
                        Log.warn("Ignoring import/" + folder + "/" + p.getFileName() + " (not in " + TASKS + ")");
                    }
                }
            } catch (IOException ignored) {
                // folder unreadable, nothing to warn about
            }
        }
    }

    private static String norm(String type) {
        String t = type.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "").replace(" ", "");
        t = t.replace("behavior", "behaviour");
        if (t.endsWith("s")) t = t.substring(0, t.length() - 1);
        return t;
    }

    private void runTask(Map<String, Object> t, String label) throws IOException {
        String type = norm(String.valueOf(t.get("type")));
        if (type.startsWith("remove") || type.startsWith("delete") || type.startsWith("uninstall")) {
            runRemoval(t, type, label);
            return;
        }
        String folder = FOLDERS.get(type);
        if (folder == null) throw new IllegalArgumentException("unknown type \"" + t.get("type")
                + "\" (use addon, resourcepack, behaviourpack or world)");
        Object f = t.get("file");
        if (!(f instanceof String file) || file.isBlank() || file.contains("/") || file.contains("\\") || file.contains("..")) {
            throw new IllegalArgumentException("\"file\" must be a plain file name");
        }
        String after = String.valueOf(t.getOrDefault("after", "move")).toLowerCase(Locale.ROOT);
        if (!Set.of("delete", "move", "keep").contains(after)) {
            throw new IllegalArgumentException("\"after\" must be delete, move or keep");
        }
        Path src = root.resolve("import").resolve(folder).resolve(file);
        if (!Files.isRegularFile(src)) throw new IOException("import/" + folder + "/" + file + " does not exist");

        Log.info("Importing " + label + " ...");
        String base = baseName(file);
        if (type.equals("world")) {
            importWorld(t, src, base);
        } else {
            boolean enable = !Boolean.FALSE.equals(t.get("enable"));
            String world = t.get("world") instanceof String w && !w.isBlank() ? w : levelName();
            int n = importPacks(src, base, tmp.resolve("x"), 0, enable, world, type);
            if (n == 0) throw new IOException("no packs (manifest.json) found in " + file);
        }

        switch (after) {
            case "delete" -> {
                Files.delete(src);
                Log.ok("Imported " + file + " and deleted it");
            }
            case "move" -> {
                Path done = root.resolve("done").resolve(folder);
                Files.createDirectories(done);
                Path dst = done.resolve(file);
                if (Files.exists(dst)) dst = done.resolve(System.currentTimeMillis() + "-" + file);
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                Log.ok("Imported " + file + " and moved it to " + DIR + "/done/" + folder + "/");
            }
            default -> Log.ok("Imported " + file + " (kept in place, marked done)");
        }
    }

    // ---- removals ----

    private static final Map<String, String> PACK_DIRS = new LinkedHashMap<>();
    static {
        PACK_DIRS.put("resource_packs", "world_resource_packs.json");
        PACK_DIRS.put("behavior_packs", "world_behavior_packs.json");
        PACK_DIRS.put("development_skin_packs", null);
    }

    /**
     * Removes something that is already installed.
     *
     *   {"type": "remove", "target": "world",          "name": "Old World"}
     *   {"type": "remove", "target": "resourcepack",   "name": "folder-or-pack-name"}
     *   {"type": "remove", "target": "behaviourpack",  "uuid": "xxxxxxxx-..."}
     *   {"type": "remove", "target": "addon",          "name": "MyAddon"}   (resource AND behaviour packs)
     *
     * Shorthand types work too: "remove-world", "remove-addon", "remove-resourcepack", "remove-behaviourpack".
     */
    private void runRemoval(Map<String, Object> t, String type, String label) throws IOException {
        String target = type.replaceFirst("^(remove|delete|uninstall)", "");
        if (target.isEmpty() && t.get("target") != null) target = norm(String.valueOf(t.get("target")));
        if (!FOLDERS.containsKey(target)) {
            throw new IllegalArgumentException("removal needs a \"target\": addon, resourcepack, behaviourpack or world");
        }
        String name = t.get("name") instanceof String n && !n.isBlank() ? n.strip() : null;
        String uuid = t.get("uuid") instanceof String u && !u.isBlank() ? u.strip() : null;
        if (name == null && uuid == null) {
            throw new IllegalArgumentException("removal needs a \"name\"" + (target.equals("world") ? "" : " or \"uuid\""));
        }
        boolean backup = Boolean.TRUE.equals(t.get("backup"));
        Log.info("Removing " + target + " " + (name != null ? name : uuid) + " ...");
        if (target.equals("world")) {
            if (name == null) throw new IllegalArgumentException("removing a world needs a \"name\"");
            removeWorld(t, name, backup);
        } else {
            removePacks(t, target, name, uuid, backup);
        }
    }

    private static void requirePlain(String s, String what) {
        if (s.contains("/") || s.contains("\\") || s.contains("..")) {
            throw new IllegalArgumentException("\"" + what + "\" must be a plain name");
        }
    }

    /** Deletes a path, or moves it to todo/removed/ when a backup was asked for. */
    private void discard(Path p, boolean backup, String kind) throws IOException {
        if (backup) {
            Path dir = root.resolve("removed").resolve(kind);
            Files.createDirectories(dir);
            Path dst = dir.resolve(System.currentTimeMillis() + "-" + p.getFileName());
            Files.move(p, dst, StandardCopyOption.REPLACE_EXISTING);
            Log.ok("Moved " + p.getFileName() + " to " + DIR + "/removed/" + kind + "/");
        } else {
            Fs.deleteTree(p);
            Log.ok("Deleted " + p.getFileName());
        }
    }

    private void removeWorld(Map<String, Object> t, String name, boolean backup) throws IOException {
        requirePlain(name, "name");
        Path dir = server.resolve("worlds").resolve(name);
        if (!Files.isDirectory(dir)) {
            Log.warn("World '" + name + "' does not exist, nothing to remove");
            return;
        }
        if (name.equals(levelName()) && !Boolean.TRUE.equals(t.get("force"))) {
            throw new IOException("'" + name + "' is the active world (level-name). Set \"force\": true to remove it anyway");
        }
        discard(dir, backup, "world");
    }

    @SuppressWarnings("unchecked")
    private void removePacks(Map<String, Object> t, String target, String name, String uuid, boolean backup)
            throws IOException {
        boolean wantRes = target.equals("resourcepack") || target.equals("addon");
        boolean wantBeh = target.equals("behaviourpack") || target.equals("addon");
        int removed = 0;
        Set<String> uuids = new java.util.HashSet<>();
        if (uuid != null) uuids.add(uuid.toLowerCase(Locale.ROOT));

        for (String dest : PACK_DIRS.keySet()) {
            boolean res = dest.equals("resource_packs");
            boolean beh = dest.equals("behavior_packs");
            if (!(res && wantRes || beh && wantBeh || dest.startsWith("development_skin") && wantRes)) continue;
            Path base = server.resolve(dest);
            if (!Files.isDirectory(base)) continue;
            List<Path> hits = new ArrayList<>();
            try (var ds = Files.newDirectoryStream(base)) {
                for (Path p : ds) {
                    if (!Files.isDirectory(p)) continue;
                    String id = existingUuid(p);
                    boolean match = uuid != null && id != null && id.equalsIgnoreCase(uuid)
                            || name != null && (p.getFileName().toString().equalsIgnoreCase(name)
                            || name.equalsIgnoreCase(headerName(p)));
                    if (match) {
                        hits.add(p);
                        if (id != null) uuids.add(id.toLowerCase(Locale.ROOT));
                    }
                }
            }
            for (Path p : hits) {
                discard(p, backup, dest);
                removed++;
            }
        }

        // unregister from the worlds (all of them, or only "world" when given)
        String only = t.get("world") instanceof String w && !w.isBlank() ? w : null;
        if (only != null) requirePlain(only, "world");
        if (!uuids.isEmpty() && Files.isDirectory(server.resolve("worlds"))) {
            try (var ds = Files.newDirectoryStream(server.resolve("worlds"))) {
                for (Path w : ds) {
                    if (!Files.isDirectory(w) || only != null && !w.getFileName().toString().equals(only)) continue;
                    for (String file : PACK_DIRS.values()) {
                        if (file != null) unregister(w, file, uuids);
                    }
                }
            }
        }
        if (removed == 0 && uuids.isEmpty()) {
            Log.warn("No installed " + target + " matches " + (name != null ? "'" + name + "'" : uuid) + ", nothing to remove");
        }
    }

    @SuppressWarnings("unchecked")
    private static String headerName(Path packDir) {
        try {
            Map<String, Object> m = (Map<String, Object>) Json.parse(
                    Files.readString(packDir.resolve("manifest.json"), StandardCharsets.UTF_8).replace("\uFEFF", ""));
            return String.valueOf(((Map<String, Object>) m.get("header")).get("name"));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void unregister(Path worldDir, String file, Set<String> uuids) throws IOException {
        Path f = worldDir.resolve(file);
        if (!Files.isRegularFile(f)) return;
        List<Object> list = new ArrayList<>();
        try {
            if (Json.parse(Files.readString(f, StandardCharsets.UTF_8).replace("\uFEFF", "")) instanceof List<?> l) {
                list.addAll(l);
            } else {
                return;
            }
        } catch (RuntimeException e) {
            Log.warn(file + " in world '" + worldDir.getFileName() + "' is unreadable, left untouched");
            return;
        }
        int before = list.size();
        list.removeIf(o -> o instanceof Map<?, ?> mm
                && uuids.contains(String.valueOf(mm.get("pack_id")).toLowerCase(Locale.ROOT)));
        if (list.size() != before) {
            Files.writeString(f, Json.write(list, true) + "\n", StandardCharsets.UTF_8);
            Log.ok("Disabled in world '" + worldDir.getFileName() + "' (" + file + ")");
        }
    }

    // ---- packs ----

    private int importPacks(Path archive, String archiveBase, Path out, int depth, boolean enable, String world,
                            String type) throws IOException {
        unzip(archive, out);
        List<Path> packs = new ArrayList<>();
        List<Path> nested = new ArrayList<>();
        Files.walkFileTree(out, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) {
                if (Files.isRegularFile(dir.resolve("manifest.json"))) {
                    packs.add(dir);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
                if (n.endsWith(".mcpack") || n.endsWith(".zip") || n.endsWith(".mcaddon")) nested.add(f);
                return FileVisitResult.CONTINUE;
            }
        });

        int count = 0;
        for (Path p : packs) {
            String name = p.equals(out) ? archiveBase : p.getFileName().toString();
            if (installPack(p, name, enable, world, type)) count++;
        }
        if (depth < 2) {
            for (Path n : nested) {
                if (insideAny(n, packs)) continue;
                count += importPacks(n, baseName(n.getFileName().toString()),
                        out.resolveSibling(out.getFileName() + "-n" + depth + "-" + count), depth + 1,
                        enable, world, type);
            }
        }
        return count;
    }

    private static boolean insideAny(Path f, List<Path> dirs) {
        for (Path d : dirs) if (f.startsWith(d)) return true;
        return false;
    }

    @SuppressWarnings("unchecked")
    private boolean installPack(Path dir, String name, boolean enable, String world, String type) throws IOException {
        Map<String, Object> m;
        try {
            Object o = Json.parse(Files.readString(dir.resolve("manifest.json"), StandardCharsets.UTF_8).replace("\uFEFF", ""));
            m = (Map<String, Object>) o;
        } catch (RuntimeException e) {
            Log.warn("Skipping " + name + ": manifest.json is not valid JSON (" + e.getMessage() + ")");
            return false;
        }
        Map<String, Object> header = m.get("header") instanceof Map<?, ?> h ? (Map<String, Object>) h : Map.of();
        String uuid = String.valueOf(header.get("uuid"));
        List<Long> version = new ArrayList<>();
        if (header.get("version") instanceof List<?> v) for (Object x : v) if (x instanceof Number n) version.add(n.longValue());
        if (uuid.equals("null") || version.size() != 3) {
            Log.warn("Skipping " + name + ": manifest.json has no header uuid/version");
            return false;
        }

        boolean resources = false, behavior = false, skin = false;
        if (m.get("modules") instanceof List<?> mods) {
            for (Object mo : mods) {
                if (!(mo instanceof Map<?, ?> mm)) continue;
                String t = String.valueOf(mm.get("type")).toLowerCase(Locale.ROOT);
                if (t.equals("resources")) resources = true;
                else if (t.equals("skin_pack")) skin = true;
                else behavior = true;
            }
        }
        String dest = skin && !resources && !behavior ? "development_skin_packs"
                : resources && !behavior ? "resource_packs" : "behavior_packs";
        if (type.equals("resourcepack") && dest.equals("behavior_packs")) {
            Log.warn(name + " is a behaviour pack but was listed as resourcepack, installing it as a behaviour pack");
        }
        if (type.equals("behaviourpack") && dest.equals("resource_packs")) {
            Log.warn(name + " is a resource pack but was listed as behaviourpack, installing it as a resource pack");
        }

        String folder = safe(name);
        Path target = server.resolve(dest).resolve(folder);
        if (Files.exists(target)) {
            String have = existingUuid(target);
            if (have != null && !have.equalsIgnoreCase(uuid)) {
                folder = folder + "_" + uuid.substring(0, 8);
                target = server.resolve(dest).resolve(folder);
            }
        }
        Fs.deleteTree(target);
        Fs.copyTree(dir, target);
        Log.ok((dest.equals("resource_packs") ? "Resource" : dest.equals("behavior_packs") ? "Behaviour" : "Skin")
                + " pack installed: " + dest + "/" + folder);

        if (enable && !dest.equals("development_skin_packs")) {
            String file = dest.equals("resource_packs") ? "world_resource_packs.json" : "world_behavior_packs.json";
            enableInWorld(world, file, uuid, version);
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static String existingUuid(Path packDir) {
        try {
            Map<String, Object> m = (Map<String, Object>) Json.parse(
                    Files.readString(packDir.resolve("manifest.json"), StandardCharsets.UTF_8).replace("\uFEFF", ""));
            return String.valueOf(((Map<String, Object>) m.get("header")).get("uuid"));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private void enableInWorld(String world, String file, String uuid, List<Long> version) throws IOException {
        Path dir = server.resolve("worlds").resolve(world);
        Files.createDirectories(dir);
        Path f = dir.resolve(file);
        List<Object> list = new ArrayList<>();
        if (Files.isRegularFile(f)) {
            try {
                if (Json.parse(Files.readString(f, StandardCharsets.UTF_8).replace("\uFEFF", "")) instanceof List<?> l) {
                    list.addAll(l);
                }
            } catch (RuntimeException e) {
                Log.warn(file + " in world '" + world + "' was unreadable and is being replaced");
            }
        }
        list.removeIf(o -> o instanceof Map<?, ?> mm && uuid.equalsIgnoreCase(String.valueOf(mm.get("pack_id"))));
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("pack_id", uuid);
        entry.put("version", new ArrayList<Object>(version));
        list.add(entry);
        Files.writeString(f, Json.write(list, true) + "\n", StandardCharsets.UTF_8);
        Log.ok("Enabled in world '" + world + "' (" + file + ")");
    }

    // ---- worlds ----

    private void importWorld(Map<String, Object> t, Path src, String archiveBase) throws IOException {
        Path out = tmp.resolve("world");
        unzip(src, out);
        Path levelDir = findLevel(out);
        if (levelDir == null) throw new IOException("no level.dat found in " + src.getFileName());

        String name = t.get("name") instanceof String s && !s.isBlank() ? s : null;
        if (name == null) {
            Path ln = levelDir.resolve("levelname.txt");
            if (Files.isRegularFile(ln)) name = Files.readString(ln, StandardCharsets.UTF_8).strip();
        }
        if (name == null || name.isBlank()) name = archiveBase;
        name = name.replaceAll("[^A-Za-z0-9 ._-]", "_").strip();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) name = safe(archiveBase);

        Path dst = server.resolve("worlds").resolve(name);
        if (Files.exists(dst)) {
            if (!Boolean.TRUE.equals(t.get("overwrite"))) {
                throw new IOException("world '" + name + "' already exists (set \"overwrite\": true to replace it)");
            }
            Fs.deleteTree(dst);
        }
        Fs.copyTree(levelDir, dst);
        Log.ok("World installed: worlds/" + name);

        if (!Boolean.FALSE.equals(t.get("set-level"))) {
            props.put("level-name", name);
            Log.info("level-name will be set to '" + name + "'");
        }
    }

    private static Path findLevel(Path root) throws IOException {
        Path[] best = {null};
        int[] bestDepth = {Integer.MAX_VALUE};
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                if (f.getFileName().toString().equals("level.dat")) {
                    int d = root.relativize(f).getNameCount();
                    if (d < bestDepth[0]) {
                        bestDepth[0] = d;
                        best[0] = f.getParent();
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return best[0];
    }

    // ---- helpers ----

    private String levelName() throws IOException {
        String set = props.get("level-name");
        if (set != null && !set.isBlank()) return set;
        Path f = server.resolve("server.properties");
        if (Files.isRegularFile(f)) {
            for (String l : Files.readAllLines(f)) {
                String s = l.strip();
                if (s.startsWith("level-name=")) return s.substring(11).strip();
            }
        }
        return "Bedrock level";
    }

    private static String baseName(String file) {
        int i = file.lastIndexOf('.');
        return i > 0 ? file.substring(0, i) : file;
    }

    private static String safe(String s) {
        String r = s.replaceAll("[^A-Za-z0-9._-]", "_");
        return r.isEmpty() || r.equals(".") || r.equals("..") ? "pack" : r;
    }

    private static void unzip(Path archive, Path out) throws IOException {
        Files.createDirectories(out);
        Path normOut = out.toAbsolutePath().normalize();
        long total = 0;
        try (ZipFile zf = new ZipFile(archive.toFile())) {
            var entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                Path dst = normOut.resolve(e.getName().replace('\\', '/')).normalize();
                if (!dst.startsWith(normOut)) throw new IOException("unsafe path in archive: " + e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(dst);
                    continue;
                }
                Files.createDirectories(dst.getParent());
                try (InputStream in = zf.getInputStream(e)) {
                    byte[] buf = new byte[65536];
                    try (var os = Files.newOutputStream(dst)) {
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            total += n;
                            if (total > MAX_UNPACKED) throw new IOException("archive is too large when unpacked");
                            os.write(buf, 0, n);
                        }
                    }
                }
            }
        } catch (java.util.zip.ZipException e) {
            throw new IOException(archive.getFileName() + " is not a valid zip archive (" + e.getMessage() + ")");
        }
    }
}
