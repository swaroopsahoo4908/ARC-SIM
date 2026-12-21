package com.arc.sim.web;

import com.arc.sim.lib.Json;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * People using Arc-Sim through a shared link. Each signs in with a user ID of their own choosing (plus the access
 * password, or the key in the link) and gets a session cookie. The ID is their workspace: their own folder under
 * {@code OpenRocket/Web Users/}, their own rockets, jobs and log. The host sees everyone on the Hosting tab and can
 * kick a user (signs them out and stops their jobs) or block them (also refuses that ID and address until unblocked).
 */
public final class Users {

    /** Seen within this long counts as connected (the page polls every second). */
    static final long CONNECTED_MS = 20_000;

    public static final class User {
        public final String id;
        final String token;
        public volatile String address;
        public volatile String agent;
        public final long signedIn = System.currentTimeMillis();
        public volatile long lastSeen = System.currentTimeMillis();
        public volatile String tab = "";
        /** Signed in on /admin: treated as the host. */
        public volatile boolean admin;
        /** Which link this browser came in through: Cloudflare, ngrok, Tailscale, network (LAN), or blank. */
        public volatile String via = "";

        User(String id, String token, String address, String agent) {
            this.id = id;
            this.token = token;
            this.address = address;
            this.agent = agent;
        }

        public boolean connected() {
            return System.currentTimeMillis() - lastSeen < CONNECTED_MS;
        }
    }

    private static final Map<String, User> byToken = new ConcurrentHashMap<>();
    private static final Set<String> blockedIds = ConcurrentHashMap.newKeySet();
    private static final Set<String> blockedAddresses = ConcurrentHashMap.newKeySet();
    private static final Map<String, String> kickedMessage = new ConcurrentHashMap<>();
    /** Session tokens the host ended, so that browser's next visit says why. */
    private static final Map<String, String> kickedTokens = new ConcurrentHashMap<>();
    private static final SecureRandom RNG = new SecureRandom();

    /** A random URL-safe token (256 bits). */
    static String newToken() {
        byte[] b = new byte[32];
        RNG.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
    private static final List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** What to stop when someone is kicked: their jobs, pages and open rockets. */
    static volatile java.util.function.Consumer<String> onKick = id -> { };

    private Users() {
    }

    /** Letters, digits, dot, dash, underscore; 2 to 32 characters. Returns null when it can't be used. */
    public static String cleanId(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (!s.matches("[A-Za-z0-9._-]{2,32}") || s.startsWith(".")) return null;
        if (s.equalsIgnoreCase("admin")) return null; // the host's sign-in on the admin page
        return s;
    }

    static boolean blocked(String id, String address) {
        return (id != null && blockedIds.contains(id.toLowerCase(Locale.ROOT))) || (address != null && blockedAddresses.contains(address));
    }

    /** Signs a user in and returns the session token for the cookie. */
    static User signInAdmin(String address, String agent) {
        User u = signIn("admin", address, agent);
        u.admin = true;
        return u;
    }

    static User signIn(String id, String address, String agent) {
        byte[] b = new byte[24];
        RNG.nextBytes(b);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        User u = new User(id, token, address, agent);
        byToken.put(token, u);
        kickedMessage.remove(id.toLowerCase(Locale.ROOT));
        System.out.println("Web user signed in: " + id + " (" + address + ")");
        changed();
        return u;
    }

    static User byToken(String token) {
        return token == null ? null : byToken.get(token);
    }

    /** Why this browser was signed out, shown on its next visit. */
    static String kickedNoteForToken(String token) {
        return token == null ? null : kickedTokens.get(token);
    }

    /** A program (X-ArcSim-Key plus X-ArcSim-User headers) acting as {@code id}: one standing session per ID. */
    static User programUser(String id, String address) {
        String token = "program:" + id.toLowerCase(Locale.ROOT);
        User u = byToken.get(token);
        if (u == null) {
            u = new User(id, token, address, "program");
            byToken.put(token, u);
            changed();
        }
        u.lastSeen = System.currentTimeMillis();
        u.address = address;
        return u;
    }

    static void signOut(String token) {
        User u = byToken.remove(token);
        if (u != null) changed();
    }

    /** Signs every session of {@code id} out and stops their work. */
    public static int kick(String id) {
        int n = 0;
        for (var it = byToken.values().iterator(); it.hasNext(); ) {
            User u = it.next();
            if (u.id.equalsIgnoreCase(id)) {
                it.remove();
                kickedTokens.put(u.token, "The host signed you out.");
                n++;
            }
        }
        kickedMessage.put(id.toLowerCase(Locale.ROOT), "The host signed you out.");
        onKick.accept(id);
        System.out.println("Web user kicked: " + id);
        changed();
        return n;
    }

    /** Kicks and refuses the ID and every address it used, until unblocked or Arc-Sim restarts. */
    public static void block(String id) {
        List<String> tokens = new ArrayList<>();
        for (User u : byToken.values()) {
            if (!u.id.equalsIgnoreCase(id)) continue;
            if (u.address != null) blockedAddresses.add(u.address);
            tokens.add(u.token);
        }
        blockedIds.add(id.toLowerCase(Locale.ROOT));
        kick(id);
        for (String t : tokens) kickedTokens.put(t, "The host blocked this user ID.");
    }

    public static void unblockAll() {
        blockedIds.clear();
        blockedAddresses.clear();
        changed();
    }

    public static List<String> blockedIds() {
        return new ArrayList<>(blockedIds);
    }

    /** One row per user ID (several browsers under one ID count once), newest activity first. */
    public static List<Map<String, Object>> list() {
        Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        List<User> all = new ArrayList<>(byToken.values());
        all.sort((a, b) -> Long.compare(b.lastSeen, a.lastSeen));
        for (User u : all) {
            Map<String, Object> r = rows.get(u.id.toLowerCase(Locale.ROOT));
            if (r == null) {
                rows.put(u.id.toLowerCase(Locale.ROOT), Json.map("id", u.id, "address", u.address, "agent", u.agent,
                        "signedIn", u.signedIn, "lastSeen", u.lastSeen, "connected", u.connected(), "tab", u.tab, "sessions", 1, "admin", u.admin, "via", u.via));
            } else {
                r.put("sessions", ((Number) r.get("sessions")).intValue() + 1);
                r.put("connected", (Boolean) r.get("connected") || u.connected());
                // One ID on both links (e.g. phone on ngrok, laptop on Cloudflare): show both.
                String v = String.valueOf(r.get("via"));
                if (!u.via.isEmpty() && !v.contains(u.via)) r.put("via", v.isEmpty() ? u.via : v + " + " + u.via);
            }
        }
        return new ArrayList<>(rows.values());
    }

    public static int connectedCount() {
        Set<String> ids = new java.util.HashSet<>();
        for (User u : byToken.values()) if (u.connected()) ids.add(u.id.toLowerCase(Locale.ROOT));
        return ids.size();
    }

    public static void addListener(Runnable r) {
        listeners.add(r);
    }

    static void changed() {
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Forgets everyone (server stopped). */
    static void clear() {
        byToken.clear();
        changed();
    }
}
