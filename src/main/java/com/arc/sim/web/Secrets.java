package com.arc.sim.web;

import com.arc.sim.AppConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;

/**
 * Browser-mode secrets (share key, password hash) in their own file next to the app, {@code .arc-sim-access.properties},
 * kept out of git by .gitignore. Separate from the settings file so a committed settings file never carries them.
 */
final class Secrets {

    private static final File FILE = new File(AppConfig.appDir(), ".arc-sim-access.properties");
    private static Properties props;
    /** When the file was read: a token or password set from the command line reaches a running server. */
    private static long loadedMtime;

    private Secrets() {
    }

    static synchronized String get(String key) {
        load();
        String v = props.getProperty(key);
        if (v == null) {
            // One-time move from the settings file, where 1.4.0 builds before this one kept them.
            String old = AppConfig.get().getField(key, null);
            if (old != null && !old.isEmpty()) {
                set(key, old);
                AppConfig.get().setField(key, null);
                AppConfig.get().save();
                v = old;
            }
        }
        return v;
    }

    static synchronized void set(String key, String value) {
        load();
        if (value == null || value.isEmpty()) props.remove(key);
        else props.setProperty(key, value);
        try (FileOutputStream out = new FileOutputStream(FILE)) {
            props.store(out, "Arc-Sim browser-mode access: share key and password hash. Keep private; do not commit.");
        } catch (IOException e) {
            System.err.println("Warning: could not save " + FILE + ": " + e.getMessage());
        }
        FILE.setReadable(false, false);
        FILE.setReadable(true, true);
        FILE.setWritable(false, false);
        FILE.setWritable(true, true);
        loadedMtime = FILE.lastModified();
    }

    private static void load() {
        if (props != null && FILE.lastModified() == loadedMtime) return;
        props = new Properties();
        loadedMtime = FILE.lastModified();
        if (FILE.isFile()) {
            try (FileInputStream in = new FileInputStream(FILE)) {
                props.load(in);
            } catch (IOException ignored) {
            }
        }
    }
}
