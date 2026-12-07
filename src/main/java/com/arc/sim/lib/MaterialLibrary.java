package com.arc.sim.lib;

import info.openrocket.core.database.Databases;
import info.openrocket.core.material.Material;
import info.openrocket.core.startup.OpenRocketCore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Every material the app offers, in three lists (bulk kg/m3, surface kg/m2, line kg/m):
 * OpenRocket's own database, a set of common rocketry stock not in it, and the user's custom materials, which are
 * saved in the library file and come back on the next launch. Printed parts get their materials from a
 * {@link PrintProfile} instead, because their density depends on wall thickness.
 */
public final class MaterialLibrary {

    private static final Map<Material.Type, List<Material>> EXTRA = new LinkedHashMap<>();
    private static final Map<Material.Type, List<Material>> CUSTOM = new LinkedHashMap<>();
    private static final Map<String, String> SOURCES = new LinkedHashMap<>();

    static {
        OpenRocketCore.initialize();
        for (Material.Type t : new Material.Type[]{Material.Type.BULK, Material.Type.SURFACE, Material.Type.LINE}) {
            EXTRA.put(t, new ArrayList<>());
            CUSTOM.put(t, new ArrayList<>());
        }
        String generic = "Typical handbook density for the stock (not a specific supplier)";
        extra(Material.Type.BULK, "Carbon Fiber, Woven (CFRP)", 1550.0, generic);
        extra(Material.Type.BULK, "Fiberglass, G10/FR4", 1850.0, generic);
        extra(Material.Type.BULK, "Aircraft Plywood, Birch", 630.0, generic);
        extra(Material.Type.BULK, "Kraft Phenolic Tubing", 950.0, generic);
        extra(Material.Type.BULK, "Basswood", 450.0, generic);
        extra(Material.Type.BULK, "Cardboard, Spiral-Wound", 680.0, generic);
        extra(Material.Type.BULK, "Aluminum 6061-T6", 2700.0, generic);
        extra(Material.Type.BULK, "Aluminum 7075-T6", 2810.0, generic);
        extra(Material.Type.BULK, "Titanium, Ti-6Al-4V", 4430.0, generic);
        extra(Material.Type.BULK, "Stainless Steel, 17-4 PH", 7750.0, generic);
        extra(Material.Type.BULK, "Nylon 6/6", 1150.0, generic);
        extra(Material.Type.BULK, "Polycarbonate", 1200.0, generic);
        extra(Material.Type.BULK, "Depron foam", 40.0, generic);
        extra(Material.Type.BULK, "EPS foam (packing)", 20.0, generic);
        // Solid filament densities so a solid printed part can be picked directly; use a print profile for real parts.
        for (Filament f : Filament.builtIns()) {
            extra(Material.Type.BULK, f.name + " (solid filament)", f.densityGcm3 * 1000.0, f.source);
        }
        extra(Material.Type.SURFACE, "Ripstop Nylon, 1.1 oz calendered", 0.0373, "1.1 oz/yd2 (Fruity Chutes canopy fabric)");
        extra(Material.Type.SURFACE, "Ripstop Nylon, 1.7 oz", 0.0576, "1.7 oz/yd2 (Top Flight standard canopy fabric)");
        extra(Material.Type.SURFACE, "Ripstop Nylon, 1.9 oz", 0.0644, "1.9 oz/yd2");
        extra(Material.Type.SURFACE, "Icarex Polyester", 0.038, generic);
        extra(Material.Type.SURFACE, "Silicone-Coated Nylon", 0.085, generic);
    }

    private MaterialLibrary() {
    }

    private static void extra(Material.Type type, String name, double density, String source) {
        EXTRA.get(type).add(Material.newMaterial(type, name, density, true));
        SOURCES.put(key(type, name), source);
    }

    private static String key(Material.Type t, String name) {
        return t.name() + "|" + name.toLowerCase(Locale.ROOT);
    }

    /** OpenRocket database first, then the extra stock, then custom materials. */
    public static synchronized List<Material> list(Material.Type type) {
        List<Material> out = new ArrayList<>();
        for (Material m : Databases.getDatabase(type)) out.add(m);
        out.addAll(EXTRA.get(type));
        out.addAll(CUSTOM.get(type));
        return out;
    }

    public static synchronized List<Material> custom(Material.Type type) {
        return List.copyOf(CUSTOM.get(type));
    }

    public static String sourceOf(Material m) {
        String s = SOURCES.get(key(m.getType(), m.getName()));
        if (s != null) return s;
        for (Material c : CUSTOM.get(m.getType())) if (c.getName().equals(m.getName())) return "User defined";
        return m.isUserDefined() ? "User defined" : "OpenRocket 24.12 material database";
    }

    public static synchronized Material find(Material.Type type, String name) {
        if (name == null) return null;
        for (Material m : list(type)) if (m.getName().equalsIgnoreCase(name)) return m;
        String n = name.toLowerCase(Locale.ROOT);
        for (Material m : list(type)) if (m.getName().toLowerCase(Locale.ROOT).startsWith(n)) return m;
        return null;
    }

    /** Adds (or replaces, by name) a custom material and saves the library file. */
    public static synchronized Material addCustom(Material.Type type, String name, double density) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Material name can't be blank.");
        if (!(density > 0)) throw new IllegalArgumentException("Density must be positive.");
        if (type != Material.Type.BULK && type != Material.Type.SURFACE && type != Material.Type.LINE) {
            throw new IllegalArgumentException("Unsupported material type: " + type);
        }
        Material mat = Material.newMaterial(type, name.trim(), density, true);
        CUSTOM.get(type).removeIf(m -> m.getName().equalsIgnoreCase(name.trim()));
        CUSTOM.get(type).add(mat);
        Library.get().save();
        return mat;
    }

    public static synchronized boolean removeCustom(Material.Type type, String name) {
        boolean removed = CUSTOM.get(type).removeIf(m -> m.getName().equalsIgnoreCase(name));
        if (removed) Library.get().save();
        return removed;
    }

    static synchronized void loadCustom(Material.Type type, String name, double density) {
        CUSTOM.get(type).removeIf(m -> m.getName().equalsIgnoreCase(name));
        CUSTOM.get(type).add(Material.newMaterial(type, name, density, true));
    }

    static synchronized List<Object> customJson() {
        List<Object> out = new ArrayList<>();
        for (Map.Entry<Material.Type, List<Material>> e : CUSTOM.entrySet()) {
            for (Material m : e.getValue()) {
                out.add(Json.map("type", e.getKey().name(), "name", m.getName(), "density", m.getDensity()));
            }
        }
        return out;
    }

    public static Map<String, Object> toJson(Material m) {
        return Json.map("type", m.getType().name(), "name", m.getName(), "density", m.getDensity(),
                "unit", unit(m.getType()), "source", sourceOf(m),
                "custom", CUSTOM.get(m.getType()).stream().anyMatch(c -> c.getName().equals(m.getName())));
    }

    public static String unit(Material.Type t) {
        return t == Material.Type.BULK ? "kg/m3" : t == Material.Type.SURFACE ? "kg/m2" : "kg/m";
    }
}
