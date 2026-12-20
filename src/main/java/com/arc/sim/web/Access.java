package com.arc.sim.web;

import com.sun.net.httpserver.HttpExchange;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The optional access password for shared and public browser mode.
 *
 * <p>Stored only as a salted PBKDF2-HMAC-SHA256 hash ({@value #ITERATIONS} iterations) in .arc-sim-access.properties,
 * never in plain text. Five wrong passwords from one visitor within {@value #WINDOW_MIN} minutes lock that visitor
 * out for the rest of the window, and {@value #MAX_FAILURES_ALL} misses from everyone together pause sign-in for all.
 */
final class Access {

    static final int ITERATIONS = 210_000;
    static final int MIN_LENGTH = 8;
    static final int MAX_FAILURES = 5;
    static final int WINDOW_MIN = 15;
    /** Misses from everyone together before sign-in pauses for all; covers a guesser who fakes many addresses. */
    static final int MAX_FAILURES_ALL = 25;
    private static final String ALL = "*";
    private static final String FIELD = "web.passwordHash";
    /** The host's own password for /admin: the Hosting tab and the long runs from any computer. */
    private static final String ADMIN_FIELD = "web.adminPasswordHash";

    private static final Map<String, Deque<Long>> failures = new ConcurrentHashMap<>();

    private Access() {
    }

    static boolean hasPassword() {
        return isHash(Secrets.get(FIELD));
    }

    static boolean hasAdminPassword() {
        return isHash(Secrets.get(ADMIN_FIELD));
    }

    private static boolean isHash(String h) {
        return h != null && h.startsWith("pbkdf2-sha256$");
    }

    /** Null or blank clears the admin password. */
    static void setAdminPassword(String password) {
        if (password == null || password.isBlank()) {
            Secrets.set(ADMIN_FIELD, null);
            return;
        }
        if (password.length() < 10) throw new IllegalArgumentException("Use at least 10 characters for the admin password.");
        Secrets.set(ADMIN_FIELD, hash(password));
    }

    static boolean checkAdmin(String password) {
        return matches(Secrets.get(ADMIN_FIELD), password);
    }

    private static String hash(String password) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        byte[] h = pbkdf2(password, salt, ITERATIONS);
        Base64.Encoder b64 = Base64.getEncoder().withoutPadding();
        return "pbkdf2-sha256$" + ITERATIONS + "$" + b64.encodeToString(salt) + "$" + b64.encodeToString(h);
    }

    /** Null or blank clears the password. */
    static void setPassword(String password) {
        if (password == null || password.isBlank()) {
            Secrets.set(FIELD, null);
            return;
        }
        if (password.length() < MIN_LENGTH) {
            throw new IllegalArgumentException("Use at least " + MIN_LENGTH + " characters for the Arc-Sim password.");
        }
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        byte[] hash = pbkdf2(password, salt, ITERATIONS);
        Base64.Encoder b64 = Base64.getEncoder().withoutPadding();
        Secrets.set(FIELD, "pbkdf2-sha256$" + ITERATIONS + "$" + b64.encodeToString(salt) + "$" + b64.encodeToString(hash));
        failures.clear();
    }

    static boolean check(String password) {
        return matches(Secrets.get(FIELD), password);
    }

    private static boolean matches(String stored, String password) {
        if (password == null) return false;
        if (stored == null || !stored.startsWith("pbkdf2-sha256$")) return false;
        String[] p = stored.split("\\$");
        if (p.length != 4) return false;
        try {
            int iter = Integer.parseInt(p[1]);
            byte[] salt = Base64.getDecoder().decode(p[2]);
            byte[] want = Base64.getDecoder().decode(p[3]);
            return MessageDigest.isEqual(want, pbkdf2(password, salt, iter));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 unavailable", e);
        }
    }

    /** The visitor's address as the tunnel reports it (Cloudflare, then proxies), else the socket address. */
    static String clientId(HttpExchange ex) {
        var h = ex.getRequestHeaders();
        String id = h.getFirst("CF-Connecting-IP");
        if (id == null) {
            String xff = h.getFirst("X-Forwarded-For");
            if (xff != null) id = xff.split(",")[0].trim();
        }
        if (id == null) id = h.getFirst("X-Real-IP");
        return id != null ? id : ex.getRemoteAddress().getAddress().getHostAddress();
    }

    /** Seconds this visitor still has to wait, or 0. */
    static long lockedForSeconds(String client) {
        return Math.max(locked(client, MAX_FAILURES), locked(ALL, MAX_FAILURES_ALL));
    }

    private static long locked(String id, int max) {
        Deque<Long> d = failures.get(id);
        if (d == null) return 0;
        long now = System.currentTimeMillis(), window = WINDOW_MIN * 60_000L;
        synchronized (d) {
            while (!d.isEmpty() && now - d.peekFirst() > window) d.pollFirst();
            if (d.size() < max) return 0;
            return Math.max(1, (d.peekFirst() + window - now) / 1000);
        }
    }

    static void recordFailure(String client) {
        add(client, MAX_FAILURES);
        add(ALL, MAX_FAILURES_ALL);
    }

    private static void add(String id, int max) {
        Deque<Long> d = failures.computeIfAbsent(id, k -> new ArrayDeque<>());
        synchronized (d) {
            d.addLast(System.currentTimeMillis());
            while (d.size() > max) d.pollFirst();
        }
    }

    static void recordSuccess(String client) {
        failures.remove(client);
    }
}
