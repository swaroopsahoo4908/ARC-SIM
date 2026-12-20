package com.arc.sim.web;

import com.arc.sim.AppConfig;
import com.arc.sim.CpuLimit;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The job list of browser mode. Every job gets a row (Queued, Running, Done, Stopped, Failed) with its progress,
 * elapsed time and ETA, and belongs to the web user who started it (null = the host). Jobs start in priority order,
 * then oldest first, as long as two budgets allow:
 * <ul>
 *   <li>cores: at most {@link CpuLimit#webCores()} jobs run at once, and their threads and parallel loops together
 *   stay within that many cores ({@link CpuLimit#asWebWork});</li>
 *   <li>memory: the estimated heap of the running jobs stays under the web memory budget, and the JVM must have that
 *   much free.</li>
 * </ul>
 * The host reorders the queue and cancels jobs from the Hosting tab. Finished rows drop off after a few seconds,
 * failed ones stay until dismissed. A job can publish live leaderboards ({@link #board}) for its tab.
 */
public final class Jobs {

    public interface Work {
        Object run(ProgressListener listener) throws Exception;
    }

    /**
     * The same job in a form a worker (Workers) can run: what kind of work, its settings, the files it reads, the
     * folder its output goes to here, and how to turn the worker's answer into this job's result. A job that has one
     * may run on a connected worker instead of on this machine.
     */
    public static final class Remote {
        public final String kind;
        public final Map<String, Object> spec;
        public final Map<String, java.io.File> inputs;
        public final java.io.File outDir;
        public final Finish finish;

        public interface Finish {
            /** {@code value}: the result the worker sent (JSON); {@code object}: its result.bin (or null); output is already in outDir. */
            Object finish(Object value, byte[] object) throws Exception;
        }

        public Remote(String kind, Map<String, Object> spec, Map<String, java.io.File> inputs, java.io.File outDir, Finish finish) {
            this.kind = kind;
            this.spec = spec;
            this.inputs = inputs;
            this.outDir = outDir;
            this.finish = finish;
        }
    }

    /** Engine 2, Engine 3 and the CFD finite-volume runs: these go to a heavy worker (the Mac) whenever one is connected. */
    static boolean heavy(String kind) {
        return kind.equals("design") || kind.equals("weather") || kind.equals("cfd-heavy");
    }

    private static final long KEEP_FINISHED_MS = 8000;
    /** Most jobs one web user may have queued or running at a time. */
    static final int PER_USER = 3;

    static final class Job {
        final int id;
        final String name, kind, owner;
        final int memMb;
        final long queuedAt = System.currentTimeMillis();
        volatile int priority;
        volatile String state = "queued";
        volatile long processed, total, startedAt, endedAt;
        volatile double eta = Double.NaN;
        volatile Object result;
        volatile String error;
        volatile boolean cancelRequested;
        /** Set when run() actually begins; until then a cancel can take the job back from the executor. */
        volatile boolean began;
        volatile Future<?> future;
        volatile int threads;
        final Map<String, List<LeaderboardRow>> boards = new LinkedHashMap<>();
        /** Set when the job can also run on a worker. */
        volatile Remote remote;
        /** The worker it runs on, or null when it runs here. */
        volatile String worker;
        /** Log lines a worker sent back, for the result box. */
        final StringBuilder remoteLog = new StringBuilder();

        Job(int id, String name, String kind, String owner, int memMb) {
            this.id = id;
            this.name = name;
            this.kind = kind;
            this.owner = owner;
            this.memMb = memMb;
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
                    for (LeaderboardRow r : e.getValue()) rows.add(Json.map("rank", r.rank, "score", r.score, "arc", r.arcText(), "arcSpread", !Double.isNaN(r.arcMean), "apogeeM", r.apogeeM,
                            "flightTimeS", r.flightTimeS, "detail", r.detail));
                    b.put(e.getKey(), rows);
                }
            }
            return Json.map("id", id, "tag", "#" + id, "name", name, "kind", kind, "owner", owner, "priority", priority,
                    "state", state, "processed", processed, "total", total, "threads", threads, "memMb", memMb,
                    "etaSeconds", Double.isNaN(eta) ? null : eta, "eta", Double.isNaN(eta) ? null : EtaTracker.formatDuration(eta),
                    "elapsed", startedAt == 0 ? null : EtaTracker.formatDuration(((endedAt > 0 ? endedAt : now) - startedAt) / 1000.0),
                    "elapsedSeconds", startedAt == 0 ? 0 : ((endedAt > 0 ? endedAt : now) - startedAt) / 1000.0,
                    "waiting", startedAt == 0 ? (now - queuedAt) / 1000.0 : 0,
                    "stopping", cancelRequested && state.equals("running"), "result", result, "error", error, "boards", b,
                    "where", worker == null ? (state.equals("queued") && remote != null && heavy(kind) && Workers.heavyConnected()
                            ? "waiting for " + Workers.heavyName() : null) : worker);
        }
    }

    /** The web user a request is acting for (set by the server per request); null = the host. */
    static final ThreadLocal<String> REQUEST_OWNER = new ThreadLocal<>();
    private static final ThreadLocal<Job> CURRENT = new ThreadLocal<>();
    private static final List<Job> rows = new ArrayList<>();
    private static final AtomicInteger counter = new AtomicInteger();
    private static final ExecutorService EXEC = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "arc-sim-web-job");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private static final List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile Job latest;
    private static volatile int memoryBudgetMb;

    static {
        AppConfig c = AppConfig.get();
        try {
            // On a server of its own the web gets every core by default; on the Mac, half.
            int def = Boolean.getBoolean("arcsim.server") ? CpuLimit.TOTAL : Math.max(1, CpuLimit.TOTAL / 2);
            CpuLimit.setWebCores(Integer.parseInt(c.getField("hosting.webCores", String.valueOf(def))));
        } catch (NumberFormatException ignored) {
        }
        try {
            // Server default: the heap less 1.5 GB for the app itself (at least 1 GB).
            String def = Boolean.getBoolean("arcsim.server")
                    ? String.valueOf(Math.max(1.0, Runtime.getRuntime().maxMemory() / 1073741824.0 - 1.5)) : "4";
            memoryBudgetMb = (int) Math.round(Double.parseDouble(c.getField("hosting.webMemoryGb", def)) * 1024);
        } catch (NumberFormatException e) {
            memoryBudgetMb = 4096;
        }
        java.util.concurrent.ScheduledExecutorService tick = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "arc-sim-web-jobs-tick");
            t.setDaemon(true);
            return t;
        });
        // Memory frees up without a job finishing (garbage collection), so look at the queue now and then too.
        tick.scheduleWithFixedDelay(Jobs::pump, 2, 2, java.util.concurrent.TimeUnit.SECONDS);
    }

    private Jobs() {
    }

    /** Rough heap a job of this kind needs while it runs, for the memory budget. */
    static int estimateMb(String kind) {
        return switch (kind) {
            case "weather" -> 700;
            case "launchday", "calibrate" -> 450;
            case "design", "motors" -> 450;
            case "cfd", "cfd-heavy" -> 600;
            case "geometry", "report" -> 300;
            case "motorsync" -> 200;
            default -> 250;
        };
    }

    public static Map<String, Object> start(String jobName, Work work) {
        return start(jobName, "", work);
    }

    public static Map<String, Object> start(String jobName, String kind, Work work) {
        return start(jobName, kind, REQUEST_OWNER.get(), work);
    }

    /** Queues a job for {@code owner} (null = the host); it starts when the core and memory budgets allow. */
    public static Map<String, Object> start(String jobName, String kind, String owner, Work work) {
        return start(jobName, kind, owner, work, null);
    }

    /** As above, and the job may run on a worker instead (heavy kinds always do while a heavy worker is connected). */
    public static Map<String, Object> start(String jobName, String kind, Work work, Remote remote) {
        return start(jobName, kind, REQUEST_OWNER.get(), work, remote);
    }

    public static Map<String, Object> start(String jobName, String kind, String owner, Work work, Remote remote) {
        Job j;
        synchronized (Jobs.class) {
            if (owner != null) {
                int mine = 0;
                for (Job x : rows) if (x.active() && owner.equalsIgnoreCase(x.owner)) mine++;
                if (mine >= PER_USER) {
                    throw new IllegalStateException("You already have " + mine + " jobs queued or running. Wait for one to finish or cancel one.");
                }
            }
            j = new Job(counter.incrementAndGet(), jobName, kind, owner, estimateMb(kind));
            j.remote = remote;
            if (work != null) pending.put(j.id, work);
            rows.add(j);
            latest = j;
        }
        say(j, ">>> Queued: " + jobName + (owner != null ? " (for " + owner + ")" : ""));
        pump();
        changed();
        return j.json();
    }

    private static final Map<Integer, Work> pending = new java.util.concurrent.ConcurrentHashMap<>();

    private static void say(Job j, String line) {
        if (j.owner != null) LogBuffer.appendFor(j.owner, line + "\n");
        String before = LogBuffer.OWNER.get();
        LogBuffer.OWNER.remove();
        try {
            System.out.println(line);
        } finally {
            if (before != null) LogBuffer.OWNER.set(before);
        }
    }

    /**
     * Starts queued jobs, best first. A heavy job goes to the heavy worker (the Mac) while one is connected and waits
     * for it there; anything else runs here while cores and memory allow, and when this machine is full, a job that
     * can run remotely goes to any worker that takes its kind (a burst worker).
     */
    static synchronized void pump() {
        List<Job> order = new ArrayList<>();
        for (Job x : rows) if (x.state.equals("queued") && !x.cancelRequested) order.add(x);
        order.sort((a, b) -> a.priority != b.priority ? Integer.compare(b.priority, a.priority) : Integer.compare(a.id, b.id));
        for (Job next : order) {
            if (next.remote != null && heavy(next.kind) && Workers.heavyConnected()) {
                Workers.Worker w = Workers.pick(next.kind, true);
                if (w != null) assignRemote(next, w);
                continue; // waits for the Mac rather than running here
            }
            int running = 0, usedMb = 0;
            for (Job x : rows) {
                if (x.state.equals("running") && x.worker == null) {
                    running++;
                    usedMb += x.memMb;
                }
            }
            Runtime rt = Runtime.getRuntime();
            long freeMb = (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / (1024 * 1024);
            // One job may always run, so a budget set too small can't stall the queue for good.
            boolean fits = running < CpuLimit.webCores() && pending.containsKey(next.id)
                    && (running == 0 || (usedMb + next.memMb <= memoryBudgetMb && freeMb >= next.memMb + 256L));
            if (fits) {
                Job go = next;
                go.state = "running";
                go.startedAt = System.currentTimeMillis();
                go.threads = Math.max(1, CpuLimit.webCores() / (running + 1));
                Work w = pending.remove(go.id);
                go.future = EXEC.submit(() -> run(go, w));
                continue;
            }
            if (next.remote != null) {
                Workers.Worker w = Workers.pick(next.kind, false);
                if (w != null) assignRemote(next, w);
            }
        }
    }

    private static void assignRemote(Job j, Workers.Worker w) {
        j.state = "running";
        j.startedAt = System.currentTimeMillis();
        j.worker = w.name;
        j.began = true;
        Workers.assign(w, j.id, j.remote);
        say(j, ">>> Starting on " + w.name + ": " + j.name);
        changed();
    }

    /** A worker's progress on job {@code id}. */
    static void remoteProgress(int id, long processed, long total, double eta, Map<String, List<LeaderboardRow>> boards, String log) {
        Job j = find(id);
        if (j == null) return;
        j.processed = processed;
        j.total = total;
        j.eta = eta;
        if (boards != null) synchronized (j.boards) {
            j.boards.putAll(boards);
        }
        if (log != null && !log.isEmpty()) {
            if (j.owner != null) LogBuffer.appendFor(j.owner, log);
            else LogBuffer.append(log);
            synchronized (j.remoteLog) {
                j.remoteLog.append(log);
            }
        }
    }

    /** A worker finished job {@code id}: state done, stopped or failed. */
    static void remoteDone(int id, String state, Object result, String error) {
        Job j = find(id);
        if (j == null) return;
        j.result = result;
        j.error = error;
        j.state = state;
        j.endedAt = System.currentTimeMillis();
        say(j, String.format(">>> %s on %s: %s (%.1fs)%s", state.equals("done") ? "Finished" : state.equals("stopped") ? "Stopped" : "FAILED",
                j.worker, j.name, (j.endedAt - j.startedAt) / 1000.0, error == null ? "" : " -- " + error));
        pump();
        changed();
    }

    /** The worker went away with job {@code id}: back in the queue, to run here or on the next worker. */
    static synchronized void remoteLost(int id) {
        Job j = find(id);
        if (j == null || !j.state.equals("running") || j.worker == null) return;
        say(j, ">>> " + j.worker + " went away; " + j.name + (j.cancelRequested ? " stopped." : " goes back in the queue."));
        String was = j.worker;
        j.worker = null;
        if (j.cancelRequested) {
            j.state = "stopped";
            j.endedAt = System.currentTimeMillis();
        } else {
            j.state = "queued";
            j.startedAt = 0;
            j.processed = 0;
            j.began = false;
        }
        pump();
        changed();
    }

    /** Queued jobs that can only run on a worker (visitors' heavy CFD) fail once no worker could take them. */
    static synchronized void failOrphans() {
        for (Job j : new ArrayList<>(rows)) {
            if (!j.state.equals("queued") || pending.containsKey(j.id)) continue;
            if (j.remote != null && Workers.pick(j.kind, heavy(j.kind)) == null && !(heavy(j.kind) && Workers.heavyConnected())) {
                j.state = "failed";
                j.error = "The computer that runs this (" + (Workers.lastHeavyName() == null ? "the host's Mac" : Workers.lastHeavyName())
                        + ") disconnected. Try again when it is back.";
                j.endedAt = System.currentTimeMillis();
                say(j, ">>> FAILED: " + j.name + " -- " + j.error);
            }
        }
        changed();
    }

    private static synchronized Job find(int id) {
        for (Job j : rows) if (j.id == id) return j;
        return null;
    }

    /** Queued jobs that have waited at least {@code seconds}, not counting heavy ones that are waiting for the Mac. */
    static synchronized int waitingLonger(double seconds) {
        long now = System.currentTimeMillis();
        int n = 0;
        for (Job j : rows) {
            if (!j.state.equals("queued") || j.cancelRequested) continue;
            if (j.remote != null && heavy(j.kind) && Workers.heavyConnected()) continue;
            if ((now - j.queuedAt) / 1000.0 >= seconds) n++;
        }
        return n;
    }

    private static void run(Job j, Work work) {
        j.began = true;
        if (j.cancelRequested || work == null) {
            j.state = "stopped";
            j.endedAt = System.currentTimeMillis();
            pump();
            return;
        }
        CURRENT.set(j);
        if (j.owner != null) LogBuffer.OWNER.set(j.owner);
        else LogBuffer.OWNER.remove();
        say(j, ">>> Starting: " + j.name);
        try {
            Object r = CpuLimit.asWebWork(j.threads, () -> work.run((p, t, e) -> {
                j.processed = p;
                j.total = t;
                j.eta = e;
            }));
            j.result = r;
            boolean stopped = j.cancelRequested || Thread.currentThread().isInterrupted();
            j.state = stopped ? "stopped" : "done";
            say(j, String.format(">>> %s: %s (%.1fs)", stopped ? "Stopped" : "Finished", j.name, (System.currentTimeMillis() - j.startedAt) / 1000.0));
        } catch (InterruptedException | CancellationException ex) {
            j.state = "stopped";
            say(j, ">>> Stopped: " + j.name);
        } catch (Throwable ex) {
            boolean stopped = j.cancelRequested && (ex.getCause() instanceof InterruptedException
                    || String.valueOf(ex.getMessage()).toLowerCase(java.util.Locale.ROOT).contains("cancel"));
            j.state = stopped ? "stopped" : "failed";
            j.error = stopped ? "stopped" : String.valueOf(ex.getMessage() == null ? ex : ex.getMessage());
            say(j, stopped ? ">>> Stopped: " + j.name : ">>> FAILED: " + j.name + " -- " + ex);
        } finally {
            j.endedAt = System.currentTimeMillis();
            CURRENT.remove();
            LogBuffer.OWNER.remove();
            Thread.interrupted();
            pump();
            changed();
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

    private static boolean mayTouch(Job j, String viewer) {
        return viewer == null || viewer.equalsIgnoreCase(j.owner);
    }

    /** Cancels one job; {@code viewer} null = the host, who may cancel anyone's. */
    public static synchronized boolean cancel(int id, String viewer) {
        for (Job j : rows) {
            if (j.id != id || !mayTouch(j, viewer)) continue;
            if (j.state.equals("queued")) {
                j.cancelRequested = true;
                pending.remove(j.id);
                j.state = "stopped";
                j.error = "cancelled before it started";
                j.endedAt = System.currentTimeMillis();
                say(j, ">>> Cancelled before starting: " + j.name);
                changed();
                return true;
            }
            if (j.state.equals("running")) {
                j.cancelRequested = true;
                if (j.worker != null) {
                    Workers.cancel(j.id);
                    say(j, "Cancel sent to " + j.worker + " for " + j.name + "...");
                    changed();
                    return true;
                }
                // Handed to the executor but not begun: take it back, or it would sit as "running" holding a core.
                if (!j.began && j.future != null && j.future.cancel(false)) {
                    j.state = "stopped";
                    j.error = "cancelled before it started";
                    j.endedAt = System.currentTimeMillis();
                    say(j, ">>> Cancelled before starting: " + j.name);
                    pump();
                    changed();
                    return true;
                }
                if (j.future != null) j.future.cancel(true);
                say(j, "Cancel requested for " + j.name + " -- stopping at the next safe checkpoint...");
                changed();
                return true;
            }
            rows.remove(j);
            changed();
            return false;
        }
        return false;
    }

    public static boolean cancel(int id) {
        return cancel(id, null);
    }

    /** Cancel All: every running and queued job the viewer may touch. */
    public static synchronized boolean cancelAll(String viewer) {
        boolean any = false;
        for (Job j : new ArrayList<>(rows)) if (j.active() && mayTouch(j, viewer)) any |= cancel(j.id, viewer);
        return any;
    }

    public static boolean cancel() {
        return cancelAll(null);
    }

    /** Stops everything a kicked user had queued or running. */
    /** Stops every job a web user started (hosting turned off). */
    public static void cancelRemote() {
        synchronized (Jobs.class) {
            for (Job j : new ArrayList<>(rows)) if (j.active() && j.owner != null) cancel(j.id, null);
        }
    }

    static void cancelOwner(String owner) {
        synchronized (Jobs.class) {
            for (Job j : new ArrayList<>(rows)) if (j.active() && owner.equalsIgnoreCase(j.owner)) cancel(j.id, null);
        }
    }

    public static synchronized void dismiss(int id, String viewer) {
        rows.removeIf(j -> j.id == id && !j.active() && mayTouch(j, viewer));
        changed();
    }

    /** Hosting tab: set a job's priority (higher starts first). */
    public static synchronized void setPriority(int id, int priority) {
        for (Job j : rows) if (j.id == id) j.priority = priority;
        changed();
        pump();
    }

    /** Hosting tab: put a queued job ahead of everything else. */
    public static synchronized void moveToTop(int id) {
        int max = 0;
        for (Job j : rows) if (j.active()) max = Math.max(max, j.priority);
        setPriority(id, max + 1);
    }

    public static boolean busy() {
        return running() + queued() > 0;
    }

    static synchronized int running() {
        int n = 0;
        for (Job j : rows) if (j.state.equals("running")) n++;
        return n;
    }

    static synchronized int queued() {
        int n = 0;
        for (Job j : rows) if (j.state.equals("queued")) n++;
        return n;
    }

    /** Jobs that may run at once: the web core budget. */
    public static int atOnce() {
        return CpuLimit.webCores();
    }

    public static int maxAtOnce() {
        return CpuLimit.TOTAL;
    }

    /** Web CPU cores: how many cores browser-mode jobs may use together. Saved in the settings. */
    public static void setAtOnce(int n) {
        CpuLimit.setWebCores(n);
        AppConfig.get().setField("hosting.webCores", String.valueOf(CpuLimit.webCores()));
        AppConfig.get().save();
        pump();
        changed();
    }

    public static int memoryBudgetMb() {
        return memoryBudgetMb;
    }

    public static void setMemoryBudgetMb(int mb) {
        memoryBudgetMb = Math.max(512, mb);
        AppConfig.get().setField("hosting.webMemoryGb", String.valueOf(memoryBudgetMb / 1024.0));
        AppConfig.get().save();
        pump();
        changed();
    }

    /** Estimated heap of the running jobs, in MB. */
    public static synchronized int memoryInUseMb() {
        int n = 0;
        for (Job j : rows) if (j.state.equals("running") && j.worker == null) n += j.memMb;
        return n;
    }

    /** The job list (only the viewer's own jobs unless the viewer is the host), plus the newest job's fields. */
    public static synchronized Map<String, Object> status(long logFrom) {
        return status(logFrom, null);
    }

    public static synchronized Map<String, Object> status(long logFrom, String viewer) {
        long now = System.currentTimeMillis();
        rows.removeIf(j -> (j.state.equals("done") || j.state.equals("stopped")) && j.endedAt > 0 && now - j.endedAt > KEEP_FINISHED_MS
                && j != latest);
        List<Object> list = new ArrayList<>();
        Job mineLatest = null;
        int run = 0, q = 0;
        for (Job j : rows) {
            if (!mayTouch(j, viewer)) continue;
            list.add(j.json());
            mineLatest = j;
            if (j.state.equals("running")) run++;
            else if (j.state.equals("queued")) q++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (viewer == null && latest != null) out.putAll(latest.json());
        else if (mineLatest != null) out.putAll(mineLatest.json());
        else out.putAll(Json.map("name", "", "state", "idle"));
        out.put("jobs", list);
        out.put("summary", run == 0 && q == 0 ? "Idle" : run + " running" + (q > 0 ? ", " + q + " queued" : ""));
        out.put("atOnce", atOnce());
        out.put("maxAtOnce", maxAtOnce());
        out.put("logEnd", LogBuffer.end());
        return out;
    }

    /** Every job, for the Hosting tab. */
    public static synchronized List<Map<String, Object>> all() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Job j : rows) out.add(j.json());
        return out;
    }

    /** One job's fields, or null once it has left the list (or isn't the viewer's). */
    public static synchronized Map<String, Object> job(int id, String viewer) {
        for (Job j : rows) if (j.id == id && mayTouch(j, viewer)) return j.json();
        return latest != null && latest.id == id && mayTouch(latest, viewer) ? latest.json() : null;
    }

    public static Map<String, Object> job(int id) {
        return job(id, null);
    }

    public static void addListener(Runnable r) {
        listeners.add(r);
    }

    private static void changed() {
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
            }
        }
    }
}
