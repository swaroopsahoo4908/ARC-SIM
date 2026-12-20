package com.arc.sim.web;

import com.arc.sim.*;
import com.arc.sim.lib.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.document.Simulation;
import info.openrocket.core.file.GeneralRocketLoader;
import info.openrocket.core.file.GeneralRocketSaver;
import info.openrocket.core.material.Material;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.*;
import info.openrocket.core.simulation.FlightData;
import info.openrocket.core.simulation.FlightDataBranch;
import info.openrocket.core.simulation.FlightDataType;
import info.openrocket.core.simulation.FlightEvent;

import java.awt.Desktop;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Browser mode: the whole app (engines, builder, library, data viewer, exporter) behind a local JSON API with a
 * single-page UI served from the jar. By default it listens on 127.0.0.1 only. With sharing on it listens on every
 * network interface and lets other computers in when they present the share key (link ?key=..., then a cookie).
 * Requests that arrive through a proxy or tunnel count as remote even when they come from this computer. Files are
 * read and written inside the app folder.
 *
 * <p>Start with {@code java -jar ArcSim.jar --web [port]} or File &gt; Open Browser Mode in the desktop app.
 */
public final class WebServer {

    public static final int DEFAULT_PORT = 8765;

    private static WebServer running;

    private final HttpServer server;
    private final File appDir;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    /** One rocket open in the browser. */
    static final class Session {
        final String id;
        final RocketBuilderModel model;
        File file;
        boolean dirty;
        /** Web user who opened it; null = the host. */
        String owner;

        Session(String id, RocketBuilderModel model, File file) {
            this.id = id;
            this.model = model;
            this.file = file;
        }
    }

    /** Listening on every interface (other computers on the network can connect). */
    private final boolean lan;
    /** Key other computers must present; null means only this computer is served. Replaced when the password changes. */
    private volatile String shareKey;

    private WebServer(int port, boolean lan, boolean keyed) throws IOException {
        Users.onKick = id -> {
            Jobs.cancelOwner(id);
            Views.dropOwner(id);
            sessions.values().removeIf(x -> id.equalsIgnoreCase(x.owner));
        };
        this.appDir = AppConfig.appDir().getCanonicalFile();
        this.lan = lan;
        this.shareKey = keyed ? shareKey() : null;
        this.server = HttpServer.create(lan ? new InetSocketAddress(port) : new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "arc-sim-web");
            t.setDaemon(true);
            return t;
        }));
    }

    /** Starts (once per JVM) and returns the local URL, keeping whatever sharing is already on. */
    public static synchronized String start(int port) throws IOException {
        return running == null ? start(port, false) : localUrl();
    }

    /**
     * Starts for this computer only ({@code share} false) or on the network with a key ({@code share} true) and
     * returns the local URL. Changing mode restarts the server on the same port, which also stops any tunnel.
     */
    public static synchronized String start(int port, boolean share) throws IOException {
        return start(port, share, share);
    }

    private static synchronized String start(int port, boolean lan, boolean keyed) throws IOException {
        if (running != null && (running.lan != lan || (running.shareKey != null) != keyed)) stop();
        if (running == null) {
            LogBuffer.install();
            info.openrocket.core.startup.OpenRocketCore.initialize();
            running = new WebServer(port, lan, keyed);
            running.server.start();
            System.out.println("Arc-Sim browser mode at " + localUrl());
            if (lan) {
                System.out.println("Shared on your network. Send one of these links (it carries the access key):");
                for (String u : shareUrls()) System.out.println("  " + u);
                System.out.println("Anyone with the link can run simulations and read or change rocket files in OpenRocket/ and motors/.");
            }
        }
        return localUrl();
    }

    private static String localUrl() {
        return "http://127.0.0.1:" + running.server.getAddress().getPort() + "/";
    }

    /** On the local network (LAN or Tailscale). */
    public static synchronized boolean isShared() {
        return running != null && running.lan;
    }

    /** Links for other computers, one per IPv4 address of this machine, each with the share key. Empty when not shared. */
    public static synchronized List<String> shareUrls() {
        List<String> out = new ArrayList<>();
        if (running == null || !running.lan) return out;
        int port = running.server.getAddress().getPort();
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address && !a.isLinkLocalAddress()) {
                        out.add("http://" + a.getHostAddress() + ":" + port + "/?key=" + running.shareKey);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /**
     * Server mode ({@code server} command): Arc-Sim runs on a machine of its own behind a tunnel, with no window and
     * no trusted "this computer". Every request is a visitor's, and the host signs in on /admin.
     */
    static volatile boolean serverMode;
    /** Server mode: the public address as configured (e.g. https://arcsim.dpdns.org), shown on the Hosting tab. */
    static volatile String serverAddress;

    public static boolean serverMode() {
        return serverMode;
    }

    /** The share key, kept in .arc-sim-access.properties so a link sent once keeps working; new key with {@link #newShareKey()}. */
    private static String shareKey() {
        String k = Secrets.get("web.shareKey");
        return k != null && k.matches("[A-Za-z0-9_-]{16,}") ? k : newShareKey();
    }

    /** Makes and saves a fresh share key; old links stop working once the server restarts. */
    public static String newShareKey() {
        byte[] b = new byte[18];
        new java.security.SecureRandom().nextBytes(b);
        String k = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        Secrets.set("web.shareKey", k);
        return k;
    }

    public static synchronized void stop() {
        Tunnel.stop();
        Funnel.stop();
        Ngrok.stop();
        if (running != null) {
            running.server.stop(0);
            running = null;
        }
        Users.clear();
    }

    /** Port the server listens on, or -1 when it isn't running. */
    public static synchronized int port() {
        return running == null ? -1 : running.server.getAddress().getPort();
    }

    /** The share key while other computers may connect, else null. */
    public static synchronized String currentShareKey() {
        return running == null ? null : running.shareKey;
    }

    /**
     * Opens a Cloudflare tunnel to this server and returns the public link with the share key. The server keeps
     * listening on 127.0.0.1 only (unless LAN sharing is also on), so the tunnel is the only way in from outside.
     *
     * @param tunnel     null for a quick tunnel (random https://*.trycloudflare.com address, no account), or the
     *                   name of a tunnel made with {@code cloudflared tunnel create}
     * @param hostname   the public hostname routed to that named tunnel (e.g. arcsim.example.org); ignored for quick
     * @param allowedMail comma-separated emails or @domains; quick tunnels then ask visitors for a one-time PIN
     */
    public static synchronized String startPublic(int port, String tunnel, String hostname, String allowedMail) throws Exception {
        boolean lan = running != null && running.lan;
        start(port, lan, true);
        String url = Tunnel.start(port(), tunnel, hostname, allowedMail);
        String link = url + "/?key=" + currentShareKey();
        System.out.println("Public link (Cloudflare): " + link);
        System.out.println("Visitors from this link reach only OpenRocket/ and motors/ and cannot change settings.");
        return link;
    }

    /**
     * Fixed public address through Tailscale Funnel ({@code https://<computer>.<tailnet>.ts.net}). Keeps Arc-Sim on
     * 127.0.0.1 (unless LAN sharing is on). Returns the address; with an access password set, send it as is and
     * visitors sign in, otherwise the returned link carries the key.
     */
    public static synchronized String startFunnel(int port) throws Exception {
        boolean lan = running != null && running.lan;
        start(port, lan, true);
        String url = Funnel.start(port());
        String link = Access.hasPassword() ? url + "/" : url + "/?key=" + currentShareKey();
        System.out.println("Fixed public address (Tailscale Funnel): " + link
                + (Access.hasPassword() ? "  (password protected)" : "  (set a password to share the plain address)"));
        return link;
    }

    /**
     * Fixed public address through ngrok's free dev domain ({@code https://<name>.ngrok-free.dev}). Same rules as
     * {@link #startFunnel}: Arc-Sim stays on 127.0.0.1 and visitors sign in with the password (or use the key link).
     */
    public static synchronized String startNgrok(int port) throws Exception {
        boolean lan = running != null && running.lan;
        start(port, lan, true);
        String url = Ngrok.start(port());
        String link = Access.hasPassword() ? url + "/" : url + "/?key=" + currentShareKey();
        System.out.println("Fixed public address (ngrok): " + link
                + (Access.hasPassword() ? "  (password protected)" : "  (set a password to share the plain address)"));
        return link;
    }

    /**
     * Fixed public address through a Cloudflare named tunnel on a domain you control (a free one works, e.g.
     * {@code arcsim.dpdns.org}): no data cap and no warning page. Set up once with {@link CloudflareSetup}. Same
     * rules as {@link #startNgrok}: Arc-Sim stays on 127.0.0.1 and visitors sign in with the password.
     */
    public static synchronized String startCloudflareFixed(int port, String tunnel, String hostname) throws Exception {
        boolean lan = running != null && running.lan;
        start(port, lan, true);
        String url = Tunnel.start(port(), tunnel, hostname, null);
        String link = Access.hasPassword() ? url + "/" : url + "/?key=" + currentShareKey();
        System.out.println("Fixed public address (Cloudflare): " + link
                + (Access.hasPassword() ? "  (password protected)" : "  (set a password to share the plain address)"));
        return link;
    }

    /**
     * Turns the public address off but keeps browser mode on this computer: closes ngrok and the Cloudflare tunnel,
     * signs every web user out and stops their jobs.
     */
    public static synchronized void stopHosting() {
        Ngrok.stop();
        Tunnel.stop();
        Jobs.cancelRemote();
        Users.clear();
    }

    public static boolean hasPassword() {
        return Access.hasPassword();
    }

    /** Closes the Cloudflare tunnel; the server keeps running in its current mode. */
    public static synchronized void stopPublic() {
        Tunnel.stop();
    }

    public static void openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Exception e) {
            System.out.println("Open " + url + " in your browser.");
        }
    }

    /**
     * Headless entry point: {@code web [port] [--no-browser] [--share | --keyed] [--new-key] [--ngrok | --funnel]
     * [--public [--allow EMAILS] [--tunnel NAME --hostname HOST]]}.
     */
    public static void main(String[] args) throws Exception {
        List<String> a = Arrays.asList(args);
        System.setProperty("java.awt.headless", String.valueOf(a.contains("--no-browser")));
        // The rocket preview and other views are the desktop app's own components; draw them in its look.
        try {
            javax.swing.SwingUtilities.invokeAndWait(Theme::installClassic);
        } catch (Throwable ignored) {
        }
        int port = DEFAULT_PORT;
        for (String s : args) if (s.matches("\\d+")) port = Integer.parseInt(s);
        if (a.contains("--new-key")) newShareKey();
        // --keyed: key required for anything not from this computer, but still bound to 127.0.0.1. For putting your
        // own tunnel in front (Tailscale Funnel, ngrok, ...): the tunnel's traffic is remote and must bring the key.
        boolean keyedOnly = (a.contains("--keyed") || a.contains("--funnel") || a.contains("--ngrok") || a.contains("--public"))
                && !a.contains("--share");
        String url = keyedOnly ? start(port, false, true) : start(port, a.contains("--share"));
        if (a.contains("--keyed")) {
            System.out.println("Key required from other computers. Send your tunnel's address with this on the end: /?key=" + currentShareKey());
        }
        if (a.contains("--public")) {
            startPublic(port, arg(a, "--tunnel"), arg(a, "--hostname"), arg(a, "--allow"));
        }
        if (a.contains("--ngrok")) startNgrok(port);
        if (a.contains("--funnel")) {
            try {
                startFunnel(port);
            } catch (Funnel.NeedsApproval na) {
                System.out.println(na.getMessage());
                openBrowser(na.approveUrl);
            }
        }
        if (!a.contains("--no-browser")) openBrowser(url);
        System.out.println("Press Ctrl+C to stop.");
        Thread.currentThread().join();
    }

    /**
     * {@code server [port] [--bind-all] [--address URL]}: the full web app on a machine of its own. No window, every
     * request is a visitor's (signed in with a user ID and the site password), and the host signs in on /admin for
     * the Hosting tab and every engine. Put a tunnel or reverse proxy in front (cloudflared to 127.0.0.1:port).
     */
    public static void server(String[] args) throws Exception {
        List<String> a = Arrays.asList(args);
        System.setProperty("java.awt.headless", "true");
        System.setProperty("arcsim.server", "true");
        serverMode = true;
        try {
            javax.swing.SwingUtilities.invokeAndWait(Theme::installClassic);
        } catch (Throwable ignored) {
        }
        int port = DEFAULT_PORT;
        for (String s : args) if (s.matches("\\d+")) port = Integer.parseInt(s);
        String addr = arg(a, "--address");
        if (addr == null) addr = System.getenv("ARCSIM_ADDRESS");
        serverAddress = addr == null ? null : addr.replaceAll("/+$", "");
        start(port, a.contains("--bind-all"), true);
        System.out.println("Arc-Sim server on port " + port + (a.contains("--bind-all") ? " (all interfaces)" : " (127.0.0.1)")
                + ", data in " + AppConfig.appDir());
        Jobs.atOnce(); // loads the job settings (server defaults) before they are printed
        System.out.printf("Web: %d of %d cores, %d MB memory budget, Java heap %d MB.%n", CpuLimit.webCores(), CpuLimit.TOTAL,
                Jobs.memoryBudgetMb(), Runtime.getRuntime().maxMemory() / 1048576);
        if (!Access.hasPassword()) System.out.println("No site password yet: visitors need the key link. Set one: java -jar ArcSim.jar password");
        if (!Access.hasAdminPassword()) System.out.println("No admin password yet, so /admin is closed. Set one: java -jar ArcSim.jar admin-password");
        if (serverAddress != null) System.out.println("Visitors: " + serverAddress + "/   Host: " + serverAddress + "/admin");
        Thread.currentThread().join();
    }

    public static void setAdminPassword(String password) {
        Access.setAdminPassword(password);
    }

    private static String arg(List<String> a, String flag) {
        int i = a.indexOf(flag);
        return i >= 0 && i + 1 < a.size() ? a.get(i + 1) : null;
    }

    // =================================================================================================== plumbing

    static final class HttpError extends RuntimeException {
        final int code;

        HttpError(int code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    private static final class Req {
        final HttpExchange ex;
        final String method;
        final String[] parts;
        final Map<String, String> q = new LinkedHashMap<>();
        boolean local;
        private byte[] body;

        Req(HttpExchange ex) {
            this.ex = ex;
            this.method = ex.getRequestMethod();
            String path = ex.getRequestURI().getRawPath();
            String[] raw = path.replaceAll("^/+|/+$", "").split("/");
            parts = new String[raw.length];
            for (int i = 0; i < raw.length; i++) parts[i] = URLDecoder.decode(raw[i], StandardCharsets.UTF_8);
            String query = ex.getRequestURI().getRawQuery();
            if (query != null) {
                for (String kv : query.split("&")) {
                    int i = kv.indexOf('=');
                    String k = URLDecoder.decode(i < 0 ? kv : kv.substring(0, i), StandardCharsets.UTF_8);
                    String v = i < 0 ? "" : URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
                    q.put(k, v);
                }
            }
        }

        byte[] bytes() throws IOException {
            if (body == null) {
                try (InputStream in = ex.getRequestBody()) {
                    body = in.readAllBytes();
                }
                if (body.length > 64L * 1024 * 1024) throw new HttpError(413, "Upload too large.");
            }
            return body;
        }

        Map<String, Object> json() throws IOException {
            byte[] b = bytes();
            if (b.length == 0) return new LinkedHashMap<>();
            return Json.obj(Json.parse(new String(b, StandardCharsets.UTF_8)));
        }

        String part(int i) {
            return i < parts.length ? parts[i] : "";
        }

        String q(String k, String def) {
            String v = q.get(k);
            return v == null || v.isEmpty() ? def : v;
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        Req r = new Req(ex);
        try {
            r.local = isLocal(ex);
            REMOTE.set(!r.local);
            // The sign-in page shows the app icon before anyone has signed in.
            if (!r.local && !("icon.png".equals(r.part(0)) && "GET".equals(r.method))) {
                admitRemote(ex, r);
                Users.User u = USER.get();
                if (u != null && u.admin) {
                    // The host signed in on the admin page (server mode): same rights as a browser on the host itself.
                    r.local = true;
                    REMOTE.set(false);
                } else if (u != null) {
                    Jobs.REQUEST_OWNER.set(u.id);
                    LogBuffer.OWNER.set(u.id);
                }
            }
            if ("api".equals(r.part(0))) {
                if (!"GET".equals(r.method)) {
                    // Writes only from this app's own page: the Origin must be this server as the browser reached it.
                    String origin = ex.getRequestHeaders().getFirst("Origin");
                    String host = ex.getRequestHeaders().getFirst("Host");
                    boolean sameOrigin = origin == null
                            || (host != null && (origin.equals("http://" + host) || origin.equals("https://" + host)))
                            || (r.local && (origin.startsWith("http://127.0.0.1:") || origin.startsWith("http://localhost:")));
                    if (!sameOrigin) throw new HttpError(403, "Cross-site request refused.");
                }
                Object out = api(r);
                if (out instanceof byte[][] file && new String(file[0], StandardCharsets.UTF_8).equals("none")) {
                    send(ex, 204, "image/png", new byte[0], null);
                } else if (out instanceof byte[][] file) {
                    send(ex, 200, new String(file[0], StandardCharsets.UTF_8), file[1], new String(file[2], StandardCharsets.UTF_8));
                } else {
                    sendJson(ex, 200, out);
                }
            } else {
                serveStatic(ex, r);
            }
        } catch (Handled done) {
            // response already written
        } catch (HttpError e) {
            sendJson(ex, e.code, Json.map("error", e.getMessage()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            sendJson(ex, 400, Json.map("error", e.getMessage()));
        } catch (Throwable e) {
            e.printStackTrace();
            try {
                sendJson(ex, 500, Json.map("error", e.toString()));
            } catch (Exception ignored) {
            }
        } finally {
            REMOTE.remove();
            USER.remove();
            Jobs.REQUEST_OWNER.remove();
            LogBuffer.OWNER.remove();
            ex.close();
        }
    }

    /**
     * This computer, reached directly: loopback address, a localhost Host header and no proxy headers. A tunnel or
     * reverse proxy running here connects from loopback too, so its forwarding headers or public Host mark it remote.
     */
    private static boolean isLocal(HttpExchange ex) {
        // On a server nothing is "this computer": the tunnel connects from loopback, and so could anything else on the
        // machine. The host signs in on /admin instead.
        if (serverMode) return false;
        if (!ex.getRemoteAddress().getAddress().isLoopbackAddress()) return false;
        var h = ex.getRequestHeaders();
        for (String k : List.of("X-Forwarded-For", "X-Forwarded-Host", "Forwarded", "X-Real-IP", "CF-Connecting-IP")) {
            if (h.containsKey(k)) return false;
        }
        String host = h.getFirst("Host");
        if (host == null) return true;
        String name = host.replaceAll(":\\d+$", "").replaceAll("^\\[|\\]$", "");
        return name.equals("127.0.0.1") || name.equals("localhost") || name.equals("::1");
    }

    /** Lets a remote browser in with the share key (query, cookie or X-ArcSim-Key header), else 403. */
    /** Thrown after a response has already been written (login page, redirect); ends the request quietly. */
    private static final class Handled extends RuntimeException {
        Handled() {
            super(null, null, false, false);
        }
    }

    /** The signed-in web user of this request; null for this computer. */
    static final ThreadLocal<Users.User> USER = new ThreadLocal<>();

    private static String requireUser() {
        String u = user();
        if (u == null) throw new HttpError(401, "Sign in first.");
        return u;
    }

    private static String user() {
        Users.User u = USER.get();
        return u == null ? null : u.id;
    }

    private static boolean keyMatches(String given, String key) {
        return given != null && key != null && java.security.MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8),
                key.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Lets a remote browser in. Everyone signs in with a user ID of their own; the credential is the key from the link
     * (query, cookie or X-ArcSim-Key header) or, when one is set, the access password. Signing in sets a session
     * cookie, which is what every later request carries. Programs may send X-ArcSim-Key and X-ArcSim-User instead.
     */
    private void admitRemote(HttpExchange ex, Req r) throws IOException {
        String key = shareKey;
        if (key == null) {
            throw new HttpError(403, "Arc-Sim browser mode only answers the computer it runs on. Start it with --share "
                    + "(or File > Share Browser Mode) to let others in.");
        }
        String address = Access.clientId(ex);
        if ("admin".equals(r.part(0)) && r.parts.length == 1) {
            adminLogin(ex, r, address);
            throw new Handled();
        }
        if ("login".equals(r.part(0))) {
            login(ex, r, key, address);
            throw new Handled();
        }
        String token = cookie(ex, "arcsim_session");
        if ("logout".equals(r.part(0))) {
            if (token != null) Users.signOut(token);
            ex.getResponseHeaders().add("Set-Cookie", "arcsim_session=; Path=/; Max-Age=0");
            ex.getResponseHeaders().set("Location", "/");
            ex.sendResponseHeaders(303, -1);
            throw new Handled();
        }
        Users.User u = Users.byToken(token);
        if (u != null && !Users.blocked(u.id, address)) {
            u.lastSeen = System.currentTimeMillis();
            u.address = address;
            String tab = ex.getRequestHeaders().getFirst("X-ArcSim-Tab");
            if (tab != null) u.tab = tab.length() > 60 ? tab.substring(0, 60) : tab;
            USER.set(u);
            return;
        }
        String given = r.q.get("key");
        boolean fromQuery = given != null;
        String header = ex.getRequestHeaders().getFirst("X-ArcSim-Key");
        if (given == null) given = header;
        if (given == null) given = cookie(ex, "arcsim_key");
        boolean keyOk = keyMatches(given, key);
        if (keyOk && fromQuery) setKeyCookie(ex, key);
        if (keyOk && header != null) {
            String id = Users.cleanId(ex.getRequestHeaders().getFirst("X-ArcSim-User"));
            if (id != null && !Users.blocked(id, address)) {
                USER.set(Users.programUser(id, address));
                return;
            }
        }
        String note = token == null ? null : Users.kickedNoteForToken(token);
        if (note != null && "api".equals(r.part(0))) throw new HttpError(401, note);
        if (!"api".equals(r.part(0)) && (keyOk || Access.hasPassword())) {
            sendLoginPage(ex, 200, note, !keyOk && Access.hasPassword(), fromQuery ? given : null);
            throw new Handled();
        }
        if (keyOk || Access.hasPassword()) throw new HttpError(401, note != null ? note : "Sign in at this address first.");
        throw new HttpError(403, "Arc-Sim: this link needs the share key. Ask the person running it for the full link.");
    }

    private static String cookie(HttpExchange ex, String name) {
        String cookies = ex.getRequestHeaders().getFirst("Cookie");
        if (cookies == null) return null;
        String found = null;
        for (String c : cookies.split(";")) {
            String t = c.trim();
            if (t.startsWith(name + "=")) found = t.substring(name.length() + 1);
        }
        return found;
    }

    private static boolean byName(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        String name = host == null ? "" : host.replaceAll(":\\d+$", "");
        return !name.isEmpty() && !name.matches("[0-9.]+|\\[.*\\]|localhost");
    }

    /** Cookie carrying the key. Secure whenever the browser came in by name (every tunnel is https). */
    private static void setKeyCookie(HttpExchange ex, String key) {
        ex.getResponseHeaders().add("Set-Cookie", "arcsim_key=" + key + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=2592000"
                + (byName(ex) ? "; Secure" : ""));
    }

    /**
     * POST /login with user=...&password=... (or the key from the link): checks them, with a lockout after repeated
     * wrong passwords, signs the user in and sets the session cookie.
     */
    private void login(HttpExchange ex, Req r, String key, String address) throws IOException {
        boolean keyCookie = keyMatches(cookie(ex, "arcsim_key"), key);
        if (!"POST".equals(r.method)) {
            sendLoginPage(ex, 200, null, !keyCookie && Access.hasPassword(), null);
            return;
        }
        Map<String, String> form = new LinkedHashMap<>();
        for (String kv : new String(r.bytes(), StandardCharsets.UTF_8).split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) form.put(kv.substring(0, i), URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        boolean keyOk = keyCookie || keyMatches(form.get("key"), key);
        boolean needPw = !keyOk && Access.hasPassword();
        if (!keyOk && !Access.hasPassword()) throw new HttpError(403, "Arc-Sim: this link needs the share key.");
        String id = Users.cleanId(form.get("user"));
        if (id == null) {
            sendLoginPage(ex, 400, "Pick a user ID: 2 to 32 letters, digits, dots, dashes or underscores.", needPw, form.get("key"));
            return;
        }
        if (Users.blocked(id, address)) {
            sendLoginPage(ex, 403, "The host has blocked this user ID.", needPw, form.get("key"));
            return;
        }
        if (needPw) {
            long wait = Access.lockedForSeconds(address);
            if (wait > 0) {
                sendLoginPage(ex, 429, "Too many wrong tries. Wait " + Math.max(1, wait / 60) + " min and try again.", true, null);
                return;
            }
            String pw = form.get("password");
            if (pw == null || !Access.check(pw)) {
                Access.recordFailure(address);
                try {
                    Thread.sleep(600); // slows guessing a little more; the lockout does the real work
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                sendLoginPage(ex, 401, "Wrong password.", true, null);
                return;
            }
            Access.recordSuccess(address);
        }
        Users.User u = Users.signIn(id, address, ex.getRequestHeaders().getFirst("User-Agent"));
        ex.getResponseHeaders().add("Set-Cookie", "arcsim_session=" + u.token + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=2592000"
                + (byName(ex) ? "; Secure" : ""));
        if (keyOk) setKeyCookie(ex, key);
        ex.getResponseHeaders().set("Location", "/");
        ex.sendResponseHeaders(303, -1);
    }

    /** The sign-in page, in the app's look: a user ID, and the password unless the link's key already vouches. */
    private static void sendLoginPage(HttpExchange ex, int code, String message, boolean askPassword, String key) throws IOException {
        String html = page("/login", askPassword ? "This Arc-Sim is password protected." : "Pick a user ID to start.",
                "<label for=\"u\">User ID:</label><input id=\"u\" name=\"user\" autofocus autocomplete=\"username\" required pattern=\"[A-Za-z0-9._-]{2,32}\">"
                        + (askPassword ? "<label for=\"p\">Password:</label><input id=\"p\" type=\"password\" name=\"password\" autocomplete=\"current-password\" required>" : "")
                        + (key == null ? "" : "<input type=\"hidden\" name=\"key\" value=\"" + key.replaceAll("[^A-Za-z0-9_-]", "") + "\">"),
                "Your user ID keeps your rockets, runs and files apart from everyone else's. Use the same one next time to get them back.",
                message, "Sign In");
        ex.getResponseHeaders().set("X-ArcSim-Login", "1"); // the page's service worker must not keep this as the app
        send(ex, code, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8), null);
    }

    /** /admin: the host signs in with the admin password and is then treated as a browser on the host itself. */
    private void adminLogin(HttpExchange ex, Req r, String address) throws IOException {
        if (!Access.hasAdminPassword()) {
            sendAdminPage(ex, 403, "No admin password is set. On the server run: java -jar ArcSim.jar admin-password");
            return;
        }
        if (!"POST".equals(r.method)) {
            sendAdminPage(ex, 200, null);
            return;
        }
        long wait = Access.lockedForSeconds(address);
        if (wait > 0) {
            sendAdminPage(ex, 429, "Too many wrong tries. Wait " + Math.max(1, wait / 60) + " min and try again.");
            return;
        }
        String pw = null;
        for (String kv : new String(r.bytes(), StandardCharsets.UTF_8).split("&")) {
            int i = kv.indexOf('=');
            if (i > 0 && kv.substring(0, i).equals("password")) pw = URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
        }
        if (!Access.checkAdmin(pw)) {
            Access.recordFailure(address);
            try {
                Thread.sleep(800);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            sendAdminPage(ex, 401, "Wrong admin password.");
            return;
        }
        Access.recordSuccess(address);
        Users.User u = Users.signInAdmin(address, ex.getRequestHeaders().getFirst("User-Agent"));
        ex.getResponseHeaders().add("Set-Cookie", "arcsim_session=" + u.token + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=604800"
                + (byName(ex) ? "; Secure" : ""));
        ex.getResponseHeaders().set("Location", "/");
        ex.sendResponseHeaders(303, -1);
    }

    /** The host's sign-in (server mode): the admin password only. */
    private static void sendAdminPage(HttpExchange ex, int code, String message) throws IOException {
        String html = page("/admin", "Host sign-in: the Hosting tab and every engine.",
                "<label for=\"p\">Admin password:</label><input id=\"p\" type=\"password\" name=\"password\" autofocus autocomplete=\"current-password\" required>",
                "This is the admin password set on the server (java -jar ArcSim.jar admin-password), not the visitors' password.",
                message, "Sign In");
        ex.getResponseHeaders().set("X-ArcSim-Login", "1"); // the page's service worker must not keep this as the app
        ex.getResponseHeaders().set("X-ArcSim-Login", "1");
        send(ex, code, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8), null);
    }

    private static String page(String action, String sub, String fields, String hint, String message, String button) {
        return """
                <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Arc-Sim sign in</title><link rel="icon" href="/icon.png"><style>
                body{margin:0;min-height:100vh;display:grid;place-items:center;background:#eeeeee;color:#333;font:12px "Lucida Grande","Lucida Sans Unicode","DejaVu Sans",Verdana,sans-serif}
                .dlg{background:#eeeeee;border:1px solid #8e8e8e;box-shadow:0 8px 30px rgba(0,0,0,.25);width:330px}
                .title{height:22px;line-height:22px;text-align:center;background:linear-gradient(#ebebeb,#d5d5d5);border-bottom:1px solid #a8a8a8}
                form{padding:14px 16px 14px;display:grid;grid-template-columns:max-content 1fr;gap:8px 8px;align-items:center}
                .head{grid-column:1/-1;display:flex;gap:10px;align-items:center;margin-bottom:4px}.head img{width:40px;height:40px}
                .head b{font-size:14px}.head p{margin:2px 0 0;color:#808080}
                input{height:22px;border:1px solid #7a8a99;background:#fff;padding:1px 3px;font:inherit}
                .btns{grid-column:1/-1;display:flex;justify-content:flex-end}
                button{height:25px;padding:0 18px;border:1px solid #7a8a99;background:linear-gradient(#dde8f3,#fff 30%,#b8cfe5);box-shadow:inset 1px 1px 0 #fff;font:inherit;color:#333}
                button:active{background:#b8cfe5}.hint{grid-column:1/-1;color:#808080;font-style:italic}
                .err{grid-column:1/-1;color:#b01c2e;margin:0}</style></head><body><div class="dlg"><div class="title">Arc-Sim</div>
                <form method="post" action="{{ACTION}}"><div class="head"><img src="/icon.png" alt=""><div><b>Arc-Sim browser mode</b>
                <p>{{SUB}}</p></div></div>
                {{FIELDS}}<div class="hint">{{HINT}}</div>
                {{MESSAGE}}<div class="btns"><button type="submit">Sign In</button></div></form></div></body></html>
                """.replace("{{ACTION}}", action).replace("{{SUB}}", sub).replace("{{FIELDS}}", fields).replace("{{HINT}}", hint)
                .replace("{{MESSAGE}}", message == null ? "" : "<p class=\"err\">" + message.replace("<", "&lt;") + "</p>")
                .replace("Sign In</button>", button + "</button>");
    }

    /** Sets (or with null/blank clears) the access password and replaces the key, so every visitor signs in again. */
    public static synchronized void setPassword(String password) {
        Access.setPassword(password);
        String k = newShareKey();
        if (running != null && running.shareKey != null) running.shareKey = k;
    }

    private static byte[][] file(String contentType, byte[] data, String downloadName) {
        return new byte[][]{contentType.getBytes(StandardCharsets.UTF_8), data,
                (downloadName == null ? "" : downloadName).getBytes(StandardCharsets.UTF_8)};
    }

    private static void send(HttpExchange ex, int code, String type, byte[] data, String downloadName) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        if (downloadName != null && !downloadName.isEmpty()) {
            ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + downloadName.replace("\"", "") + "\"");
        }
        ex.sendResponseHeaders(code, data.length == 0 ? -1 : data.length);
        if (data.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(data);
            }
        }
    }

    private static void sendJson(HttpExchange ex, int code, Object o) throws IOException {
        send(ex, code, "application/json; charset=utf-8", Json.write(o).getBytes(StandardCharsets.UTF_8), null);
    }

    private void serveStatic(HttpExchange ex, Req r) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.equals("/") || path.isEmpty()) path = "/index.html";
        if (path.contains("..")) throw new HttpError(400, "Bad path");
        String res = path.equals("/icon.png") ? "/com/arc/sim/icon.png" : "/web" + path;
        try (InputStream in = WebServer.class.getResourceAsStream(res)) {
            if (in == null) {
                send(ex, 404, "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8), null);
                return;
            }
            String type = path.endsWith(".html") ? "text/html; charset=utf-8" : path.endsWith(".js") ? "text/javascript; charset=utf-8"
                    : path.endsWith(".css") ? "text/css; charset=utf-8" : path.endsWith(".svg") ? "image/svg+xml"
                    : path.endsWith(".png") ? "image/png" : "application/octet-stream";
            send(ex, 200, type, in.readAllBytes(), null);
        }
    }

    /** True while handling a request from another computer (shared link or tunnel). */
    private static final ThreadLocal<Boolean> REMOTE = ThreadLocal.withInitial(() -> false);

    /** Folders a remote visitor may read and write: rockets and run outputs, and motor files. Nothing else. */
    private static final List<String> REMOTE_ROOTS = List.of("OpenRocket", "motors");

    /** File types a remote visitor may upload. No programs, scripts, launchers or settings. */
    private static final Set<String> REMOTE_UPLOAD_TYPES = Set.of("ork", "eng", "rse", "csv", "txt", "parquet", "xlsx", "rkt");

    /**
     * Resolves a path relative to the app folder and refuses anything outside it. For remote visitors the reachable
     * part is narrower: {@code OpenRocket/} and {@code motors/} only, so the app itself, its launchers, the settings
     * file and the source tree can't be read or replaced from outside.
     */
    private File appFile(String rel) throws IOException {
        if (rel == null || rel.isBlank()) throw new HttpError(400, "Missing path.");
        if (REMOTE.get() && (rel.equals(".") || rel.equals("./"))) return userRoot();
        File f = new File(rel);
        if (!f.isAbsolute()) f = new File(appDir, rel);
        File c = f.getCanonicalFile();
        if (!c.toPath().startsWith(appDir.toPath())) throw new HttpError(403, "Only files inside the Arc-Sim folder are reachable: " + rel);
        if (REMOTE.get()) {
            boolean ok = c.toPath().startsWith(userRoot().toPath());
            for (String root : REMOTE_READ_ROOTS) ok |= c.toPath().startsWith(new File(appDir, root).getCanonicalFile().toPath());
            if (!ok) throw new HttpError(403, "From a shared link only your own folder, the ARC designs and the motor files are reachable.");
        }
        return c;
    }

    /** Folders every web user may read: the bundled ARC designs and the motor files. Writes go to their own folder. */
    private static final List<String> REMOTE_READ_ROOTS = List.of("OpenRocket/Designs", "motors");

    /** The signed-in web user's own folder: {@code OpenRocket/Web Users/<id>}. */
    private File userRoot() throws IOException {
        String id = user();
        File d = new File(new File(new File(appDir, "OpenRocket"), "Web Users"), id == null ? "_anonymous" : id);
        d.mkdirs();
        return d.getCanonicalFile();
    }

    /** A path a web user is about to write: must be in their own folder. The host may write anywhere in the app folder. */
    private File writable(File f) throws IOException {
        if (!REMOTE.get()) return f;
        File c = f.getCanonicalFile();
        if (!c.toPath().startsWith(userRoot().toPath())) {
            throw new HttpError(403, "From a shared link you can only save into your own folder (" + rel(userRoot()) + ").");
        }
        return c;
    }

    /** Where an engine puts its runs by default: next to the app for the host, in the user's folder for a web user. */
    private File defaultFolder(String folder) throws IOException {
        return REMOTE.get() ? new File(userRoot(), folder) : OutputNaming.appRelativeFolder(appDir, folder);
    }

    private String rel(File f) {
        try {
            return appDir.toPath().relativize(f.getCanonicalFile().toPath()).toString().replace('\\', '/');
        } catch (Exception e) {
            return f.getPath();
        }
    }

    // =================================================================================================== routing

    private Object api(Req r) throws Exception {
        String a = r.part(1);
        return switch (a) {
            case "info" -> info();
            case "hosting" -> hosting(r);
            case "designs" -> designs(r);
            case "files" -> files(r);
            case "data" -> data(r);
            case "rockets" -> rockets(r);
            case "motors" -> motors(r);
            case "library" -> library(r);
            case "jobs" -> jobs(r);
            case "weather" -> weather(r);
            case "flightlog" -> flightLog(r);
            case "quick" -> {
                // The model a browser flies by itself (quick.js): one OpenRocket flight's tables.
                Map<String, Object> b = r.json();
                File ork = jobRocket(b, new StringBuilder());
                SimRunner runner = new SimRunner(ork);
                yield QuickModel.build(runner, envOf(Json.obj(b.get("env"))));
            }
            case "config" -> config(r);
            // The page has no Log panel any more; visitors never get the app's log.
            case "log" -> {
                if (!r.local) throw new HttpError(404, "No log in browser mode.");
                yield Json.map("log", LogBuffer.since(Long.parseLong(r.q("from", "0"))), "end", LogBuffer.end());
            }
            case "view" -> view(r);
            case "inspect" -> inspect(r.json());
            case "gridconfig" -> {
                if (!r.local) throw new HttpError(403, "Engine 1 runs for hours, so shared links leave it out.");
                yield gridConfig(r);
            }
            case "text" -> textFile(r);
            case "location" -> location(r);
            case "quickstart" -> quickstart();
            case "cpu" -> cpu(r);
            case "prefs" -> prefs(r);
            default -> throw new HttpError(404, "No API route /" + String.join("/", r.parts));
        };
    }

    // =================================================================================================== info

    private Object info() {
        List<Object> sites = new ArrayList<>();
        sites.add(site("MDRA_SOD_FARM", LaunchSite.MDRA_SOD_FARM));
        sites.add(site("SPAAR_LANCASTER", LaunchSite.SPAAR_LANCASTER));
        boolean remote = REMOTE.get();
        return Json.map("app", "Arc-Sim", "version", ArcSimGui.APP_VERSION, "appDir", remote ? "(host computer)" : appDir.getAbsolutePath(),
                "libraryFile", remote ? "arc-sim-library.json" : Library.get().file().getAbsolutePath(), "motorCount", MotorLibrary.motorCount(),
                "motorFolder", remote ? "motors" : MotorLibrary.motorDir().getAbsolutePath(), "localMotors", MotorLibrary.localReport(),
                "weatherKeySet", !AppConfig.get().weatherApiKey.isBlank(), "sites", sites,
                "busy", Jobs.busy(), "meshUsesCad", MeshSource.useCad(), "shared", lan, "publicUrl", Tunnel.url() != null ? Tunnel.url() : Ngrok.url() != null ? Ngrok.url() : Funnel.url(), "remote", remote,
                "passwordSet", Access.hasPassword(), "user", user(), "userFolder", remote && user() != null ? "OpenRocket/Web Users/" + user() : null,
                "admin", USER.get() != null && USER.get().admin, "server", serverMode, "host", !remote,
                "cpu", cpuText(), "atOnce", Jobs.atOnce(), "maxAtOnce", Jobs.maxAtOnce(),
                "printMaterial", PrintMaterial.current().name(), "printMaterials", printMaterials(),
                "folders", Json.map("fullFactorial", OutputNaming.FULL_FACTORIAL_FOLDER, "solves", OutputNaming.OPENROCKET_SOLVES_FOLDER,
                        "engine3", OutputNaming.ENGINE_3_FOLDER, "cad", OutputNaming.CAD_FILES_FOLDER));
    }

    private static List<Object> printMaterials() {
        List<Object> out = new ArrayList<>();
        for (PrintMaterial m : PrintMaterial.values()) out.add(Json.map("id", m.name(), "label", m.toString(), "template", m.templateFileName()));
        return out;
    }

    private static String cpuText() {
        return CpuLimit.enabled()
                ? "CPU: " + CpuLimit.cores() + " of " + CpuLimit.TOTAL + " cores" + (CpuLimit.efficiencyOnly() ? " (efficiency)" : "")
                : "CPU: all " + CpuLimit.TOTAL + " cores";
    }

    private static Map<String, Object> site(String id, LaunchSite s) {
        return Json.map("id", id, "label", s.label, "lat", s.latitudeDeg, "lon", s.longitudeDeg, "altM", s.altitudeM);
    }

    private static LaunchSite parseSite(Object o) {
        if (o instanceof String s) return LaunchSite.parse(s);
        Map<String, Object> m = Json.obj(o);
        String id = Json.str(m, "id", "");
        if (!id.isEmpty() && !id.equalsIgnoreCase("CUSTOM")) return LaunchSite.parse(id);
        return LaunchSite.custom(Json.str(m, "label", "Custom site"), Json.num(m, "lat", 39.0), Json.num(m, "lon", -76.1),
                Json.num(m, "altM", 0));
    }

    // =================================================================================================== designs & files

    private Object designs(Req r) throws Exception {
        if (r.part(2).equals("template")) {
            // "ARC designs" menu: the ARC V2 CAD template in a print material, written to OpenRocket/.
            PrintMaterial m = PrintMaterial.fromId(Json.str(r.json(), "material", "basic"));
            File dir = r.local ? new File(appDir, "OpenRocket") : userRoot();
            dir.mkdirs();
            File dest = new File(dir, m.templateFileName());
            Files.copy(CadTemplate.extractBundled(m).toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            if (r.local) PrintMaterial.setCurrent(m);
            return Json.map("path", rel(dest));
        }
        if (r.parts.length == 2) {
            List<Object> out = new ArrayList<>();
            for (Designs.Design d : Designs.all()) out.add(d.toJson());
            return out;
        }
        Designs.Design d = Designs.byId(r.part(2));
        if (d == null) throw new HttpError(404, "No design " + r.part(2));
        File f = Designs.extract(d);
        return Json.map("path", rel(f), "design", d.toJson());
    }

    private static final Set<String> LISTED = Set.of("ork", "parquet", "csv", "txt", "xlsx", "pdf", "stl", "obj", "properties", "eng", "rse");

    private Object files(Req r) throws Exception {
        String sub = r.part(2);
        if (sub.equals("download")) {
            File f = appFile(r.q("path", ""));
            if (!f.isFile()) throw new HttpError(404, "No file " + r.q("path", ""));
            String n = f.getName().toLowerCase(Locale.ROOT);
            String type = n.endsWith(".pdf") ? "application/pdf" : n.endsWith(".csv") ? "text/csv" : "application/octet-stream";
            return file(type, Files.readAllBytes(f.toPath()), f.getName());
        }
        if (sub.equals("upload")) {
            String name = r.q("name", "upload.ork").replaceAll("[^A-Za-z0-9._ -]", "_");
            if (!r.local) {
                int dot = name.lastIndexOf('.');
                String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
                if (!REMOTE_UPLOAD_TYPES.contains(ext)) {
                    throw new HttpError(403, "From a shared link only rocket, motor and data files can be uploaded ("
                            + String.join(", ", new java.util.TreeSet<>(REMOTE_UPLOAD_TYPES)) + ").");
                }
            }
            String folder = r.q("folder", "OpenRocket/Uploads");
            File dir = r.local ? appFile(folder) : new File(userRoot(), "Uploads");
            dir.mkdirs();
            File out = new File(dir, name);
            Files.write(out.toPath(), r.bytes());
            return Json.map("path", rel(out), "bytes", out.length());
        }
        String dirQ = r.q("dir", ".");
        File root = appFile(dirQ);
        int max = Integer.parseInt(r.q("max", "2000"));
        List<Object> out = new ArrayList<>();
        Deque<File> stack = new ArrayDeque<>();
        stack.push(root);
        if (!r.local && (dirQ.equals(".") || dirQ.equals("./"))) stack.push(new File(appDir, "OpenRocket/Designs"));
        while (!stack.isEmpty() && out.size() < max) {
            File d = stack.pop();
            File[] kids = d.listFiles();
            if (kids == null) continue;
            Arrays.sort(kids, Comparator.comparing(File::getName));
            for (File k : kids) {
                if (k.getName().startsWith(".") || k.getName().equals("target") || k.getName().equals("src")) continue;
                if (k.isDirectory()) {
                    if (!k.getName().endsWith(".app")) stack.push(k);
                    continue;
                }
                String n = k.getName();
                int dot = n.lastIndexOf('.');
                if (dot < 0 || !LISTED.contains(n.substring(dot + 1).toLowerCase(Locale.ROOT))) continue;
                out.add(Json.map("path", rel(k), "name", n, "bytes", k.length(), "modified", k.lastModified()));
            }
        }
        out.sort((x, y) -> Long.compare(((Number) Json.obj(y).get("modified")).longValue(), ((Number) Json.obj(x).get("modified")).longValue()));
        return out;
    }

    private Object data(Req r) throws Exception {
        File f = appFile(r.q("path", ""));
        int cap = Integer.parseInt(r.q("cap", "5000"));
        String n = f.getName().toLowerCase(Locale.ROOT);
        List<String> cols = new ArrayList<>();
        List<Object> rows = new ArrayList<>();
        long total;
        if (n.endsWith(".parquet")) {
            MiniParquet.ReadResult pr = MiniParquet.read(f, cap);
            cols.addAll(pr.columnNames);
            for (Object[] row : pr.rows) rows.add(Arrays.asList(row));
            total = MiniParquet.countRows(f);
        } else if (n.endsWith(".csv")) {
            CsvUtil.Table t = CsvUtil.read(f);
            cols.addAll(t.header);
            for (int i = 0; i < t.rows.size() && i < cap; i++) rows.add(t.rows.get(i));
            total = t.rows.size();
        } else if (n.endsWith(".xlsx")) {
            try (org.apache.poi.ss.usermodel.Workbook wb = org.apache.poi.ss.usermodel.WorkbookFactory.create(f, null, true)) {
                String sheetName = r.q("sheet", wb.getSheetName(0));
                org.apache.poi.ss.usermodel.Sheet sh = wb.getSheet(sheetName);
                if (sh == null) sh = wb.getSheetAt(0);
                org.apache.poi.ss.usermodel.DataFormatter fmt = new org.apache.poi.ss.usermodel.DataFormatter();
                boolean first = true;
                total = 0;
                for (org.apache.poi.ss.usermodel.Row row : sh) {
                    List<Object> vals = new ArrayList<>();
                    for (int c = 0; c < Math.max(row.getLastCellNum(), 0); c++) vals.add(fmt.formatCellValue(row.getCell(c)));
                    if (first) {
                        for (Object v : vals) cols.add(String.valueOf(v));
                        first = false;
                    } else {
                        total++;
                        if (rows.size() < cap) rows.add(vals);
                    }
                }
                List<Object> sheets = new ArrayList<>();
                for (int i = 0; i < wb.getNumberOfSheets(); i++) sheets.add(wb.getSheetName(i));
                return Json.map("columns", cols, "rows", rows, "total", total, "sheets", sheets, "sheet", sh.getSheetName());
            }
        } else {
            throw new HttpError(400, "Data Viewer reads .parquet, .csv and .xlsx.");
        }
        return Json.map("columns", cols, "rows", rows, "total", total);
    }

    // =================================================================================================== rockets

    private Session session(String id) {
        Session s = sessions.get(id);
        if (s == null || (REMOTE.get() && (s.owner == null || !s.owner.equalsIgnoreCase(user())))) {
            throw new HttpError(404, "No open rocket " + id + " (it may have been closed).");
        }
        return s;
    }

    private Object rockets(Req r) throws Exception {
        if (r.parts.length == 2) {
            if (r.method.equals("POST")) return openRocket(r.json());
            List<Object> out = new ArrayList<>();
            for (Session s : sessions.values()) {
                if (REMOTE.get() && (s.owner == null || !s.owner.equalsIgnoreCase(user()))) continue;
                out.add(Json.map("id", s.id, "name", s.model.getRocket().getName(), "file", s.file == null ? null : rel(s.file), "dirty", s.dirty));
            }
            return out;
        }
        Session s = session(r.part(2));
        String action = r.part(3);
        synchronized (s) {
            switch (action) {
                case "" -> {
                    if (r.method.equals("DELETE")) {
                        sessions.remove(s.id);
                        return Json.map("closed", s.id);
                    }
                    return rocketJson(s);
                }
                case "components" -> {
                    return component(s, r);
                }
                case "undo" -> {
                    if (s.model.getDocument().isUndoAvailable()) s.model.getDocument().undo();
                    s.dirty = true;
                    return rocketJson(s);
                }
                case "redo" -> {
                    if (s.model.getDocument().isRedoAvailable()) s.model.getDocument().redo();
                    s.dirty = true;
                    return rocketJson(s);
                }
                case "apply" -> {
                    RocketOptions o = RocketOptions.fromJson(r.json());
                    RocketOptions.Report rep;
                    OpenRocketDocument doc = s.model.getDocument();
                    doc.startUndo("Apply options");
                    try {
                        rep = o.applyTo(doc);
                    } finally {
                        doc.stopUndo();
                    }
                    s.dirty = true;
                    Map<String, Object> j = rocketJson(s);
                    j.put("report", rep.lines);
                    return j;
                }
                case "config" -> {
                    Map<String, Object> b = r.json();
                    Simulation sim = sim0(s);
                    FlightConfigurationId fcid = new FlightConfigurationId(Json.str(b, "id", ""));
                    if (!s.model.getRocket().containsFlightConfigurationID(fcid)) throw new HttpError(400, "No such configuration.");
                    sim.setFlightConfigurationId(fcid);
                    s.model.getRocket().setSelectedConfiguration(fcid);
                    s.dirty = true;
                    return rocketJson(s);
                }
                case "save" -> {
                    Map<String, Object> b = r.json();
                    File out = b.containsKey("path") ? appFile(Json.str(b, "path", "")) : s.file;
                    if (out == null) throw new HttpError(400, "Give a path to save to.");
                    out = writable(out);
                    if (!out.getName().toLowerCase(Locale.ROOT).endsWith(".ork")) out = new File(out.getPath() + ".ork");
                    out.getParentFile().mkdirs();
                    s.model.saveToOrk(out);
                    s.file = out;
                    s.dirty = false;
                    return Json.map("path", rel(out));
                }
                case "download" -> {
                    File tmp = File.createTempFile("arcsim", ".ork");
                    try {
                        s.model.saveToOrk(tmp);
                        String name = s.file != null ? s.file.getName() : s.model.getRocket().getName().replaceAll("[^A-Za-z0-9._-]", "_") + ".ork";
                        return file("application/octet-stream", Files.readAllBytes(tmp.toPath()), name);
                    } finally {
                        tmp.delete();
                    }
                }
                case "simulate" -> {
                    return simulate(s, r.json());
                }
                case "safety" -> {
                    Map<String, Object> b = r.json();
                    OpenRocketDocument work;
                    synchronized (s) {
                        work = s.model.getDocument().copy();
                    }
                    RocketOptions.fromJson(Json.obj(b.get("options"))).applyTo(work);
                    SimRunner runner = new SimRunner(work);
                    if (Json.bool(b, "calibrated", true) && s.file != null) runner.setCalibration(FlightCal.find(s.file));
                    SafetyCheck.Result res = SafetyCheck.run(runner, envOf(Json.obj(b.get("env"))), Json.num(b, "finShearGPa", Double.NaN));
                    return safetyJson(res);
                }
                case "massbudget" -> {
                    synchronized (s) {
                        return massBudget(s.model.getDocument());
                    }
                }
                case "export" -> {
                    String fmt = r.q("format", "stl");
                    boolean cad = Boolean.parseBoolean(r.q("cad", String.valueOf(MeshSource.useCad())));
                    if (fmt.equals("parts")) {
                        // Every part as its own STL and OBJ (one fin per fin set), zipped.
                        String base = s.model.getRocket().getName().replaceAll("[^A-Za-z0-9._-]", "_");
                        java.nio.file.Path dir = Files.createTempDirectory("arcsim-parts");
                        try {
                            com.arc.sim.CadParts.write(com.arc.sim.CadParts.build(s.model.previewGeometry(), cad), dir.toFile(), base);
                            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                            try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bos);
                                 var files = Files.list(dir)) {
                                for (java.nio.file.Path f : (Iterable<java.nio.file.Path>) files.sorted()::iterator) {
                                    zip.putNextEntry(new java.util.zip.ZipEntry(base + "_parts/" + f.getFileName()));
                                    Files.copy(f, zip);
                                    zip.closeEntry();
                                }
                            }
                            return file("application/zip", bos.toByteArray(), base + "_parts.zip");
                        } finally {
                            try (var files = Files.list(dir)) {
                                files.forEach(f -> f.toFile().delete());
                            }
                            dir.toFile().delete();
                        }
                    }
                    List<MeshExporter.Triangle> tris = MeshExporter.buildMesh(s.model.previewGeometry(), cad);
                    File tmp = File.createTempFile("arcsim", "." + fmt);
                    try {
                        String base = s.model.getRocket().getName().replaceAll("[^A-Za-z0-9._-]", "_");
                        if (fmt.equals("obj")) MeshExporter.writeObj(tris, tmp, base);
                        else MeshExporter.writeStl(tris, tmp, base);
                        return file("application/octet-stream", Files.readAllBytes(tmp.toPath()), base + "." + fmt);
                    } finally {
                        tmp.delete();
                    }
                }
                default -> throw new HttpError(404, "Unknown rocket action " + action);
            }
        }
    }

    private Map<String, Object> openRocket(Map<String, Object> b) throws Exception {
        String source = Json.str(b, "source", "file");
        RocketBuilderModel model;
        File f = null;
        switch (source) {
            case "design" -> {
                Designs.Design d = Designs.byId(Json.str(b, "id", ""));
                if (d == null) throw new HttpError(404, "No design " + Json.str(b, "id", ""));
                f = Designs.extract(d);
                model = RocketBuilderModel.loadFromOrk(f);
            }
            case "template" -> {
                PrintMaterial m = PrintMaterial.fromId(Json.str(b, "material", "basic"));
                model = RocketBuilderModel.newFromCadTemplate(m);
            }
            case "new" -> model = RocketBuilderModel.newRocket();
            default -> {
                f = appFile(Json.str(b, "path", ""));
                if (!f.isFile()) throw new HttpError(404, "No file " + Json.str(b, "path", ""));
                model = RocketBuilderModel.loadFromOrk(f);
            }
        }
        String id = UUID.randomUUID().toString().substring(0, 8);
        Session s = new Session(id, model, f);
        s.owner = REMOTE.get() ? user() : null;
        sessions.put(id, s);
        return rocketJson(s);
    }

    private static Simulation sim0(Session s) {
        OpenRocketDocument doc = s.model.getDocument();
        if (doc.getSimulationCount() == 0) throw new HttpError(400, "The rocket has no simulation.");
        return doc.getSimulation(0);
    }

    private Map<String, Object> rocketJson(Session s) {
        Rocket rocket = s.model.getRocket();
        OpenRocketDocument doc = s.model.getDocument();
        FlightConfigurationId fcid = doc.getSimulationCount() > 0 ? doc.getSimulation(0).getFlightConfigurationId()
                : rocket.getSelectedConfiguration().getFlightConfigurationID();
        rocket.setSelectedConfiguration(fcid);
        Map<String, Object> j = new LinkedHashMap<>();
        j.put("id", s.id);
        j.put("name", rocket.getName());
        j.put("file", s.file == null ? null : rel(s.file));
        j.put("dirty", s.dirty);
        j.put("tree", tree(rocket, fcid));
        RocketBuilderModel.StabilityInfo st = s.model.computeStability();
        j.put("stability", Json.map("ok", st.ok, "error", st.error, "massKg", st.massKg, "cgM", st.cgXM, "cpM", st.cpXM,
                "refDiameterM", st.referenceDiameterM, "calibers", st.marginCalibers, "rating", st.rating.name(), "warnings", st.warnings));
        j.put("geometry", geometry(s.model.previewGeometry()));
        List<Object> configs = new ArrayList<>();
        for (FlightConfiguration fc : rocket.getFlightConfigurations()) {
            configs.add(Json.map("id", fc.getFlightConfigurationID().toString(), "name", fc.getName(),
                    "active", fc.getFlightConfigurationID().equals(fcid)));
        }
        j.put("configs", configs);
        List<Object> sims = new ArrayList<>();
        for (int i = 0; i < doc.getSimulationCount(); i++) {
            Simulation sm = doc.getSimulation(i);
            sims.add(Json.map("index", i, "name", sm.getName(), "config", sm.getFlightConfigurationId().toString()));
        }
        j.put("simulations", sims);
        j.put("canUndo", doc.isUndoAvailable());
        j.put("canRedo", doc.isRedoAvailable());
        j.put("undoLabel", doc.isUndoAvailable() ? doc.getUndoDescription() : null);
        j.put("redoLabel", doc.isRedoAvailable() ? doc.getRedoDescription() : null);
        j.put("absFile", s.file == null ? null : (REMOTE.get() ? rel(s.file) : s.file.getAbsolutePath()));
        return j;
    }

    private static Map<String, Object> tree(RocketComponent c, FlightConfigurationId fcid) {
        List<Object> kids = new ArrayList<>();
        for (RocketComponent ch : c.getChildren()) kids.add(tree(ch, fcid));
        Map<String, Object> n = Json.map("id", c.getID().toString(), "name", c.getName(), "type", c.getComponentName(),
                "className", c.getClass().getSimpleName(), "children", kids, "massOverridden", c.isMassOverridden());
        List<Object> addable = new ArrayList<>();
        for (RocketBuilderModel.ComponentType t : RocketBuilderModel.ComponentType.values()) {
            if (t.isAddableTo(c)) addable.add(Json.map("id", t.name(), "label", t.displayName));
        }
        n.put("addable", addable);
        return n;
    }

    private static Map<String, Object> geometry(RocketGeometryExtractor.Geometry g) {
        List<Object> bodies = new ArrayList<>();
        for (RocketGeometryExtractor.BodyShape b : g.bodies) {
            bodies.add(Json.map("kind", b.kind.name(), "x", b.xStart, "length", b.length, "fore", b.foreRadius, "aft", b.aftRadius,
                    "profile", b.profileR, "label", b.label));
        }
        List<Object> fins = new ArrayList<>();
        for (RocketGeometryExtractor.FinShape f : g.fins) {
            fins.add(Json.map("x", f.xStart, "root", f.rootChord, "tip", f.tipChord, "sweep", f.sweep, "height", f.height,
                    "parentRadius", f.parentRadius, "count", f.finCount, "label", f.label));
        }
        List<Object> masses = new ArrayList<>();
        for (RocketGeometryExtractor.PointMassShape p : g.pointMasses) {
            masses.add(Json.map("x", p.xCenter, "length", p.lengthAlongAxis, "massKg", p.massKg, "kind", p.kindLabel, "label", p.label));
        }
        List<Object> app = new ArrayList<>();
        for (RocketGeometryExtractor.AppendageShape a : g.appendages) {
            app.add(Json.map("kind", a.kind.name(), "x", a.xCenter, "parentRadius", a.parentRadius, "height", a.protrusionHeight,
                    "length", a.lengthAlongAxis, "label", a.label));
        }
        return Json.map("bodies", bodies, "fins", fins, "masses", masses, "appendages", app, "length", g.totalLength,
                "maxRadius", g.maxRadius, "skipped", g.skipped);
    }

    private RocketComponent findComponent(Session s, String cid) {
        for (RocketComponent c : s.model.getRocket()) if (c.getID().toString().equals(cid)) return c;
        throw new HttpError(404, "No component " + cid);
    }

    private Object component(Session s, Req r) throws Exception {
        RocketComponent c = findComponent(s, r.part(4));
        String act = r.part(5);
        OpenRocketDocument doc = s.model.getDocument();
        FlightConfigurationId fcid = sim0(s).getFlightConfigurationId();
        if (r.method.equals("GET")) {
            return Json.map("id", c.getID().toString(), "props", ComponentProps.describe(c, fcid), "facts", ComponentProps.facts(c, fcid));
        }
        Map<String, Object> b = r.json();
        String label = switch (act) {
            case "" -> "Edit " + c.getName();
            case "add" -> "Add component";
            case "remove" -> "Remove " + c.getName();
            case "move" -> "Move " + c.getName();
            case "print" -> "Apply print profile";
            case "parachute", "cord" -> "Apply catalog item";
            case "motor" -> "Assign motor";
            default -> throw new HttpError(404, "Unknown component action " + act);
        };
        doc.startUndo(label);
        Object selected = c.getID().toString();
        try {
            switch (act) {
                case "" -> {
                    for (Map.Entry<String, Object> e : Json.obj(b.get("props")).entrySet()) ComponentProps.set(c, e.getKey(), e.getValue());
                }
                case "add" -> {
                    RocketBuilderModel.ComponentType t = RocketBuilderModel.ComponentType.valueOf(Json.str(b, "type", ""));
                    if (!t.isAddableTo(c)) throw new HttpError(400, t.displayName + " can't go inside " + c.getComponentName());
                    selected = s.model.addComponent(c, t).getID().toString();
                }
                case "remove" -> {
                    if (c instanceof Rocket) throw new HttpError(400, "Can't remove the rocket.");
                    s.model.removeComponent(c);
                    selected = null;
                }
                case "move" -> {
                    if ("up".equals(Json.str(b, "dir", "up"))) s.model.moveComponentUp(c);
                    else s.model.moveComponentDown(c);
                }
                case "print" -> {
                    PrintProfile p = Library.get().profile(Json.str(b, "profile", ""));
                    if (p == null) throw new HttpError(400, "No print profile " + Json.str(b, "profile", ""));
                    double t = RocketOptions.printedThicknessM(c);
                    if (!(t > 0)) throw new HttpError(400, c.getComponentName() + " isn't a printed shell or plate.");
                    c.setMassOverridden(false);
                    ((StructuralComponent) c).setMaterial(p.materialFor(t));
                }
                case "parachute" -> {
                    if (!(c instanceof Parachute p)) throw new HttpError(400, "Select a parachute.");
                    ParachuteSpec spec = Library.get().parachute(Json.str(b, "id", ""));
                    if (spec == null) throw new HttpError(400, "No parachute " + Json.str(b, "id", ""));
                    spec.applyTo(p);
                }
                case "cord" -> {
                    if (!(c instanceof ShockCord sc)) throw new HttpError(400, "Select a shock cord.");
                    ShockCordSpec spec = Library.get().cord(Json.str(b, "id", ""));
                    if (spec == null) throw new HttpError(400, "No shock cord " + Json.str(b, "id", ""));
                    spec.applyTo(sc, sc.getCordLength());
                }
                case "motor" -> {
                    if (!(c instanceof MotorMount mm)) throw new HttpError(400, "Select a body tube or inner tube.");
                    String spec = Json.str(b, "motor", "");
                    if (spec.isBlank()) {
                        var mc = mm.getMotorConfig(fcid);
                        mc.setMotor(null);
                        mm.setMotorConfig(mc, fcid);
                    } else {
                        ThrustCurveMotor m = MotorLibrary.find(spec);
                        if (m == null) throw new HttpError(400, "No motor " + spec);
                        mm.setMotorMount(true);
                        var mc = mm.getMotorConfig(fcid);
                        mc.setMotor(m);
                        double d = Json.num(b, "delayS", Double.NaN);
                        if (Double.isNaN(d)) d = m.getStandardDelays().length > 0 ? m.getStandardDelays()[0] : 0;
                        mc.setEjectionDelay(d);
                        mm.setMotorConfig(mc, fcid);
                    }
                }
                default -> {
                }
            }
        } finally {
            doc.stopUndo();
        }
        s.dirty = true;
        Map<String, Object> j = rocketJson(s);
        j.put("selected", selected);
        return j;
    }

    private Map<String, Object> simulate(Session s, Map<String, Object> b) throws Exception {
        OpenRocketDocument work = s.model.getDocument().copy();
        RocketOptions o = RocketOptions.fromJson(Json.obj(b.get("options")));
        List<String> report = o.isEmpty() ? List.of() : o.applyTo(work).lines;
        SimRunner runner = new SimRunner(work);
        if (Json.bool(b, "calibrated", true) && s.file != null) runner.setCalibration(FlightCal.find(s.file));
        Map<String, Object> env = Json.obj(b.get("env"));
        LaunchSite site = parseSite(env.getOrDefault("site", "MDRA_SOD_FARM"));
        EnvironmentPoint p = new EnvironmentPoint(Json.num(env, "windAvg", 0), Json.num(env, "windStdDev", 0),
                Json.num(env, "turbulencePct", 0) / 100.0, Json.num(env, "windDir", 0), Json.num(env, "tempC", 15),
                Json.num(env, "pressureMbar", 1013.25), Json.num(env, "rodAngle", 0), site);
        long seed = (long) Json.num(b, "seed", SimRunner.DEFAULT_SEED);
        SimRunner.FlightResult res = runner.run(p, seed);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", res.ok);
        out.put("error", res.error);
        out.put("apogeeM", res.apogeeM);
        out.put("apogeeFt", res.apogeeM * 3.28084);
        out.put("flightTimeS", res.flightTimeS);
        out.put("optionsApplied", report);
        out.put("calibration", runner.calibration() == null ? null : runner.calibration().describe());
        if (res.ok) {
            FlightData fd = work.getSimulation(0).getSimulatedData();
            out.put("maxVelocityMs", fd.getMaxVelocity());
            out.put("maxAccelerationMs2", fd.getMaxAcceleration());
            out.put("maxMach", fd.getMaxMachNumber());
            out.put("timeToApogeeS", fd.getTimeToApogee());
            out.put("railExitVelocityMs", fd.getLaunchRodVelocity());
            out.put("deploymentVelocityMs", fd.getDeploymentVelocity());
            out.put("groundHitVelocityMs", fd.getGroundHitVelocity());
            out.put("optimumDelayS", fd.getOptimumDelay());
            FlightDataBranch br = fd.getBranch(0);
            List<Double> t = br.get(FlightDataType.TYPE_TIME);
            Map<String, Object> series = new LinkedHashMap<>();
            series.put("t", downsample(t, t, 600));
            series.put("altitude", downsample(t, br.get(FlightDataType.TYPE_ALTITUDE), 600));
            series.put("velocity", downsample(t, br.get(FlightDataType.TYPE_VELOCITY_TOTAL), 600));
            series.put("acceleration", downsample(t, br.get(FlightDataType.TYPE_ACCELERATION_TOTAL), 600));
            series.put("stability", downsample(t, br.get(FlightDataType.TYPE_STABILITY), 600));
            series.put("thrust", downsample(t, br.get(FlightDataType.TYPE_THRUST_FORCE), 600));
            series.put("mass", downsample(t, br.get(FlightDataType.TYPE_MASS), 600));
            // For the 3D flight playback: where it is (east, north, up) and which way it points.
            series.put("east", downsample(t, br.get(FlightDataType.TYPE_POSITION_X), 600));
            series.put("north", downsample(t, br.get(FlightDataType.TYPE_POSITION_Y), 600));
            series.put("theta", downsample(t, br.get(FlightDataType.TYPE_ORIENTATION_THETA), 600));
            series.put("phi", downsample(t, br.get(FlightDataType.TYPE_ORIENTATION_PHI), 600));
            FlightEvent dep = br.getFirstEvent(FlightEvent.Type.RECOVERY_DEVICE_DEPLOYMENT), ap = br.getFirstEvent(FlightEvent.Type.APOGEE),
                    bo = br.getFirstEvent(FlightEvent.Type.BURNOUT);
            out.put("marks", Json.map("deploy", dep == null ? null : dep.getTime(), "apogee", ap == null ? null : ap.getTime(),
                    "burnout", bo == null ? null : bo.getTime()));
            out.put("series", series);
            List<Object> events = new ArrayList<>();
            for (var ev : br.getEvents()) events.add(Json.map("t", ev.getTime(), "type", ev.getType().name()));
            out.put("events", events);
            double minStab = Double.NaN;
            List<Double> st = br.get(FlightDataType.TYPE_STABILITY);
            List<Double> alt = br.get(FlightDataType.TYPE_ALTITUDE);
            List<Double> vel = br.get(FlightDataType.TYPE_VELOCITY_TOTAL);
            // Powered and coasting ascent only: above 2 m, faster than 10 m/s, before apogee and before the first
            // recovery deployment (OpenRocket keeps computing a "stability" value under canopy that means nothing).
            double stopT = fd.getTimeToApogee();
            for (var ev : br.getEvents()) {
                if (ev.getType() == info.openrocket.core.simulation.FlightEvent.Type.RECOVERY_DEVICE_DEPLOYMENT) stopT = Math.min(stopT, ev.getTime());
            }
            if (st != null) {
                for (int i = 0; i < st.size(); i++) {
                    if (t.get(i) >= stopT) break;
                    Double v = st.get(i);
                    if (v != null && !v.isNaN() && alt.get(i) > 2 && vel.get(i) > 10) minStab = Double.isNaN(minStab) ? v : Math.min(minStab, v);
                }
            }
            out.put("minStabilityCal", minStab);
        }
        return out;
    }

    private static List<Double> downsample(List<Double> t, List<Double> v, int n) {
        List<Double> out = new ArrayList<>();
        if (v == null) return out;
        int step = Math.max(1, v.size() / n);
        for (int i = 0; i < v.size(); i += step) out.add(v.get(i));
        return out;
    }

    // =================================================================================================== motors

    private Object motors(Req r) throws Exception {
        String sub = r.part(2);
        if (sub.equals("curve")) {
            ThrustCurveMotor m = MotorLibrary.find(r.q("key", ""));
            if (m == null) throw new HttpError(404, "No motor " + r.q("key", ""));
            Map<String, Object> j = MotorLibrary.toJson(m);
            j.put("curve", MotorLibrary.thrustCurve(m));
            return j;
        }
        if (sub.equals("import")) {
            if (!r.local) throw new HttpError(403, "Only the host can add motors to the library.");
            List<Object> out = new ArrayList<>();
            for (ThrustCurveMotor m : MotorLibrary.importBytes(r.q("name", "motor.eng"), r.bytes())) out.add(MotorLibrary.toJson(m));
            return Json.map("imported", out, "motorCount", MotorLibrary.motorCount());
        }
        MotorLibrary.Query q = new MotorLibrary.Query();
        q.text = r.q("q", "");
        q.impulseClass = r.q("class", null);
        String dia = r.q("dia", null);
        q.diameterMm = dia == null ? null : Double.parseDouble(dia);
        q.manufacturer = r.q("maker", null);
        q.includeOutOfProduction = !"1".equals(r.q("current", "0"));
        q.limit = Integer.parseInt(r.q("limit", "400"));
        List<Object> out = new ArrayList<>();
        for (ThrustCurveMotor m : MotorLibrary.search(q)) out.add(MotorLibrary.toJson(m));
        return Json.map("motors", out, "total", MotorLibrary.motorCount());
    }

    // =================================================================================================== library

    private Object library(Req r) throws Exception {
        String kind = r.part(2);
        Library lib = Library.get();
        if (kind.isEmpty()) {
            List<Object> fil = new ArrayList<>(), prof = new ArrayList<>(), ch = new ArrayList<>(), co = new ArrayList<>(), pl = new ArrayList<>();
            for (Filament f : lib.filaments()) fil.add(f.toJson());
            for (PrintProfile p : lib.profiles()) prof.add(p.toJson());
            for (ParachuteSpec p : lib.parachutes()) ch.add(p.toJson());
            for (ShockCordSpec c : lib.cords()) co.add(c.toJson());
            for (PayloadPreset p : lib.payloads()) pl.add(p.toJson());
            Map<String, Object> mats = new LinkedHashMap<>();
            for (Material.Type t : new Material.Type[]{Material.Type.BULK, Material.Type.SURFACE, Material.Type.LINE}) {
                List<Object> l = new ArrayList<>();
                for (Material m : MaterialLibrary.list(t)) l.add(MaterialLibrary.toJson(m));
                mats.put(t.name(), l);
            }
            return Json.map("filaments", fil, "printProfiles", prof, "defaultPrintProfile", lib.defaultProfile().id,
                    "parachutes", ch, "cords", co, "payloads", pl, "materials", mats, "file", lib.file().getAbsolutePath());
        }
        if (!r.local && !kind.equals("print-calc")) throw new HttpError(403, "From a shared link the library is read-only.");
        if (r.method.equals("DELETE")) {
            String id = r.part(3);
            if (kind.equals("materials")) {
                return Json.map("removed", MaterialLibrary.removeCustom(Material.Type.valueOf(r.q("type", "BULK")), id));
            }
            return Json.map("removed", lib.removeUserEntry(singular(kind), id));
        }
        if (kind.equals("print-calc")) {
            Filament f = lib.filament(r.q("filament", "pla-basic"));
            if (f == null) throw new HttpError(400, "No filament " + r.q("filament", ""));
            PrintProfile p = new PrintProfile("calc", "calc", f, Integer.parseInt(r.q("walls", "2")),
                    Double.parseDouble(r.q("line", "0.42")), Double.parseDouble(r.q("infill", "15")) / 100.0, Double.NaN,
                    Double.parseDouble(r.q("calibration", "1")));
            double t = Double.parseDouble(r.q("thicknessMm", "2"));
            return Json.map("skinMm", p.skinMm(), "solidFraction", p.solidFraction(t),
                    "densityKgM3", p.effectiveDensityKgM3(t / 1000.0));
        }
        Map<String, Object> b = r.json();
        switch (kind) {
            case "materials" -> {
                Material m = MaterialLibrary.addCustom(Material.Type.valueOf(Json.str(b, "type", "BULK")), Json.str(b, "name", ""),
                        Json.num(b, "density", Double.NaN));
                return MaterialLibrary.toJson(m);
            }
            case "filaments" -> {
                Map<String, Object> m = new LinkedHashMap<>(b);
                m.putIfAbsent("id", "user-" + Json.str(b, "name", "filament").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-"));
                return lib.addFilament(Filament.fromJson(m)).toJson();
            }
            case "printProfiles" -> {
                Filament f = lib.filament(Json.str(b, "filament", "pla-basic"));
                if (f == null) throw new HttpError(400, "No filament " + Json.str(b, "filament", ""));
                PrintProfile base = PrintProfile.of(f, (int) Json.num(b, "walls", 2), Json.num(b, "lineWidthMm", 0.42), Json.num(b, "infill", 0.15));
                double cal = Json.num(b, "calibration", 1.0);
                PrintProfile p = new PrintProfile(Json.str(b, "id", base.id + (cal != 1.0 ? "-cal" : "")),
                        Json.str(b, "name", base.name + (cal != 1.0 ? String.format(Locale.ROOT, ", x%.3f", cal) : "")), f, base.walls,
                        base.lineWidthMm, base.infill, Json.num(b, "skinPerFaceMm", Double.NaN), cal);
                lib.addProfile(p);
                if (Json.bool(b, "makeDefault", false)) lib.setDefaultProfile(p.id);
                return p.toJson();
            }
            case "defaultPrintProfile" -> {
                lib.setDefaultProfile(Json.str(b, "id", ""));
                return Json.map("default", lib.defaultProfile().id);
            }
            case "parachutes" -> {
                Map<String, Object> m = new LinkedHashMap<>(b);
                m.putIfAbsent("id", "user-" + System.currentTimeMillis());
                return lib.addParachute(ParachuteSpec.fromJson(m)).toJson();
            }
            case "cords" -> {
                Map<String, Object> m = new LinkedHashMap<>(b);
                m.putIfAbsent("id", "user-" + System.currentTimeMillis());
                return lib.addCord(ShockCordSpec.fromJson(m)).toJson();
            }
            case "payloads" -> {
                Map<String, Object> m = new LinkedHashMap<>(b);
                m.putIfAbsent("id", "user-" + System.currentTimeMillis());
                return lib.addPayload(PayloadPreset.fromJson(m)).toJson();
            }
            default -> throw new HttpError(404, "Unknown library section " + kind);
        }
    }

    private static String singular(String kind) {
        return switch (kind) {
            case "filaments" -> "filament";
            case "printProfiles" -> "profile";
            case "parachutes" -> "parachute";
            case "cords" -> "cord";
            case "payloads" -> "payload";
            default -> kind;
        };
    }

    // =================================================================================================== jobs

    private Object jobs(Req r) throws Exception {
        String kind = r.part(2);
        String viewer = r.local ? null : user();
        if (!r.local && viewer == null) throw new HttpError(401, "Sign in first.");
        if (kind.isEmpty() || kind.equals("status")) return Jobs.status(Long.parseLong(r.q("from", "-1")), viewer);
        if (kind.equals("cancel")) {
            Map<String, Object> b = r.json();
            return Json.map("cancelled", b.containsKey("id") ? Jobs.cancel((int) Json.num(b, "id", -1), viewer) : Jobs.cancelAll(viewer));
        }
        if (kind.equals("dismiss")) {
            Jobs.dismiss((int) Json.num(r.json(), "id", -1), viewer);
            return Jobs.status(-1, viewer);
        }
        if (kind.equals("atonce")) {
            if (!r.local) throw new HttpError(403, "Only the computer running Arc-Sim can change how many jobs run at once.");
            Jobs.setAtOnce((int) Json.num(r.json(), "n", Jobs.atOnce()));
            return Jobs.status(-1, null);
        }
        if (kind.equals("job")) {
            Map<String, Object> j = Jobs.job(Integer.parseInt(r.q("id", "-1")), viewer);
            return j == null ? Json.map("gone", true) : j;
        }
        if ((kind.equals("sweep") || kind.equals("preview")) && !r.local) {
            throw new HttpError(403, "Engine 1 runs for hours, so browser mode leaves it out. Run it in the Arc-Sim app.");
        }
        if (kind.equals("motorsync") && !r.local) throw new HttpError(403, "Only the host can add motors to the library.");
        Map<String, Object> b = r.json();
        return switch (kind) {
            case "geometry" -> startGeometry(b);
            case "design" -> startDesign(b);
            case "weather" -> startWeather(b);
            case "launchday" -> startLaunchDay(b);
            case "calibrate" -> startCalibrate(b);
            case "motorcompare" -> startMotorCompare(b);
            case "report" -> startReport(b);
            case "sweep" -> startSweep(b);
            case "preview" -> startPreview(b);
            case "motorsync" -> Jobs.start("Motor sync from ThrustCurve.org", l -> {
                MotorLibrary.SyncResult res = MotorLibrary.syncFromThrustCurve((m, d, t) -> {
                    l.onProgress(d, Math.max(t, 1), Double.NaN);
                    System.out.println(m + " (" + d + "/" + t + ")");
                }, Json.bool(b, "certCurves", false));
                return Json.map("listed", res.listed, "skippedKnown", res.skippedKnown, "downloaded", res.downloaded,
                        "added", res.added, "errors", res.errors, "motorCount", MotorLibrary.motorCount());
            });
            default -> throw new HttpError(404, "Unknown job " + kind);
        };
    }

    /** The rocket file a job runs on: an open browser rocket (saved to a temp copy) or a path, then the options. */
    private File jobRocket(Map<String, Object> b, StringBuilder log) throws Exception {
        File ork;
        if (b.get("rocket") != null) {
            Session s = session(Json.str(b, "rocket", ""));
            File dir = REMOTE.get() ? new File(userRoot(), "Browser") : new File(new File(appDir, "OpenRocket"), "Browser");
            dir.mkdirs();
            String base = s.file != null ? s.file.getName().replaceFirst("(?i)\\.ork$", "") : s.model.getRocket().getName().replaceAll("[^A-Za-z0-9._-]", "_");
            ork = new File(dir, base + (s.dirty ? "_edited" : "") + ".ork");
            synchronized (s) {
                s.model.saveToOrk(ork);
            }
            if (s.file != null) FlightCal.copy(s.file, ork);
        } else {
            ork = appFile(Json.str(b, "path", ""));
        }
        if (!ork.isFile()) throw new HttpError(404, "No rocket file " + ork);
        // A web user's calibration of a shared design lives in their own folder.
        if (FlightCal.find(ork) == null && REMOTE.get()) {
            File mine = new File(new File(userRoot(), "Flight Logs"), ork.getName());
            if (FlightCal.find(mine) != null) {
                File copy = new File(new File(userRoot(), "Browser"), ork.getName());
                copy.getParentFile().mkdirs();
                Files.copy(ork.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                FlightCal.copy(mine, copy);
                ork = copy;
            }
        }
        File out = RocketOptions.fromJson(Json.obj(b.get("options"))).prepare(ork, null, log);
        if (!Json.bool(b, "calibrated", true) && FlightCal.find(out) != null) {
            // Fly it as drawn: a copy without the calibration beside it.
            File dir = REMOTE.get() ? new File(userRoot(), "Browser") : new File(new File(appDir, "OpenRocket"), "Prepared");
            dir.mkdirs();
            File bare = new File(dir, out.getName().replaceFirst("(?i)\\.ork$", "") + "__as_drawn.ork");
            Files.copy(out.toPath(), bare.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(FlightCal.sidecar(bare).toPath());
            out = bare;
        } else if (FlightCal.find(out) != null) {
            log.append("Flying with the flight-log calibration: ").append(FlightCal.find(out).describe()).append('\n');
        }
        return out;
    }

    private File outDir(Map<String, Object> b, File ork, String folder) throws IOException {
        String o = Json.str(b, "outDir", "");
        return o.isBlank() ? defaultFolder(folder) : writable(appFile(o));
    }

    private static GridAxis axis(Map<String, Object> b, String key, GridAxis def) {
        Map<String, Object> a = Json.obj(b.get(key));
        if (a.isEmpty()) return def;
        return GridAxis.fromRangeAndCount(Json.num(a, "min", def.min), Json.num(a, "max", def.max), (int) Json.num(a, "count", def.count()));
    }

    private Object startSweep(Map<String, Object> b) throws Exception {
        StringBuilder log = new StringBuilder();
        File ork = jobRocket(b, log);
        File props = new File(appDir, "sweep_grid.properties");
        GridAxis.SweepConfig cfg;
        if (props.isFile()) {
            cfg = GridAxis.load(props);
        } else {
            cfg = new GridAxis.SweepConfig();
            cfg.windAvg = new GridAxis(0, 22, 0.5);
            cfg.windStdDev = new GridAxis(0, 0, 1);
            cfg.turbulencePct = new GridAxis(0, 60, 10);
            cfg.windDir = new GridAxis(0, 0, 1);
            cfg.temp = new GridAxis(-10, 40, 5);
            cfg.pressure = new GridAxis(970, 1030, 10);
            cfg.rodAngle = new GridAxis(0, 6, 3);
            cfg.maxCombosSafety = 5_000_000;
            cfg.threads = Runtime.getRuntime().availableProcessors();
        }
        Map<String, Object> axes = Json.obj(b.get("axes"));
        cfg.windAvg = axis(axes, "windAvg", cfg.windAvg);
        cfg.windStdDev = axis(axes, "windStdDev", cfg.windStdDev);
        cfg.turbulencePct = axis(axes, "turbulencePct", cfg.turbulencePct);
        cfg.windDir = axis(axes, "windDir", cfg.windDir);
        cfg.temp = axis(axes, "temp", cfg.temp);
        cfg.pressure = axis(axes, "pressure", cfg.pressure);
        cfg.rodAngle = axis(axes, "rodAngle", cfg.rodAngle);
        List<LaunchSite> sites = new ArrayList<>();
        for (Object o : Json.arr(b.get("sites"))) sites.add(parseSite(o));
        if (!sites.isEmpty()) cfg.sites = sites;
        Map<String, Object> t = Json.obj(b.get("targets"));
        cfg.targetApogeeM = Json.num(t, "apogeeM", cfg.targetApogeeM);
        cfg.apogeeToleranceM = Json.num(t, "apogeeTolM", cfg.apogeeToleranceM);
        cfg.targetTimeS = Json.num(t, "timeS", cfg.targetTimeS);
        cfg.timeToleranceS = Json.num(t, "timeTolS", cfg.timeToleranceS);
        if (b.containsKey("threads")) cfg.threads = (int) Json.num(b, "threads", cfg.threads);
        if (Json.bool(b, "previewOnly", false)) {
            return Json.map("totalCombos", cfg.totalCombos(), "maxCombosSafety", cfg.maxCombosSafety, "threads", cfg.threads);
        }
        boolean force = Json.bool(b, "force", false);
        long resume = (long) Json.num(b, "resume", 0);
        File out = outDir(b, ork, OutputNaming.FULL_FACTORIAL_FOLDER);
        GridAxis.SweepConfig fcfg = cfg;
        return Jobs.start("Engine 1: Full Factorial Sweep", "sweep", l -> {
            System.out.print(log);
            File res = FullFactorialSweep.run(ork, fcfg, resume, out, force, l, Jobs.board("main"));
            Long safe = res == null ? null : safeResumeIndex(res);
            if (res != null) return Json.map("output", rel(res), "safeResume", safe);
            return res == null ? null : Json.map("output", rel(res));
        });
    }

    private DesignSolver.Bounds bounds(Map<String, Object> b) {
        DesignSolver.Bounds bd = new DesignSolver.Bounds();
        Map<String, Object> m = Json.obj(b.get("bounds"));
        bd.maxBallastKg = Json.num(m, "maxBallastKg", bd.maxBallastKg);
        bd.maxFinHeightM = Json.num(m, "maxFinHeightM", bd.maxFinHeightM);
        bd.maxHoleRadiusM = Json.num(m, "maxHoleRadiusIn", bd.maxHoleRadiusM / 0.0254) * 0.0254;
        bd.maxOuterIters = (int) Json.num(m, "maxPasses", bd.maxOuterIters);
        return bd;
    }

    private Object startDesign(Map<String, Object> b) throws Exception {
        StringBuilder log = new StringBuilder();
        File ork = jobRocket(b, log);
        Map<String, Object> env = Json.obj(b.get("env"));
        Map<String, Object> t = Json.obj(b.get("targets"));
        LaunchSite site = parseSite(env.getOrDefault("site", "MDRA_SOD_FARM"));
        File out = outDir(b, ork, OutputNaming.OPENROCKET_SOLVES_FOLDER);
        DesignSolver.Bounds bd = bounds(b);
        return Jobs.start("Engine 2: Design Solver", "design", l -> {
            System.out.print(log);
            SimRunner runner = new SimRunner(ork);
            DesignSolver.ComponentSelection sel = selection(b, runner.getDocument().getRocket());
            DesignSolver.Result res = DesignSolver.run(runner, ork, Json.num(t, "apogeeM", 243.84),
                    Json.num(t, "timeMinS", 37.5), Json.num(t, "timeMaxS", 39.5), site, Json.num(env, "windAvg", 0),
                    Json.num(env, "windStdDev", 0), Json.num(env, "turbulencePct", 0), Json.num(env, "windDir", 0),
                    Json.num(env, "tempC", 15), Json.num(env, "pressureMbar", 1013.25), sel, bd, out, l, Jobs.board("main"));
            File parts = DesignSolver.exportParts(res, runner, Json.bool(b, "useCad", MeshSource.useCad()));
            Map<String, Object> j = designJson(res);
            if (j != null && parts != null) j.put("partsDir", rel(parts));
            return j;
        });
    }

    private Map<String, Object> designJson(DesignSolver.Result res) {
        if (res == null) return null;
        return Json.map("ballastG", res.ballastKg * 1000, "finHeightMm", res.finHeightM * 1000, "holeRadiusIn", res.holeRadiusM / 0.0254,
                "fixedSweepMm", res.fixedSweepM * 1000, "apogeeM", res.flightResult == null ? null : res.flightResult.apogeeM,
                "flightTimeS", res.flightResult == null ? null : res.flightResult.flightTimeS, "apogeeOk", res.apogeeOk,
                "timeOk", res.timeOk, "savedOrk", res.savedOrkFile == null ? null : rel(res.savedOrkFile),
                "arcScore", res.arcScore, "arcFlights", res.arcFlights);
    }

    private final Map<String, Object[]> lastWeatherRuns = new ConcurrentHashMap<>();

    private Object startWeather(Map<String, Object> b) throws Exception {
        StringBuilder log = new StringBuilder();
        File ork = jobRocket(b, log);
        Map<String, Object> w = Json.obj(b.get("weather"));
        Map<String, Object> t = Json.obj(b.get("targets"));
        LaunchSite site = parseSite(w.getOrDefault("site", "MDRA_SOD_FARM"));
        WeatherClient.Reading reading = new WeatherClient.Reading(Json.str(w, "location", site.label), Json.num(w, "windAvg", 0),
                Json.num(w, "windGust", Json.num(w, "windAvg", 0)), Json.num(w, "windDir", 0), Json.num(w, "tempC", 15),
                Json.num(w, "pressureMbar", 1013.25), Json.str(w, "condition", "entered in browser mode"), Instant.now());
        File out = outDir(b, ork, OutputNaming.ENGINE_3_FOLDER);
        DesignSolver.Bounds bd = bounds(b);
        int samples = (int) Json.num(b, "localSweepSamples", 1000);
        return Jobs.start("Engine 3: Weather-Driven Design", "weather", l -> {
            System.out.print(log);
            SimRunner runner = new SimRunner(ork);
            DesignSolver.ComponentSelection sel = selection(b, runner.getDocument().getRocket());
            WeatherDrivenDesign.Result res = WeatherDrivenDesign.run(runner, ork, reading, Json.num(w, "windStdDev", 0),
                    Json.num(w, "turbulencePct", 0), Json.num(t, "apogeeM", 243.84), Json.num(t, "timeMinS", 37.5),
                    Json.num(t, "timeMaxS", 39.5), site, sel, bd, samples, out, l, Jobs.board("main"), Jobs.board("local"));
            if (res == null) return null;
            String key = UUID.randomUUID().toString().substring(0, 8);
            lastWeatherRuns.put(key, new Object[]{res, reading, Json.num(t, "apogeeM", 243.84), Json.num(t, "timeMinS", 37.5), Json.num(t, "timeMaxS", 39.5)});
            List<Object> margins = new ArrayList<>();
            for (WeatherDrivenDesign.MarginFin mf : res.marginFins) {
                margins.add(Json.map("windMs", mf.windSpeedMs, "finHeightMm", mf.finHeightM * 1000,
                        "apogeeM", mf.flightResult == null ? null : mf.flightResult.apogeeM,
                        "stl", mf.stlFile == null ? null : rel(mf.stlFile)));
            }
            return Json.map("runKey", key, "runDir", res.runDir == null ? null : rel(res.runDir), "main", designJson(res.mainSolve),
                    "margins", margins, "localSweep", res.localSweepXlsx == null ? null : rel(res.localSweepXlsx),
                    "mainStl", res.mainCadStl == null ? null : rel(res.mainCadStl),
                    "partsDir", res.mainPartsDir == null ? null : rel(res.mainPartsDir));
        });
    }

    // =================================================================================================== hosting (host only)

    /**
     * The Hosting tab in the browser, for the host only: on the Mac (local) or signed in on /admin (server). The
     * same as the window's Hosting tab: address, web cores and memory, users with kick/block, every web job.
     */
    private Object hosting(Req r) throws Exception {
        if (!r.local) throw new HttpError(403, "Only the host can see the Hosting tab.");
        String act = r.part(2);
        if (!act.isEmpty()) {
            if (!"POST".equals(r.method)) throw new HttpError(405, "POST");
            Map<String, Object> b = r.json();
            if (("kick".equals(act) || "block".equals(act)) && "admin".equals(Json.str(b, "id", "")))
                throw new HttpError(400, "That's you. Sign out from the bar at the top instead.");
            switch (act) {
                case "kick" -> Users.kick(Json.str(b, "id", ""));
                case "block" -> Users.block(Json.str(b, "id", ""));
                case "unblock" -> Users.unblockAll();
                case "cores" -> Jobs.setAtOnce((int) Json.num(b, "n", CpuLimit.webCores()));
                case "memory" -> Jobs.setMemoryBudgetMb((int) Math.round(Json.num(b, "gb", Jobs.memoryBudgetMb() / 1024.0) * 1024));
                case "job" -> {
                    int id = (int) Json.num(b, "id", -1);
                    Map<String, Object> j = Jobs.job(id);
                    if (j == null) throw new HttpError(404, "No job " + id);
                    switch (Json.str(b, "do", "")) {
                        case "up" -> Jobs.setPriority(id, ((Number) j.get("priority")).intValue() + 1);
                        case "down" -> Jobs.setPriority(id, ((Number) j.get("priority")).intValue() - 1);
                        case "top" -> Jobs.moveToTop(id);
                        case "cancel" -> Jobs.cancel(id);
                        default -> throw new HttpError(400, "do: up, down, top or cancel");
                    }
                }
                case "start" -> {
                    if (serverMode) throw new HttpError(400, "On a server the tunnel runs as its own service.");
                    com.arc.sim.Hosting.start();
                }
                case "stop" -> {
                    if (serverMode) throw new HttpError(400, "On a server the tunnel runs as its own service.");
                    com.arc.sim.Hosting.stop();
                }
                default -> throw new HttpError(404, "No hosting action " + act);
            }
        }
        List<Object> jobs = new ArrayList<>();
        for (Map<String, Object> j : Jobs.all()) if (j.get("owner") != null) jobs.add(j);
        Runtime rt = Runtime.getRuntime();
        return Json.map("server", serverMode, "address", serverMode ? serverAddress : com.arc.sim.Hosting.link(),
                "hosting", serverMode || com.arc.sim.Hosting.isOn(), "starting", !serverMode && com.arc.sim.Hosting.isStarting(),
                "provider", serverMode ? "server" : com.arc.sim.Hosting.providerName(com.arc.sim.Hosting.provider()),
                "error", serverMode ? null : com.arc.sim.Hosting.lastError(), "ready", serverMode || com.arc.sim.Hosting.providerReady(),
                "passwordSet", Access.hasPassword(), "cores", CpuLimit.webCores(), "maxCores", CpuLimit.TOTAL,
                "memoryMb", Jobs.memoryBudgetMb(), "memoryInUseMb", Jobs.memoryInUseMb(), "heapMb", rt.maxMemory() / 1048576,
                "heapUsedMb", (rt.totalMemory() - rt.freeMemory()) / 1048576, "users", Users.list(), "blocked", Users.blockedIds(),
                "connected", Users.connectedCount(), "jobs", jobs);
    }

    /** Launch Day (phone tab): ballast for the target in today's weather, ARC score +/-, go/no-go checks. */
    private Object startLaunchDay(Map<String, Object> b) throws Exception {
        StringBuilder log = new StringBuilder();
        File ork = jobRocket(b, log);
        Map<String, Object> w = Json.obj(b.get("weather"));
        Map<String, Object> t = Json.obj(b.get("targets"));
        LaunchSite site = parseSite(w.getOrDefault("site", "MDRA_SOD_FARM"));
        double avg = Json.num(w, "windAvg", 0), gust = Math.max(avg, Json.num(w, "windGust", avg));
        // Gusts as a turbulence intensity for the multi-level wind model: a gust is about 2.5 sd above the mean.
        double turbIn = Json.num(w, "turbulencePct", Double.NaN);
        double turb = !Double.isNaN(turbIn) ? turbIn : avg < 0.5 ? 10 : Math.max(5, Math.min(40, 100 * (gust - avg) / (2.5 * avg)));
        EnvironmentPoint env = new EnvironmentPoint(avg, Math.max(0, (gust - avg) / 2.5), turb / 100.0, Json.num(w, "windDir", 0),
                Json.num(w, "tempC", 15), Json.num(w, "pressureMbar", 1013.25), Json.num(b, "rodAngleDeg", 0), site);
        ArcScore.Targets targets = new ArcScore.Targets(Json.num(t, "apogeeFt", ArcScore.TARGET_FT_2027),
                Json.num(t, "timeMinS", ArcScore.TIME_MIN_2027), Json.num(t, "timeMaxS", ArcScore.TIME_MAX_2027));
        double massG = Json.num(b, "massG", Double.NaN);
        boolean solve = Json.bool(b, "solveBallast", true);
        int flights = (int) Math.max(4, Math.min(40, Json.num(b, "flights", 12)));
        // The name of the file picked, not of the prepared copy that carries the motor change.
        String picked = Json.str(b, "path", "");
        String name = (picked.isBlank() ? ork.getName() : new File(picked).getName()).replaceFirst("(?i)\\.ork$", "");
        return Jobs.start("Launch Day: " + name, "launchday", l -> {
            System.out.print(log);
            SimRunner runner = new SimRunner(ork);
            LaunchDay.Result r = LaunchDay.run(runner, env, targets, Double.isNaN(massG) ? Double.NaN : massG / 1000, solve, flights, l);
            Map<String, Object> safety = null;
            try {
                safety = safetyJson(SafetyCheck.run(runner, env, Double.NaN));
            } catch (Exception e) {
                System.out.println("Safety check skipped: " + e.getMessage());
            }
            List<Object> checks = new ArrayList<>();
            for (LaunchDay.Check c : r.checks) checks.add(Json.map("level", c.level, "text", c.text));
            return Json.map("rocket", name, "motor", runner.motorLabel(), "site", site.label, "windAvg", avg, "windGust", gust, "windDir", env.windDirectionDeg,
                    "turbulencePct", turb, "tempC", env.temperatureC, "pressureMbar", env.pressureMbar,
                    "targets", Json.map("apogeeFt", targets.targetFt(), "timeMinS", targets.timeMinS(), "timeMaxS", targets.timeMaxS()),
                    "modelMassG", r.modelMassKg * 1000, "measuredMassG", Double.isNaN(r.measuredMassKg) ? null : r.measuredMassKg * 1000,
                    "hasBallast", r.hasBallast, "ballastFileG", r.ballastFileKg * 1000, "ballastMatchedG", r.ballastMatchedKg * 1000,
                    "ballastSolvedG", r.ballastSolvedKg * 1000, "solved", r.solved, "cannotReach", r.cannotReach,
                    "asWeighed", predictionJson(r.asWeighed), "withBallast", r.withBallast == null ? null : predictionJson(r.withBallast),
                    "checks", checks, "flights", flights,
                    "calibration", runner.calibration() == null || runner.calibration().isIdentity() ? null : runner.calibration().describe(),
                    "safety", safety);
        });
    }

    // =================================================================================================== flight logs

    /** Where this user's flight logs, notebook and calibrations of shared designs go. */
    private File flightLogDir() throws IOException {
        File d = REMOTE.get() ? new File(userRoot(), "Flight Logs") : new File(new File(appDir, "OpenRocket"), "Flight Logs");
        d.mkdirs();
        return d.getCanonicalFile();
    }

    private static FlightLog.Mapping mapping(Map<String, Object> m, FlightLog log) {
        FlightLog.Mapping x = log.detected.copy();
        if (m == null || m.isEmpty()) return x;
        x.timeCol = (int) Json.num(m, "timeCol", x.timeCol);
        x.altCol = (int) Json.num(m, "altCol", x.altCol);
        x.pressureCol = (int) Json.num(m, "pressureCol", x.pressureCol);
        x.velocityCol = (int) Json.num(m, "velocityCol", x.velocityCol);
        x.timeUnit = Json.str(m, "timeUnit", x.timeUnit);
        x.altUnit = Json.str(m, "altUnit", x.altUnit);
        x.pressureUnit = Json.str(m, "pressureUnit", x.pressureUnit);
        if (x.timeCol < 0 || x.timeCol >= log.headers.size()) throw new HttpError(400, "Pick the time column.");
        if ((x.altCol < 0 || x.altCol >= log.headers.size()) && (x.pressureCol < 0 || x.pressureCol >= log.headers.size()))
            throw new HttpError(400, "Pick an altitude or a pressure column.");
        return x;
    }

    private static Map<String, Object> mappingJson(FlightLog.Mapping m) {
        return Json.map("timeCol", m.timeCol, "altCol", m.altCol, "pressureCol", m.pressureCol, "velocityCol", m.velocityCol,
                "timeUnit", m.timeUnit, "altUnit", m.altUnit, "pressureUnit", m.pressureUnit);
    }

    /** At most {@code max} points of a curve, in feet, for drawing. */
    private static Map<String, Object> curve(double[] t, double[] alt, int max) {
        int n = t.length, step = Math.max(1, (int) Math.ceil(n / (double) max));
        List<Object> ts = new ArrayList<>(), as = new ArrayList<>();
        for (int i = 0; i < n; i += step) {
            ts.add(Math.round(t[i] * 1000) / 1000.0);
            as.add(Math.round(alt[i] / ArcScore.FT * 10) / 10.0);
        }
        if ((n - 1) % step != 0) {
            ts.add(Math.round(t[n - 1] * 1000) / 1000.0);
            as.add(Math.round(alt[n - 1] / ArcScore.FT * 10) / 10.0);
        }
        return Json.map("t", ts, "ft", as);
    }

    private FlightLog readLog(String path) throws IOException {
        File f = appFile(path);
        if (!f.isFile()) throw new HttpError(404, "No log file " + path);
        if (f.length() > 50L * 1024 * 1024) throw new HttpError(400, "That log is over 50 MB.");
        try {
            return FlightLog.parse(f.getName(), Files.readString(f.toPath(), StandardCharsets.ISO_8859_1));
        } catch (IllegalArgumentException e) {
            throw new HttpError(400, e.getMessage());
        }
    }

    private Object flightLog(Req r) throws Exception {
        String sub = r.part(2);
        switch (sub) {
            case "parse" -> {
                Map<String, Object> b = r.json();
                FlightLog log = readLog(Json.str(b, "path", ""));
                FlightLog.Mapping m = mapping(Json.obj(b.get("mapping")), log);
                List<Object> preview = new ArrayList<>();
                for (int i = 0; i < Math.min(6, log.rows.size()); i++) {
                    List<Object> row = new ArrayList<>();
                    for (double v : log.rows.get(i)) row.add(nan(v));
                    preview.add(row);
                }
                Map<String, Object> out = Json.map("name", log.name, "headers", log.headers, "rows", log.rows.size(), "preview", preview,
                        "detected", mappingJson(log.detected), "mapping", mappingJson(m));
                try {
                    log.analyse(m, null);
                    out.put("apogeeFt", nan(log.apogeeM / ArcScore.FT));
                    out.put("apogeeTimeS", nan(log.apogeeTimeS));
                    out.put("descentFps", nan(log.descentRateMs / ArcScore.FT));
                    out.put("flightTimeS", nan(log.flightTimeS));
                    out.put("flightTimeEstimatedS", nan(log.flightTimeEstimatedS));
                    out.put("maxVelocityFps", nan(log.maxVelocityMs / ArcScore.FT));
                    out.put("notes", log.notes);
                    out.put("curve", curve(log.t, log.alt, 800));
                } catch (IllegalArgumentException e) {
                    out.put("error", e.getMessage());
                }
                return out;
            }
            case "calibration" -> {
                File ork = appFile(r.q("path", ""));
                FlightCal c = FlightCal.find(ork);
                File where = FlightCal.sidecar(ork);
                if (c == null && REMOTE.get()) {
                    File mine = new File(flightLogDir(), ork.getName());
                    c = FlightCal.find(mine);
                    where = FlightCal.sidecar(mine);
                }
                return c == null ? Json.map("calibration", null)
                        : Json.map("calibration", c.toJson(), "text", c.describe(), "file", rel(where));
            }
            case "clear" -> {
                File ork = appFile(Json.str(r.json(), "path", ""));
                File f = FlightCal.sidecar(ork);
                if (!f.isFile() && REMOTE.get()) f = FlightCal.sidecar(new File(flightLogDir(), ork.getName()));
                if (f.isFile()) Files.delete(writable(f).toPath());
                return Json.map("cleared", true);
            }
            case "save" -> {
                Map<String, Object> b = r.json();
                Object[] fit = pendingFits.get(Json.str(b, "key", ""));
                if (fit == null) throw new HttpError(404, "That fit is gone (Arc-Sim restarted?). Run the fit again.");
                FlightCal.Fit f = (FlightCal.Fit) fit[0];
                File rocket = (File) fit[1];
                Map<String, Object> entry = new LinkedHashMap<>(Json.obj(fit[2]));
                // Beside the rocket if this user may write there; otherwise a copy of the rocket in their Flight Logs.
                File target = rocket;
                boolean copied = false;
                if (REMOTE.get() && !rocket.getCanonicalFile().toPath().startsWith(userRoot().toPath())) {
                    target = new File(flightLogDir(), rocket.getName());
                    Files.copy(rocket.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    copied = true;
                }
                if (Json.bool(b, "apply", true)) f.cal.save(target);
                entry.put("notes", Json.str(b, "notes", ""));
                entry.put("flightDate", Json.str(b, "flightDate", ""));
                entry.put("applied", Json.bool(b, "apply", true));
                addNotebook(entry);
                return Json.map("saved", rel(FlightCal.sidecar(target)), "rocket", rel(target), "copied", copied, "applied", Json.bool(b, "apply", true));
            }
            case "notebook" -> {
                if ("POST".equals(r.method)) {
                    Map<String, Object> b = r.json();
                    String id = Json.str(b, "id", "");
                    synchronized (WebServer.class) {
                        List<Object> list = notebook();
                        list.removeIf(e -> id.equals(Json.str(Json.obj(e), "id", "")) && Json.bool(b, "delete", false));
                        for (Object e : list) if (id.equals(Json.str(Json.obj(e), "id", "")) && b.containsKey("notes")) Json.obj(e).put("notes", Json.str(b, "notes", ""));
                        writeNotebook(list);
                    }
                }
                return notebook();
            }
            default -> throw new HttpError(404, "Unknown flight log call " + sub);
        }
    }

    private final Map<String, Object[]> pendingFits = java.util.Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object[]> e) {
            return size() > 40;
        }
    });

    private List<Object> notebook() throws IOException {
        File f = new File(flightLogDir(), "notebook.json");
        if (!f.isFile()) return new ArrayList<>();
        try {
            return new ArrayList<>(Json.arr(Json.parse(Files.readString(f.toPath(), StandardCharsets.UTF_8))));
        } catch (RuntimeException e) {
            return new ArrayList<>();
        }
    }

    private void writeNotebook(List<Object> list) throws IOException {
        Files.writeString(new File(flightLogDir(), "notebook.json").toPath(), Json.write(list), StandardCharsets.UTF_8);
    }

    private void addNotebook(Map<String, Object> entry) throws IOException {
        synchronized (WebServer.class) {
            List<Object> list = notebook();
            list.add(0, entry);
            writeNotebook(list);
        }
    }

    /** Compare Motors: the rocket on every ARC-legal motor that fits, ranked by ARC score. */
    private Object startMotorCompare(Map<String, Object> b) throws Exception {
        StringBuilder log = new StringBuilder();
        File ork = jobRocket(b, log);
        EnvironmentPoint env = envOf(Json.obj(b.get("env")));
        Map<String, Object> t = Json.obj(b.get("targets"));
        ArcScore.Targets targets = new ArcScore.Targets(Json.num(t, "apogeeFt", ArcScore.TARGET_FT_2027),
                Json.num(t, "timeMinS", ArcScore.TIME_MIN_2027), Json.num(t, "timeMaxS", ArcScore.TIME_MAX_2027));
        int max = (int) Math.max(1, Math.min(60, Json.num(b, "max", 40)));
        return Jobs.start("Compare motors: " + ork.getName().replaceFirst("(?i)\\.ork$", ""), "design", l -> {
            System.out.print(log);
            SimRunner base = new SimRunner(ork);
            List<MotorCompare.Row> rows = MotorCompare.run(base.getDocument(), base.calibration(), env, targets, max, l);
            List<Object> out = new ArrayList<>();
            for (MotorCompare.Row r : rows) out.add(r.toJson());
            return Json.map("rows", out, "diameterMm", MotorCompare.mountDiameterMm(base.getDocument().getRocket(),
                    base.getDocument().getRocket().getSelectedConfiguration().getFlightConfigurationID()),
                    "calibration", base.calibration() == null ? null : base.calibration().describe());
        });
    }

    /** Flight log calibration: fit OpenRocket's drag and the parachute's Cd to a logged flight. */
    private Object startCalibrate(Map<String, Object> b) throws Exception {
        StringBuilder log = new StringBuilder();
        Map<String, Object> bb = new LinkedHashMap<>(b);
        bb.put("calibrated", false); // fit from the drawing, not from an earlier fit
        File ork = jobRocket(bb, log);
        String picked = Json.str(b, "path", "");
        File rocket = picked.isBlank() ? ork : appFile(picked);
        String name = rocket.getName().replaceFirst("(?i)\\.ork$", "");
        String logPath = Json.str(b, "logPath", "");
        FlightLog flog = readLog(logPath);
        FlightLog.Mapping m = mapping(Json.obj(b.get("mapping")), flog);
        Map<String, Object> w = Json.obj(b.get("weather"));
        LaunchSite site = parseSite(w.getOrDefault("site", "MDRA_SOD_FARM"));
        double avg = Json.num(w, "windAvg", 0), gust = Math.max(avg, Json.num(w, "windGust", avg));
        double turb = avg < 0.5 ? 10 : Math.max(5, Math.min(40, 100 * (gust - avg) / (2.5 * avg)));
        EnvironmentPoint env = new EnvironmentPoint(avg, Math.max(0, (gust - avg) / 2.5), turb / 100.0, Json.num(w, "windDir", 0),
                Json.num(w, "tempC", 15), Json.num(w, "pressureMbar", 1013.25), Json.num(b, "rodAngleDeg", 0), site);
        double massG = Json.num(b, "massG", Double.NaN);
        // Keep a copy of the log with the notebook.
        File keep = new File(flightLogDir(), java.time.LocalDate.now() + "_" + new File(logPath).getName());
        File logFile = appFile(logPath);
        if (!logFile.getCanonicalFile().equals(keep.getCanonicalFile())) Files.copy(logFile.toPath(), keep.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        String keepRel = rel(keep);
        Map<String, Object> opts = Json.obj(b.get("options"));
        return Jobs.start("Flight log fit: " + name, "calibrate", l -> {
            System.out.print(log);
            SimRunner runner = new SimRunner(ork);
            FlightCal.Fit f = FlightCal.fit(runner, env, flog, m, Double.isNaN(massG) ? Double.NaN : massG / 1000, l);
            String key = UUID.randomUUID().toString().substring(0, 8);
            ArcScore.Targets t = ArcScore.Targets.arc2027();
            double logTime = f.logFlightTimeS;
            Map<String, Object> entry = Json.map("id", key, "saved", java.time.LocalDateTime.now().withNano(0).toString(), "rocket", name,
                    "rocketPath", rel(rocket), "motor", runner.motorLabel(), "massG", Double.isNaN(massG) ? null : massG,
                    "site", site.label, "windAvg", avg, "windDir", env.windDirectionDeg, "tempC", env.temperatureC, "log", keepRel,
                    "logApogeeFt", nan(f.logApogeeM / ArcScore.FT), "logTimeS", nan(logTime), "logDescentFps", nan(f.logDescentMs / ArcScore.FT),
                    "arcScore", Double.isNaN(logTime) ? null : nan(t.score(f.logApogeeM, logTime)),
                    "simApogeeBeforeFt", nan(f.simApogeeBeforeM / ArcScore.FT), "simTimeBeforeS", nan(f.simTimeBeforeS),
                    "dragFactor", f.cal.dragFactor, "chuteFactor", f.cal.chuteFactor, "options", opts);
            pendingFits.put(key, new Object[]{f, rocket, entry});
            return Json.map("key", key, "rocket", name, "motor", runner.motorLabel(), "dragFactor", f.cal.dragFactor, "chuteFactor", f.cal.chuteFactor,
                    "dragPlusMinusPct", nan(f.dragPlusMinus * 100), "dragAtLimit", f.dragAtLimit, "chuteAtLimit", f.chuteAtLimit,
                    "altUnit", f.altUnitUsed, "modelMassG", f.modelMassKg * 1000, "flownMassG", f.flownMassKg * 1000,
                    "log", Json.map("apogeeFt", nan(f.logApogeeM / ArcScore.FT), "descentFps", nan(f.logDescentMs / ArcScore.FT),
                            "timeS", nan(f.logFlightTimeS), "timeMeasured", !Double.isNaN(flog.flightTimeS), "maxVelocityFps", nan(f.logMaxVelocityMs / ArcScore.FT),
                            "arcScore", entry.get("arcScore")),
                    "before", Json.map("apogeeFt", nan(f.simApogeeBeforeM / ArcScore.FT), "descentFps", nan(f.simDescentBeforeMs / ArcScore.FT),
                            "timeS", nan(f.simTimeBeforeS), "rmsFt", nan(f.rmsBeforeM / ArcScore.FT)),
                    "after", Json.map("apogeeFt", nan(f.simApogeeAfterM / ArcScore.FT), "descentFps", nan(f.simDescentAfterMs / ArcScore.FT),
                            "timeS", nan(f.simTimeAfterS), "rmsFt", nan(f.rmsAfterM / ArcScore.FT)),
                    "curves", Json.map("log", curve(flog.t, flog.alt, 800), "before", curve(f.before.t, f.before.alt, 800),
                            "after", curve(f.after.t, f.after.alt, 800)),
                    "notes", f.notes);
        });
    }

    /** A builder or Launch Day environment from {windAvg, windGust | windStdDev, turbulencePct, windDir, tempC, pressureMbar, rodAngle, site}. */
    private static EnvironmentPoint envOf(Map<String, Object> w) {
        LaunchSite site = parseSite(w.getOrDefault("site", "MDRA_SOD_FARM"));
        double avg = Json.num(w, "windAvg", 0);
        double sd = w.containsKey("windGust") ? Math.max(0, (Json.num(w, "windGust", avg) - avg) / 2.5) : Json.num(w, "windStdDev", 0);
        double turb = w.containsKey("turbulencePct") ? Json.num(w, "turbulencePct", 10) : avg < 0.5 ? 10 : Math.max(5, Math.min(40, 100 * sd / avg));
        return new EnvironmentPoint(avg, sd, turb / 100.0, Json.num(w, "windDir", 0), Json.num(w, "tempC", 15), Json.num(w, "pressureMbar", 1013.25),
                Json.num(w, "rodAngle", Json.num(w, "rodAngleDeg", 0)), site);
    }

    static Map<String, Object> safetyJson(SafetyCheck.Result r) {
        List<Object> items = new ArrayList<>();
        for (SafetyCheck.Item i : r.items) items.add(Json.map("group", i.group(), "level", i.level(), "title", i.title(), "text", i.text()));
        return Json.map("worst", r.worst(), "items", items, "massG", nan(r.massKg * 1000), "lengthMm", nan(r.lengthM * 1000),
                "impulseNs", nan(r.impulseNs), "thrustToWeight", nan(r.thrustToWeight), "railSpeed", nan(r.railSpeed),
                "maxSpeed", nan(r.maxSpeed), "maxMach", nan(r.maxMach), "maxAccelG", nan(r.maxAccelG), "flutterMargin", nan(r.flutterMargin),
                "flutterSpeed", nan(r.flutterSpeedMin), "finShearGPa", nan(r.finShearGPa), "finShearSource", r.finShearSource,
                "deployLoadN", nan(r.deployLoadN), "landingSpeed", nan(r.landingSpeed));
    }

    /** OpenRocket's component mass analysis at launch: every part's mass and CG, against the ARC 650 g limit. */
    private static Map<String, Object> massBudget(OpenRocketDocument doc) {
        Rocket rocket = doc.getRocket();
        info.openrocket.core.rocketcomponent.FlightConfiguration cfg = doc.getSimulationCount() > 0
                ? rocket.getFlightConfiguration(doc.getSimulation(0).getFlightConfigurationId()) : rocket.getSelectedConfiguration();
        if (cfg == null) cfg = rocket.getSelectedConfiguration();
        List<Object> rows = new ArrayList<>();
        for (info.openrocket.core.masscalc.CMAnalysisEntry e : info.openrocket.core.masscalc.MassCalculator.getCMAnalysis(cfg).values()) {
            if (e.totalCM == null || e.totalCM.weight <= 0) continue;
            if (e.source instanceof Rocket || e.source instanceof info.openrocket.core.rocketcomponent.AxialStage) continue; // totals, not parts
            String type = e.source instanceof RocketComponent c ? c.getComponentName()
                    : e.source instanceof info.openrocket.core.motor.Motor ? "Motor" : "";
            boolean overridden = e.source instanceof RocketComponent c && c.isMassOverridden();
            rows.add(Json.map("name", e.name, "type", type, "eachG", e.eachMass * 1000, "totalG", e.totalCM.weight * 1000,
                    "cgMm", e.totalCM.x * 1000, "overridden", overridden));
        }
        rows.sort((x, y) -> Double.compare(Json.num(Json.obj(y), "totalG", 0), Json.num(Json.obj(x), "totalG", 0)));
        info.openrocket.core.masscalc.RigidBody launch = info.openrocket.core.masscalc.MassCalculator.calculateLaunch(cfg);
        info.openrocket.core.masscalc.RigidBody dry = info.openrocket.core.masscalc.MassCalculator.calculateStructure(cfg);
        return Json.map("rows", rows, "launchG", launch.getMass() * 1000, "launchCgMm", launch.getCM().x * 1000, "structureG", dry.getMass() * 1000,
                "limitG", SafetyCheck.ARC_MAX_MASS_KG * 1000, "lengthMm", cfg.getLength() * 1000);
    }

    private static Map<String, Object> predictionJson(LaunchDay.Prediction p) {
        ArcScore.Spread s = p.spread;
        return Json.map("score", nan(s.scoreMean), "scoreSd", nan(s.scoreSd), "scoreP10", nan(s.scoreP10), "scoreP90", nan(s.scoreP90),
                "apogeeFt", nan(s.apogeeMeanM / ArcScore.FT), "apogeeSdFt", nan(s.apogeeSdM / ArcScore.FT),
                "timeS", nan(s.timeMeanS), "timeSdS", nan(s.timeSdS), "inWindow", nan(s.inWindow), "ok", s.flights - s.failed,
                "failed", s.failed, "railSpeed", nan(p.railSpeedMin), "stability", nan(p.stabilityRailMean), "stabilityMin", nan(p.stabilityMin),
                "driftM", nan(p.driftMeanM), "driftSdM", nan(p.driftSdM), "driftBearing", nan(p.driftBearingDeg),
                "landingSpeed", nan(p.landingSpeedMean), "deploySpeed", nan(p.deploySpeedMax), "optimumDelay", nan(p.optimumDelayMean),
                "maxSpeed", nan(p.maxSpeedMean));
    }

    private static Double nan(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? null : v;
    }

    private Object startReport(Map<String, Object> b) throws Exception {
        String kind = Json.str(b, "kind", "sweep");
        if (kind.equals("sweep")) {
            File parquet = appFile(Json.str(b, "path", ""));
            return Jobs.start("Engine 1: Generate PDF Report", "report", l -> {
                File pdf = new File(parquet.getParentFile(), OutputNaming.baseName(parquet) + "_report.pdf");
                return Json.map("pdf", rel(ReportGenerator.generateFullFactorialReport(parquet, pdf)));
            });
        }
        Object[] run = lastWeatherRuns.get(Json.str(b, "runKey", ""));
        if (run == null) throw new HttpError(404, "Run that weather design again; its result is no longer in memory.");
        return Jobs.start("Engine 3: Generate PDF Report", "report", l -> {
            WeatherDrivenDesign.Result res = (WeatherDrivenDesign.Result) run[0];
            File pdf = new File(res.runDir != null ? res.runDir : appDir, "weather_design_report.pdf");
            return Json.map("pdf", rel(ReportGenerator.generateWeatherDesignReport(res, (WeatherClient.Reading) run[1],
                    (Double) run[2], (Double) run[3], (Double) run[4], pdf)));
        });
    }

    // =================================================================================================== weather & config

    private final WeatherClient weatherClient = new WeatherClient(AppConfig.get().weatherApiKey);

    private Object weather(Req r) throws Exception {
        String key = AppConfig.get().weatherApiKey;
        if (key == null || key.isBlank()) throw new HttpError(400, "No weather API key is configured yet. Set one under File > Preferences "
                + "(a free key is available at weatherapi.com) to use live weather pulls.");
        weatherClient.setApiKey(key);
        double lat = Double.parseDouble(r.q("lat", "39.000443")), lon = Double.parseDouble(r.q("lon", "-76.105813"));
        WeatherClient.Reading w = r.q("date", null) != null
                ? weatherClient.getForecast(lat, lon, java.time.LocalDate.parse(r.q("date", "")), Integer.parseInt(r.q("hour", "12")))
                : weatherClient.getCurrent(lat, lon);
        return Json.map("location", w.locationName, "windAvg", w.windAvgMs, "windGust", w.windGustMs, "windDir", w.windDirDeg,
                "tempC", w.tempC, "pressureMbar", w.pressureMbar, "condition", w.conditionText, "fetched", w.formattedFetchTime(),
                "windStdDevEstimate", w.estimatedWindStdDevMs());
    }

    private Object config(Req r) throws Exception {
        AppConfig cfg = AppConfig.get();
        if (r.method.equals("POST") && !r.local) throw new HttpError(403, "Only the computer running Arc-Sim can change its settings.");
        if (r.method.equals("POST")) {
            Map<String, Object> b = r.json();
            if (b.containsKey("weatherApiKey")) cfg.weatherApiKey = Json.str(b, "weatherApiKey", "").trim();
            if (b.containsKey("meshUsesCad")) MeshSource.setUseCad(Json.bool(b, "meshUsesCad", true));
            if (b.containsKey("accessPassword")) setPassword(Json.str(b, "accessPassword", ""));
            cfg.save();
        }
        return Json.map("weatherKeySet", !cfg.weatherApiKey.isBlank(), "meshUsesCad", MeshSource.useCad(),
                "passwordSet", Access.hasPassword());
    }

    // =================================================================================================== desktop-twin helpers

    /** The rocket a tab names: an open builder rocket, a bundled design, or a file. */
    private RocketGeometryExtractor.Geometry geometryOf(Map<String, Object> b, String[] name) throws Exception {
        if (b.get("rocket") != null) {
            Session s = session(Json.str(b, "rocket", ""));
            synchronized (s) {
                name[0] = (s.file != null ? s.file.getName() : "New Rocket (unsaved)") + (s.dirty ? " *" : "");
                return s.model.previewGeometry();
            }
        }
        File ork = appFile(Json.str(b, "path", ""));
        if (!ork.isFile()) throw new HttpError(404, "File not found: " + Json.str(b, "path", ""));
        name[0] = ork.getName();
        return RocketGeometryExtractor.extract(new SimRunner(ork).getDocument().getRocket());
    }

    /** Preview and other drawing views: GET {id}.png, GET {id}/map, POST {id}/event | rocket | clear | set | choose. */
    private Object view(Req r) throws Exception {
        String id = r.part(2);
        if (id.endsWith(".png")) {
            id = id.substring(0, id.length() - 4);
            if (Views.find(id) == null) makeView(id, r.q("kind", "preview"), "1".equals(r.q("masses", "0")));
            ownView(id);
            long have = Long.parseLong(r.q("have", "0"));
            long[] hash = new long[1];
            byte[] png = Views.png(id, Integer.parseInt(r.q("w", "800")), Integer.parseInt(r.q("h", "180")),
                    Double.parseDouble(r.q("s", "1")), have, hash);
            r.ex.getResponseHeaders().set("X-Frame-Hash", Long.toString(hash[0]));
            if (png == null) return new byte[][]{"none".getBytes(StandardCharsets.UTF_8), new byte[0], new byte[0]};
            return new byte[][]{"image/png".getBytes(StandardCharsets.UTF_8), png, "".getBytes(StandardCharsets.UTF_8)};
        }
        String what = r.part(3);
        if (what.equals("mesh")) {
            if (Views.find(id) == null) makeView(id, "preview", "1".equals(r.q("masses", "0")));
            ownView(id);
            long[] hash = new long[1];
            java.util.Set<Long> have = new java.util.HashSet<>();
            for (String h : r.q("have", "").split(",")) {
                try {
                    if (!h.isBlank()) have.add(Long.parseLong(h.trim()));
                } catch (NumberFormatException ignored) {
                }
            }
            byte[] mesh = Views.mesh(id, have, hash);
            r.ex.getResponseHeaders().set("X-Frame-Hash", Long.toString(hash[0]));
            if (mesh == null) return new byte[][]{"none".getBytes(StandardCharsets.UTF_8), new byte[0], new byte[0]};
            String enc = r.ex.getRequestHeaders().getFirst("Accept-Encoding");
            if (enc != null && enc.contains("gzip")) {
                // Meshes are 1-2 MB raw and squeeze well; this is most of what a preview costs over a tunnel now.
                java.io.ByteArrayOutputStream gz = new java.io.ByteArrayOutputStream();
                try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(gz)) {
                    z.write(mesh);
                }
                mesh = gz.toByteArray();
                r.ex.getResponseHeaders().set("Content-Encoding", "gzip");
            }
            return new byte[][]{"application/octet-stream".getBytes(StandardCharsets.UTF_8), mesh, "".getBytes(StandardCharsets.UTF_8)};
        }
        if (Views.find(id) != null) ownView(id);
        if (what.equals("map")) return Views.map(id);
        Map<String, Object> b = r.json();
        switch (what) {
            case "event" -> {
                Views.event(id, b);
                return Json.map("ok", true);
            }
            case "set" -> {
                if (b.get("text") != null) b.put("text", panelPath(Json.str(b, "text", ""), REMOTE.get()));
                Views.set(id, b, null);
                return Json.map("ok", true);
            }
            case "choose" -> {
                String p = Json.str(b, "path", "");
                Views.chosen(id, p.isBlank() ? null : appFile(p).getAbsolutePath());
                return Json.map("ok", true);
            }
            case "rocket" -> {
                String[] name = {""};
                RocketGeometryExtractor.Geometry g = geometryOf(b, name);
                Views.setGeometry(id, Json.bool(b, "masses", false), g, name[0]);
                return Json.map("name", name[0], "bodies", g.bodies.size(), "fins", g.fins.size(), "length", g.totalLength,
                        "skipped", g.skipped);
            }
            case "clear" -> {
                Views.setGeometry(id, Json.bool(b, "masses", false), null, "");
                return Json.map("ok", true);
            }
            default -> throw new HttpError(404, "No view action " + what);
        }
    }

    /**
     * A path typed into a CFD / Fin Lab field from the page: a relative one is taken inside the Arc-Sim folder, and from
     * another computer anything outside the shared folders is refused.
     */
    private String panelPath(String text, boolean remote) {
        String t = text.trim();
        boolean looksLikePath = t.contains("/") || t.contains("\\") || t.toLowerCase(Locale.ROOT).endsWith(".ork");
        if (!looksLikePath) return text;
        try {
            File f = new File(t);
            if (!f.isAbsolute()) f = new File(appDir, t);
            if (remote) return appFile(f.getPath()).getAbsolutePath();
            return f.getCanonicalFile().getPath();
        } catch (IOException e) {
            throw new HttpError(400, e.getMessage());
        }
    }

    /** Long CFD runs the web version leaves out; null when the job is fine to run from a browser. */
    static String heavyWork(String jobName) {
        String n = jobName.toLowerCase(Locale.ROOT);
        if (n.startsWith("cfd finite volume") || n.startsWith("cfd 3d finite volume")) return "The finite-volume solver";
        if (n.startsWith("live launch")) return "Live Launch";
        if (n.startsWith("fin 3d")) return "The 3D fin model";
        return null;
    }

    /** Greys out the long-run buttons and drops the 3D fin model from a panel served to a browser. */
    private static void leaveOutHeavyWork(java.awt.Component c) {
        if (c instanceof javax.swing.JButton b && "Run Finite Volume".equals(b.getText())) {
            b.setEnabled(false);
            b.setToolTipText("Runs for a long time, so browser mode leaves it out. Use the Arc-Sim app.");
        }
        if (c instanceof javax.swing.JComboBox<?> box) {
            for (int i = box.getItemCount() - 1; i >= 0; i--) {
                if (String.valueOf(box.getItemAt(i)).startsWith("3D fin on a wall")) box.removeItemAt(i);
            }
        }
        if (c instanceof java.awt.Container k) for (java.awt.Component ch : k.getComponents()) leaveOutHeavyWork(ch);
    }

    /** The CFD and Fin Lab panels of the window, one set per page, plus rocket previews. */
    private void makeView(String id, String kind, boolean masses) throws IOException {
        if (kind.equals("preview")) {
            Views.preview(id, masses);
            return;
        }
        boolean remote = REMOTE.get();
        String owner = user();
        File ownRoot = remote ? userRoot() : null;
        Views.View[] holder = new Views.View[1];
        com.arc.sim.cfd.CfdPanel.Host host = new com.arc.sim.cfd.CfdPanel.Host() {
            @Override
            public void run(String name, com.arc.sim.cfd.CfdPanel.Task task) {
                String heavy = remote ? heavyWork(name) : null;
                if (heavy != null) {
                    if (holder[0] != null) holder[0].event(Json.map("type", "message", "title", "Browser mode", "kind", "info",
                            "text", heavy + " runs for a long time, so browser mode leaves it out. Run it in the Arc-Sim app."));
                    return;
                }
                try {
                    Jobs.start(name, "cfd", owner, l -> {
                        task.run(l);
                        return null;
                    });
                } catch (IllegalStateException e) {
                    if (holder[0] != null) holder[0].event(Json.map("type", "message", "title", "Browser mode", "kind", "warn", "text", e.getMessage()));
                }
            }

            @Override
            public void log(String text) {
                LogBuffer.appendFor(owner, text);
                String before = LogBuffer.OWNER.get();
                LogBuffer.OWNER.remove();
                System.out.print(text);
                if (before != null) LogBuffer.OWNER.set(before);
            }
        };
        if (kind.equals("launch") && remote) throw new HttpError(403, "Live Launch runs for a long time, so shared links leave it out.");
        // Shared and hosted pages get their own panels (ids carry the user), without the multi-hour runs.
        Views.View v = Views.getOrCreate(id, () -> {
            javax.swing.JComponent c = switch (kind) {
                case "cfd" -> new com.arc.sim.cfd.CfdPanel(host);
                case "finlab" -> new com.arc.sim.fin.FinLabPanel(host);
                case "launch" -> new com.arc.sim.cfd.LaunchPanel(host);
                default -> throw new HttpError(400, "No panel " + kind);
            };
            if (remote) leaveOutHeavyWork(c);
            return c;
        });
        holder[0] = v;
        v.owner = remote ? owner : ""; // "" = the host's own page; a shared link can't take it over
        String base = appDir.getAbsolutePath() + File.separator;
        if (remote) v.shownPath = s -> s.startsWith(base) ? s.substring(base.length()).replace('\\', '/') : new File(s).isAbsolute() ? "(host computer)" : s;
        Views.View fv = v;
        Views.onEdt(() -> v.comp.putClientProperty(Dialogs.SINK, new Dialogs.Sink() {
            @Override
            public void message(String title, String text, int type) {
                fv.event(Json.map("type", "message", "title", title, "text", text,
                        "kind", type == javax.swing.JOptionPane.WARNING_MESSAGE ? "warn" : type == javax.swing.JOptionPane.ERROR_MESSAGE ? "err" : "info"));
            }

            @Override
            public void chooseInto(javax.swing.JTextField target, boolean dirs, String ext) {
                fv.chooseTarget = target;
                fv.event(Json.map("type", "choose", "dirs", dirs, "ext", ext));
            }

            @Override
            public File saveTarget(File suggested) {
                File base = ownRoot != null ? ownRoot : new File(appDir, "OpenRocket");
                try {
                    File c = suggested.getCanonicalFile();
                    if (c.toPath().startsWith(base.getCanonicalFile().toPath())) return c;
                } catch (IOException ignored) {
                }
                base.mkdirs();
                return new File(base, suggested.getName());
            }

            @Override
            public void opened(File f) {
                fv.event(Json.map("type", "opened", "path", rel(f), "dir", f.isDirectory()));
            }
        }));
    }

    /** A web user only reaches the views their own pages made. */
    private static void ownView(String id) {
        Views.View v = Views.find(id);
        if (v == null || !REMOTE.get()) return;
        String me = user();
        if (v.owner == null) v.owner = me;
        else if (me == null || !v.owner.equalsIgnoreCase(me)) throw new HttpError(404, "No view " + id);
    }

    /** Inspect Rocket: the mass components, parachutes and trapezoidal fin sets with the solver's default picks. */
    private Object inspect(Map<String, Object> b) throws Exception {
        File ork = appFile(Json.str(b, "path", ""));
        if (!ork.isFile()) throw new HttpError(404, "File not found: " + Json.str(b, "path", ""));
        SimRunner runner = new SimRunner(ork);
        Rocket rocket = runner.getDocument().getRocket();
        String view = Json.str(b, "view", "");
        if (!view.isEmpty()) Views.setGeometry(view, false, RocketGeometryExtractor.extract(rocket), ork.getName());
        List<RocketInspector.Item<MassComponent>> masses = RocketInspector.listMassComponents(rocket);
        List<RocketInspector.Item<Parachute>> chutes = RocketInspector.listParachutes(rocket);
        List<RocketInspector.Item<TrapezoidFinSet>> fins = RocketInspector.listTrapezoidFinSets(rocket);
        return Json.map("file", ork.getName(), "masses", items(masses), "parachutes", items(chutes), "fins", items(fins),
                "ballast", idOf(RocketInspector.suggestBallastDefault(rocket)),
                "parachute", idOf(RocketInspector.suggestMainParachuteDefault(chutes)),
                "finSet", idOf(RocketInspector.suggestFinSetDefault(fins)));
    }

    private static <T extends RocketComponent> List<Object> items(List<RocketInspector.Item<T>> list) {
        List<Object> out = new ArrayList<>();
        for (RocketInspector.Item<T> it : list) out.add(Json.map("id", it.component.getID().toString(), "label", it.label));
        return out;
    }

    private static String idOf(RocketComponent c) {
        return c == null ? null : c.getID().toString();
    }

    /** The ballast, parachute and fin set the page picked (by component id), found again in the rocket a job loads. */
    private static DesignSolver.ComponentSelection selection(Map<String, Object> b, Rocket rocket) {
        Map<String, Object> m = Json.obj(b.get("selection"));
        if (m.isEmpty()) return null;
        DesignSolver.ComponentSelection sel = new DesignSolver.ComponentSelection();
        String ballast = Json.str(m, "ballast", ""), chute = Json.str(m, "parachute", ""), fin = Json.str(m, "finSet", "");
        for (RocketComponent c : rocket) {
            String cid = c.getID().toString();
            if (cid.equals(ballast) && c instanceof MassComponent mc) sel.ballastComponents = List.of(mc);
            if (cid.equals(chute) && c instanceof Parachute p) sel.parachute = p;
            if (cid.equals(fin) && c instanceof TrapezoidFinSet f) sel.finSet = f;
        }
        return sel;
    }

    private static Long safeResumeIndex(File parquet) {
        try {
            File summary = new File(parquet.getParentFile(), OutputNaming.baseName(parquet) + "_summary.csv");
            if (!summary.exists()) return null;
            for (List<String> row : CsvUtil.read(summary).rows) {
                if (row.size() >= 2 && row.get(0).equals("Safe resume index")) return Long.parseLong(row.get(1).trim());
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Engine 1's "Preview combination count & time estimate", run as a job like the window's. */
    private Object startPreview(Map<String, Object> b) throws Exception {
        Map<String, Object> pb = new LinkedHashMap<>(b);
        pb.put("previewOnly", true);
        @SuppressWarnings("unchecked")
        Map<String, Object> size = (Map<String, Object>) startSweep(pb);
        long total = ((Number) size.get("totalCombos")).longValue();
        long cap = ((Number) size.get("maxCombosSafety")).longValue();
        int threads = ((Number) size.get("threads")).intValue();
        long resume = (long) Json.num(b, "resume", 0);
        File ork = null;
        try {
            ork = Json.str(b, "path", "").isBlank() ? null : appFile(Json.str(b, "path", ""));
        } catch (Exception ignored) {
        }
        File timedOrk = ork;
        Map<String, Object> cfgBody = pb;
        return Jobs.start("Preview grid size", "preview", l -> {
            long remaining = Math.max(0, total - Math.min(resume, total));
            System.out.printf("Grid total: %,d combinations%s%n", total,
                    resume > 0 ? String.format(" (%,d remaining after resume index %,d)", remaining, resume) : "");
            if (remaining > 0 && timedOrk != null && timedOrk.isFile()) {
                System.out.println("Timing a few simulations on this machine to estimate the runtime...");
                GridAxis.SweepConfig cfg = sweepConfig(cfgBody);
                double secPerSim = FullFactorialSweep.calibrate(timedOrk, cfg, Math.min(resume, total), total);
                double estSec = remaining * secPerSim;
                int usable = CpuLimit.threads(Math.min(threads, CpuLimit.TOTAL));
                System.out.printf("Measured %.0f ms per simulation on one thread.%n", secPerSim * 1000);
                System.out.printf("Estimated time: ~%.1f hours single-threaded, ~%.1f hours across %d threads (assumes near-linear scaling)%n",
                        estSec / 3600.0, estSec / 3600.0 / usable, usable);
            } else if (remaining > 0) {
                System.out.println("Choose a rocket .ork file above to get a timed runtime estimate.");
            }
            if (remaining > cap) {
                System.out.println("This EXCEEDS the safety cap (" + cap + ") -- you'll need to check 'Force' or coarsen the grid to actually run it.");
            }
            return Json.map("totalCombos", total, "maxCombosSafety", cap, "threads", threads);
        });
    }

    /** The grid a sweep body describes, on top of the grid config file. */
    private GridAxis.SweepConfig sweepConfig(Map<String, Object> b) throws Exception {
        File props = gridFile(b);
        GridAxis.SweepConfig cfg = props.isFile() ? GridAxis.load(props) : defaultGrid();
        Map<String, Object> axes = Json.obj(b.get("axes"));
        cfg.windAvg = axis(axes, "windAvg", cfg.windAvg);
        cfg.windStdDev = axis(axes, "windStdDev", cfg.windStdDev);
        cfg.turbulencePct = axis(axes, "turbulencePct", cfg.turbulencePct);
        cfg.windDir = axis(axes, "windDir", cfg.windDir);
        cfg.temp = axis(axes, "temp", cfg.temp);
        cfg.pressure = axis(axes, "pressure", cfg.pressure);
        cfg.rodAngle = axis(axes, "rodAngle", cfg.rodAngle);
        List<LaunchSite> sites = new ArrayList<>();
        for (Object o : Json.arr(b.get("sites"))) sites.add(parseSite(o));
        if (!sites.isEmpty()) cfg.sites = sites;
        return cfg;
    }

    private static GridAxis.SweepConfig defaultGrid() {
        GridAxis.SweepConfig cfg = new GridAxis.SweepConfig();
        cfg.windAvg = new GridAxis(0, 22, 0.5);
        cfg.windStdDev = new GridAxis(0, 0, 1);
        cfg.turbulencePct = new GridAxis(0, 60, 10);
        cfg.windDir = new GridAxis(0, 0, 1);
        cfg.temp = new GridAxis(-10, 40, 5);
        cfg.pressure = new GridAxis(970, 1030, 10);
        cfg.rodAngle = new GridAxis(0, 6, 3);
        cfg.maxCombosSafety = 5_000_000;
        cfg.threads = Runtime.getRuntime().availableProcessors();
        return cfg;
    }

    /** The grid config file a sweep uses: the page's, or sweep_grid.properties next to the app. */
    private File gridFile(Map<String, Object> b) throws IOException {
        String p = Json.str(b, "config", "");
        if (p.isBlank() || REMOTE.get()) return new File(appDir, "sweep_grid.properties");
        return appFile(p);
    }

    /** Grid config (.properties): GET loads ranges and sites, POST saves them (this computer only). */
    private Object gridConfig(Req r) throws Exception {
        if (r.method.equals("POST")) {
            if (!r.local) throw new HttpError(403, "Only the computer running Arc-Sim can change the grid config file.");
            Map<String, Object> b = r.json();
            File f = appFile(Json.str(b, "path", "sweep_grid.properties"));
            Properties props = new Properties();
            if (f.exists()) try (InputStream in = new java.io.FileInputStream(f)) {
                props.load(in);
            }
            Map<String, Object> axes = Json.obj(b.get("axes"));
            String[][] keys = {{"windAvg", "windAvg"}, {"windStdDev", "windStdDev"}, {"turbulencePct", "turbulencePct"},
                    {"windDir", "windDir"}, {"temp", "temp"}, {"pressure", "pressure"}, {"rodAngle", "rodAngle"}};
            for (String[] k : keys) {
                Map<String, Object> a = Json.obj(axes.get(k[0]));
                if (a.isEmpty()) continue;
                GridAxis g = GridAxis.fromRangeAndCount(Json.num(a, "min", 0), Json.num(a, "max", 0), (int) Json.num(a, "count", 1));
                props.setProperty(k[1] + ".min", String.valueOf(g.min));
                props.setProperty(k[1] + ".max", String.valueOf(g.max));
                props.setProperty(k[1] + ".step", String.valueOf(g.step));
            }
            List<String> specs = new ArrayList<>();
            for (Object o : Json.arr(b.get("sites"))) specs.add(String.valueOf(o));
            props.setProperty("sites", String.join(",", specs));
            props.setProperty("maxCombosSafety", props.getProperty("maxCombosSafety", "50000000"));
            props.setProperty("threads", props.getProperty("threads", String.valueOf(Runtime.getRuntime().availableProcessors())));
            try (OutputStream out = new java.io.FileOutputStream(f)) {
                props.store(out, "Full-factorial sweep grid for FullFactorialSweep (Engine 1).");
            }
            System.out.println("Saved grid ranges and sites to " + f.getName() + ".");
            return Json.map("path", rel(f));
        }
        File f = REMOTE.get() ? new File(appDir, "sweep_grid.properties") : appFile(r.q("path", "sweep_grid.properties"));
        if (!f.isFile()) throw new HttpError(404, "File not found: " + r.q("path", "sweep_grid.properties"));
        GridAxis.SweepConfig cfg = GridAxis.load(f);
        Map<String, Object> axes = new LinkedHashMap<>();
        axes.put("windAvg", ax(cfg.windAvg));
        axes.put("windStdDev", ax(cfg.windStdDev));
        axes.put("turbulencePct", ax(cfg.turbulencePct));
        axes.put("windDir", ax(cfg.windDir));
        axes.put("temp", ax(cfg.temp));
        axes.put("pressure", ax(cfg.pressure));
        axes.put("rodAngle", ax(cfg.rodAngle));
        List<Object> sites = new ArrayList<>();
        for (LaunchSite ls : cfg.sites) {
            String id = ls.latitudeDeg == LaunchSite.MDRA_SOD_FARM.latitudeDeg && ls.longitudeDeg == LaunchSite.MDRA_SOD_FARM.longitudeDeg ? "MDRA_SOD_FARM"
                    : ls.latitudeDeg == LaunchSite.SPAAR_LANCASTER.latitudeDeg && ls.longitudeDeg == LaunchSite.SPAAR_LANCASTER.longitudeDeg ? "SPAAR_LANCASTER" : "CUSTOM";
            sites.add(Json.map("id", id, "lat", ls.latitudeDeg, "lon", ls.longitudeDeg, "altM", ls.altitudeM));
        }
        System.out.println("Loaded grid ranges and sites from " + f.getName() + ".");
        return Json.map("axes", axes, "sites", sites, "maxCombosSafety", cfg.maxCombosSafety, "threads", cfg.threads);
    }

    private static Map<String, Object> ax(GridAxis g) {
        return Json.map("min", g.min, "max", g.max, "count", g.count());
    }

    /** Plain-text files for "Edit sites/safety cap...": this computer only. */
    private Object textFile(Req r) throws Exception {
        if (!r.local) throw new HttpError(403, "From a shared link files can't be edited as text.");
        if (r.method.equals("POST")) {
            Map<String, Object> b = r.json();
            File f = appFile(Json.str(b, "path", ""));
            Files.writeString(f.toPath(), Json.str(b, "text", ""), StandardCharsets.UTF_8);
            System.out.println("Saved " + f.getName() + ".");
            return Json.map("path", rel(f));
        }
        File f = appFile(r.q("path", ""));
        return Json.map("path", rel(f), "text", f.isFile() ? Files.readString(f.toPath(), StandardCharsets.UTF_8) : "");
    }

    /** "Use Current Location": where this computer is. Never handed to other computers. */
    private Object location(Req r) throws Exception {
        if (!r.local) throw new HttpError(403, "The host computer's location isn't shared over a link. Enter lat/lon by hand.");
        DeviceLocation.Reading d = DeviceLocation.fetch(AppConfig.get().weatherApiKey);
        System.out.printf("Current location resolved via %s: %.5f, %.5f, %.0f m%n", d.source, d.latitudeDeg, d.longitudeDeg, d.altitudeM);
        System.out.println(d.accuracyNote);
        return Json.map("lat", d.latitudeDeg, "lon", d.longitudeDeg, "altM", d.altitudeM, "source", d.source);
    }

    private Object quickstart() throws Exception {
        File guide = new File(appDir, "QUICKSTART.md");
        if (!guide.isFile()) throw new HttpError(404, "QUICKSTART.md was not found alongside the application. It should be distributed "
                + "in the same folder as the jar/launcher.");
        return Json.map("text", Files.readString(guide.toPath(), StandardCharsets.UTF_8));
    }

    /** CPU Limit dialog: GET the settings, POST new ones (this computer only). */
    private Object cpu(Req r) throws Exception {
        if (r.method.equals("POST")) {
            if (!r.local) throw new HttpError(403, "Only the computer running Arc-Sim can change its CPU limit.");
            Map<String, Object> b = r.json();
            String msg = CpuLimit.apply(Json.bool(b, "on", false), (int) Json.num(b, "count", CpuLimit.TOTAL), CpuLimit.mask(),
                    Json.bool(b, "lowPriority", CpuLimit.lowPriority()), Json.bool(b, "efficiency", false));
            if (msg != null) System.out.println(msg);
        }
        return Json.map("on", CpuLimit.enabled(), "count", CpuLimit.cores(), "total", CpuLimit.TOTAL, "lowPriority", CpuLimit.lowPriority(),
                "efficiency", CpuLimit.efficiencyOnly(), "efficiencyCores", CpuLimit.efficiencyCores(), "text", cpuText());
    }

    /** The preview's CAD toggle and print material, and File > Preferences. Changes only from this computer. */
    private Object prefs(Req r) throws Exception {
        if (r.method.equals("POST")) {
            if (!r.local) throw new HttpError(403, "Only the computer running Arc-Sim can change its settings.");
            Map<String, Object> b = r.json();
            if (b.containsKey("meshUsesCad")) MeshSource.setUseCad(Json.bool(b, "meshUsesCad", true));
            if (b.containsKey("printMaterial")) PrintMaterial.setCurrent(PrintMaterial.fromId(Json.str(b, "printMaterial", "")));
            if (b.containsKey("weatherApiKey")) AppConfig.get().weatherApiKey = Json.str(b, "weatherApiKey", "").trim();
            AppConfig.get().save();
        }
        return Json.map("meshUsesCad", MeshSource.useCad(), "printMaterial", PrintMaterial.current().name(),
                "weatherApiKey", r.local ? AppConfig.get().weatherApiKey : null);
    }

    /** Geometry Exporter's Export Mesh: STL/OBJ of the whole rocket and, optionally, every part, in a new run folder. */
    private Object startGeometry(Map<String, Object> b) throws Exception {
        File ork = appFile(Json.str(b, "path", ""));
        if (!ork.isFile()) throw new HttpError(404, "File not found: " + Json.str(b, "path", ""));
        boolean doStl = Json.bool(b, "stl", true), doObj = Json.bool(b, "obj", true), doParts = Json.bool(b, "parts", true);
        if (!doStl && !doObj) throw new HttpError(400, "Pick at least one export format.");
        File outDir = outDir(b, ork, OutputNaming.CAD_FILES_FOLDER);
        return Jobs.start("Geometry Exporter", "geometry", l -> {
            RocketGeometryExtractor.Geometry geo = RocketGeometryExtractor.extract(new SimRunner(ork).getDocument().getRocket());
            File runDir = OutputNaming.uniqueDir(ork, outDir, "geometry");
            String base = OutputNaming.baseName(ork);
            boolean useCad = MeshSource.useCad();
            System.out.println("Mesh source: " + (useCad ? "ARC V2 CAD model (when the airframe matches)" : "generated mesh"));
            List<MeshExporter.Triangle> tris = MeshExporter.buildMesh(geo, useCad);
            System.out.println("Built mesh: " + tris.size() + " triangles. Writing to " + (REMOTE.get() ? rel(runDir) : runDir.getAbsolutePath()));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("runDir", rel(runDir));
            if (doStl) {
                File stl = new File(runDir, base + ".stl");
                MeshExporter.writeStl(tris, stl, ork.getName());
                System.out.println("Wrote " + rel(stl));
                out.put("stl", rel(stl));
            }
            if (doObj) {
                File obj = new File(runDir, base + ".obj");
                MeshExporter.writeObj(tris, obj, ork.getName());
                System.out.println("Wrote " + rel(obj));
                out.put("obj", rel(obj));
            }
            if (doParts) {
                CadParts.export(geo, useCad, new File(runDir, "parts"), base);
                out.put("partsDir", rel(new File(runDir, "parts")));
            }
            return out;
        });
    }
}
