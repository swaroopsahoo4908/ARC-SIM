package com.arc.sim.web;

import com.arc.sim.lib.Json;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One-time setup of a Cloudflare named tunnel for hosting, run from the Hosting tab: installs {@code cloudflared}
 * with Homebrew if needed, signs in to Cloudflare ({@code cloudflared tunnel login}, which opens the browser to pick
 * the domain), creates the tunnel and points the hostname at it. Each step is skipped when it's already done, so
 * running it again is safe.
 *
 * <p>Files live where cloudflared keeps them: {@code ~/.cloudflared/cert.pem} (account sign-in) and
 * {@code ~/.cloudflared/<tunnel id>.json} (the tunnel's credentials). Nothing secret goes in Arc-Sim's folder.
 */
public final class CloudflareSetup {

    private static final Pattern LOGIN_URL = Pattern.compile("https://dash\\.cloudflare\\.com/\\S+");
    private static final Pattern HOST = Pattern.compile("(?i)^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$");

    private CloudflareSetup() {
    }

    public static File dir() {
        return new File(System.getProperty("user.home"), ".cloudflared");
    }

    public static boolean signedIn() {
        return new File(dir(), "cert.pem").isFile();
    }

    /** "https://x.y/" or "x.y/" to "x.y"; null when it isn't a hostname. */
    public static String cleanHost(String s) {
        if (s == null) return null;
        String h = s.trim().toLowerCase().replaceAll("^https?://", "").replaceAll("/.*$", "");
        return HOST.matcher(h).matches() ? h : null;
    }

    /** True when the tunnel can start without any more setup: cloudflared, sign-in and the tunnel's credentials. */
    public static boolean ready(String tunnelId) {
        return Tunnel.findCloudflared() != null && signedIn() && tunnelId != null && !tunnelId.isBlank()
                && new File(dir(), tunnelId + ".json").isFile();
    }

    /**
     * Runs every step that isn't done yet. Returns the tunnel id. Blocking: signing in waits (up to 10 minutes) for
     * the person to approve in the browser.
     */
    public static String run(String tunnelName, String hostname, Consumer<String> log) throws Exception {
        String host = cleanHost(hostname);
        if (host == null) throw new IllegalArgumentException("Enter the hostname, for example arcsim.dpdns.org.");
        if (tunnelName == null || !tunnelName.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Tunnel name: letters, digits, - and _ only.");
        }

        // 1. cloudflared
        File bin = Tunnel.findCloudflared();
        if (bin == null) {
            File brew = brew();
            if (brew == null) {
                throw new IllegalStateException("cloudflared is not installed and Homebrew wasn't found. Install Homebrew "
                        + "from brew.sh, or put cloudflared in a tools/ folder next to ArcSim.jar, then try again.");
            }
            log.accept("Installing cloudflared with Homebrew (a minute or two)...");
            exec(List.of(brew.getPath(), "install", "cloudflared"), log, 900, true);
            bin = Tunnel.findCloudflared();
            if (bin == null) throw new IllegalStateException("Homebrew finished but cloudflared wasn't found.");
        }
        log.accept("cloudflared: " + bin);
        String cf = bin.getPath();

        // 2. Sign in (writes ~/.cloudflared/cert.pem for the domain picked in the browser)
        if (!signedIn()) {
            log.accept("Signing in to Cloudflare: approve in the browser and pick " + zoneHint(host) + ".");
            login(cf, log);
            if (!signedIn()) throw new IllegalStateException("Cloudflare sign-in didn't finish (no cert.pem).");
            log.accept("Signed in.");
        } else {
            log.accept("Already signed in to Cloudflare (" + new File(dir(), "cert.pem") + ").");
        }

        // 3. The tunnel and its credentials
        String id = tunnelId(cf, tunnelName);
        if (id == null) {
            log.accept("Creating tunnel " + tunnelName + "...");
            String out = exec(List.of(cf, "tunnel", "create", tunnelName), log, 120, true);
            Matcher m = Pattern.compile("(?i)with id ([0-9a-f-]{36})").matcher(out);
            id = m.find() ? m.group(1) : tunnelId(cf, tunnelName);
            if (id == null) throw new IllegalStateException("The tunnel was created but its id wasn't found.");
        } else {
            log.accept("Tunnel " + tunnelName + " already exists (" + id + ").");
        }
        File cred = new File(dir(), id + ".json");
        if (!cred.isFile()) {
            log.accept("Writing the tunnel's credentials...");
            exec(List.of(cf, "tunnel", "token", "--cred-file", cred.getPath(), tunnelName), log, 120, true);
        }

        // 4. Point the hostname at the tunnel (a proxied CNAME to <id>.cfargotunnel.com)
        log.accept("Pointing " + host + " at the tunnel...");
        try {
            exec(List.of(cf, "tunnel", "route", "dns", "--overwrite-dns", tunnelName, host), log, 120, true);
        } catch (IllegalStateException e) {
            if (!String.valueOf(e.getMessage()).contains("overwrite-dns")) throw e;
            exec(List.of(cf, "tunnel", "route", "dns", tunnelName, host), log, 120, true);
        }
        log.accept("Cloudflare is set up: https://" + host + "/ (tunnel " + tunnelName + ").");
        return id;
    }

    private static String zoneHint(String host) {
        String[] p = host.split("\\.");
        // arcsim.dpdns.org is its own zone; sim.arcsim.dpdns.org lives in arcsim.dpdns.org.
        return p.length > 3 ? String.join(".", java.util.Arrays.copyOfRange(p, 1, p.length)) : host;
    }

    private static File brew() {
        for (String p : new String[]{"/opt/homebrew/bin/brew", "/usr/local/bin/brew", "/home/linuxbrew/.linuxbrew/bin/brew"}) {
            File f = new File(p);
            if (f.canExecute()) return f;
        }
        return null;
    }

    /** The id of the tunnel with this name on the signed-in account, or null. */
    static String tunnelId(String cf, String name) throws Exception {
        String out = exec(List.of(cf, "tunnel", "list", "--output", "json"), s -> { }, 60, false);
        int start = out.indexOf('[');
        if (start < 0) return null;
        for (Object o : Json.arr(Json.parse(out.substring(start)))) {
            Map<String, Object> t = Json.obj(o);
            // Live tunnels have deleted_at missing or the zero time 0001-01-01.
            String deleted = Json.str(t, "deleted_at", "");
            if (name.equals(Json.str(t, "name", null)) && (deleted.isEmpty() || deleted.startsWith("0001-"))) {
                return Json.str(t, "id", null);
            }
        }
        return null;
    }

    /** {@code cloudflared tunnel login}: prints a URL, opens the browser and waits until the account approves. */
    private static void login(String cf, Consumer<String> log) throws Exception {
        Process p = new ProcessBuilder(cf, "tunnel", "login").redirectErrorStream(true).start();
        boolean[] opened = {false};
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                String url = null;
                boolean failed = false;
                while ((line = in.readLine()) != null) {
                    log.accept("  " + line);
                    Matcher m = LOGIN_URL.matcher(line);
                    if (m.find()) url = m.group();
                    // cloudflared opens the browser itself; open it only when it says that didn't work.
                    if (line.toLowerCase().contains("fail")) failed = true;
                    if (url != null && failed && !opened[0]) {
                        WebServer.openBrowser(url);
                        opened[0] = true;
                    }
                }
            } catch (Exception ignored) {
            }
        }, "cloudflared-login");
        reader.setDaemon(true);
        reader.start();
        if (!p.waitFor(10, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            throw new IllegalStateException("Cloudflare sign-in timed out after 10 minutes.");
        }
        reader.join(2000);
    }

    /** Runs a command, streams its output to the log (when {@code show}), and throws with the tail when it fails. */
    static String exec(List<String> cmd, Consumer<String> log, int timeoutSec, boolean show) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        // A Mac app starts with a bare PATH; Homebrew's folders let brew and cloudflared find their helpers.
        pb.environment().merge("PATH", "/opt/homebrew/bin:/usr/local/bin", (a, b) -> a + ":" + b);
        pb.environment().put("HOMEBREW_NO_AUTO_UPDATE", "1");
        Process p = pb.start();
        List<String> lines = new ArrayList<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    synchronized (lines) {
                        lines.add(line);
                    }
                    if (show) log.accept("  " + line);
                }
            } catch (Exception ignored) {
            }
        }, "setup-step");
        reader.setDaemon(true);
        reader.start();
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new IllegalStateException(String.join(" ", cmd.subList(0, Math.min(3, cmd.size()))) + " timed out.");
        }
        reader.join(2000);
        String out;
        synchronized (lines) {
            out = String.join("\n", lines);
        }
        if (p.exitValue() != 0) {
            String tail;
            synchronized (lines) {
                tail = String.join("\n", lines.subList(Math.max(0, lines.size() - 6), lines.size()));
            }
            throw new IllegalStateException(new File(cmd.get(0)).getName() + " " + String.join(" ", cmd.subList(1, Math.min(4, cmd.size())))
                    + " failed:\n" + tail);
        }
        return out;
    }
}
