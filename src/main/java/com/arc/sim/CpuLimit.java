package com.arc.sim;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

/**
 * App-wide CPU limit, off by default.
 *
 * <p>Two layers. Every engine sizes its worker threads through {@link #threads}, and the CFD solvers run their
 * parallel loops through {@link #parallelFor} on one shared pool of that size, so the app never asks for more than
 * the chosen number of cores. On top of that, where the operating system allows it:
 * <ul>
 *   <li>Windows and Linux: the process is pinned to the chosen cores (Windows process affinity, Linux taskset), a
 *   hard limit no matter how many threads run.</li>
 *   <li>macOS: there is no core pinning on Apple silicon. "Efficiency cores only" puts the process in the background
 *   QoS band (taskpolicy -b), which macOS schedules on the efficiency cores, leaving the performance cores free.</li>
 *   <li>All systems: optional lower scheduling priority, so other apps win when they need the CPU.</li>
 * </ul>
 * Settings are stored in the app config and applied again at start-up.
 */
public final class CpuLimit {

    /** Logical cores the machine has, read before any pinning narrows what Java reports. */
    public static final int TOTAL = Runtime.getRuntime().availableProcessors();

    private static volatile boolean enabled;
    private static volatile int cores = TOTAL;
    private static volatile long mask = allMask();
    private static volatile boolean lowPriority, efficiencyOnly;
    private static volatile ForkJoinPool pool;

    private CpuLimit() {
    }

    public enum Os { WINDOWS, MAC, LINUX, OTHER }

    public static Os os() {
        String n = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (n.contains("win")) return Os.WINDOWS;
        if (n.contains("mac") || n.contains("darwin")) return Os.MAC;
        if (n.contains("linux")) return Os.LINUX;
        return Os.OTHER;
    }

    /** True where the process can be pinned to chosen cores. */
    public static boolean canPin() {
        return (os() == Os.WINDOWS || os() == Os.LINUX) && TOTAL <= 64;
    }

    public static boolean enabled() {
        return enabled;
    }

    public static int cores() {
        return enabled ? cores : TOTAL;
    }

    public static long mask() {
        return mask;
    }

    public static boolean lowPriority() {
        return lowPriority;
    }

    public static boolean efficiencyOnly() {
        return efficiencyOnly;
    }

    static long allMask() {
        return TOTAL >= 64 ? -1L : (1L << TOTAL) - 1;
    }

    // ------------------------------------------------------------------------------------------------- web share

    /**
     * Thread budget of the browser-mode job running on this thread (inherited by threads it starts), or null for the
     * desktop's own work. Web jobs together never use more than {@link #webCores()} cores: their parallel loops share
     * one pool of that size, and each job gets its share of it as its thread count.
     */
    private static final InheritableThreadLocal<java.util.concurrent.atomic.AtomicInteger> WEB_BUDGET = new InheritableThreadLocal<>();
    private static volatile int webCores = Math.max(1, TOTAL / 2);
    private static volatile ForkJoinPool webPool;

    public static int webCores() {
        return webCores;
    }

    public static void setWebCores(int n) {
        webCores = Math.max(1, Math.min(TOTAL, n));
    }

    /** Runs {@code body} as browser-mode work allowed {@code threads} threads. */
    public static <T> T asWebWork(int threads, java.util.concurrent.Callable<T> body) throws Exception {
        return asWebWork(new java.util.concurrent.atomic.AtomicInteger(threads), body);
    }

    /**
     * Runs {@code body} as browser-mode work whose thread allowance is {@code budget}, read every time the work asks
     * (so the job queue can rebalance a running job when others start or finish).
     */
    public static <T> T asWebWork(java.util.concurrent.atomic.AtomicInteger budget, java.util.concurrent.Callable<T> body) throws Exception {
        java.util.concurrent.atomic.AtomicInteger before = WEB_BUDGET.get();
        WEB_BUDGET.set(budget);
        try {
            return body.call();
        } finally {
            if (before == null) WEB_BUDGET.remove();
            else WEB_BUDGET.set(before);
        }
    }

    public static boolean isWebWork() {
        return WEB_BUDGET.get() != null;
    }

    private static ForkJoinPool webPool() {
        ForkJoinPool p = webPool;
        if (p == null || p.getParallelism() != webCores) {
            synchronized (CpuLimit.class) {
                p = webPool;
                if (p == null || p.getParallelism() != webCores) {
                    ForkJoinPool old = p;
                    p = new ForkJoinPool(webCores, pool -> {
                        java.util.concurrent.ForkJoinWorkerThread t = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
                        t.setName("arc-sim-web-worker-" + t.getPoolIndex());
                        t.setPriority(Thread.NORM_PRIORITY - 2);
                        t.setDaemon(true);
                        return t;
                    }, null, false);
                    webPool = p;
                    if (old != null) old.shutdown();
                }
            }
        }
        return p;
    }

    /** Worker threads an engine should start when it would like {@code wanted}. */
    public static int threads(int wanted) {
        int n = enabled ? Math.max(1, Math.min(wanted, cores)) : Math.max(1, wanted);
        java.util.concurrent.atomic.AtomicInteger web = WEB_BUDGET.get();
        return web == null ? n : Math.max(1, Math.min(n, Math.min(webCores, web.get())));
    }

    /** Parallel loop over [from, to): on the limited shared pool when the limit is on, else the common pool. */
    public static void parallelFor(int from, int to, IntConsumer body) {
        if (WEB_BUDGET.get() != null) {
            ForkJoinPool p = webPool();
            Thread t = Thread.currentThread();
            if (t instanceof java.util.concurrent.ForkJoinWorkerThread w && w.getPool() == p) {
                IntStream.range(from, to).parallel().forEach(body);
            } else {
                p.submit(() -> IntStream.range(from, to).parallel().forEach(body)).join();
            }
            return;
        }
        if (!enabled) {
            IntStream.range(from, to).parallel().forEach(body);
            return;
        }
        ForkJoinPool p = pool();
        Thread t = Thread.currentThread();
        if (t instanceof java.util.concurrent.ForkJoinWorkerThread
                && ((java.util.concurrent.ForkJoinWorkerThread) t).getPool() == p) {
            // Already on the limited pool (a loop inside a loop): run here so the work stays in it.
            IntStream.range(from, to).parallel().forEach(body);
        } else {
            p.submit(() -> IntStream.range(from, to).parallel().forEach(body)).join();
        }
    }

    private static ForkJoinPool pool() {
        ForkJoinPool p = pool;
        if (p == null || p.getParallelism() != cores) {
            synchronized (CpuLimit.class) {
                p = pool;
                if (p == null || p.getParallelism() != cores) {
                    ForkJoinPool old = p;
                    p = new ForkJoinPool(Math.max(1, cores));
                    pool = p;
                    if (old != null) old.shutdown();
                }
            }
        }
        return p;
    }

    /** Efficiency-core count on Apple silicon (hw.perflevel1), or 0 when unknown. */
    public static int efficiencyCores() {
        if (os() != Os.MAC) return 0;
        String out = run(List.of("sysctl", "-n", "hw.perflevel1.logicalcpu"), new StringBuilder());
        try {
            return Integer.parseInt(out.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------------------------------------- settings

    /** Reads the saved settings and applies them; called once at start-up. Returns a status line for the log. */
    public static String loadAndApply() {
        AppConfig c = AppConfig.get();
        boolean on = Boolean.parseBoolean(c.getField("cpu.limit.enabled", "false"));
        int n = parseInt(c.getField("cpu.limit.cores", String.valueOf(TOTAL)), TOTAL);
        long m = parseMask(c.getField("cpu.limit.mask", Long.toHexString(allMask())));
        boolean low = Boolean.parseBoolean(c.getField("cpu.limit.lowPriority", "false"));
        boolean eff = Boolean.parseBoolean(c.getField("cpu.limit.efficiencyOnly", "false"));
        if (!on) {
            set(false, TOTAL, allMask(), false, false);
            return null;
        }
        return apply(true, n, m, low, eff);
    }

    /**
     * Sets and applies the limit. With pinning, the core count is the number of cores in the mask. Returns a
     * one-paragraph description of what took effect, including anything the system refused.
     */
    public static String apply(boolean on, int count, long coreMask, boolean lowerPriority, boolean efficiency) {
        boolean wasLow = lowPriority, wasEff = efficiencyOnly;
        if (canPin() && on) count = Math.max(1, Long.bitCount(coreMask & allMask()));
        count = Math.max(1, Math.min(TOTAL, count));
        long m = on ? (coreMask & allMask()) : allMask();
        if (m == 0) m = allMask();
        set(on, on ? count : TOTAL, m, on && lowerPriority, on && efficiency && os() == Os.MAC);
        AppConfig c = AppConfig.get();
        c.setField("cpu.limit.enabled", String.valueOf(on));
        c.setField("cpu.limit.cores", String.valueOf(count));
        c.setField("cpu.limit.mask", Long.toHexString(m));
        c.setField("cpu.limit.lowPriority", String.valueOf(lowerPriority));
        c.setField("cpu.limit.efficiencyOnly", String.valueOf(efficiency));

        StringBuilder msg = new StringBuilder();
        long pid = ProcessHandle.current().pid();
        msg.append(on ? String.format(Locale.ROOT, "CPU limit on: engines use at most %d of %d cores.", cores, TOTAL)
                : "CPU limit off: engines may use all " + TOTAL + " cores.");
        StringBuilder err = new StringBuilder();
        switch (os()) {
            case WINDOWS: {
                String ps = "$p = Get-Process -Id " + pid + "; $p.ProcessorAffinity = [IntPtr]" + m
                        + "; $p.PriorityClass = '" + (lowPriority ? "BelowNormal" : "Normal") + "'";
                run(List.of("powershell", "-NoProfile", "-NonInteractive", "-Command", ps), err);
                if (err.length() == 0) {
                    msg.append(on && m != allMask() ? " Pinned to cores " + coreList(m) + "." : "");
                    msg.append(lowPriority ? " Priority: below normal." : "");
                }
                break;
            }
            case LINUX: {
                run(List.of("taskset", "-a", "-p", Long.toHexString(m), String.valueOf(pid)), err);
                if (err.length() == 0 && on && m != allMask()) msg.append(" Pinned to cores ").append(coreList(m)).append('.');
                if (lowPriority) {
                    renice(pid, 10, err);
                    msg.append(" Priority lowered (nice 10).");
                } else if (wasLow) {
                    msg.append(" Priority stays lowered until Arc-Sim restarts (raising it again needs admin rights).");
                }
                break;
            }
            case MAC: {
                if (efficiencyOnly) {
                    run(List.of("taskpolicy", "-b", "-p", String.valueOf(pid)), err);
                    if (err.length() == 0) msg.append(" Running on the efficiency cores only (background QoS).");
                } else if (wasEff) {
                    run(List.of("taskpolicy", "-B", "-p", String.valueOf(pid)), err);
                    if (err.length() == 0) msg.append(" Performance cores allowed again.");
                }
                if (lowPriority) {
                    run(List.of("renice", "-n", "10", "-p", String.valueOf(pid)), err);
                    msg.append(" Priority lowered (nice 10).");
                } else if (wasLow) {
                    msg.append(" Priority stays lowered until Arc-Sim restarts (raising it again needs admin rights).");
                }
                break;
            }
            default:
                break;
        }
        if (err.length() > 0) msg.append(" The system did not accept part of it: ").append(err.toString().trim());
        return msg.toString();
    }

    static void set(boolean on, int n, long m, boolean low, boolean eff) {
        enabled = on;
        cores = n;
        mask = m;
        lowPriority = low;
        efficiencyOnly = eff;
    }

    /** "0-3, 6" style list of the cores in a mask. */
    public static String coreList(long m) {
        List<String> parts = new ArrayList<>();
        int i = 0;
        while (i < 64) {
            if ((m >> i & 1) == 0) {
                i++;
                continue;
            }
            int j = i;
            while (j + 1 < 64 && (m >> (j + 1) & 1) == 1) j++;
            parts.add(i == j ? String.valueOf(i) : i + "-" + j);
            i = j + 1;
        }
        return String.join(", ", parts);
    }

    private static void renice(long pid, int nice, StringBuilder err) {
        // Linux applies nice per thread: renice every thread of the process.
        java.io.File tasks = new java.io.File("/proc/" + pid + "/task");
        String[] ids = tasks.list();
        if (ids == null) {
            run(List.of("renice", "-n", String.valueOf(nice), "-p", String.valueOf(pid)), err);
            return;
        }
        List<String> cmd = new ArrayList<>(List.of("renice", "-n", String.valueOf(nice), "-p"));
        for (String id : ids) cmd.add(id);
        run(cmd, err);
    }

    /** Runs a short system command; returns its output and appends any failure to {@code err}. */
    private static String run(List<String> cmd, StringBuilder err) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line).append('\n');
            }
            if (!p.waitFor(15, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                err.append(cmd.get(0)).append(" timed out. ");
            } else if (p.exitValue() != 0) {
                err.append(cmd.get(0)).append(": ").append(out.toString().trim()).append(' ');
            }
            return out.toString();
        } catch (Exception e) {
            err.append(cmd.get(0)).append(" is not available (").append(e.getMessage()).append("). ");
            return "";
        }
    }

    private static int parseInt(String s, int dflt) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return dflt;
        }
    }

    private static long parseMask(String s) {
        try {
            return Long.parseUnsignedLong(s.trim(), 16);
        } catch (Exception e) {
            return allMask();
        }
    }
}
