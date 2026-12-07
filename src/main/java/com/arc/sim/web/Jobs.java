package com.arc.sim.web;

import com.arc.sim.EtaTracker;
import com.arc.sim.ProgressListener;
import com.arc.sim.lib.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * One long-running job at a time (sweeps, solves, weather designs, reports, motor sync), like the desktop app.
 * The browser polls {@link #status} for progress, log text and the result.
 */
public final class Jobs {

    public interface Work {
        Object run(ProgressListener listener) throws Exception;
    }

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "arc-sim-web-job");
        t.setDaemon(true);
        return t;
    });

    private static volatile Future<?> current;
    private static volatile String name = "";
    private static volatile String state = "idle";
    private static volatile long processed, total;
    private static volatile double eta = Double.NaN;
    private static volatile long started, finished;
    private static volatile long logStart;
    private static volatile Object result;
    private static volatile String error;
    private static final List<Object> history = new ArrayList<>();

    private Jobs() {
    }

    public static synchronized Map<String, Object> start(String jobName, Work work) {
        if (current != null && !current.isDone()) {
            throw new IllegalStateException("'" + name + "' is still running. Cancel it or wait for it to finish.");
        }
        name = jobName;
        state = "running";
        processed = 0;
        total = 0;
        eta = Double.NaN;
        result = null;
        error = null;
        started = System.currentTimeMillis();
        finished = 0;
        logStart = LogBuffer.end();
        System.out.println(">>> Starting: " + jobName);
        current = EXEC.submit(() -> {
            try {
                Object r = work.run((p, t, e) -> {
                    processed = p;
                    total = t;
                    eta = e;
                });
                result = r;
                state = Thread.currentThread().isInterrupted() ? "cancelled" : "done";
                System.out.printf(">>> Finished: %s (%.1fs)%n", jobName, (System.currentTimeMillis() - started) / 1000.0);
            } catch (Throwable ex) {
                error = ex.toString();
                state = Thread.currentThread().isInterrupted() ? "cancelled" : "failed";
                System.out.println(">>> FAILED: " + jobName + " -- " + ex);
            } finally {
                finished = System.currentTimeMillis();
                synchronized (Jobs.class) {
                    history.add(0, Json.map("name", jobName, "state", state, "seconds", (finished - started) / 1000.0, "error", error));
                    if (history.size() > 20) history.remove(history.size() - 1);
                }
            }
        });
        return status(LogBuffer.end());
    }

    public static synchronized boolean cancel() {
        if (current == null || current.isDone()) return false;
        current.cancel(true);
        System.out.println("Cancel requested -- stopping at the next safe checkpoint...");
        return true;
    }

    public static boolean busy() {
        return current != null && !current.isDone();
    }

    public static synchronized Map<String, Object> status(long logFrom) {
        long from = logFrom < 0 ? logStart : logFrom;
        return Json.map("name", name, "state", state, "processed", processed, "total", total,
                "etaSeconds", eta, "eta", Double.isNaN(eta) ? null : EtaTracker.formatDuration(eta),
                "elapsedSeconds", started == 0 ? 0 : ((finished > 0 ? finished : System.currentTimeMillis()) - started) / 1000.0,
                "log", LogBuffer.since(from), "logEnd", LogBuffer.end(), "result", result, "error", error,
                "history", new ArrayList<>(history));
    }
}
