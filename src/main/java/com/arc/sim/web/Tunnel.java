package com.arc.sim.web;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs Cloudflare's {@code cloudflared} next to browser mode so people outside the network can reach it.
 *
 * <p>The tunnel is an outbound connection from this computer to Cloudflare: no router port is opened and nothing
 * else on the computer is published, only {@code http://127.0.0.1:<port>}. Requests that come through it carry
 * Cloudflare's headers, so the web server treats them as remote and asks for the share key.
 *
 * <p>Two kinds: a quick tunnel (no account, random {@code https://*.trycloudflare.com} address that changes every
 * start; optional {@code --allowed-mail} one-time-PIN gate), or a named tunnel made with {@code cloudflared tunnel
 * create} and routed to a hostname on your own domain. A quick tunnel won't start while
 * {@code ~/.cloudflared/config.yaml} exists; move that file aside or use the named tunnel.
 */
public final class Tunnel {

    private static final Pattern QUICK_URL = Pattern.compile("https://[a-z0-9-]+\\.trycloudflare\\.com");
    private static final Pattern CONNECTED = Pattern.compile("(?i)registered tunnel connection");

    private static Process process;
    private static String url;
    private static final List<String> recent = new ArrayList<>();

    private Tunnel() {
    }

    public static synchronized boolean isRunning() {
        return process != null && process.isAlive();
    }

    /** The public base URL (no trailing slash) while running, else null. */
    public static synchronized String url() {
        return isRunning() ? url : null;
    }

    /** Finds cloudflared: on the PATH, in the usual Homebrew places, or in a tools/ folder next to the app. */
    public static File findCloudflared() {
        List<File> candidates = new ArrayList<>();
        String path = System.getenv("PATH");
        if (path != null) for (String dir : path.split(File.pathSeparator)) candidates.add(new File(dir, exe()));
        String home = System.getProperty("user.home");
        for (String dir : new String[]{"/opt/homebrew/bin", "/usr/local/bin", home + "/.homebrew/bin", home + "/homebrew/bin",
                "/usr/bin", "C:\\Program Files (x86)\\cloudflared", "C:\\Program Files\\cloudflared"}) {
            candidates.add(new File(dir, exe()));
        }
        try {
            candidates.add(new File(new File(com.arc.sim.AppConfig.appDir(), "tools"), exe()));
        } catch (Throwable ignored) {
        }
        for (File f : candidates) if (f.isFile() && f.canExecute()) return f;
        return null;
    }

    private static String exe() {
        return System.getProperty("os.name", "").toLowerCase().contains("win") ? "cloudflared.exe" : "cloudflared";
    }

    /**
     * Starts the tunnel to {@code http://127.0.0.1:port} and waits up to 45 s for it to come up. Returns the public
     * base URL. Replaces a tunnel that is already running.
     */
    public static synchronized String start(int port, String tunnelName, String hostname, String allowedMail) throws Exception {
        stop();
        File bin = findCloudflared();
        if (bin == null) {
            throw new IllegalStateException("cloudflared is not installed. On a Mac: brew install cloudflared "
                    + "(or download it from Cloudflare and put it in a tools/ folder next to ArcSim.jar).");
        }
        boolean named = tunnelName != null && !tunnelName.isBlank();
        if (named && (hostname == null || hostname.isBlank())) {
            throw new IllegalArgumentException("A named tunnel needs the hostname routed to it, e.g. arcsim.example.org.");
        }
        String origin = "http://127.0.0.1:" + port;
        List<String> cmd = new ArrayList<>(List.of(bin.getAbsolutePath(), "tunnel", "--no-autoupdate"));
        if (named) {
            cmd.addAll(List.of("run", "--url", origin, tunnelName.trim()));
        } else {
            cmd.addAll(List.of("--url", origin));
            if (allowedMail != null && !allowedMail.isBlank()) cmd.addAll(List.of("--allowed-mail", allowedMail.replace(" ", "")));
        }
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        recent.clear();
        Process p = pb.start();
        process = p;
        CompletableFuture<String> ready = new CompletableFuture<>();
        String fixedUrl = named ? "https://" + hostname.trim().replaceAll("^https?://", "").replaceAll("/+$", "") : null;
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    synchronized (recent) {
                        recent.add(line);
                        if (recent.size() > 40) recent.remove(0);
                    }
                    if (!named) {
                        Matcher m = QUICK_URL.matcher(line);
                        if (m.find()) ready.complete(m.group());
                    } else if (CONNECTED.matcher(line).find()) {
                        ready.complete(fixedUrl);
                    }
                }
            } catch (IOException ignored) {
            }
            ready.complete(null);
        }, "cloudflared-log");
        reader.setDaemon(true);
        reader.start();
        Runtime.getRuntime().addShutdownHook(new Thread(p::destroy));

        String got;
        try {
            got = ready.get(45, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            got = null;
        }
        if (got == null || !p.isAlive()) {
            String log;
            synchronized (recent) {
                log = String.join("\n", recent.subList(Math.max(0, recent.size() - 8), recent.size()));
            }
            stop();
            throw new IllegalStateException("cloudflared did not come up. Last output:\n" + log);
        }
        url = got;
        System.out.println("Cloudflare tunnel up: " + url + (named ? " (tunnel " + tunnelName.trim() + ")" : " (quick tunnel)"));
        return url;
    }

    public static synchronized void stop() {
        if (process != null) {
            process.destroy();
            try {
                if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
            System.out.println("Cloudflare tunnel closed.");
        }
        process = null;
        url = null;
    }
}
