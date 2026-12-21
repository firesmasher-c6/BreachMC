package com.firesmasher.breachmc.util;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * ========================================================================
 * Tar
 * ========================================================================
 *
 * tar.gz extraction with path stripping, built on commons-compress.
 * Used to unpack the downloaded standalone Python.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Tar {
    private Tar() {}

    public static void extractTarGz(Path archive, Path dest, int strip) throws IOException {
        Path root = dest.toAbsolutePath().normalize();
        Files.createDirectories(root);
        try (TarArchiveInputStream in = new TarArchiveInputStream(
                new GzipCompressorInputStream(new BufferedInputStream(Files.newInputStream(archive), 1 << 16)))) {
            TarArchiveEntry e;
            while ((e = in.getNextEntry()) != null) {
                String rel = stripped(e.getName(), strip);
                if (rel == null) continue;
                Path t = safe(root, rel, e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(t);
                } else if (e.isSymbolicLink()) {
                    Files.createDirectories(t.getParent());
                    Files.deleteIfExists(t);
                    Files.createSymbolicLink(t, Path.of(e.getLinkName()));
                    continue;
                } else if (e.isLink()) {
                    String linkRel = stripped(e.getLinkName(), strip);
                    if (linkRel == null) continue;
                    Files.createDirectories(t.getParent());
                    Files.deleteIfExists(t);
                    Files.createLink(t, safe(root, linkRel, e.getLinkName()));
                    continue;
                } else {
                    Files.createDirectories(t.getParent());
                    Files.copy(in, t, StandardCopyOption.REPLACE_EXISTING);
                }
                chmod(t, e.getMode(), e.isDirectory());
            }
        }
    }

    private static String stripped(String name, int strip) {
        List<String> parts = new ArrayList<>();
        for (String p : name.split("/")) {
            if (!p.isEmpty() && !p.equals(".")) parts.add(p);
        }
        return parts.size() <= strip ? null : String.join("/", parts.subList(strip, parts.size()));
    }

    private static Path safe(Path root, String rel, String original) throws IOException {
        Path t = root.resolve(rel).normalize();
        if (!t.startsWith(root)) throw new IOException("Unsafe path in archive: " + original);
        return t;
    }

    private static void chmod(Path p, int mode, boolean dir) {
        int m = (mode & 0777) | (dir ? 0700 : 0600);
        Set<PosixFilePermission> s = EnumSet.noneOf(PosixFilePermission.class);
        PosixFilePermission[] all = PosixFilePermission.values(); // rwxrwxrwx order
        for (int i = 0; i < 9; i++) {
            if ((m >> (8 - i) & 1) != 0) s.add(all[i]);
        }
        try {
            Files.setPosixFilePermissions(p, s);
        } catch (IOException | UnsupportedOperationException ignored) {
            // non-POSIX filesystem
        }
    }
}
