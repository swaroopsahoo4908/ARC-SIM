package com.arc.sim.web;

import com.arc.sim.AppConfig;
import com.arc.sim.lib.Json;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Extra cores on demand, with commands the host writes. When a job has waited in the queue for {@code burst.waitSec}
 * seconds, the server runs {@code burst.startCommand}; that command is expected to bring up a computer that runs
 * {@code java -jar ArcSim.jar worker --burst ...}. Once that worker has sat idle for {@code burst.idleMinutes}, the
 * server runs {@code burst.stopCommand}. Hours are counted per calendar month (UTC), and no new start happens once
 * {@code burst.hourCap} is reached (0 = no cap).
 *
 * <p>Nothing here knows about any cloud: the two commands are whatever the host puts in the settings file
 * ({@code .arc-sim-config.properties} in the data folder). They are not settable from the web page, since a command
 * box on a web page would let anyone with the admin password run programs on the server.
 */
public final class Burst {

    enum State { OFF, STARTING, ON, STOPPING }

    private static volatile State state = State.OFF;
    private static volatile long since = System.currentTimeMillis();
    private static volatile long lastSeen;
    private static volatile long coolUntil;
    private static volatile String last = "";
    private static final File FILE = new File(AppConfig.appDir(), ".arc-sim-burst.properties");
    private static ScheduledExecutorService timer;

    private Burst() {
    }

    static final class Settings {
        String start, stop;
        int waitSec, idleMinutes, bootMinutes;
        double hourCap;

        static Settings read() {
            AppConfig c = AppConfig.get();
            Settings s = new Settings();
            s.start = c.getField("burst.startCommand", "").trim();
            s.stop = c.getField("burst.stopCommand", "").trim();
            s.waitSec = parse(c.getField("burst.waitSec", "60"), 60);
            s.idleMinutes = parse(c.getField("burst.idleMinutes", "10"), 10);
            s.bootMinutes = parse(c.getField("burst.bootMinutes", "10"), 10);
            try {
                s.hourCap = Double.parseDouble(c.getField("burst.hourCap", "0"));
            } catch (NumberFormatException e) {
                s.hourCap = 0;
            }
            return s;
        }

        private static int parse(String v, int def) {
            try {
                return Math.max(0, Integer.parseInt(v.trim()));
            } catch (NumberFormatException e) {
                return def;
            }
        }
    }

    /** Starts watching the queue (server mode, and only when a start command is set). */
    public static synchronized void watch() {
        if (timer != null) return;
        timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "arc-sim-burst");
            t.setDaemon(true);
            return t;
        });
        timer.scheduleWithFixedDelay(() -> {
            try {
                tick(Settings.read(), System.currentTimeMillis());
            } catch (Throwable e) {
                System.out.println("Burst: " + e);
            }
        }, 15, 15, TimeUnit.SECONDS);
    }

    /** One look at the queue; {@code now} in ms. Package-private for tests. */
    static synchronized void tick(Settings s, long now) {
        if (s.start.isEmpty()) {
            if (state == State.ON || state == State.STARTING) stop(s, now, "the start command was removed");
            return;
        }
        boolean connected = Workers.burstConnected();
        if (connected) lastSeen = now;
        switch (state) {
            case OFF -> {
                if (now < coolUntil) return;
                int waiting = Jobs.waitingLonger(s.waitSec);
                if (waiting == 0) return;
                if (s.hourCap > 0 && hoursThisMonth(now) >= s.hourCap) {
                    if (!last.startsWith("Cap reached")) {
                        last = String.format("Cap reached: %.1f of %.1f hours this month; jobs wait their turn here.", hoursThisMonth(now), s.hourCap);
                        System.out.println("Burst: " + last);
                    }
                    return;
                }
                System.out.println("Burst: " + waiting + " job(s) waited over " + s.waitSec + " s; running the start command.");
                state = State.STARTING;
                since = now;
                run(s.start, "start", waiting);
            }
            case STARTING -> {
                if (connected) {
                    count(now);
                    state = State.ON;
                    since = now;
                    System.out.println("Burst: the extra worker is connected.");
                } else if (now - since > s.bootMinutes * 60_000L) {
                    count(now);
                    stop(s, now, "no worker connected within " + s.bootMinutes + " minutes");
                    coolUntil = now + 10 * 60_000L;
                }
            }
            case ON -> {
                count(now);
                since = now;
                boolean capped = s.hourCap > 0 && hoursThisMonth(now) >= s.hourCap;
                if (!connected && now - lastSeen > 5 * 60_000L) {
                    state = State.OFF;
                    last = "The extra worker went away on its own.";
                    System.out.println("Burst: " + last);
                } else if (Workers.burstIdleFor(capped ? 30_000L : s.idleMinutes * 60_000L)) {
                    stop(s, now, capped ? "monthly hour cap reached" : "idle for " + s.idleMinutes + " minutes");
                }
            }
            case STOPPING -> {
                if (!connected || now - since > 5 * 60_000L) state = State.OFF;
            }
        }
    }

    private static void stop(Settings s, long now, String why) {
        System.out.println("Burst: stopping the extra worker (" + why + ").");
        if (!s.stop.isEmpty()) run(s.stop, "stop", 0);
        state = Workers.burstConnected() ? State.STOPPING : State.OFF;
        since = now;
        last = "Stopped: " + why + ".";
    }

    /** Stop it now (the Hosting tab's button). */
    public static synchronized void stopNow() {
        Settings s = Settings.read();
        long now = System.currentTimeMillis();
        if (state == State.ON || state == State.STARTING) {
            count(now);
            stop(s, now, "stopped from the Hosting tab");
        }
        coolUntil = now + 15 * 60_000L;
    }

    private static void run(String command, String what, int waiting) {
        Thread t = new Thread(() -> {
            try {
                ProcessBuilder pb = new ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true);
                pb.environment().put("ARCSIM_BURST_WAITING", String.valueOf(waiting));
                Process p = pb.start();
                String out = new String(p.getInputStream().readAllBytes());
                boolean ended = p.waitFor(15, TimeUnit.MINUTES);
                int code = ended ? p.exitValue() : -1;
                String tail = out.length() > 600 ? out.substring(out.length() - 600) : out;
                last = "The " + what + " command " + (code == 0 ? "finished" : ended ? "exited with " + code : "timed out") + (tail.isBlank() ? "." : ": " + tail.trim());
                System.out.println("Burst: " + last);
            } catch (Exception e) {
                last = "The " + what + " command couldn't run: " + e.getMessage();
                System.out.println("Burst: " + last);
            }
        }, "arc-sim-burst-" + what);
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ hours this month

    private static synchronized void count(long now) {
        if (state != State.ON && state != State.STARTING) return;
        addHours(Math.max(0, now - since) / 3_600_000.0);
    }

    static synchronized void addHours(double h) {
        Properties p = load();
        String key = "hours." + YearMonth.now(ZoneOffset.UTC);
        double was = 0;
        try {
            was = Double.parseDouble(p.getProperty(key, "0"));
        } catch (NumberFormatException ignored) {
        }
        p.setProperty(key, String.valueOf(was + h));
        try (FileOutputStream o = new FileOutputStream(FILE)) {
            p.store(o, "Arc-Sim burst worker hours per month (UTC)");
        } catch (IOException e) {
            System.out.println("Burst: couldn't save hours: " + e.getMessage());
        }
    }

    static double hoursThisMonth(long now) {
        try {
            double h = Double.parseDouble(load().getProperty("hours." + YearMonth.now(ZoneOffset.UTC), "0"));
            if (state == State.ON || state == State.STARTING) h += Math.max(0, now - since) / 3_600_000.0;
            return h;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Properties load() {
        Properties p = new Properties();
        if (FILE.isFile()) {
            try (FileInputStream in = new FileInputStream(FILE)) {
                p.load(in);
            } catch (IOException ignored) {
            }
        }
        return p;
    }

    /** For the Hosting tab. */
    static Map<String, Object> status() {
        Settings s = Settings.read();
        return Json.map("set", !s.start.isEmpty(), "state", state.name().toLowerCase(java.util.Locale.ROOT),
                "hoursThisMonth", Math.round(hoursThisMonth(System.currentTimeMillis()) * 10) / 10.0, "hourCap", s.hourCap,
                "waitSec", s.waitSec, "idleMinutes", s.idleMinutes, "last", last);
    }

    /** For tests. */
    static synchronized void reset() {
        state = State.OFF;
        since = System.currentTimeMillis();
        coolUntil = 0;
        last = "";
    }
}
