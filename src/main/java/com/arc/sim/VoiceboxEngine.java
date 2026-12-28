package com.arc.sim;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Runs Voicebox's speech engine without the Voicebox app: the app carries it as a program of its own, which has no
 * window and no Dock icon. Arc-Sim starts it the way the app does, on the same voices and models, when there is
 * something to say and nothing answers, and stops it after a while without use and at quit. An engine that somebody
 * else started is used and never stopped.
 */
final class VoiceboxEngine {

    static long idleMs = 10 * 60_000, startMs = 120_000;
    /** For tests: another engine, another data folder. */
    static File engineFile, dataFolder;

    private static Process ours;
    private static long last;
    private static ScheduledExecutorService sweeper;

    private VoiceboxEngine() {
    }

    /** The engine inside the installed app, or null. */
    static File engine() {
        if (engineFile != null) return engineFile;
        String home = System.getProperty("user.home");
        List<String> at = switch (CpuLimit.os()) {
            case MAC -> List.of("/Applications/Voicebox.app/Contents/MacOS/voicebox-server", home + "/Applications/Voicebox.app/Contents/MacOS/voicebox-server");
            case WINDOWS -> List.of(env("LOCALAPPDATA") + "\\Voicebox\\voicebox-server.exe", env("LOCALAPPDATA") + "\\Programs\\Voicebox\\voicebox-server.exe", env("ProgramFiles") + "\\Voicebox\\voicebox-server.exe");
            default -> List.of("/usr/bin/voicebox-server");
        };
        return at.stream().map(File::new).filter(File::isFile).findFirst().orElse(null);
    }

    /** Where the app keeps its voices; null until it has been opened once. */
    static File data() {
        if (dataFolder != null) return dataFolder;
        String home = System.getProperty("user.home"), id = "sh.voicebox.app";
        File f = switch (CpuLimit.os()) {
            case MAC -> new File(home, "Library/Application Support/" + id);
            case WINDOWS -> new File(env("APPDATA"), id);
            default -> new File(home, ".local/share/" + id);
        };
        return f.isDirectory() ? f : null;
    }

    private static String env(String name) {
        String v = System.getenv(name);
        return v == null ? "" : v;
    }

    static boolean installed() {
        return engine() != null && data() != null;
    }

    private static boolean answers(URI u) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(u.getHost(), u.getPort() < 0 ? 80 : u.getPort()), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Whether something answers at {@code base} already. */
    static boolean running(URI base) {
        return answers(base);
    }

    /** Makes sure an engine answers at {@code base}, starting one if need be; it takes 10 to 30 seconds to come up. */
    static void ready(URI base) throws IOException, InterruptedException {
        synchronized (VoiceboxEngine.class) {
            last = System.currentTimeMillis();
            if (answers(base)) return;
            File engine = engine(), data = data();
            if (engine == null || data == null) return;
            if (ours == null || !ours.isAlive()) start(engine, data, base);
            Process p = ours;
            long until = System.currentTimeMillis() + startMs;
            while (!answers(base)) {
                if (!p.isAlive()) throw new IOException("Voicebox's engine stopped while starting. Open the Voicebox app once to see why.");
                if (System.currentTimeMillis() > until) {
                    stop();
                    throw new IOException("Voicebox's engine didn't start.");
                }
                Thread.sleep(250);
            }
            last = System.currentTimeMillis();
        }
    }

    private static void start(File engine, File data, URI base) throws IOException {
        List<String> c = new ArrayList<>(List.of(engine.getPath(), "--data-dir", data.getPath(), "--port", String.valueOf(base.getPort() < 0 ? 80 : base.getPort()),
                // It checks for this process and quits when it is gone, even after a crash.
                "--parent-pid", String.valueOf(ProcessHandle.current().pid())));
        ProcessBuilder b = new ProcessBuilder(c).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Map<String, String> e = b.environment();
        e.remove("JAVA_TOOL_OPTIONS");
        String models = AppConfig.get().getField("voice.models", "");
        if (!models.isBlank() && Path.of(models).toFile().isDirectory()) e.put("VOICEBOX_MODELS_DIR", models);
        if (new File(engine.getParentFile(), CpuLimit.os() == CpuLimit.Os.WINDOWS ? "ffmpeg.exe" : "ffmpeg").length() > 65536) e.putIfAbsent("VOICEBOX_FFMPEG_DIR", engine.getParent());
        ours = b.start();
        if (sweeper == null) {
            sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "Voicebox engine");
                t.setDaemon(true);
                return t;
            });
            long every = Math.max(200, idleMs / 10);
            sweeper.scheduleWithFixedDelay(VoiceboxEngine::sweep, every, every, TimeUnit.MILLISECONDS);
            Runtime.getRuntime().addShutdownHook(new Thread(VoiceboxEngine::leave, "Voicebox engine at quit"));
        }
    }

    /** Called before and after each use, so that a long answer doesn't count as idle. */
    static void used() {
        synchronized (VoiceboxEngine.class) {
            last = System.currentTimeMillis();
        }
    }

    static boolean isOurs() {
        synchronized (VoiceboxEngine.class) {
            return ours != null && ours.isAlive();
        }
    }

    private static void sweep() {
        synchronized (VoiceboxEngine.class) {
            if (ours != null && System.currentTimeMillis() - last > idleMs && !VoiceboxMemory.busy() && !appOpen()) stop();
        }
    }

    /** At quit. */
    private static void leave() {
        Process p = ours;
        if (p == null || !p.isAlive()) return;
        if (appOpen()) Voicebox.keepEngine();
        else p.destroy();
    }

    static synchronized void stop() {
        Process p = ours;
        ours = null;
        if (p == null || !p.isAlive()) return;
        p.destroy();
        try {
            if (!p.waitFor(8, TimeUnit.SECONDS)) p.destroyForcibly();
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    /** The Voicebox app, opened after Arc-Sim started the engine, uses that same engine; then it stays. */
    private static boolean appOpen() {
        return ProcessHandle.allProcesses().anyMatch(h -> h.info().command().map(s -> s.matches("(?i).*[/\\\\]voicebox(?:\\.exe)?")).orElse(false));
    }
}
