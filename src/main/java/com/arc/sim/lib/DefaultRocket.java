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
 * The rocket every tab starts on: MOD3C-CAD (50 mm fins, F20W-4, 13 nickels in the nose, 18 in chute), from the bundled designs. Until Dec 2026 it was the
 * ARC V2 template.
 *
 * <p>{@link #apply} fills in empty rocket fields each start. The first start after the default changes it also moves
 * fields that still hold the old default (the V2 templates, CSWARCMOD1E they were made from, or
 * the 60 mm CSWARCMOD3C); anything else the user
 * picked stays, and so does a V2 file picked afterwards.
 */
public final class DefaultRocket {

    public static final String ID = "MOD3C-CAD";
    static final String MARKER = "default.rocket", MARK = ID + " 50 mm";
    /** SHA-256 of bundled versions this one replaces (40 mm fins; 50 mm with a 15 in chute; the F15-4 without nose ballast): an untouched copy of one is brought up to date. */
    private static final List<String> OLD_COPIES = List.of("384f24361e6318d1517829f80601f04128b1c142379792bc93141a858cb3777e",
            "51ee3976c776b6f3b44a3bd863c752d82742f9472cc8fb0e6d03c2543e768b03", "1cfead5adfb9c5813dfe3d703432772438b9f099df46f22a3a31d0662fd26f60");
    static final List<String> FIELDS = List.of("engine1.orkFile", "engine2.orkFile", "engine3.orkFile", "engine4.orkFile",
            "cfd.orkFile", "atmo.orkFile", "loads.orkFile", "stability.orkFile");

    private DefaultRocket() {
    }

    public static Designs.Design design() {
        return Designs.byId(ID);
    }

    /** The file in OpenRocket/Designs, written when it isn't there yet or is an older bundled version; edits to it survive. */
    public static File file() throws IOException {
        File f = new File(Designs.folder(), design().file);
        return f.isFile() && !OLD_COPIES.contains(sha256(f)) ? f : Designs.extract(design());
    }

    private static String sha256(File f) throws IOException {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f.toPath())));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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
        boolean first = !MARK.equals(fields.get(MARKER)), changed = first;
        for (String key : FIELDS) {
            String v = fields.get(key);
            if (v == null || v.isBlank() || (first && isOldDefault(v))) {
                fields.put(key, path);
                changed = true;
            }
        }
        fields.put(MARKER, MARK);
        return changed;
    }

    static boolean isOldDefault(String path) {
        String n = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        return n.equalsIgnoreCase("ARC_V2_template.ork") || n.equalsIgnoreCase("ARC_V2_template_aero.ork")
                || n.equalsIgnoreCase("CSWARCMOD1E.ork") || n.equalsIgnoreCase("CSWARCMOD3C.ork");
    }
}
