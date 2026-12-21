package com.arc.sim;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Flies a batch of independent runs of one design on several threads, each with its own copy of the runner
 * ({@link SimRunner#copy}), and hands the results back in order on the calling thread. Everything that reads the
 * results (leaderboards, spreadsheets, progress) therefore sees exactly the sequence a one-thread loop would, and
 * because each run is seeded the numbers are the same too; only the wall-clock time changes.
 */
public final class ParallelRuns {

    private ParallelRuns() {
    }

    public interface Run<T> {
        T fly(SimRunner runner, int index) throws Exception;
    }

    public interface Sink<T> {
        void accept(int index, T result) throws Exception;
    }

    /** Tests pin the thread count with this (0 = follow the CPU limit). */
    static volatile int threadsOverride = 0;

    /** Threads a batch of {@code n} runs would use under the CPU limit (and the browser-mode share, on web jobs). */
    public static int threadsFor(int n) {
        int allowed = threadsOverride > 0 ? threadsOverride : CpuLimit.threads(CpuLimit.TOTAL);
        return Math.max(1, Math.min(n, allowed));
    }

    /** A pool of worker threads that inherit the caller's browser-mode budget. Daemon, so a stuck run never holds the app open. */
    public static ExecutorService pool(int threads) {
        int prio = Thread.currentThread().getPriority();
        return Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "arc-sim-runs");
            t.setDaemon(true);
            t.setPriority(prio);
            return t;
        });
    }

    /**
     * Flies runs 0..n-1 and passes each result to {@code sink} in index order. Returns false if the calling thread
     * was interrupted (cancelled); results already passed on stay passed on.
     */
    public static <T> boolean run(SimRunner base, int n, Run<T> run, Sink<T> sink) throws Exception {
        int threads = threadsFor(n);
        Long seedBefore = base.seed();
        if (threads <= 1) {
            try {
                for (int i = 0; i < n; i++) {
                    if (Thread.currentThread().isInterrupted()) return false;
                    sink.accept(i, run.fly(base, i));
                }
                return true;
            } finally {
                if (seedBefore == null) base.clearSeed();
                else base.setSeed(seedBefore);
            }
        }
        BlockingQueue<SimRunner> runners = new ArrayBlockingQueue<>(threads);
        runners.add(base);
        for (int i = 1; i < threads; i++) runners.add(base.copy());
        ExecutorService pool = pool(threads);
        try {
            List<Future<T>> futures = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    SimRunner r = runners.take();
                    try {
                        return run.fly(r, idx);
                    } finally {
                        runners.add(r);
                    }
                }));
            }
            for (int i = 0; i < n; i++) {
                if (Thread.currentThread().isInterrupted()) return false;
                T result;
                try {
                    result = futures.get(i).get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                } catch (ExecutionException e) {
                    Throwable c = e.getCause();
                    if (c instanceof Exception ex) throw ex;
                    throw new RuntimeException(c);
                }
                sink.accept(i, result);
            }
            return true;
        } finally {
            pool.shutdownNow();
            if (seedBefore == null) base.clearSeed();
            else base.setSeed(seedBefore);
        }
    }
}
