package com.arc.sim;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The filament the ARC V2.1 airframe is printed in. The mass is the estimated total of the printed parts (nose, upper,
 * mid, lower, motor mount, retainer cap, four fins) from the sliced CAD; per-part values are in
 * {@code /cad/arc_v2_parts.json}.
 *
 * <p>The slicer model (0.20 mm Standard, 2 walls, 5/3 solid layers, 15% infill) reproduces the weighed V2 prints:
 * PLA Basic 306 g at 1.2406 g per cm3 of extruded volume (Bambu TDS: 1.24), PLA Aero 180.6 g at 0.7322 g/cm3 (inside
 * the 0.55 to 1.05 g/cm3 print-density range Bambu lists for Aero, TDS V4.0). V2.1: 248.53 cm3 extruded.
 */
public enum PrintMaterial {
    BASIC("basic", "PLA Basic", 308.34),
    AERO("aero", "PLA Aero", 181.97);

    public static final String CONFIG_KEY = "print.material";
    private static volatile PrintMaterial current;
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    public final String id;
    public final String label;
    public final double printedMassG;

    PrintMaterial(String id, String label, double printedMassG) {
        this.id = id;
        this.label = label;
        this.printedMassG = printedMassG;
    }

    public String templateResource() {
        return this == AERO ? "/cad/ARC_V2_template_aero.ork" : "/cad/ARC_V2_template.ork";
    }

    public String templateFileName() {
        return this == AERO ? "ARC_V2_template_aero.ork" : "ARC_V2_template.ork";
    }

    @Override
    public String toString() {
        return label + " (" + printedMassG + " g)";
    }

    public static PrintMaterial fromId(String id) {
        for (PrintMaterial m : values()) if (m.id.equalsIgnoreCase(id) || m.label.equalsIgnoreCase(id) || m.name().equalsIgnoreCase(id)) return m;
        return BASIC;
    }

    public static PrintMaterial current() {
        PrintMaterial m = current;
        if (m == null) {
            String stored;
            try {
                stored = AppConfig.get().getField(CONFIG_KEY, BASIC.id);
            } catch (Throwable t) {
                stored = BASIC.id;
            }
            m = fromId(stored);
            current = m;
        }
        return m;
    }

    public static void setCurrent(PrintMaterial m) {
        if (current == m) return;
        current = m;
        try {
            AppConfig cfg = AppConfig.get();
            cfg.setField(CONFIG_KEY, m.id);
            cfg.save();
        } catch (Throwable ignored) {
        }
        for (Runnable r : LISTENERS) r.run();
    }

    public static void addListener(Runnable r) {
        LISTENERS.add(r);
    }

    public static void removeListener(Runnable r) {
        LISTENERS.remove(r);
    }
}
