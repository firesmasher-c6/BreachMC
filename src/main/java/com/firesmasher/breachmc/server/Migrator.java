package com.firesmasher.breachmc.server;

import com.firesmasher.breachmc.util.Fs;
import com.firesmasher.breachmc.util.Log;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * ========================================================================
 * Migrator
 * ========================================================================
 *
 * Moves user data from a vanilla BDS folder into the Endstone server
 * folder. Endstone has no migration feature of its own, it is a
 * drop-in layer over BDS, so worlds, packs and config files are
 * carried over to a fresh Endstone-managed BDS. Binaries and
 * version-bound vanilla packs are never copied.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Migrator {
    public static final String MARKER = ".breachmc-migrated";

    private static final List<String> FILES =
            List.of("server.properties", "allowlist.json", "whitelist.json", "permissions.json");
    private static final List<String> PACK_DIRS = List.of("behavior_packs", "resource_packs");
    private static final List<String> MERGE_DIRS = List.of("config", "development_behavior_packs",
            "development_resource_packs", "development_skin_packs");

    private Migrator() {}

    public static void migrate(Path bds, Path server, boolean move, boolean fresh) throws IOException {
        Files.createDirectories(server);

        Set<String> generatedWorlds = new HashSet<>();
        if (fresh) generatedWorlds.addAll(childNames(server.resolve("worlds")));

        // Files
        for (String f : FILES) {
            Path src = bds.resolve(f);
            if (!Files.isRegularFile(src)) continue;
            Path dst = server.resolve(f);
            if (f.equals("server.properties") && Files.isRegularFile(dst)) {
                Files.copy(dst, server.resolve("server.properties.endstone-default"),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
            Log.ok("Carried over " + f);
        }

        // Worlds
        Path worldsSrc = bds.resolve("worlds");
        if (Files.isDirectory(worldsSrc)) {
            Path worldsDst = server.resolve("worlds");
            Files.createDirectories(worldsDst);
            for (String name : childNames(worldsSrc)) {
                Path src = worldsSrc.resolve(name);
                Path dst = worldsDst.resolve(name);
                if (!Files.isDirectory(src)) continue;
                String size = Fs.human(Fs.size(src));
                Fs.deleteTree(dst);
                if (move) {
                    Log.info("Moving world '" + name + "' (" + size + ") ...");
                    try {
                        Files.move(src, dst);
                    } catch (IOException e) {
                        Fs.copyTree(src, dst);
                        Fs.deleteTree(src);
                    }
                } else {
                    Log.info("Copying world '" + name + "' (" + size + ") ...");
                    Fs.copyTree(src, dst);
                }
                Log.ok("World '" + name + "' migrated");
            }
        }

        // Packs: skip anything the fresh BDS already ships (vanilla packs are version-bound)
        for (String dir : PACK_DIRS) {
            Path src = bds.resolve(dir);
            if (!Files.isDirectory(src)) continue;
            int copied = 0;
            for (String name : childNames(src)) {
                Path dst = server.resolve(dir).resolve(name);
                if (Files.exists(dst)) continue;
                Fs.copyTree(src.resolve(name), dst);
                copied++;
            }
            Log.ok(dir + ": " + copied + " custom pack(s) carried over");
        }

        for (String dir : MERGE_DIRS) {
            Path src = bds.resolve(dir);
            if (!Files.isDirectory(src)) continue;
            Fs.copyTree(src, server.resolve(dir));
            Log.ok("Carried over " + dir + "/");
        }

        // Remove the empty world that the bootstrap run generated, unless it was replaced.
        for (String name : generatedWorlds) {
            if (!Files.isDirectory(worldsSrc.resolve(name)) && !isSameAsMigrated(worldsSrc, name)) {
                Fs.deleteTree(server.resolve("worlds").resolve(name));
                Log.info("Removed bootstrap world '" + name + "'");
            }
        }

        String level = levelName(server.resolve("server.properties"));
        if (level != null && !Files.isDirectory(server.resolve("worlds").resolve(level))) {
            Log.warn("server.properties level-name is '" + level + "' but worlds/" + level
                    + " does not exist. A new world will be generated.");
        }

        Files.writeString(server.resolve(MARKER), "migrated=" + java.time.Instant.now() + "\n");
    }

    private static boolean isSameAsMigrated(Path worldsSrc, String name) {
        return Files.isDirectory(worldsSrc.resolve(name));
    }

    private static List<String> childNames(Path dir) throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) out.add(p.getFileName().toString());
        }
        return out;
    }

    private static String levelName(Path props) {
        if (!Files.isRegularFile(props)) return null;
        try (Stream<String> lines = Files.lines(props)) {
            return lines.map(String::strip)
                    .filter(l -> l.startsWith("level-name="))
                    .map(l -> l.substring("level-name=".length()).strip())
                    .findFirst().orElse(null);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
