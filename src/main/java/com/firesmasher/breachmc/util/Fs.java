package com.firesmasher.breachmc.util;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.file.PathUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * ========================================================================
 * Fs
 * ========================================================================
 *
 * Thin wrappers over commons-io for deleting and copying trees.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Fs {
    private Fs() {}

    public static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) PathUtils.deleteDirectory(p);
        else Files.delete(p);
    }

    public static void copyTree(Path src, Path dst) throws IOException {
        if (Files.isDirectory(src)) {
            PathUtils.copyDirectory(src, dst, StandardCopyOption.REPLACE_EXISTING);
        } else {
            Files.createDirectories(dst.toAbsolutePath().getParent());
            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static long size(Path p) {
        try {
            return Files.isDirectory(p) ? PathUtils.sizeOfDirectory(p) : Files.size(p);
        } catch (IOException e) {
            return 0;
        }
    }

    public static String human(long bytes) {
        return FileUtils.byteCountToDisplaySize(bytes);
    }
}
