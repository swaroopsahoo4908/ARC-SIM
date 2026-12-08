package com.arc.sim.web;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tailscale Funnel in front of browser mode: a fixed public address, {@code https://<computer>.<tailnet>.ts.net},
 * that stays the same every time and needs no domain.
 *
 * <p>Funnel is an outbound connection from this computer to Tailscale's relays; no router port is opened and only
 * {@code http://127.0.0.1:<port>} is published. Funnel passes the {@code *.ts.net} Host through, so the web server
 * sees those visitors as remote and asks for the key or password.
 *
 * <p>Needs the Tailscale app installed and signed in. The first time, Tailscale asks you to approve Funnel for the
 * tailnet in the browser.
 */
public final class Funnel {

    private static final Pattern APPROVE_URL = Pattern.compile("https://login\\.tailscale\\.com/\\S+");
    private static final Pattern DNS_NAME = Pattern.compile("\"Self\"\\s*:\\s*\\{.*?\"DNSName\"\\s*:\\s*\"([^\"]+)\"", Pattern.DOTALL);

    private static String url;
    private static int port = -1;

    private Funnel() {
    }

    public static synchronized boolean isRunning() {
        return url != null;
    }

    /** Public base URL (no trailing slash) while on, else null. */
    public static synchronized String url() {
        return url;
    }

    /** The tailscale CLI: on the PATH, the CLI integration, Homebrew, or inside the Mac app. */
    public static File findTailscale() {
        List<File> c = new ArrayList<>();
        String override = System.getProperty("arcsim.tailscale");
        if (override != null) c.add(new File(override));
        String path = System.getenv("PATH");
        if (path != null) for (String d : path.split(File.pathSeparator)) c.add(new File(d, "tailscale"));
        c.add(new File("/usr/local/bin/tailscale"));
        c.add(new File("/opt/homebrew/bin/tailscale"));
        c.add(new File("/Applications/Tailscale.app/Contents/MacOS/Tailscale"));
        c.add(new File("C:\\Program Files\\Tailscale\\tailscale.exe"));
        for (File f : c) if (f.isFile() && f.canExecute()) return f;
        return null;
    }

    /** Thrown when Tailscale wants Funnel approved in the browser first; {@link #approveUrl} is the page. */
    public static final class NeedsApproval extends IllegalStateException {
        public final String approveUrl;

        NeedsApproval(String approveUrl) {
            super("Tailscale needs you to allow Funnel for this computer once. Open " + approveUrl
                    + " , approve it, then try again.");
            this.approveUrl = approveUrl;
        }
    }

    /** Points Funnel (public port 443) at {@code 127.0.0.1:localPort} and returns the public base URL. */
    public static synchronized String start(int localPort) throws Exception {
        File ts = findTailscale();
        if (ts == null) {
            throw new IllegalStateException("Tailscale is not installed. Get it from tailscale.com/download (or the Mac App Store), "
                    + "open it and sign in, then try again.");
        }
        Result on = run(ts, 40, "funnel", "--bg", "--https=443", "127.0.0.1:" + localPort);
        Matcher m = APPROVE_URL.matcher(on.out);
        if (m.find() && (on.code != 0 || !on.finished)) throw new NeedsApproval(m.group());
        if (!on.finished) throw new IllegalStateException("tailscale funnel did not finish:\n" + on.out);
        if (on.code != 0) throw new IllegalStateException("tailscale funnel failed:\n" + on.out);

        Result st = run(ts, 15, "status", "--json");
        Matcher d = DNS_NAME.matcher(st.out);
        if (!d.find()) throw new IllegalStateException("Could not read this computer's Tailscale name. Is Tailscale signed in?\n" + st.out);
        url = "https://" + d.group(1).replaceAll("\\.$", "");
        port = localPort;
        Runtime.getRuntime().addShutdownHook(new Thread(Funnel::stopQuietly));
        System.out.println("Tailscale Funnel on: " + url + " -> 127.0.0.1:" + localPort);
        return url;
    }

    /** Turns this Funnel off (port 443). */
    public static synchronized void stop() {
        if (url == null) return;
        stopQuietly();
        System.out.println("Tailscale Funnel off.");
    }

    private static synchronized void stopQuietly() {
        File ts = findTailscale();
        if (ts != null && url != null) {
            try {
                run(ts, 15, "funnel", "--https=443", "off");
            } catch (Exception ignored) {
            }
        }
        url = null;
        port = -1;
    }

    private record Result(int code, boolean finished, String out) {
    }

    private static Result run(File ts, int timeoutS, String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        cmd.add(ts.getAbsolutePath());
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().put("TAILSCALE_BE_CLI", "1"); // the Mac app binary otherwise may open its window
        Process p = pb.start();
        StringBuilder out = new StringBuilder();
        Thread reader = new Thread(() -> {
            try {
                out.append(new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        });
        reader.setDaemon(true);
        reader.start();
        boolean done = p.waitFor(timeoutS, TimeUnit.SECONDS);
        if (!done) p.destroy();
        reader.join(2000);
        return new Result(done ? p.exitValue() : -1, done, out.toString());
    }
}
