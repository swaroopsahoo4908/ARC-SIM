package com.arc.sim.lib;

import com.arc.sim.AppConfig;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;

/**
 * The rocket every tab starts on: MOD3C-CAD, from the bundled designs. Until Dec 2026 it was the ARC V2 template.
 *
 * <p>{@link #apply} fills in empty rocket fields each start. The first start after the default changes it also moves
 * fields that still hold the old default (the V2 templates, or CSWARCMOD1E they were made from); anything else the user
 * picked stays, and so does a V2 file picked afterwards.
 */
public final class DefaultRocket {

    public static final String ID = "MOD3C-CAD";
    static final String MARKER = "default.rocket";
    static final List<String> FIELDS = List.of("engine1.orkFile", "engine2.orkFile", "engine3.orkFile", "engine4.orkFile",
            "cfd.orkFile", "atmo.orkFile", "loads.orkFile", "stability.orkFile");

    private DefaultRocket() {
    }

    public static Designs.Design design() {
        return Designs.byId(ID);
    }

    /** The file in OpenRocket/Designs, written only when it isn't there yet, so edits to it survive a restart. */
    public static File file() throws IOException {
        File f = new File(Designs.folder(), design().file);
        return f.isFile() ? f : Designs.extract(design());
    }

    /** A throwaway copy of the bundled file, for a new rocket that has no file of its own yet. */
    public static File tempCopy() throws IOException {
        File tmp = File.createTempFile("arc-default-rocket-", ".ork");
        tmp.deleteOnExit();
        try (InputStream in = DefaultRocket.class.getResourceAsStream("/designs/" + design().file)) {
            if (in == null) throw new IOException("Bundled design " + design().file + " is missing from the jar.");
            Files.copy(in, tmp.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return tmp;
    }

    /** Call before the tabs are built. */
    public static void apply() {
        try {
            AppConfig cfg = AppConfig.get();
            if (update(cfg.fields, file().getPath())) cfg.save();
        } catch (Exception e) {
            System.err.println("Could not set the default rocket: " + e.getMessage());
        }
    }

    /** True when anything changed. */
    static boolean update(Map<String, String> fields, String path) {
        boolean first = !ID.equals(fields.get(MARKER)), changed = first;
        for (String key : FIELDS) {
            String v = fields.get(key);
            if (v == null || v.isBlank() || (first && isOldDefault(v))) {
                fields.put(key, path);
                changed = true;
            }
        }
        fields.put(MARKER, ID);
        return changed;
    }

    static boolean isOldDefault(String path) {
        String n = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        return n.equalsIgnoreCase("ARC_V2_template.ork") || n.equalsIgnoreCase("ARC_V2_template_aero.ork")
                || n.equalsIgnoreCase("CSWARCMOD1E.ork");
    }
}
