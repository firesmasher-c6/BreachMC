package com.firesmasher.breachmc.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * ========================================================================
 * Http
 * ========================================================================
 *
 * Small HTTP helper on java.net.http. Fetches text and downloads
 * files with retries, a .part temp file and a SHA-256 digest.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Http {
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .build();
    private static final int ATTEMPTS = 3;

    private Http() {}

    private static HttpRequest req(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", "BreachMC/1.0")
                .timeout(Duration.ofMinutes(10))
                .GET().build();
    }

    private static void backoff(int attempt) throws IOException {
        try {
            Thread.sleep(1500L * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    public static String getString(String url) throws IOException {
        IOException last = null;
        for (int i = 1; i <= ATTEMPTS; i++) {
            try {
                HttpResponse<String> r = CLIENT.send(req(url), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() / 100 == 2) return r.body();
                last = new IOException("HTTP " + r.statusCode() + " for " + url);
                // client errors (404 etc.) will not change on a retry
                if (r.statusCode() / 100 == 4 && r.statusCode() != 429) throw last;
            } catch (IOException e) {
                last = e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
            if (i < ATTEMPTS) backoff(i);
        }
        throw last;
    }

    /** Downloads to dest (via .part file). Returns the SHA-256 hex digest. */
    public static String download(String url, Path dest, String label) throws IOException {
        IOException last = null;
        for (int i = 1; i <= ATTEMPTS; i++) {
            try {
                return downloadOnce(url, dest, label);
            } catch (IOException e) {
                last = e;
                Log.warn("Download failed (" + e.getMessage() + ") attempt " + i + "/" + ATTEMPTS);
            }
            if (i < ATTEMPTS) backoff(i);
        }
        throw last;
    }

    private static String downloadOnce(String url, Path dest, String label) throws IOException {
        Path part = dest.resolveSibling(dest.getFileName() + ".part");
        Files.createDirectories(dest.toAbsolutePath().getParent());
        try {
            HttpResponse<InputStream> r = CLIENT.send(req(url), HttpResponse.BodyHandlers.ofInputStream());
            if (r.statusCode() / 100 != 2) {
                r.body().close();
                throw new IOException("HTTP " + r.statusCode() + " for " + url);
            }
            long total = r.headers().firstValueAsLong("content-length").orElse(-1);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            Log.info("Downloading " + label + (total > 0 ? " (" + Fs.human(total) + ")" : "") + " ...");
            long read = 0;
            int lastPct = 0;
            long lastMark = 0;
            byte[] buf = new byte[1 << 16];
            try (InputStream in = r.body(); OutputStream out = Files.newOutputStream(part)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    read += n;
                    if (total > 0) {
                        int pct = (int) (read * 100 / total);
                        if (pct >= lastPct + 20) {
                            lastPct = pct - pct % 20;
                            Log.info(label + " " + lastPct + "%");
                        }
                    } else if (read - lastMark >= 20L << 20) {
                        lastMark = read;
                        Log.info(label + " " + Fs.human(read));
                    }
                }
            }
            Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING);
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } finally {
            Files.deleteIfExists(part);
        }
    }
}
