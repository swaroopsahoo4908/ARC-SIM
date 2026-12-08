package com.arc.sim.web;

import com.arc.sim.AppConfig;
import com.arc.sim.EtaTracker;
import com.arc.sim.LeaderboardListener;
import com.arc.sim.LeaderboardRow;
import com.arc.sim.ProgressListener;
import com.arc.sim.lib.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The job list of browser mode, the same as the desktop window's: every job gets a row (Queued, Running, Done,
 * Stopped, Failed) with its progress, elapsed time and ETA; "Run at once" jobs run side by side and the rest wait.
 * Finished rows drop off after a few seconds, failed ones stay until dismissed. A job can publish live leaderboards
 * ({@link #board}) that the engine tabs show while it runs.
 */
public final class Jobs {

    public interface Work {
        Object run(ProgressListener listener) throws Exception;
    }

    private static final long KEEP_FINISHED_MS = 8000;
    private static final int MAX_AT_ONCE = Math.max(8, Runtime.getRuntime().availableProcessors());

    /** One row of the list. */
    static final class Job {
        final int id;
        final String name, kind;
        volatile String state = "queued";
        volatile long processed, total, startedAt, endedAt;
        volatile double eta = Double.NaN;
        volatile Object result;
        volatile String error;
        volatile boolean cancelRequested;
        volatile Future<?> future;
        final Map<String, List<LeaderboardRow>> boards = new LinkedHashMap<>();

        Job(int id, String name, String kind) {
            this.id = id;
            this.name = name;
            this.kind = kind;
        }

        boolean active() {
            return state.equals("queued") || state.equals("running");
        }

        Map<String, Object> json() {
            long now = System.currentTimeMillis();
            Map<String, Object> b = new LinkedHashMap<>();
            synchronized (boards) {
                for (var e : boards.entrySet()) {
                    List<Object> rows = new ArrayList<>();
                    for (LeaderboardRow r : e.getValue()) rows.add(Json.map("rank", r.rank, "score", r.score, "apogeeM", r.apogeeM,
                            "flightTimeS", r.flightTimeS, "detail", r.detail));
                    b.put(e.getKey(), rows);
                }
            }
            return Json.map("id", id, "tag", "#" + id, "name", name, "kind", kind, "state", state, "processed", processed,
                    "total", total, "etaSeconds", Double.isNaN(eta) ? null : eta, "eta", Double.isNaN(eta) ? null : EtaTracker.formatDuration(eta),
                    "elapsed", startedAt == 0 ? null : EtaTracker.formatDuration(((endedAt > 0 ? endedAt : now) - startedAt) / 1000.0),
                    "elapsedSeconds", startedAt == 0 ? 0 : ((endedAt > 0 ? endedAt : now) - startedAt) / 1000.0,
                    "stopping", cancelRequested && state.equals("running"), "result", result, "error", error, "boards", b);
        }
    }

    private static final ThreadLocal<Job> CURRENT = new ThreadLocal<>();
    private static final List<Job> rows = new ArrayList<>();
    private static final AtomicInteger counter = new AtomicInteger();
    private static final ThreadPoolExecutor POOL;
    private static volatile Job latest;

    static {
        int initial;
        try {
            int cores = Runtime.getRuntime().availableProcessors();
            initial = Integer.parseInt(AppConfig.get().getField("jobs.atOnce", String.valueOf(Math.min(4, Math.max(2, cores / 2)))));
        } catch (Exception e) {
            initial = 2;
        }
        initial = Math.max(1, Math.min(MAX_AT_ONCE, initial));
        AtomicInteger n = new AtomicInteger();
        POOL = new ThreadPoolExecutor(initial, initial, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "arc-sim-web-job-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    private Jobs() {
    }

    public static Map<String, Object> start(String jobName, Work work) {
        return start(jobName, "", work);
    }

    /** Queues a job; it starts as soon as a slot is free. {@code kind} tells the page which tab it belongs to. */
    public static synchronized Map<String, Object> start(String jobName, String kind, Work work) {
        Job j = new Job(counter.incrementAndGet(), jobName, kind);
        rows.add(j);
        latest = j;
        System.out.println(">>> Queued: " + jobName + (running() >= POOL.getCorePoolSize() ? " (waiting for a free slot)" : ""));
        j.future = POOL.submit(() -> run(j, work));
        return j.json();
    }

    private static void run(Job j, Work work) {
        if (j.cancelRequested) return;
        CURRENT.set(j);
        j.startedAt = System.currentTimeMillis();
        j.state = "running";
        System.out.println(">>> Starting: " + j.name);
        try {
            Object r = work.run((p, t, e) -> {
                j.processed = p;
                j.total = t;
                j.eta = e;
            });
            j.result = r;
            boolean stopped = j.cancelRequested || Thread.currentThread().isInterrupted();
            j.state = stopped ? "stopped" : "done";
            System.out.printf(">>> %s: %s (%.1fs)%n", stopped ? "Stopped" : "Finished", j.name, (System.currentTimeMillis() - j.startedAt) / 1000.0);
        } catch (InterruptedException | CancellationException ex) {
            j.state = "stopped";
            System.out.println(">>> Stopped: " + j.name);
        } catch (Throwable ex) {
            boolean stopped = j.cancelRequested && (ex.getCause() instanceof InterruptedException
                    || String.valueOf(ex.getMessage()).toLowerCase(java.util.Locale.ROOT).contains("cancel"));
            j.state = stopped ? "stopped" : "failed";
            j.error = stopped ? "stopped" : String.valueOf(ex.getMessage() == null ? ex : ex.getMessage());
            if (stopped) System.out.println(">>> Stopped: " + j.name);
            else System.out.println(">>> FAILED: " + j.name + " -- " + ex);
        } finally {
            j.endedAt = System.currentTimeMillis();
            CURRENT.remove();
            Thread.interrupted();
        }
    }

    /** A leaderboard of the job running on this thread, shown live on its tab under {@code key}. */
    public static LeaderboardListener board(String key) {
        Job j = CURRENT.get();
        if (j == null) return LeaderboardListener.NONE;
        synchronized (j.boards) {
            j.boards.put(key, new ArrayList<>());
        }
        return top -> {
            synchronized (j.boards) {
                j.boards.put(key, new ArrayList<>(top));
            }
        };
    }

    public static synchronized boolean cancel(int id) {
        for (Job j : rows) {
            if (j.id != id) continue;
            if (j.state.equals("queued")) {
                j.cancelRequested = true;
                if (j.future != null) j.future.cancel(false);
                j.state = "stopped";
                j.error = "cancelled before it started";
                j.endedAt = System.currentTimeMillis();
                System.out.println(">>> Cancelled before starting: " + j.name);
                return true;
            }
            if (j.state.equals("running")) {
                j.cancelRequested = true;
                if (j.future != null) j.future.cancel(true);
                System.out.println("Cancel requested for " + j.name + " -- stopping at the next safe checkpoint...");
                return true;
            }
            rows.remove(j);
            return false;
        }
        return false;
    }

    /** Cancel All: every running and queued job. */
    public static synchronized boolean cancel() {
        boolean any = false;
        for (Job j : new ArrayList<>(rows)) if (j.active()) any |= cancel(j.id);
        return any;
    }

    public static synchronized void dismiss(int id) {
        rows.removeIf(j -> j.id == id && !j.active());
    }

    public static boolean busy() {
        return running() + queued() > 0;
    }

    private static synchronized int running() {
        int n = 0;
        for (Job j : rows) if (j.state.equals("running")) n++;
        return n;
    }

    private static synchronized int queued() {
        int n = 0;
        for (Job j : rows) if (j.state.equals("queued")) n++;
        return n;
    }

    public static synchronized int atOnce() {
        return POOL.getCorePoolSize();
    }

    public static int maxAtOnce() {
        return MAX_AT_ONCE;
    }

    public static synchronized void setAtOnce(int n) {
        n = Math.max(1, Math.min(MAX_AT_ONCE, n));
        if (n >= POOL.getCorePoolSize()) {
            POOL.setMaximumPoolSize(n);
            POOL.setCorePoolSize(n);
        } else {
            POOL.setCorePoolSize(n);
            POOL.setMaximumPoolSize(n);
        }
        AppConfig.get().setField("jobs.atOnce", String.valueOf(n));
    }

    /** The job list plus the newest job's fields at the top level (the page's tabs read their own job by id). */
    public static synchronized Map<String, Object> status(long logFrom) {
        long now = System.currentTimeMillis();
        rows.removeIf(j -> (j.state.equals("done") || j.state.equals("stopped")) && j.endedAt > 0 && now - j.endedAt > KEEP_FINISHED_MS
                && j != latest);
        List<Object> list = new ArrayList<>();
        for (Job j : rows) list.add(j.json());
        int run = running(), q = queued();
        Map<String, Object> out = new LinkedHashMap<>();
        if (latest != null) out.putAll(latest.json());
        else out.putAll(Json.map("name", "", "state", "idle"));
        out.put("jobs", list);
        out.put("summary", run == 0 && q == 0 ? "Idle" : run + " running" + (q > 0 ? ", " + q + " queued" : ""));
        out.put("atOnce", atOnce());
        out.put("maxAtOnce", MAX_AT_ONCE);
        out.put("logEnd", LogBuffer.end());
        return out;
    }

    /** One job's fields, or null once it has left the list. */
    public static synchronized Map<String, Object> job(int id) {
        for (Job j : rows) if (j.id == id) return j.json();
        return latest != null && latest.id == id ? latest.json() : null;
    }
}
