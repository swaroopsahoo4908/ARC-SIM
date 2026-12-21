package com.arc.sim.web;

import com.arc.sim.AppConfig;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Pushes to Sky's phone through ntfy (the ntfy app subscribed to a secret topic), and keeps a healthchecks.io check fed
 * so an outage is reported even when this Mac can't say anything (asleep, off, no internet).
 * <ul>
 * <li>Admin sign-in codes for two-factor /admin.</li>
 * <li>Offline alerts: once a minute the public link(s) are fetched from outside through the tunnel; all up pings the
 * healthchecks URL, any down twice in a row pings its /fail and pushes "down" (and "back up" later). If pings stop
 * altogether, healthchecks.io raises the alarm itself through its own ntfy integration.</li>
 * <li>Hosting started or stopped, and the watchdog bringing a tunnel back.</li>
 * </ul>
 * An ntfy.sh topic is public to anyone who knows its name, so the name is long and random and is kept with the
 * passwords, never in the tracked config.
 */
public final class Alerts {

    private static final String TOPIC = "alerts.ntfyTopic";
    private static final String HC_URL = "alerts.healthcheckUrl";
    private static final String SERVER = "alerts.ntfyServer";
    public static final String TWO_FACTOR = "web.admin2fa";

    private static final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private static final SecureRandom rnd = new SecureRandom();
    private static Thread monitor;
    private static volatile String status = "Not watching (hosting is off).";
    private static volatile long lastCheck;
    private static int downStreak;
    private static boolean reportedDown;

    private Alerts() {
    }

    public static String topic() {
        String t = Secrets.get(TOPIC);
        return t == null || t.isBlank() ? null : t;
    }

    public static String server() {
        String s = AppConfig.get().getField(SERVER, "https://ntfy.sh");
        return s.replaceAll("/+$", "");
    }

    /** A new random topic (about 120 bits): the old one stops getting anything. */
    public static String newTopic() {
        final String abc = "abcdefghijkmnpqrstuvwxyz23456789";
        StringBuilder b = new StringBuilder("arcsim-");
        for (int i = 0; i < 24; i++) b.append(abc.charAt(rnd.nextInt(abc.length())));
        Secrets.set(TOPIC, b.toString());
        return b.toString();
    }

    public static void clearTopic() {
        Secrets.set(TOPIC, null);
        AppConfig.get().setField(TWO_FACTOR, "false");
        AppConfig.get().save();
    }

    public static String healthcheckUrl() {
        String u = Secrets.get(HC_URL);
        return u == null || u.isBlank() ? null : u;
    }

    public static void setHealthcheckUrl(String url) {
        url = url == null ? "" : url.trim();
        if (!url.isEmpty() && !url.matches("https://[A-Za-z0-9.-]+/[A-Za-z0-9_./-]+")) {
            throw new IllegalArgumentException("That doesn't look like a ping URL (e.g. https://hc-ping.com/1f2e...).");
        }
        Secrets.set(HC_URL, url.isEmpty() ? null : url);
    }

    /** Two-factor /admin: on only with a topic to send codes to. */
    public static boolean twoFactor() {
        return topic() != null && Boolean.parseBoolean(AppConfig.get().getField(TWO_FACTOR, "false"));
    }

    public static void setTwoFactor(boolean on) {
        if (on && topic() == null) throw new IllegalStateException("Make an ntfy topic and subscribe to it on your phone first.");
        AppConfig.get().setField(TWO_FACTOR, String.valueOf(on));
        AppConfig.get().save();
    }

    /** Sends now; returns null when ntfy took it, else what went wrong. */
    public static String sendNow(String title, String message, int priority, String tags) {
        String t = topic();
        if (t == null) return "No ntfy topic set.";
        try {
            HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(server() + "/" + t)).timeout(Duration.ofSeconds(15))
                    .header("Title", ascii(title)).header("Priority", String.valueOf(priority))
                    .POST(HttpRequest.BodyPublishers.ofString(message, StandardCharsets.UTF_8));
            if (tags != null) rb.header("Tags", tags);
            HttpResponse<String> r = http.send(rb.build(), HttpResponse.BodyHandlers.ofString());
            return r.statusCode() / 100 == 2 ? null : "ntfy answered HTTP " + r.statusCode();
        } catch (Exception e) {
            return "Couldn't reach " + server() + ": " + e.getMessage();
        }
    }

    /** Sends in the background; failures go to the log. */
    public static void send(String title, String message, int priority, String tags) {
        if (topic() == null) return;
        Thread th = new Thread(() -> {
            String err = sendNow(title, message, priority, tags);
            if (err != null) System.out.println("Phone alert not sent: " + err);
        }, "ntfy-send");
        th.setDaemon(true);
        th.start();
    }

    private static String ascii(String s) {
        return s.replaceAll("[^\\x20-\\x7e]", "-");
    }

    // ------------------------------------------------------------------ two-factor codes

    /** A 6-digit code for an admin sign-in from {@code address}; pushed to the phone. Returns the code, or throws. */
    static String sendCode(String address, String via) {
        String code = String.format("%06d", rnd.nextInt(1_000_000));
        String err = sendNow("Arc-Sim admin code " + code, "Code " + code + " signs in on /admin" + (via != null ? " (" + via + ")" : "")
                + " from " + address + ". It works for 5 minutes. If this wasn't you, someone has the admin password: change it.", 5, "key");
        if (err != null) throw new IllegalStateException(err);
        return code;
    }

    // ------------------------------------------------------------------ offline alerts

    public static String status() {
        return status;
    }

    public static synchronized void hostingStarted(String link, String link2) {
        send("Arc-Sim is online", "Hosting at " + (link != null ? link : "") + (link2 != null ? (link != null ? " and " : "") + link2 : ""), 3, "white_check_mark");
        if (monitor != null) return;
        downStreak = 0;
        reportedDown = false;
        monitor = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(lastCheck == 0 ? 20_000 : 60_000);
                } catch (InterruptedException e) {
                    return;
                }
                try {
                    check();
                } catch (Exception e) {
                    status = "Check failed: " + e.getMessage();
                }
            }
        }, "offline-alerts");
        monitor.setDaemon(true);
        monitor.start();
    }

    public static synchronized void hostingStopped() {
        if (monitor != null) {
            monitor.interrupt();
            monitor = null;
        }
        status = "Not watching (hosting is off).";
        send("Arc-Sim hosting stopped", "The public link was turned off on the Mac. healthchecks.io will report it down once its grace time passes.", 3, "stop_sign");
    }

    /** The watchdog's news: a tunnel died and was started again (or couldn't be). */
    public static void watchdog(String what) {
        send("Arc-Sim: " + what, what + " (" + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) + ")", 3, "wrench");
    }

    private static void check() {
        lastCheck = System.currentTimeMillis();
        String a = com.arc.sim.Hosting.link(), b = com.arc.sim.Hosting.secondLink();
        StringBuilder down = new StringBuilder();
        int tried = 0;
        for (String l : new String[]{a, b}) {
            if (l == null) continue;
            tried++;
            String why = probe(l);
            if (why != null) down.append(down.length() == 0 ? "" : "; ").append(l).append(": ").append(why);
        }
        String now = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
        if (tried == 0) {
            status = "No public link yet (" + now + ").";
            return;
        }
        if (down.length() == 0) {
            downStreak = 0;
            ping("");
            status = "All links answering (checked " + now + ")" + (healthcheckUrl() != null ? ", healthchecks.io pinged." : ".");
            if (reportedDown) {
                reportedDown = false;
                send("Arc-Sim is back up", "The public link answers again.", 3, "white_check_mark");
            }
        } else {
            downStreak++;
            status = "Not answering (" + now + "): " + down;
            if (downStreak >= 2) {
                ping("/fail");
                if (!reportedDown) {
                    reportedDown = true;
                    send("Arc-Sim link down", down + ". The Mac is up; the watchdog keeps restarting the tunnel.", 4, "warning");
                }
            }
        }
    }

    /** Fetches the sign-in page's icon through the public address, the way a visitor would. */
    private static String probe(String link) {
        try {
            HttpRequest r = HttpRequest.newBuilder(URI.create(link.replaceAll("/+$", "") + "/icon.png")).timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "Arc-Sim offline check").header("ngrok-skip-browser-warning", "1").GET().build();
            HttpResponse<Void> resp = http.send(r, HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() == 200 ? null : "HTTP " + resp.statusCode();
        } catch (Exception e) {
            return e.getClass().getSimpleName() + (e.getMessage() != null ? " " + e.getMessage() : "");
        }
    }

    private static void ping(String suffix) {
        String u = healthcheckUrl();
        if (u == null) return;
        try {
            http.send(HttpRequest.newBuilder(URI.create(u + suffix)).timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            System.out.println("healthchecks.io ping failed: " + e.getMessage());
        }
    }

    /** For the Hosting tabs. */
    public static Map<String, Object> json() {
        String t = topic();
        return com.arc.sim.lib.Json.map("topic", t, "server", server(), "subscribe", t == null ? null : server() + "/" + t,
                "twoFactor", twoFactor(), "healthcheckUrl", healthcheckUrl(), "status", status);
    }
}
