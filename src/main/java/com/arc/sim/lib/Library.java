package com.arc.sim.lib;

import com.arc.sim.AppConfig;
import info.openrocket.core.material.Material;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The component library: filaments, print profiles, parachutes, shock cords and payload presets, plus the custom
 * materials kept by {@link MaterialLibrary}. Built-in entries come from code; user entries are saved to
 * {@code arc-sim-library.json} next to the app and reloaded on start, so nothing defined in the app is lost on exit.
 */
public final class Library {

    public static final String FILE_NAME = "arc-sim-library.json";

    private static Library instance;

    private final File file;
    private final List<Filament> filaments = new ArrayList<>();
    private final List<PrintProfile> profiles = new ArrayList<>();
    private final List<ParachuteSpec> parachutes = new ArrayList<>();
    private final List<ShockCordSpec> cords = new ArrayList<>();
    private final List<PayloadPreset> payloads = new ArrayList<>();
    private String defaultProfileId;
    private boolean loading;

    private Library(File file) {
        info.openrocket.core.startup.OpenRocketCore.initialize();
        this.file = file;
        filaments.addAll(Filament.builtIns());
        parachutes.addAll(ParachuteSpec.builtIns());
        cords.addAll(ShockCordSpec.builtIns());
        payloads.addAll(PayloadPreset.builtIns());
        Filament basic = filament("pla-basic");
        profiles.add(PrintProfile.of(basic, 2, 0.42, 0.15));
        profiles.add(PrintProfile.of(basic, 3, 0.42, 0.15));
        profiles.add(PrintProfile.of(basic, 2, 0.42, 0.10));
        profiles.add(PrintProfile.of(filament("pla-aero"), 2, 0.42, 0.15));
        profiles.add(PrintProfile.of(filament("petg-hf"), 2, 0.42, 0.15));
        profiles.add(PrintProfile.of(filament("pla-cf"), 2, 0.42, 0.15));
        profiles.add(PrintProfile.of(filament("asa"), 2, 0.42, 0.15));
        defaultProfileId = profiles.get(0).id;
    }

    public static synchronized Library get() {
        if (instance == null) {
            instance = new Library(new File(AppConfig.appDir(), FILE_NAME));
            instance.load();
        }
        return instance;
    }

    /** For tests: a library backed by another file. */
    public static synchronized Library useFile(File f) {
        instance = new Library(f);
        instance.load();
        return instance;
    }

    public File file() {
        return file;
    }

    // ---------------------------------------------------------------- queries

    public synchronized List<Filament> filaments() {
        return List.copyOf(filaments);
    }

    public synchronized Filament filament(String id) {
        for (Filament f : filaments) if (f.id.equalsIgnoreCase(id) || f.name.equalsIgnoreCase(id)) return f;
        return null;
    }

    public synchronized List<PrintProfile> profiles() {
        return List.copyOf(profiles);
    }

    public synchronized PrintProfile profile(String id) {
        if (id == null) return null;
        for (PrintProfile p : profiles) if (p.id.equalsIgnoreCase(id) || p.name.equalsIgnoreCase(id)) return p;
        return null;
    }

    public synchronized PrintProfile defaultProfile() {
        PrintProfile p = profile(defaultProfileId);
        return p != null ? p : profiles.get(0);
    }

    public synchronized List<ParachuteSpec> parachutes() {
        return List.copyOf(parachutes);
    }

    public synchronized ParachuteSpec parachute(String id) {
        if (id == null) return null;
        for (ParachuteSpec p : parachutes) if (p.id.equalsIgnoreCase(id) || p.label().equalsIgnoreCase(id)) return p;
        return null;
    }

    public synchronized List<ShockCordSpec> cords() {
        return List.copyOf(cords);
    }

    public synchronized ShockCordSpec cord(String id) {
        if (id == null) return null;
        for (ShockCordSpec c : cords) if (c.id.equalsIgnoreCase(id) || c.name.equalsIgnoreCase(id)) return c;
        return null;
    }

    public synchronized List<PayloadPreset> payloads() {
        return List.copyOf(payloads);
    }

    public synchronized PayloadPreset payload(String id) {
        if (id == null) return null;
        for (PayloadPreset p : payloads) if (p.id.equalsIgnoreCase(id) || p.name.equalsIgnoreCase(id)) return p;
        return null;
    }

    // ---------------------------------------------------------------- edits (each saves)

    public synchronized Filament addFilament(Filament f) {
        replace(filaments, f, x -> x.id, x -> x.builtIn);
        save();
        return f;
    }

    public synchronized PrintProfile addProfile(PrintProfile p) {
        replace(profiles, p, x -> x.id, x -> false);
        save();
        return p;
    }

    public synchronized void setDefaultProfile(String id) {
        if (profile(id) == null) throw new IllegalArgumentException("No print profile " + id);
        defaultProfileId = id;
        save();
    }

    public synchronized ParachuteSpec addParachute(ParachuteSpec p) {
        replace(parachutes, p, x -> x.id, x -> x.builtIn);
        save();
        return p;
    }

    public synchronized ShockCordSpec addCord(ShockCordSpec c) {
        replace(cords, c, x -> x.id, x -> x.builtIn);
        save();
        return c;
    }

    public synchronized PayloadPreset addPayload(PayloadPreset p) {
        replace(payloads, p, x -> x.id, x -> x.builtIn);
        save();
        return p;
    }

    /** Removes a user entry of any kind by id. Built-in entries can't be removed. */
    public synchronized boolean removeUserEntry(String kind, String id) {
        boolean r = switch (kind) {
            case "filament" -> {
                boolean gone = filaments.removeIf(f -> !f.builtIn && f.id.equals(id));
                // A profile without its filament can't compute a density; drop those too (keeping at least one).
                if (gone) profiles.removeIf(p -> profiles.size() > 1 && p.filament.id.equals(id));
                yield gone;
            }
            case "profile" -> profiles.size() > 1 && profiles.removeIf(p -> p.id.equals(id));
            case "parachute" -> parachutes.removeIf(p -> !p.builtIn && p.id.equals(id));
            case "cord" -> cords.removeIf(c -> !c.builtIn && c.id.equals(id));
            case "payload" -> payloads.removeIf(p -> !p.builtIn && p.id.equals(id));
            default -> throw new IllegalArgumentException("Unknown library kind " + kind);
        };
        if (r) {
            if (profile(defaultProfileId) == null) defaultProfileId = profiles.get(0).id;
            save();
        }
        return r;
    }

    private static <T> void replace(List<T> list, T item, java.util.function.Function<T, String> id,
                                    java.util.function.Predicate<T> builtIn) {
        String key = id.apply(item);
        for (T existing : list) {
            if (id.apply(existing).equalsIgnoreCase(key) && builtIn.test(existing)) {
                throw new IllegalArgumentException("'" + key + "' is a built-in entry; pick another id.");
            }
        }
        list.removeIf(x -> id.apply(x).equalsIgnoreCase(key));
        list.add(item);
    }

    // ---------------------------------------------------------------- persistence

    private void load() {
        if (!file.isFile()) return;
        loading = true;
        try {
            Map<String, Object> root = Json.obj(Json.parse(Files.readString(file.toPath(), StandardCharsets.UTF_8)));
            for (Object o : Json.arr(root.get("materials"))) {
                Map<String, Object> m = Json.obj(o);
                try {
                    MaterialLibrary.loadCustom(Material.Type.valueOf(Json.str(m, "type", "BULK")), Json.str(m, "name", "?"),
                            Json.num(m, "density", 1000));
                } catch (Exception ignored) {
                }
            }
            for (Object o : Json.arr(root.get("filaments"))) safe(() -> filaments.add(Filament.fromJson(Json.obj(o))));
            for (Object o : Json.arr(root.get("printProfiles"))) {
                safe(() -> {
                    PrintProfile p = PrintProfile.fromJson(Json.obj(o), this::filament);
                    profiles.removeIf(x -> x.id.equalsIgnoreCase(p.id));
                    profiles.add(p);
                });
            }
            for (Object o : Json.arr(root.get("parachutes"))) safe(() -> parachutes.add(ParachuteSpec.fromJson(Json.obj(o))));
            for (Object o : Json.arr(root.get("cords"))) safe(() -> cords.add(ShockCordSpec.fromJson(Json.obj(o))));
            for (Object o : Json.arr(root.get("payloads"))) safe(() -> payloads.add(PayloadPreset.fromJson(Json.obj(o))));
            String def = Json.str(root, "defaultPrintProfile", null);
            if (def != null && profile(def) != null) defaultProfileId = def;
        } catch (Exception e) {
            System.err.println("Could not read " + file + " (" + e.getMessage() + "); keeping a backup and starting fresh.");
            try {
                Files.copy(file.toPath(), new File(file.getPath() + ".bad").toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
            }
        } finally {
            loading = false;
        }
    }

    private static void safe(Runnable r) {
        try {
            r.run();
        } catch (Exception e) {
            System.err.println("Skipping a library entry: " + e.getMessage());
        }
    }

    public synchronized Map<String, Object> userEntriesJson() {
        List<Object> fil = new ArrayList<>();
        for (Filament f : filaments) if (!f.builtIn) fil.add(f.toJson());
        List<Object> prof = new ArrayList<>();
        for (PrintProfile p : profiles) prof.add(p.toJson());
        List<Object> ch = new ArrayList<>();
        for (ParachuteSpec p : parachutes) if (!p.builtIn) ch.add(p.toJson());
        List<Object> co = new ArrayList<>();
        for (ShockCordSpec c : cords) if (!c.builtIn) co.add(c.toJson());
        List<Object> pl = new ArrayList<>();
        for (PayloadPreset p : payloads) if (!p.builtIn) pl.add(p.toJson());
        return Json.map("version", 1, "defaultPrintProfile", defaultProfileId, "materials", MaterialLibrary.customJson(),
                "filaments", fil, "printProfiles", prof, "parachutes", ch, "cords", co, "payloads", pl);
    }

    public synchronized void save() {
        if (loading) return;
        try {
            File tmp = new File(file.getPath() + ".tmp");
            Files.writeString(tmp.toPath(), Json.write(userEntriesJson()), StandardCharsets.UTF_8);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            System.err.println("Could not save the component library to " + file + ": " + e.getMessage());
        }
    }
}
