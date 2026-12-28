package com.arc.sim;

import com.arc.sim.lib.Json;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The latest {@link Finding} of each kind, so Skye can talk about any tab's results. The app and its host share one
 * list, kept in a hidden file beside the settings so yesterday's sweep can still be asked about; everybody else on a
 * hosted link has a list of their own, in memory only.
 */
public final class Findings {

    static final String FILE = ".arc-sim-results.json";

    /** The app's own. */
    public static final Findings HOST = new Findings(new File(AppConfig.appDir(), FILE));
    private static final Map<String, Findings> USERS = new ConcurrentHashMap<>();

    /** Where it is kept; null = in memory only. */
    private final File file;
    private final List<Finding> list = new ArrayList<>();
    private boolean read;

    Findings(File file) {
        this.file = file;
    }

    /** A list that belongs to nobody. */
    public static Findings loose() {
        return new Findings(null);
    }

    /**
     * Whose results a page shows.
     *
     * @param remote not the host's own browser; the host and the admin share the app's list
     * @param user   the web user's id; somebody without one gets a list nobody else sees
     */
    public static Findings of(boolean remote, String user) {
        return !remote || "admin".equals(user) ? HOST : user == null || user.isBlank() ? loose() : USERS.computeIfAbsent(user, u -> new Findings(null));
    }

    /** Reads a result as it comes in. A result that can't be put into words must never lose the run that made it. */
    public void add(java.util.concurrent.Callable<Finding> reading) {
        try {
            Finding f = reading.call();
            if (f != null && !f.verdict.isEmpty()) put(f);
        } catch (Exception | LinkageError e) {
            System.out.println("Skye couldn't read that result: " + e);
        }
    }

    synchronized void put(Finding f) {
        load();
        list.removeIf(o -> o.kind.equals(f.kind));
        list.add(f);
        if (file == null) return;
        List<Object> out = new ArrayList<>();
        for (Finding o : list) out.add(o.toJson());
        try {
            Files.writeString(file.toPath(), Json.write(out), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // kept in memory then
        }
    }

    private void load() {
        if (read || file == null) return;
        read = true;
        try {
            if (file.isFile()) for (Object o : Json.arr(Json.parse(Files.readString(file.toPath(), StandardCharsets.UTF_8)))) list.add(Finding.fromJson(Json.obj(o)));
        } catch (IOException | RuntimeException ignored) {
            // a damaged file starts over
        }
    }

    /** Oldest first. */
    public synchronized List<Finding> all() {
        load();
        return List.copyOf(list);
    }

    /** The newest of any of these kinds, or of all when there are none; null if there is none. */
    synchronized Finding latest(String... kinds) {
        load();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (kinds.length == 0 || List.of(kinds).contains(list.get(i).kind)) return list.get(i);
        }
        return null;
    }
}
