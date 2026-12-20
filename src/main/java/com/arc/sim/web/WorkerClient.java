package com.arc.sim.web;

import com.arc.sim.CpuLimit;
import com.arc.sim.FlightCal;
import com.arc.sim.LeaderboardListener;
import com.arc.sim.LeaderboardRow;
import com.arc.sim.ProgressListener;
import com.arc.sim.cfd.CfdStudy;
import com.arc.sim.cfd.FvJob;
import com.arc.sim.lib.Json;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * This computer lending its cores to an Arc-Sim server (see {@link Workers}). It connects out to the server, so it
 * works from behind a home router with no open port. Used two ways: {@code java -jar ArcSim.jar worker ...} on any
 * computer, and the Arc-Sim app's "Help the server" switch on the Mac.
 */
public final class WorkerClient {

    /** Pieces of output are sent at most this big; Cloudflare's free plan refuses requests over 100 MB. */
    static final long PART_BYTES = 32L * 1024 * 1024;

    public final String server, token, name, takes;
    public final boolean burst;
    public final int slots;
    private final String id = UUID.randomUUID().toString();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final ExecutorService pool;
    private final Map<Integer, Task> tasks = new ConcurrentHashMap<>();
    private volatile boolean running;
    private volatile Thread loop;
    private volatile String status = "Off";
    private volatile int done;

    private static final class Task {
        final int job;
        final String kind;
        final String owner;
        volatile Future<?> future;
        volatile long processed, total;
        volatile double eta = Double.NaN;
        final Map<String, List<LeaderboardRow>> boards = new LinkedHashMap<>();
        volatile boolean boardsChanged;
        long logFrom;

        Task(int job, String kind) {
            this.job = job;
            this.kind = kind;
            this.owner = "worker-task-" + job;
        }
    }

    /**
     * @param takes "heavy" (Engine 2, Engine 3, CFD finite volume: the Mac) or "all" (anything: a burst computer)
     * @param slots jobs at once; each gets cores / slots threads
     */
    public WorkerClient(String server, String token, String name, String takes, boolean burst, int slots) {
        String s = server.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://" + s;
        this.server = s;
        this.token = token.trim();
        this.name = name == null || name.isBlank() ? defaultName() : name.trim();
        this.takes = "all".equals(takes) ? "all" : "heavy";
        this.burst = burst;
        this.slots = Math.max(1, Math.min(16, slots));
        this.pool = Executors.newFixedThreadPool(this.slots, r -> {
            Thread t = new Thread(r, "arc-sim-worker-task");
            t.setDaemon(true);
            return t;
        });
    }

    // ------------------------------------------------------------------ the Arc-Sim app's own worker ("Help the Server")

    private static WorkerClient app;

    /** The server the Mac helps (settings: worker.server, worker.enabled; the token is kept with the other secrets). */
    public static String appServer() {
        return com.arc.sim.AppConfig.get().getField("worker.server", "");
    }

    public static boolean appHasToken() {
        String t = Secrets.get("worker.token");
        return t != null && !t.isBlank();
    }

    public static boolean appEnabled() {
        return Boolean.parseBoolean(com.arc.sim.AppConfig.get().getField("worker.enabled", "false"));
    }

    /** Saves the address (and a new token, unless null/blank) and switches helping on or off. */
    public static synchronized void appConfigure(String server, String token, boolean on) {
        com.arc.sim.AppConfig c = com.arc.sim.AppConfig.get();
        if (server != null) c.setField("worker.server", server.trim());
        if (token != null && !token.isBlank()) Secrets.set("worker.token", token.trim());
        c.setField("worker.enabled", String.valueOf(on));
        c.save();
        if (app != null) {
            WorkerClient old = app;
            app = null;
            Thread t = new Thread(old::stop, "arc-sim-worker-stop"); // off the window's thread: it tells the server
            t.setDaemon(true);
            t.start();
        }
        if (on) appStart();
    }

    /** At launch: help the server if it was on. Takes Engine 2/3 and CFD finite volume, one at a time, on the web cores. */
    public static synchronized void appStart() {
        if (app != null || !appEnabled() || appServer().isBlank() || !appHasToken()) return;
        app = new WorkerClient(appServer(), Secrets.get("worker.token"), null, "heavy", false, 1);
        app.start();
    }

    public static synchronized String appStatus() {
        if (app != null) return app.status() + (app.finishedJobs() > 0 ? " (" + app.finishedJobs() + " done)" : "");
        if (!appEnabled()) return "Off";
        return appServer().isBlank() ? "Off: no server address" : !appHasToken() ? "Off: no worker token" : "Off";
    }

    public static synchronized boolean appRunning() {
        return app != null && app.isRunning();
    }

    public static String defaultName() {
        try {
            String h = java.net.InetAddress.getLocalHost().getHostName();
            return h.replaceFirst("\\.local$", "");
        } catch (Exception e) {
            return System.getProperty("os.name", "worker");
        }
    }

    public synchronized void start() {
        if (running) return;
        LogBuffer.install();
        running = true;
        status = "Connecting to " + server + "...";
        loop = new Thread(this::run, "arc-sim-worker");
        loop.setDaemon(true);
        loop.start();
    }

    /** Stops polling and the jobs running here (the server puts them back in its queue). */
    public synchronized void stop() {
        boolean was = running;
        running = false;
        for (Task t : tasks.values()) if (t.future != null) t.future.cancel(true);
        if (loop != null) loop.interrupt();
        status = "Off";
        if (!was) return;
        // Tell the server right away, so it stops sending work here and runs this computer's jobs elsewhere.
        try {
            http.send(req("/api/worker/poll").timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(Json.map("id", id, "leaving", true))))
                    .header("Content-Type", "application/json").build(), HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
            // the server drops it after 45 s without a poll anyway
        }
    }

    public boolean isRunning() {
        return running;
    }

    public String status() {
        return status;
    }

    public int runningJobs() {
        return tasks.size();
    }

    public int finishedJobs() {
        return done;
    }

    // ------------------------------------------------------------------ the poll loop

    private void run() {
        long backoff = 2000;
        boolean announced = false;
        while (running) {
            try {
                List<Object> progress = new ArrayList<>();
                for (Task t : tasks.values()) {
                    Map<String, Object> p = Json.map("job", t.job, "processed", t.processed, "total", t.total,
                            "eta", Double.isNaN(t.eta) ? null : t.eta);
                    String log = LogBuffer.since(t.owner, t.logFrom);
                    t.logFrom += log.length();
                    if (!log.isEmpty()) p.put("log", log);
                    if (t.boardsChanged) {
                        t.boardsChanged = false;
                        Map<String, Object> b = new LinkedHashMap<>();
                        synchronized (t.boards) {
                            for (var e : t.boards.entrySet()) {
                                List<Object> rows = new ArrayList<>();
                                for (LeaderboardRow r : e.getValue()) rows.add(Json.map("rank", r.rank, "score", n(r.score),
                                        "apogeeM", n(r.apogeeM), "flightTimeS", n(r.flightTimeS), "detail", r.detail, "arcScore", n(r.arcScore),
                                        "arcMean", n(r.arcMean), "arcSd", n(r.arcSd), "arcFlights", r.arcFlights));
                                b.put(e.getKey(), rows);
                            }
                        }
                        p.put("boards", b);
                    }
                    progress.add(p);
                }
                Map<String, Object> body = Json.map("id", id, "name", name, "takes", takes, "burst", burst, "slots", slots,
                        "cores", CpuLimit.webCores(), "progress", progress, "waitMs", tasks.isEmpty() ? Workers.POLL_WAIT_MS : 2000);
                HttpResponse<String> res = http.send(req("/api/worker/poll").timeout(Duration.ofSeconds(45))
                        .POST(HttpRequest.BodyPublishers.ofString(Json.write(body))).header("Content-Type", "application/json").build(),
                        HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() != 200) throw new IOException(error(res.statusCode(), res.body()));
                Map<String, Object> m = Json.obj(Json.parse(res.body()));
                if (!announced) {
                    System.out.println("Worker " + name + ": connected to " + server + " (takes " + (takes.equals("all") ? "anything" : "Engine 2/3 and CFD finite volume")
                            + ", " + slots + " at once, " + CpuLimit.webCores() + " cores).");
                    announced = true;
                }
                status = "Connected to " + server + (tasks.isEmpty() ? ", waiting for work" : ", running " + tasks.size() + " job(s)");
                backoff = 2000;
                for (Object o : Json.arr(m.get("cancel"))) {
                    Task t = tasks.get(((Number) o).intValue());
                    if (t != null && t.future != null) t.future.cancel(true);
                }
                for (Object o : Json.arr(m.get("tasks"))) begin(Json.obj(o));
            } catch (InterruptedException e) {
                if (!running) break;
            } catch (Exception e) {
                if (!running) break;
                status = "Can't reach the server: " + e.getMessage() + " (trying again)";
                if (announced) System.out.println("Worker " + name + ": " + status);
                announced = false;
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException ie) {
                    if (!running) break;
                }
                backoff = Math.min(30_000, backoff * 2);
            }
        }
    }

    private static Object n(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? null : v;
    }

    private HttpRequest.Builder req(String path) {
        return HttpRequest.newBuilder(URI.create(server + path)).header("Authorization", "Bearer " + token).header("X-Worker-Id", id);
    }

    private static String error(int code, String body) {
        String msg = body;
        try {
            msg = Json.str(Json.obj(Json.parse(body)), "error", body);
        } catch (RuntimeException ignored) {
        }
        if (msg != null && msg.length() > 200) msg = msg.substring(0, 200);
        return "HTTP " + code + (msg == null || msg.isBlank() ? "" : ": " + msg);
    }

    // ------------------------------------------------------------------ one job

    private void begin(Map<String, Object> t) {
        int job = (int) Json.num(t, "job", -1);
        String kind = Json.str(t, "kind", "");
        Map<String, Object> spec = Json.obj(t.get("spec"));
        List<Object> inputs = Json.arr(t.get("inputs"));
        Task task = new Task(job, kind);
        task.logFrom = LogBuffer.end(task.owner);
        tasks.put(job, task);
        int threads = Math.max(1, CpuLimit.webCores() / slots);
        task.future = pool.submit(() -> {
            LogBuffer.OWNER.set(task.owner);
            Path dir = null;
            String state = "failed", error = null;
            File zip = null;
            try {
                dir = Files.createTempDirectory("arcsim-job-" + job + "-");
                File out = new File(dir.toFile(), "out");
                out.mkdirs();
                String prep = Json.str(spec, "prepLog", "");
                if (!prep.isEmpty()) System.out.print(prep);
                File ork = new File(dir.toFile(), safe(Json.str(spec, "orkName", "rocket.ork")));
                for (Object o : inputs) {
                    String n = Json.str(Json.obj(o), "name", "");
                    File to = n.equals("rocket") ? ork : n.equals("calibration") ? FlightCal.sidecar(ork) : null;
                    if (to != null) download(job, n, to);
                }
                Object[] res = CpuLimit.asWebWork(threads, () -> work(kind, ork, spec, out, task));
                state = Thread.currentThread().isInterrupted() ? "stopped" : "done";
                zip = pack(dir.toFile(), out, res[0], (byte[]) res[1]);
            } catch (InterruptedException | java.util.concurrent.CancellationException e) {
                state = "stopped";
            } catch (Throwable e) {
                boolean stopped = Thread.currentThread().isInterrupted() || e.getCause() instanceof InterruptedException;
                state = stopped ? "stopped" : "failed";
                error = stopped ? null : String.valueOf(e.getMessage() == null ? e : e.getMessage());
                if (!stopped) System.out.println(">>> FAILED here: " + e);
            } finally {
                LogBuffer.OWNER.remove();
                Thread.interrupted();
            }
            if (!running) state = "requeue"; // switched off here: the server runs it elsewhere
            try {
                send(job, state, error, zip);
            } catch (Exception e) {
                System.out.println("Worker " + name + ": couldn't send job " + job + " back (" + e.getMessage() + "); the server will run it again.");
            } finally {
                tasks.remove(job);
                done++;
                deleteTree(dir);
            }
        });
    }

    /** Runs one job; returns {JSON value, serialized object or null}. */
    private static Object[] work(String kind, File ork, Map<String, Object> spec, File out, Task task) throws Exception {
        ProgressListener l = (p, t, e) -> {
            task.processed = p;
            task.total = t;
            task.eta = e;
        };
        EngineRuns.Ctx ctx = new EngineRuns.Ctx() {
            @Override
            public LeaderboardListener board(String key) {
                synchronized (task.boards) {
                    task.boards.put(key, new ArrayList<>());
                }
                return top -> {
                    synchronized (task.boards) {
                        task.boards.put(key, new ArrayList<>(top));
                    }
                    task.boardsChanged = true;
                };
            }

            @Override
            public String rel(File f) {
                return marker(out, f);
            }
        };
        return switch (kind) {
            case "design" -> new Object[]{EngineRuns.design(ork, spec, out, l, ctx), null};
            case "weather" -> {
                EngineRuns.Weather w = EngineRuns.weather(ork, spec, out, l, ctx, true);
                yield new Object[]{w == null ? null : w.json, null};
            }
            case "launchday" -> new Object[]{EngineRuns.launchDay(ork, spec, l), null};
            case "motors" -> new Object[]{EngineRuns.motors(ork, spec, l), null};
            case "cfd-heavy" -> {
                FvJob job = FvJob.fromMap(spec, new File(out, "case"));
                FvJob.Answer a = job.run(new CfdStudy(ork), System.out::print, l);
                yield new Object[]{Json.map("done", true), FvJob.pack(a)};
            }
            default -> throw new IllegalArgumentException("This Arc-Sim doesn't know the job kind \"" + kind + "\"; update it.");
        };
    }

    /** "@out/sub/file" for a file under the job's output folder; the server swaps in its own folder. */
    static String marker(File out, File f) {
        try {
            Path o = out.getCanonicalFile().toPath(), p = f.getCanonicalFile().toPath();
            if (!p.startsWith(o)) return null;
            return "@out/" + o.relativize(p).toString().replace('\\', '/');
        } catch (IOException e) {
            return null;
        }
    }

    private void download(int job, String name, File to) throws Exception {
        HttpResponse<InputStream> res = http.send(req("/api/worker/input?job=" + job + "&name=" + URLEncoder.encode(name, StandardCharsets.UTF_8))
                .timeout(Duration.ofMinutes(10)).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = res.body()) {
            if (res.statusCode() != 200) throw new IOException(error(res.statusCode(), new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            Files.copy(in, to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static File pack(File dir, File out, Object value, byte[] bin) throws IOException {
        File zip = new File(dir, "result.zip");
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            z.putNextEntry(new ZipEntry("result.json"));
            z.write(Json.write(Json.map("value", value)).getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            if (bin != null) {
                z.putNextEntry(new ZipEntry("result.bin"));
                z.write(bin);
                z.closeEntry();
            }
            Path o = out.toPath();
            try (Stream<Path> files = Files.walk(o)) {
                for (Path p : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                    z.putNextEntry(new ZipEntry("out/" + o.relativize(p).toString().replace('\\', '/')));
                    Files.copy(p, z);
                    z.closeEntry();
                }
            }
        }
        return zip;
    }

    private void send(int job, String state, String error, File zip) throws Exception {
        if (zip != null) {
            long size = zip.length();
            try (InputStream in = Files.newInputStream(zip.toPath())) {
                for (long sent = 0; sent < size; sent += PART_BYTES) {
                    byte[] piece = in.readNBytes((int) Math.min(PART_BYTES, size - sent));
                    HttpResponse<String> r = http.send(req("/api/worker/part?job=" + job).timeout(Duration.ofMinutes(10))
                            .POST(HttpRequest.BodyPublishers.ofByteArray(piece)).build(), HttpResponse.BodyHandlers.ofString());
                    if (r.statusCode() != 200) throw new IOException(error(r.statusCode(), r.body()));
                }
            }
        }
        String q = "/api/worker/done?job=" + job + "&state=" + state + (error == null ? "" : "&error=" + URLEncoder.encode(error, StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(req(q).timeout(Duration.ofMinutes(5)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IOException(error(r.statusCode(), r.body()));
    }

    private static String safe(String name) {
        String n = new File(name).getName().replaceAll("[^A-Za-z0-9._ -]", "_");
        return n.isBlank() ? "rocket.ork" : n;
    }

    private static void deleteTree(Path dir) {
        if (dir == null) return;
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
        }
    }
}
