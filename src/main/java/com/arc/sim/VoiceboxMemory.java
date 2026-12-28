package com.arc.sim;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Keeps Arc-Sim from filling the computer's memory through Voicebox, which holds every model it has loaded until it
 * quits. A model that got loaded for Arc-Sim is unloaded once Arc-Sim hasn't used it for a while. One that was loaded
 * already belongs to something else and is left alone.
 */
final class VoiceboxMemory {

    /** Chat is several times the size of the voice and used less, so it goes sooner. */
    static long chatIdleMs = 2 * 60_000, voiceIdleMs = 8 * 60_000;

    private static final class Held {
        final long idleMs;
        int using;
        long last = System.currentTimeMillis();

        Held(long idleMs) {
            this.idleMs = idleMs;
        }
    }

    private static final Map<String, Held> OURS = new HashMap<>();
    private static ScheduledExecutorService sweeper;

    private VoiceboxMemory() {
    }

    interface Call<T> {
        T run() throws IOException, InterruptedException;
    }

    /** Runs a call that uses {@code model}, and notes whether that is what loads it. */
    static <T> T with(String model, long idleMs, Call<T> call) throws IOException, InterruptedException {
        Held h;
        synchronized (OURS) {
            h = OURS.get(model);
            if (h != null) h.using++;
        }
        if (h == null && !Voicebox.models("loaded").contains(model)) {
            synchronized (OURS) {
                h = OURS.computeIfAbsent(model, k -> new Held(idleMs));
                h.using++;
                start();
            }
        }
        try {
            return call.run();
        } finally {
            if (h != null) {
                synchronized (OURS) {
                    h.using--;
                    h.last = System.currentTimeMillis();
                }
            }
            VoiceboxEngine.used();
        }
    }

    static boolean busy() {
        synchronized (OURS) {
            return OURS.values().stream().anyMatch(h -> h.using > 0);
        }
    }

    private static void start() {
        if (sweeper != null) return;
        sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Voicebox memory");
            t.setDaemon(true);
            return t;
        });
        long every = Math.max(200, Math.min(chatIdleMs, voiceIdleMs) / 6);
        sweeper.scheduleWithFixedDelay(() -> release(false), every, every, TimeUnit.MILLISECONDS);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> release(true), "Voicebox memory at quit"));
    }

    /** Unloads what Arc-Sim loaded and no longer uses; {@code all} = without waiting for it to sit idle. */
    static void release(boolean all) {
        java.util.List<String> go = new java.util.ArrayList<>();
        synchronized (OURS) {
            long now = System.currentTimeMillis();
            OURS.entrySet().removeIf(e -> {
                Held h = e.getValue();
                boolean done = h.using == 0 && (all || now - h.last > h.idleMs);
                if (done) go.add(e.getKey());
                return done;
            });
        }
        for (String m : go) {
            try {
                Voicebox.unload(m);
            } catch (IOException ignored) {
                // Voicebox has quit, and its models with it
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Whether macOS says memory is short (its own warning level, what Activity Monitor shows as yellow or red); false elsewhere. */
    static boolean tight() {
        if (CpuLimit.os() != CpuLimit.Os.MAC) return false;
        try {
            Process p = new ProcessBuilder("/usr/sbin/sysctl", "-n", "kern.memorystatus_vm_pressure_level").redirectErrorStream(true).start();
            if (!p.waitFor(2, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            return Integer.parseInt(new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim()) >= 2;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
