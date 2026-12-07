package com.arc.sim.lib;

import info.openrocket.core.database.Databases;
import info.openrocket.core.material.Material;
import info.openrocket.core.rocketcomponent.ShockCord;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Shock cord stock by linear density. The library holds every line material in OpenRocket's own database, plus
 * products whose published weight per length lets the density be worked out directly.
 */
public final class ShockCordSpec {

    public final String id;
    public final String name;
    public final double linearDensityKgM;
    public final double ratedLb;
    public final String source;
    public final boolean builtIn;

    public ShockCordSpec(String id, String name, double linearDensityKgM, double ratedLb, String source, boolean builtIn) {
        if (linearDensityKgM <= 0) throw new IllegalArgumentException("Linear density must be positive.");
        this.id = id;
        this.name = name;
        this.linearDensityKgM = linearDensityKgM;
        this.ratedLb = ratedLb;
        this.source = source == null ? "" : source;
        this.builtIn = builtIn;
    }

    public Material toMaterial() {
        Material existing = MaterialLibrary.find(Material.Type.LINE, name);
        if (existing != null && Math.abs(existing.getDensity() - linearDensityKgM) < 1e-9) return existing;
        return Material.newMaterial(Material.Type.LINE, name, linearDensityKgM, true);
    }

    public void applyTo(ShockCord cord, double lengthM) {
        cord.setMaterial(toMaterial());
        if (lengthM > 0) cord.setCordLength(lengthM);
        cord.setName("Shock cord: " + name);
    }

    public Map<String, Object> toJson() {
        return Json.map("id", id, "name", name, "linearDensityKgM", linearDensityKgM, "gramsPerMetre", linearDensityKgM * 1000,
                "ratedLb", Double.isNaN(ratedLb) ? null : ratedLb, "source", source, "builtIn", builtIn);
    }

    public static ShockCordSpec fromJson(Map<String, Object> m) {
        return new ShockCordSpec(Json.str(m, "id", "cord-" + System.nanoTime()), Json.str(m, "name", "Custom cord"),
                Json.num(m, "linearDensityKgM", 0.005), Json.num(m, "ratedLb", Double.NaN), Json.str(m, "source", "User defined"), false);
    }

    private static final double OZ = 0.028349523125;
    private static final double FT = 0.3048;

    static List<ShockCordSpec> builtIns() {
        List<ShockCordSpec> l = new ArrayList<>();
        l.add(new ShockCordSpec("rocketman-tn-5-8", "Rocketman 5/8 in tubular nylon (3,200 lb)", 1.23 * OZ / (5 * FT), 3200,
                "the-rocketman.com: 5 ft weighs 1.23 oz", true));
        l.add(new ShockCordSpec("rocketman-tn-1-25", "Rocketman 1.25 in tubular nylon webbing (4,400 lb)", 3.5 * OZ / (5 * FT), 4400,
                "the-rocketman.com: 5 ft weighs 3.5 oz", true));
        int i = 0;
        for (Material m : Databases.LINE_MATERIAL) {
            if (m.isUserDefined()) continue;
            l.add(new ShockCordSpec("or-line-" + (i++), m.getName(), m.getDensity(), Double.NaN,
                    "OpenRocket 24.12 line-material database", true));
        }
        return l;
    }

    @Override
    public String toString() {
        return String.format("%s (%.2f g/m)", name, linearDensityKgM * 1000);
    }
}
