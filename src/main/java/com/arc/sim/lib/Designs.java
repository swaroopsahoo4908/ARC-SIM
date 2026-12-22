package com.arc.sim.lib;

import com.arc.sim.AppConfig;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The CSW ARC design history bundled with the app (src/main/resources/designs/index.json): MOD1E through MOD3C-CAD. Each
 * entry extracts to {@code OpenRocket/Designs/} next to the app on first use, so engines can run on it like any
 * other .ork and the user can open it in OpenRocket.
 */
public final class Designs {

    public static final class Design {
        public final String id;
        public final String file;
        public final String title;
        public final String summary;
        public final String layout;
        public final String massModel;
        public final String motors;
        public final String date;

        Design(Map<String, Object> m) {
            id = Json.str(m, "id", "?");
            file = Json.str(m, "file", id + ".ork");
            title = Json.str(m, "title", id);
            summary = Json.str(m, "summary", "");
            layout = Json.str(m, "layout", "");
            massModel = Json.str(m, "massModel", "");
            motors = Json.str(m, "motors", "");
            date = Json.str(m, "date", "");
        }

        public boolean isDefault() {
            return id.equals(DefaultRocket.ID);
        }

        public String menuLabel() {
            return id + " - " + title + (isDefault() ? " (default)" : "");
        }

        public Map<String, Object> toJson() {
            return Json.map("id", id, "file", file, "title", title, "summary", summary, "layout", layout,
                    "massModel", massModel, "motors", motors, "date", date, "label", menuLabel());
        }

        @Override
        public String toString() {
            return id + " - " + title;
        }
    }

    private static List<Design> cache;

    private Designs() {
    }

    public static synchronized List<Design> all() {
        if (cache != null) return cache;
        List<Design> out = new ArrayList<>();
        try (InputStream in = Designs.class.getResourceAsStream("/designs/index.json")) {
            if (in != null) {
                Map<String, Object> root = Json.obj(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
                for (Object o : Json.arr(root.get("designs"))) out.add(new Design(Json.obj(o)));
            }
        } catch (IOException e) {
            System.err.println("Could not read the bundled design index: " + e.getMessage());
        }
        cache = List.copyOf(out);
        return cache;
    }

    /** For menus: the default rocket on top, then the design history in order. */
    public static List<Design> defaultFirst() {
        List<Design> out = new ArrayList<>(all());
        out.sort(java.util.Comparator.comparing(d -> !d.isDefault()));   // stable sort
        return out;
    }

    public static Design byId(String id) {
        for (Design d : all()) if (d.id.equalsIgnoreCase(id)) return d;
        return null;
    }

    public static File folder() {
        File d = new File(new File(AppConfig.appDir(), "OpenRocket"), "Designs");
        d.mkdirs();
        return d;
    }

    /** Copies the bundled file to {@code OpenRocket/Designs/} (overwriting, so the bundled version wins) and returns it. */
    public static File extract(Design d) throws IOException {
        File out = new File(folder(), d.file);
        try (InputStream in = Designs.class.getResourceAsStream("/designs/" + d.file)) {
            if (in == null) throw new IOException("Bundled design " + d.file + " is missing from the jar.");
            Files.copy(in, out.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return out;
    }
}
