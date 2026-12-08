package com.arc.sim.web;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ngrok in front of browser mode. A free ngrok account comes with one dev domain (something like
 * {@code https://abc123.ngrok-free.dev}) that stays the same every time, so this gives a fixed address without
 * owning a domain. Like the other tunnels it is an outbound connection to ngrok; only {@code 127.0.0.1:<port>} is
 * published, and ngrok passes the public Host and X-Forwarded-For through, so visitors count as remote and need the
 * key or password.
 *
 * <p>Needs {@code ngrok} installed and its authtoken added once ({@code ngrok config add-authtoken ...}).
 */
public final class Ngrok {

    private static final Pattern URL = Pattern.compile("\"?url\"?[=:]\\s*\"?(https://[A-Za-z0-9.-]+)");
    private static Process process;
    private static String url;
    private static final List<String> recent = new ArrayList<>();

    private Ngrok() {
    }

    public static synchronized boolean isRunning() {
        return process != null && process.isAlive() && url != null;
    }

    public static synchronized String url() {
        return isRunning() ? url : null;
    }

    public static File findNgrok() {
        List<File> c = new ArrayList<>();
        String override = System.getProperty("arcsim.ngrok");
        if (override != null) c.add(new File(override));
        String path = System.getenv("PATH");
        String exe = System.getProperty("os.name", "").toLowerCase().contains("win") ? "ngrok.exe" : "ngrok";
        if (path != null) for (String d : path.split(File.pathSeparator)) c.add(new File(d, exe));
        String home = System.getProperty("user.home");
        for (String d : new String[]{"/opt/homebrew/bin", "/usr/local/bin", home + "/.homebrew/bin", home + "/bin"}) c.add(new File(d, exe));
        try {
            c.add(new File(new File(com.arc.sim.AppConfig.appDir(), "tools"), exe));
        } catch (Throwable ignored) {
        }
        for (File f : c) if (f.isFile() && f.canExecute()) return f;
        return null;
    }

    /** Starts ngrok to {@code 127.0.0.1:port} on the account's dev domain and returns the public base URL. */
    public static synchronized String start(int port) throws Exception {
        stop();
        File bin = findNgrok();
        if (bin == null) {
            throw new IllegalStateException("ngrok is not installed. Make a free account at ngrok.com, then in Terminal: "
                    + "brew install ngrok  and  ngrok config add-authtoken <token from the ngrok dashboard>");
        }
        // A second agent can't use the same dev domain. If one is already up (say a hand-run "ngrok http 8080"),
        // its local API on 4040 would also answer the check below with the wrong tunnel, so stop here and say so.
        for (String[] t : localTunnels()) {
            if (!pointsAt(t[1], port)) {
                throw new IllegalStateException("Another ngrok is already running and holding your address (" + t[0] + " -> " + t[1]
                        + "), so ARC-SIM can't use it. Close that one (Ctrl+C in its Terminal window, or run  pkill ngrok ) and try again.");
            }
        }
        List<String> cmd = List.of(bin.getAbsolutePath(), "http", "127.0.0.1:" + port, "--log", "stdout", "--log-format", "logfmt");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        process = p;
        recent.clear();
        final String[] found = {null};
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    synchronized (recent) {
                        recent.add(line);
                        if (recent.size() > 40) recent.remove(0);
                    }
                    if (line.contains("started tunnel") || line.contains("url=")) {
                        Matcher m = URL.matcher(line);
                        if (m.find()) synchronized (found) {
                            found[0] = m.group(1);
                            found.notifyAll();
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }, "ngrok-log");
        reader.setDaemon(true);
        reader.start();
        Runtime.getRuntime().addShutdownHook(new Thread(p::destroy));

        long end = System.currentTimeMillis() + 30_000;
        String got = null;
        while (System.currentTimeMillis() < end && p.isAlive()) {
            synchronized (found) {
                got = found[0];
            }
            if (got == null) got = fromLocalApi(port); // the agent's local API lists the tunnel too
            if (got != null) break;
            Thread.sleep(500);
        }
        if (got == null || !p.isAlive()) {
            String log;
            synchronized (recent) {
                log = String.join("\n", recent.subList(Math.max(0, recent.size() - 8), recent.size()));
            }
            stop();
            if (log.contains("ERR_NGROK_334") || log.contains("already online")) {
                throw new IllegalStateException("Your ngrok address is already in use by another ngrok session (another Terminal window or "
                        + "another computer signed in to the same account). Stop that one (Ctrl+C, or  pkill ngrok ) and try again.");
            }
            throw new IllegalStateException("ngrok did not come up" + (log.contains("authtoken") || log.contains("ERR_NGROK_4018")
                    ? ": add your authtoken first (ngrok config add-authtoken <token>)." : ". Last output:\n" + log));
        }
        url = got.replaceAll("/+$", "");
        System.out.println("ngrok up: " + url + " -> 127.0.0.1:" + port);
        return url;
    }

    /** Our tunnel from the agent's local API: only one that forwards to {@code port}. */
    private static String fromLocalApi(int port) {
        for (String[] t : localTunnels()) if (pointsAt(t[1], port)) return t[0];
        return null;
    }

    static boolean pointsAt(String addr, int port) {
        return addr != null && (addr.endsWith(":" + port) || addr.endsWith(":" + port + "/"));
    }

    /** {public_url, upstream addr} for each tunnel the agent on 127.0.0.1:4040 reports; empty if none is running. */
    static List<String[]> localTunnels() {
        List<String[]> out = new ArrayList<>();
        String body;
        try {
            HttpClient c = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(java.time.Duration.ofMillis(400)).build();
            body = c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + Integer.getInteger("arcsim.ngrokApiPort", 4040) + "/api/tunnels"))
                    .timeout(java.time.Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString()).body();
        } catch (Exception e) {
            return out;
        }
        String[] parts = body.split("\"public_url\"");
        Pattern urlP = Pattern.compile("^\\s*:\\s*\"(https?://[^\"]+)\"");
        Pattern addrP = Pattern.compile("\"addr\"\\s*:\\s*\"([^\"]+)\"");
        for (int i = 1; i < parts.length; i++) {
            Matcher u = urlP.matcher(parts[i]);
            if (!u.find()) continue;
            Matcher a = addrP.matcher(parts[i]);
            out.add(new String[]{u.group(1), a.find() ? a.group(1) : "?"});
        }
        return out;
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
            if (url != null) System.out.println("ngrok closed.");
        }
        process = null;
        url = null;
    }
}
