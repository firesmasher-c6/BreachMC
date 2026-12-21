package com.firesmasher.breachmc.web;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * ========================================================================
 * Passwords
 * ========================================================================
 *
 * PBKDF2-HMAC-SHA256 password hashing.
 * Format: pbkdf2-sha256$iterations$salt$hash (base64url).
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Passwords {
    private static final String PREFIX = "pbkdf2-sha256";
    private static final int ITER = 210_000;
    private static final SecureRandom RNG = new SecureRandom();
    private static final String ALPHABET = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private Passwords() {}

    public static String hash(String password) {
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        byte[] h = derive(password, salt, ITER);
        Base64.Encoder e = Base64.getUrlEncoder().withoutPadding();
        return PREFIX + "$" + ITER + "$" + e.encodeToString(salt) + "$" + e.encodeToString(h);
    }

    public static boolean isHash(String s) {
        return s != null && s.startsWith(PREFIX + "$") && s.split("\\$").length == 4;
    }

    public static boolean verify(String password, String stored) {
        try {
            String[] p = stored.split("\\$");
            if (p.length != 4 || !p[0].equals(PREFIX)) return false;
            int iter = Integer.parseInt(p[1]);
            if (iter < 1000 || iter > 5_000_000) return false;
            Base64.Decoder d = Base64.getUrlDecoder();
            byte[] want = d.decode(p[3]);
            byte[] got = derive(password, d.decode(p[2]), iter);
            return MessageDigest.isEqual(want, got);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static String random(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(ALPHABET.charAt(RNG.nextInt(ALPHABET.length())));
        return sb.toString();
    }

    public static String token() {
        byte[] b = new byte[32];
        RNG.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] derive(String password, byte[] salt, int iter) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iter, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
