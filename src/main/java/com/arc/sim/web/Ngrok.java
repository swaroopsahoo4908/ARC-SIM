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
            if (got == null) got = fromLocalApi(); // the agent's local API lists the tunnel too
            if (got != null) break;
            Thread.sleep(500);
        }
        if (got == null || !p.isAlive()) {
            String log;
            synchronized (recent) {
                log = String.join("\n", recent.subList(Math.max(0, recent.size() - 8), recent.size()));
            }
            stop();
            throw new IllegalStateException("ngrok did not come up" + (log.contains("authtoken") || log.contains("ERR_NGROK_4018")
                    ? ": add your authtoken first (ngrok config add-authtoken <token>)." : ". Last output:\n" + log));
        }
        url = got.replaceAll("/+$", "");
        System.out.println("ngrok up: " + url + " -> 127.0.0.1:" + port);
        return url;
    }

    private static String fromLocalApi() {
        try {
            HttpClient c = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(java.time.Duration.ofMillis(400)).build();
            String body = c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:4040/api/tunnels")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).body();
            Matcher m = Pattern.compile("\"public_url\"\\s*:\\s*\"(https://[^\"]+)\"").matcher(body);
            return m.find() ? m.group(1) : null;
        } catch (Exception e) {
            return null;
        }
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
