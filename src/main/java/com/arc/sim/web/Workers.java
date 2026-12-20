package com.arc.sim.web;

import com.arc.sim.LeaderboardRow;
import com.arc.sim.lib.Json;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Computers that lend their cores to this server. A worker (the Mac's Arc-Sim with "Help the server" on, or
 * {@code java -jar ArcSim.jar worker} anywhere) connects out to the server, so it needs no open port: it long-polls
 * {@code /api/worker/poll} with a worker token, downloads a job's input files, runs the job with the same engine code,
 * and posts the output folder and result back. Progress, leaderboards and log lines ride along on each poll.
 *
 * <p>A worker says what it takes: {@code heavy} (Engine 2, Engine 3, CFD finite volume) or {@code all}. While a heavy
 * worker is connected, heavy jobs run only there; anything else runs on the server first and spills to an
 * {@code all} worker when the server is full. A worker that stops polling for {@value #GONE_MS} ms is dropped and its
 * jobs go back in the queue.
 */
public final class Workers {

    static final long GONE_MS = 45_000;
    static final long POLL_WAIT_MS = 20_000;
    private static final String TOKEN_FIELD = "web.workerTokenHash";

    public static final class Worker {
        final String id;
        volatile String name;
        volatile boolean heavyOnly, burst;
        volatile int slots, cores;
        volatile long lastSeen = System.currentTimeMillis();
        volatile long idleSince = System.currentTimeMillis();
        final Set<Integer> jobs = ConcurrentHashMap.newKeySet();
        final Deque<Integer> outbox = new ArrayDeque<>();
        final Set<Integer> cancels = new HashSet<>();

        Worker(String id) {
            this.id = id;
        }

        boolean takes(String kind) {
            return !heavyOnly || Jobs.heavy(kind);
        }
    }

    private static final Map<String, Worker> WORKERS = new ConcurrentHashMap<>();
    /** Job id -> what to send for it. */
    private static final Map<Integer, Jobs.Remote> REMOTES = new ConcurrentHashMap<>();
    private static volatile String lastHeavy;

    static {
        java.util.concurrent.ScheduledExecutorService reaper = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "arc-sim-workers");
            t.setDaemon(true);
            return t;
        });
        reaper.scheduleWithFixedDelay(Workers::reap, 10, 10, java.util.concurrent.TimeUnit.SECONDS);
    }

    private Workers() {
    }

    // ------------------------------------------------------------------ token

    /** Makes a new worker token (the old one stops working) and returns it; only its SHA-256 is kept. */
    public static String newToken() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        String token = "aw_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        Secrets.set(TOKEN_FIELD, sha(token));
        return token;
    }

    static boolean hasToken() {
        return Secrets.get(TOKEN_FIELD) != null;
    }

    static boolean checkToken(String token) {
        String want = Secrets.get(TOKEN_FIELD);
        if (want == null || token == null || token.isBlank()) return false;
        return MessageDigest.isEqual(want.getBytes(StandardCharsets.UTF_8), sha(token.trim()).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : h) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ placement (called from Jobs.pump under its lock)

    private static boolean alive(Worker w) {
        return System.currentTimeMillis() - w.lastSeen < GONE_MS;
    }

    public static boolean heavyConnected() {
        for (Worker w : WORKERS.values()) if (alive(w) && w.heavyOnly) return true;
        return false;
    }

    static String heavyName() {
        for (Worker w : WORKERS.values()) if (alive(w) && w.heavyOnly) return w.name;
        return null;
    }

    static String lastHeavyName() {
        return lastHeavy;
    }

    /** A worker with a free slot that takes {@code kind}; {@code heavyWorker}: only the heavy (Mac) kind. */
    static Worker pick(String kind, boolean heavyWorker) {
        Worker best = null;
        for (Worker w : WORKERS.values()) {
            if (!alive(w) || !w.takes(kind) || (heavyWorker && !w.heavyOnly) || w.jobs.size() >= w.slots) continue;
            if (best == null || w.slots - w.jobs.size() > best.slots - best.jobs.size()) best = w;
        }
        return best;
    }

    static void assign(Worker w, int jobId, Jobs.Remote remote) {
        REMOTES.put(jobId, remote);
        synchronized (w) {
            w.jobs.add(jobId);
            w.outbox.add(jobId);
            w.notifyAll();
        }
    }

    static void cancel(int jobId) {
        for (Worker w : WORKERS.values()) {
            synchronized (w) {
                if (w.jobs.contains(jobId)) {
                    w.cancels.add(jobId);
                    w.notifyAll();
                }
            }
        }
    }

    /** True while an {@code all} (burst) worker is connected and running nothing. */
    static boolean burstIdleFor(long ms) {
        for (Worker w : WORKERS.values()) {
            if (alive(w) && w.burst) return w.jobs.isEmpty() && System.currentTimeMillis() - w.idleSince >= ms;
        }
        return false;
    }

    static boolean burstConnected() {
        for (Worker w : WORKERS.values()) if (alive(w) && w.burst) return true;
        return false;
    }

    private static void reap() {
        boolean dropped = false;
        for (Worker w : new ArrayList<>(WORKERS.values())) {
            if (alive(w)) continue;
            WORKERS.remove(w.id);
            dropped = true;
            System.out.println("Worker " + w.name + " disconnected" + (w.jobs.isEmpty() ? "." : "; its " + w.jobs.size() + " job(s) go back in the queue."));
            for (int id : new ArrayList<>(w.jobs)) {
                REMOTES.remove(id);
                File up = UPLOADS.remove(id);
                if (up != null) up.delete();
                Jobs.remoteLost(id);
            }
        }
        if (dropped) Jobs.failOrphans();
    }

    // ------------------------------------------------------------------ the HTTP side (/api/worker/*)

    /** For the Hosting tab. */
    static List<Object> list() {
        List<Object> out = new ArrayList<>();
        for (Worker w : WORKERS.values()) {
            if (!alive(w)) continue;
            out.add(Json.map("name", w.name, "takes", w.heavyOnly ? "Engine 2/3, CFD finite volume" : "anything",
                    "burst", w.burst, "cores", w.cores, "slots", w.slots, "running", w.jobs.size(),
                    "seenSecondsAgo", (System.currentTimeMillis() - w.lastSeen) / 1000.0));
        }
        return out;
    }

    /** Long poll: register or refresh the worker, take its progress, hand it new jobs and cancels. */
    static Map<String, Object> poll(Map<String, Object> b) throws InterruptedException {
        String id = Json.str(b, "id", "");
        if (id.isBlank() || id.length() > 64) throw new IllegalArgumentException("worker id");
        if (Json.bool(b, "leaving", false)) {
            // Switched off on that computer: gone now, its jobs back in the queue.
            Worker gone = WORKERS.get(id);
            if (gone != null) {
                gone.lastSeen = 0;
                reap();
            }
            return Json.map("ok", true);
        }
        Worker w = WORKERS.computeIfAbsent(id, k -> {
            Worker x = new Worker(k);
            return x;
        });
        boolean isNew = w.name == null;
        w.name = Json.str(b, "name", "worker").replaceAll("[^\\p{L}\\p{N} ._'-]", "").trim();
        if (w.name.isEmpty()) w.name = "worker";
        w.heavyOnly = "heavy".equals(Json.str(b, "takes", "heavy"));
        w.burst = Json.bool(b, "burst", false);
        w.slots = (int) Math.max(1, Math.min(16, Json.num(b, "slots", 1)));
        w.cores = (int) Math.max(1, Json.num(b, "cores", 1));
        w.lastSeen = System.currentTimeMillis();
        if (w.heavyOnly) lastHeavy = w.name;
        if (isNew) System.out.println("Worker " + w.name + " connected (" + w.cores + " cores, " + w.slots + " at once, takes "
                + (w.heavyOnly ? "heavy jobs" : "anything") + ").");
        for (Object o : Json.arr(b.get("progress"))) {
            Map<String, Object> p = Json.obj(o);
            int job = (int) Json.num(p, "job", -1);
            if (!w.jobs.contains(job)) continue;
            Map<String, List<LeaderboardRow>> boards = null;
            Map<String, Object> bj = Json.obj(p.get("boards"));
            if (!bj.isEmpty()) {
                boards = new LinkedHashMap<>();
                for (var e : bj.entrySet()) {
                    List<LeaderboardRow> rows = new ArrayList<>();
                    for (Object ro : Json.arr(e.getValue())) {
                        Map<String, Object> r = Json.obj(ro);
                        rows.add(new LeaderboardRow((int) Json.num(r, "rank", 0), Json.num(r, "score", Double.NaN), Json.num(r, "apogeeM", Double.NaN),
                                Json.num(r, "flightTimeS", Double.NaN), Json.str(r, "detail", ""), Json.num(r, "arcScore", Double.NaN),
                                Json.num(r, "arcMean", Double.NaN), Json.num(r, "arcSd", Double.NaN), (int) Json.num(r, "arcFlights", 0)));
                    }
                    boards.put(e.getKey(), rows);
                }
            }
            Jobs.remoteProgress(job, (long) Json.num(p, "processed", 0), (long) Json.num(p, "total", 0), Json.num(p, "eta", Double.NaN),
                    boards, Json.str(p, "log", ""));
        }
        if (isNew) Jobs.pump(); // queued work it can take
        List<Object> tasks = new ArrayList<>();
        List<Object> cancels = new ArrayList<>();
        long until = System.currentTimeMillis() + (long) Math.max(0, Math.min(POLL_WAIT_MS, Json.num(b, "waitMs", POLL_WAIT_MS)));
        synchronized (w) {
            while (w.outbox.isEmpty() && w.cancels.isEmpty() && System.currentTimeMillis() < until) {
                w.wait(Math.max(1, until - System.currentTimeMillis()));
            }
            while (!w.outbox.isEmpty()) {
                int job = w.outbox.poll();
                Jobs.Remote r = REMOTES.get(job);
                if (r == null) continue;
                List<Object> inputs = new ArrayList<>();
                for (var e : r.inputs.entrySet()) inputs.add(Json.map("name", e.getKey(), "size", e.getValue().length()));
                tasks.add(Json.map("job", job, "kind", r.kind, "spec", r.spec, "inputs", inputs));
            }
            cancels.addAll(w.cancels);
            w.cancels.clear();
            if (w.jobs.isEmpty() && tasks.isEmpty()) {
                if (w.idleSince == 0) w.idleSince = System.currentTimeMillis();
            } else {
                w.idleSince = 0;
            }
        }
        w.lastSeen = System.currentTimeMillis();
        return Json.map("tasks", tasks, "cancel", cancels, "pollMs", 0);
    }

    /** An input file of a job assigned to this worker. */
    static File input(String workerId, int job, String name) {
        Worker w = WORKERS.get(workerId);
        if (w == null || !w.jobs.contains(job)) throw new WebServer.HttpError(404, "Not your job");
        Jobs.Remote r = REMOTES.get(job);
        File f = r == null ? null : r.inputs.get(name);
        if (f == null || !f.isFile()) throw new WebServer.HttpError(404, "No input " + name);
        return f;
    }

    private static final Map<Integer, File> UPLOADS = new ConcurrentHashMap<>();

    /** One piece of a job's zipped output (tunnels cap a request at about 100 MB, so big outputs come in pieces). */
    static void part(String workerId, int job, InputStream body) throws IOException {
        Worker w = WORKERS.get(workerId);
        if (w == null || !w.jobs.contains(job)) throw new WebServer.HttpError(404, "Not your job");
        File f = UPLOADS.computeIfAbsent(job, k -> {
            try {
                File t = File.createTempFile("arcsim-worker-" + k + "-", ".zip");
                t.deleteOnExit();
                return t;
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        if (f.length() > 4L * 1024 * 1024 * 1024) throw new WebServer.HttpError(413, "Over 4 GB of output.");
        try (java.io.OutputStream o = new java.io.FileOutputStream(f, true)) {
            body.transferTo(o);
        }
    }

    /** done with the pieces sent by {@link #part}. */
    static void doneFromParts(String workerId, int job, String state, String error) throws IOException {
        File f = UPLOADS.remove(job);
        if (f == null) {
            done(workerId, job, state, error, null);
            return;
        }
        try (InputStream in = new java.io.BufferedInputStream(new java.io.FileInputStream(f))) {
            done(workerId, job, state, error, in);
        } finally {
            Files.deleteIfExists(f.toPath());
        }
    }

    /** The worker's answer: a zip with result.json, maybe result.bin, and out/... for the job's output folder. */
    static void done(String workerId, int job, String state, String error, InputStream zip) throws IOException {
        Worker w = WORKERS.get(workerId);
        if (w == null || !w.jobs.contains(job)) throw new WebServer.HttpError(404, "Not your job");
        if ("requeue".equals(state)) {
            // Help was switched off on that computer: it leaves now, and its jobs go back in the queue.
            if (zip != null) zip.close();
            w.lastSeen = 0;
            reap();
            return;
        }
        Jobs.Remote r = REMOTES.remove(job);
        Object value = null;
        byte[] bin = null;
        Object result = null;
        String st = state == null ? "failed" : state;
        try {
            if (r != null && zip != null) {
                long total = 0;
                File out = r.outDir;
                try (ZipInputStream z = new ZipInputStream(zip)) {
                    ZipEntry e;
                    while ((e = z.getNextEntry()) != null) {
                        String n = e.getName();
                        if (n.equals("result.json")) value = Json.obj(Json.parse(new String(z.readAllBytes(), StandardCharsets.UTF_8))).get("value");
                        else if (n.equals("result.bin")) bin = z.readAllBytes();
                        else if (n.startsWith("out/") && !e.isDirectory() && out != null) {
                            File f = new File(out, n.substring(4)).getCanonicalFile();
                            if (!f.toPath().startsWith(out.getCanonicalFile().toPath())) throw new IOException("Bad path in a worker's output: " + n);
                            f.getParentFile().mkdirs();
                            long size = Files.copy(z, f.toPath(), StandardCopyOption.REPLACE_EXISTING);
                            total += size;
                            if (total > 4L * 1024 * 1024 * 1024) throw new IOException("A worker sent more than 4 GB of output.");
                        }
                    }
                }
            }
            if (st.equals("done") && r != null) result = r.finish.finish(value, bin);
        } catch (Exception e) {
            st = "failed";
            error = "Couldn't take the worker's result: " + e.getMessage();
        } finally {
            synchronized (w) {
                w.jobs.remove(job);
                w.cancels.remove(job);
                if (w.jobs.isEmpty()) w.idleSince = System.currentTimeMillis();
            }
        }
        Jobs.remoteDone(job, st, result, error);
    }

    /** Drops a worker now, as if it had stopped polling (its jobs go back in the queue). */
    static void forget(String id) {
        Worker w = WORKERS.get(id);
        if (w == null) return;
        w.lastSeen = 0;
        reap();
    }

    static String describe() {
        StringBuilder b = new StringBuilder();
        for (Worker w : WORKERS.values()) if (alive(w)) b.append(String.format(Locale.ROOT, "%s (%d cores) ", w.name, w.cores));
        return b.toString().trim();
    }
}
