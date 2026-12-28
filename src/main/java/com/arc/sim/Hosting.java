package com.arc.sim;

import com.arc.sim.web.CloudflareSetup;
import com.arc.sim.web.Ngrok;
import com.arc.sim.web.Tunnel;
import com.arc.sim.web.WebServer;

import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Hosting the web version from inside the running app: the public ngrok address, the settings that keep it out of
 * the way (menu bar, keep awake, open at login), and change notifications for the Hosting tab and the menu bar icon.
 * The web server runs in this same Java process, so visitors share the app's memory and its web core budget.
 */
public final class Hosting {

    public static final String AUTO_START = "hosting.autoStart";
    public static final String KEEP_IN_MENU_BAR = "hosting.keepInMenuBar";
    public static final String MENU_BAR_ONLY = "hosting.menuBarOnly";
    public static final String KEEP_AWAKE = "hosting.keepAwake";
    /** "ngrok" (default), "cloudflare", or "both" (the Cloudflare address and an ngrok one at the same time). */
    public static final String PROVIDER = "hosting.provider";
    public static final String CF_TUNNEL = "hosting.cfTunnel";
    public static final String CF_HOSTNAME = "hosting.cfHostname";
    public static final String CF_TUNNEL_ID = "hosting.cfTunnelId";

    public enum Provider { NGROK, CLOUDFLARE, BOTH }

    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static volatile String link;
    /** With BOTH: the ngrok address (link is the Cloudflare one). */
    private static volatile String link2;
    private static Thread watchdog;
    private static volatile String lastError;
    private static volatile boolean starting;
    private static volatile boolean settingUp;
    /** Which service the running address goes through, null when not hosting. */
    private static volatile Provider active;
    private static Process caffeinate;

    private Hosting() {
    }

    public static boolean isOn() {
        Provider a = active;
        if (a == null) return false;
        return switch (a) {
            case NGROK -> Ngrok.isRunning();
            case CLOUDFLARE -> Tunnel.isRunning();
            case BOTH -> Tunnel.isRunning() || Ngrok.isRunning();
        };
    }

    public static Provider provider() {
        String v = AppConfig.get().getField(PROVIDER, "ngrok");
        return "cloudflare".equalsIgnoreCase(v) ? Provider.CLOUDFLARE : "both".equalsIgnoreCase(v) ? Provider.BOTH : Provider.NGROK;
    }

    public static void setProvider(Provider p) {
        AppConfig.get().setField(PROVIDER, p.name().toLowerCase(java.util.Locale.ROOT));
        AppConfig.get().save();
        changed();
    }

    /** The provider currently carrying the address (may differ from {@link #provider()} until a restart). */
    public static Provider active() {
        return isOn() ? active : null;
    }

    public static String providerName(Provider p) {
        return p == Provider.CLOUDFLARE ? "Cloudflare" : p == Provider.BOTH ? "Cloudflare + ngrok" : "ngrok";
    }

    public static String cfTunnel() {
        String t = AppConfig.get().getField(CF_TUNNEL, "arcsim");
        return t == null || t.isBlank() ? "arcsim" : t.trim();
    }

    public static String cfHostname() {
        return AppConfig.get().getField(CF_HOSTNAME, "").trim();
    }

    public static void setCloudflare(String tunnel, String hostname) {
        AppConfig.get().setField(CF_TUNNEL, tunnel == null || tunnel.isBlank() ? "arcsim" : tunnel.trim());
        AppConfig.get().setField(CF_HOSTNAME, hostname == null ? "" : hostname.trim());
        AppConfig.get().save();
        changed();
    }

    /** True once the Cloudflare tunnel is set up on this Mac (cloudflared, sign-in, tunnel credentials). */
    public static boolean cloudflareReady() {
        return CloudflareSetup.ready(AppConfig.get().getField(CF_TUNNEL_ID, "")) && CloudflareSetup.cleanHost(cfHostname()) != null;
    }

    public static boolean isSettingUp() {
        return settingUp;
    }

    /**
     * Runs the one-time Cloudflare setup (blocking; sign-in waits for the browser). Saves the tunnel and hostname
     * first so a failed run keeps what was typed.
     */
    public static void setUpCloudflare(String tunnel, String hostname, java.util.function.Consumer<String> log) throws Exception {
        setCloudflare(tunnel, hostname);
        settingUp = true;
        changed();
        try {
            String id = CloudflareSetup.run(cfTunnel(), cfHostname(), log);
            AppConfig.get().setField(CF_TUNNEL_ID, id);
            AppConfig.get().setField(CF_HOSTNAME, CloudflareSetup.cleanHost(cfHostname()));
            AppConfig.get().save();
        } finally {
            settingUp = false;
            changed();
        }
    }

    /** Whether the chosen provider can start right now without setup. */
    public static boolean providerReady() {
        return switch (provider()) {
            case CLOUDFLARE -> cloudflareReady();
            case NGROK -> ngrokInstalled();
            case BOTH -> cloudflareReady() && ngrokInstalled();
        };
    }

    public static boolean isStarting() {
        return starting;
    }

    /** The public address while hosting (with BOTH, the Cloudflare one), else null. */
    public static String link() {
        if (!isOn()) return null;
        // With BOTH and the tunnel down, the ngrok address is the one that works.
        if (active == Provider.BOTH && !Tunnel.isRunning()) return link2;
        return link;
    }

    /** With BOTH: the ngrok address while it runs, else null. */
    public static String secondLink() {
        return active == Provider.BOTH && Ngrok.isRunning() && Tunnel.isRunning() ? link2 : null;
    }

    public static String lastError() {
        return lastError;
    }

    public static boolean ngrokInstalled() {
        return Ngrok.findNgrok() != null;
    }

    /** Starts hosting (blocking, a few seconds). Needs the access password set. Returns the (first) address. */
    public static synchronized String start() throws Exception {
        if (isOn()) return link();
        if (!WebServer.hasPassword()) throw new IllegalStateException("Set the access password first.");
        starting = true;
        lastError = null;
        changed();
        try {
            Provider p = provider();
            link = link2 = null;
            switch (p) {
                case CLOUDFLARE -> {
                    if (!cloudflareReady()) throw new IllegalStateException("Set up Cloudflare first (Hosting tab).");
                    link = WebServer.startCloudflareFixed(WebServer.DEFAULT_PORT, cfTunnel(), cfHostname());
                }
                case NGROK -> link = WebServer.startNgrok(WebServer.DEFAULT_PORT);
                case BOTH -> {
                    if (!cloudflareReady()) throw new IllegalStateException("Set up Cloudflare first (Hosting tab).");
                    if (!ngrokInstalled()) throw new IllegalStateException("Install ngrok first (Hosting tab: choose ngrok and press Start Hosting for the steps).");
                    // Either address alone is enough; one that fails is noted and the other keeps going.
                    String errs = "";
                    try {
                        link = WebServer.startCloudflareFixed(WebServer.DEFAULT_PORT, cfTunnel(), cfHostname());
                    } catch (Exception e) {
                        errs += "Cloudflare: " + e.getMessage() + " ";
                    }
                    try {
                        link2 = WebServer.startNgrok(WebServer.DEFAULT_PORT);
                    } catch (Exception e) {
                        errs += "ngrok: " + e.getMessage();
                    }
                    if (link == null && link2 == null) throw new IllegalStateException(errs.trim());
                    if (!errs.isEmpty()) lastError = errs.trim();
                }
            }
            active = p;
            if (bool(KEEP_AWAKE, true)) keepAwake(true);
            startWatchdog();
            System.out.println("Hosting on " + (link != null ? link : link2) + (link != null && link2 != null ? " and " + link2 : ""));
            return link != null ? link : link2;
        } catch (Exception e) {
            lastError = e.getMessage();
            throw e;
        } finally {
            starting = false;
            changed();
        }
    }

    /**
     * For a Mac that hosts around the clock: once a minute, an address whose tunnel process has died (network gone,
     * cloudflared or ngrok crashed, Mac woke from sleep) is started again. Stops with {@link #stop()}.
     */
    private static synchronized void startWatchdog() {
        if (watchdog != null) return;
        watchdog = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    return;
                }
                Provider a = active;
                if (a == null || starting) continue;
                boolean wantCf = a == Provider.CLOUDFLARE || a == Provider.BOTH, wantNg = a == Provider.NGROK || a == Provider.BOTH;
                try {
                    if (wantCf && !Tunnel.isRunning()) {
                        System.out.println("Hosting: the Cloudflare tunnel stopped; starting it again.");
                        link = WebServer.startCloudflareFixed(WebServer.DEFAULT_PORT, cfTunnel(), cfHostname());
                        changed();
                    }
                    if (wantNg && !Ngrok.isRunning()) {
                        System.out.println("Hosting: ngrok stopped; starting it again.");
                        String l = WebServer.startNgrok(WebServer.DEFAULT_PORT);
                        if (a == Provider.BOTH) link2 = l;
                        else link = l;
                        changed();
                    }
                } catch (Exception e) {
                    lastError = e.getMessage();
                    System.out.println("Hosting: couldn't restart the address (" + e.getMessage() + "); trying again in a minute.");
                    changed();
                }
            }
        }, "hosting-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /** Starts on a background thread; errors land in {@link #lastError()}. */
    public static void startAsync() {
        new Thread(() -> {
            try {
                start();
            } catch (Exception e) {
                System.out.println("Hosting did not start: " + e.getMessage());
            }
        }, "start-hosting").start();
    }

    /** Closes the public address, signs every web user out and stops their jobs. Browser mode on this Mac stays. */
    public static synchronized void stop() {
        active = null; // first, so the watchdog doesn't bring a tunnel back
        if (watchdog != null) {
            watchdog.interrupt();
            watchdog = null;
        }
        WebServer.stopHosting();
        keepAwake(false);
        link = link2 = null;
        System.out.println("Hosting stopped.");
        changed();
    }

    public static boolean bool(String key, boolean def) {
        return Boolean.parseBoolean(AppConfig.get().getField(key, String.valueOf(def)));
    }

    public static void set(String key, boolean value) {
        AppConfig.get().setField(key, String.valueOf(value));
        AppConfig.get().save();
        if (key.equals(KEEP_AWAKE) && isOn()) keepAwake(value);
        changed();
    }

    /**
     * macOS: {@code caffeinate -i -w <pid>} keeps the Mac from idle-sleeping while Arc-Sim runs, so the site stays
     * reachable with the lid open and the screen off. It ends by itself when Arc-Sim quits.
     */
    private static synchronized void keepAwake(boolean on) {
        if (caffeinate != null) {
            caffeinate.destroy();
            caffeinate = null;
        }
        if (!on || CpuLimit.os() != CpuLimit.Os.MAC) return;
        try {
            caffeinate = new ProcessBuilder("/usr/bin/caffeinate", "-i", "-w", String.valueOf(ProcessHandle.current().pid()))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (Exception e) {
            System.out.println("Could not keep the Mac awake: " + e.getMessage());
        }
    }

    // ---- Open at login (macOS LaunchAgent) ----

    private static File loginAgent() {
        return new File(System.getProperty("user.home"), "Library/LaunchAgents/org.arcsim.app.plist");
    }

    public static boolean opensAtLogin() {
        return loginAgent().isFile();
    }

    /** The ArcSim.app next to the jar, or null when running from somewhere else (e.g. an IDE). */
    public static File appBundle() {
        File app = new File(AppConfig.appDir(), "ArcSim.app");
        return app.isDirectory() ? app : null;
    }

    /**
     * Adds or removes a LaunchAgent that opens ArcSim.app in the background at login ({@code --background}: no window,
     * hosting starts if a password is set). Uses {@code open} so macOS launches it like a normal app.
     */
    public static void setOpenAtLogin(boolean on) throws Exception {
        File plist = loginAgent();
        if (!on) {
            if (plist.isFile()) {
                runQuiet("launchctl", "unload", plist.getPath());
                if (!plist.delete()) throw new IllegalStateException("Could not remove " + plist);
            }
            changed();
            return;
        }
        File app = appBundle();
        if (app == null) throw new IllegalStateException("ArcSim.app was not found next to ArcSim.jar.");
        plist.getParentFile().mkdirs();
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n"
                + "    <key>Label</key><string>org.arcsim.app</string>\n"
                + "    <key>ProgramArguments</key>\n    <array>\n"
                + "        <string>/usr/bin/open</string>\n        <string>-g</string>\n        <string>-a</string>\n"
                + "        <string>" + escape(app.getAbsolutePath()) + "</string>\n"
                + "        <string>--args</string>\n        <string>--background</string>\n"
                + "    </array>\n"
                + "    <key>RunAtLoad</key><true/>\n"
                + "</dict>\n</plist>\n";
        try (FileWriter w = new FileWriter(plist, StandardCharsets.UTF_8)) {
            w.write(xml);
        }
        changed();
    }

    // ---- Keep Arc-Sim running (macOS LaunchAgent that reopens it) and restart ----

    /** The agents' test for a running Arc-Sim: ArcSim.app is a program of its own, everything else is Java with the jar. */
    private static final String RUNNING = "/usr/bin/pgrep -f 'ArcSim\\.app/Contents/MacOS/ArcSim|java .*ArcSim\\.jar' >/dev/null";

    /** Agents made by an older version only know the Java command, and would keep opening an Arc-Sim that is running. */
    public static void refreshAgents() {
        if (CpuLimit.os() != CpuLimit.Os.MAC || appBundle() == null) return;
        Thread t = new Thread(() -> {
            try {
                if (keepsRunning() && outdated(keepAliveAgent())) setKeepRunning(true);
                if (remoteStartOn() && outdated(remoteStartAgent())) setRemoteStart(true);
            } catch (Exception e) {
                System.out.println("Couldn't update the background helpers: " + e.getMessage());
            }
        }, "agents");
        t.setDaemon(true);
        t.start();
    }

    static boolean outdated(File agent) throws java.io.IOException {
        return !java.nio.file.Files.readString(agent.toPath()).contains("Contents/MacOS/ArcSim|");
    }

    private static File keepAliveAgent() {
        return new File(System.getProperty("user.home"), "Library/LaunchAgents/org.arcsim.keepalive.plist");
    }

    /** Written when you quit Arc-Sim yourself, so the keep-running agent leaves it closed; removed at every launch. */
    private static File quitMarker() {
        return new File(System.getProperty("user.home"), "Library/Application Support/Arc-Sim/quit-on-purpose");
    }

    public static void markQuit(boolean onPurpose) {
        File f = quitMarker();
        try {
            if (onPurpose) {
                f.getParentFile().mkdirs();
                if (!f.isFile()) java.nio.file.Files.writeString(f.toPath(), java.time.LocalDateTime.now() + "\n");
            } else {
                java.nio.file.Files.deleteIfExists(f.toPath());
            }
        } catch (Exception e) {
            System.out.println("Couldn't " + (onPurpose ? "write " : "remove ") + f + ": " + e.getMessage());
        }
    }

    public static boolean keepsRunning() {
        return keepAliveAgent().isFile();
    }

    /**
     * Adds or removes a LaunchAgent that checks every minute and reopens Arc-Sim in the background (hosting starts
     * if a password is set) when it isn't running: after a crash, a force quit, or the Mac restarting and logging in.
     * Quitting it yourself (Quit in the menu bar or window, Cmd+Q) leaves it closed until you open it again.
     */
    public static void setKeepRunning(boolean on) throws Exception {
        setKeepRunning(on, appBundle());
    }

    static void setKeepRunning(boolean on, File app) throws Exception {
        File plist = keepAliveAgent();
        runQuiet("launchctl", "unload", plist.getPath());
        if (!on) {
            if (plist.isFile() && !plist.delete()) throw new IllegalStateException("Could not remove " + plist);
            changed();
            return;
        }
        if (app == null) throw new IllegalStateException("ArcSim.app was not found next to ArcSim.jar.");
        plist.getParentFile().mkdirs();
        // Paths go in as arguments ($1, $2), not into the script, so a folder name with a quote in it stays safe.
        String script = "[ -f \"$1\" ] || " + RUNNING + " || /usr/bin/open -g -a \"$2\" --args --background";
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n"
                + "    <key>Label</key><string>org.arcsim.keepalive</string>\n"
                + "    <key>ProgramArguments</key>\n    <array>\n"
                + "        <string>/bin/sh</string>\n        <string>-c</string>\n"
                + "        <string>" + escape(script) + "</string>\n"
                + "        <string>arcsim-keepalive</string>\n"
                + "        <string>" + escape(quitMarker().getAbsolutePath()) + "</string>\n"
                + "        <string>" + escape(app.getAbsolutePath()) + "</string>\n"
                + "    </array>\n"
                + "    <key>StartInterval</key><integer>60</integer>\n"
                + "</dict>\n</plist>\n";
        try (FileWriter w = new FileWriter(plist, StandardCharsets.UTF_8)) {
            w.write(xml);
        }
        runQuiet("launchctl", "load", plist.getPath());
        changed();
    }

    // ---- Start from anywhere (macOS LaunchAgent run on demand, e.g. by a Shortcuts automation) ----

    /** The one line a Shortcuts automation (Run Shell Script) runs to open Arc-Sim and start hosting. */
    public static final String REMOTE_START_COMMAND = "launchctl kickstart gui/$(id -u)/org.arcsim.start";

    private static File remoteStartAgent() {
        return new File(System.getProperty("user.home"), "Library/LaunchAgents/org.arcsim.start.plist");
    }

    /** Touched by the start agent when Arc-Sim is already running: it starts hosting within a few seconds. */
    static File startRequest() {
        return new File(System.getProperty("user.home"), "Library/Application Support/Arc-Sim/start-hosting");
    }

    static File remoteStartLog() {
        return new File(System.getProperty("user.home"), "Library/Logs/Arc-Sim-start.log");
    }

    public static boolean remoteStartOn() {
        return remoteStartAgent().isFile();
    }

    /**
     * Adds or removes a LaunchAgent that does nothing until something asks launchd for it
     * ({@link #REMOTE_START_COMMAND}). Then: if Arc-Sim isn't running it opens ArcSim.app in the background, which
     * starts hosting (if a password is set), and clears "quit on purpose" so Keep running looks after it again; if it is
     * running it asks it to start hosting. launchd runs it in your login session, like the login item, so it works
     * from a Shortcuts automation, an SSH command or Terminal alike, and no path has to be typed into the shortcut.
     * Each run is logged to ~/Library/Logs/Arc-Sim-start.log.
     */
    public static void setRemoteStart(boolean on) throws Exception {
        setRemoteStart(on, appBundle());
    }

    static void setRemoteStart(boolean on, File app) throws Exception {
        File plist = remoteStartAgent();
        runQuiet("launchctl", "unload", plist.getPath());
        if (!on) {
            if (plist.isFile() && !plist.delete()) throw new IllegalStateException("Could not remove " + plist);
            changed();
            return;
        }
        if (app == null) throw new IllegalStateException("ArcSim.app was not found next to ArcSim.jar.");
        plist.getParentFile().mkdirs();
        startRequest().getParentFile().mkdirs();
        remoteStartLog().getParentFile().mkdirs();
        // $1 quit marker, $2 ArcSim.app, $3 start request, $4 log. Paths are arguments, so quotes in folder names are safe.
        String script = "rm -f \"$1\"; "
                + "if " + RUNNING + "; then touch \"$3\"; echo \"$(date) Arc-Sim was running: asked it to start hosting\" >> \"$4\"; "
                + "elif /usr/bin/open -g -a \"$2\" --args --background; then echo \"$(date) opened Arc-Sim (hosting starts if a password is set)\" >> \"$4\"; "
                + "else echo \"$(date) could not open $2\" >> \"$4\"; fi";
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n"
                + "    <key>Label</key><string>org.arcsim.start</string>\n"
                + "    <key>ProgramArguments</key>\n    <array>\n"
                + "        <string>/bin/sh</string>\n        <string>-c</string>\n"
                + "        <string>" + escape(script) + "</string>\n"
                + "        <string>arcsim-start</string>\n"
                + "        <string>" + escape(quitMarker().getAbsolutePath()) + "</string>\n"
                + "        <string>" + escape(app.getAbsolutePath()) + "</string>\n"
                + "        <string>" + escape(startRequest().getAbsolutePath()) + "</string>\n"
                + "        <string>" + escape(remoteStartLog().getAbsolutePath()) + "</string>\n"
                + "    </array>\n"
                + "</dict>\n</plist>\n";
        try (FileWriter w = new FileWriter(plist, StandardCharsets.UTF_8)) {
            w.write(xml);
        }
        runQuiet("launchctl", "load", plist.getPath());
        changed();
    }

    private static Thread startWatcher;

    /** Watches for the start agent's request while Arc-Sim runs, and starts hosting when one comes in. */
    public static synchronized void watchStartRequests() {
        if (startWatcher != null) return;
        startWatcher = new Thread(() -> {
            File f = startRequest();
            while (true) {
                try {
                    Thread.sleep(3000);
                    if (!f.isFile()) continue;
                    java.nio.file.Files.deleteIfExists(f.toPath());
                    if (isOn()) {
                        System.out.println("Start request: already hosting.");
                    } else if (providerReady() && com.arc.sim.web.WebServer.hasPassword()) {
                        System.out.println("Start request: starting hosting.");
                        startAsync();
                    } else {
                        System.out.println("Start request: can't host yet (" + (providerReady() ? "no access password" : "tunnel not set up") + ").");
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    System.out.println("Start request: " + e.getMessage());
                }
            }
        }, "start-requests");
        startWatcher.setDaemon(true);
        startWatcher.start();
    }

    /** True when {@link #restart()} can bring Arc-Sim back by itself (macOS, ArcSim.app next to the jar). */
    public static boolean canRestart() {
        return CpuLimit.os() == CpuLimit.Os.MAC && appBundle() != null;
    }

    /**
     * Quits and reopens Arc-Sim in the background (hosting comes back if a password is set), e.g. from /admin after
     * putting a new ArcSim.jar on the Mac. Everyone is signed out, the host included; sign in on /admin again.
     */
    public static void restart() throws Exception {
        if (!canRestart()) throw new IllegalStateException("Restart works on the Mac with ArcSim.app next to ArcSim.jar.");
        File app = appBundle();
        // A separate process that outlives this one: wait for it to exit, then open the app again.
        new ProcessBuilder("/bin/sh", "-c", "sleep 6; /usr/bin/open -g -a \"$1\" --args --background", "arcsim-restart", app.getAbsolutePath())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        System.out.println("Restarting Arc-Sim...");
        markQuit(false);
        AppConfig.get().save();
        if (isOn()) stop();
        System.exit(0);
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static void runQuiet(String... cmd) {
        try {
            new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
        } catch (Exception ignored) {
        }
    }

    public static void addListener(Runnable r) {
        listeners.add(r);
    }

    static void changed() {
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
            }
        }
    }
}
