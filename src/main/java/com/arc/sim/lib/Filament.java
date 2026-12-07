package com.arc.sim.lib;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A printing filament: its solid density from the manufacturer's data sheet (ISO 1183) and, for foaming filaments,
 * the factor by which the printed plastic is lighter than the solid.
 *
 * <p>Built-in densities are copied from Bambu Lab technical data sheets. PLA Aero's foam factor is not a data-sheet
 * number: it comes from weighing the same ARC V2 parts in both materials (180.6 g Aero against 306 g Basic), which
 * gives 0.605 once the different solid densities (1.21 and 1.24 g/cm3) are taken out.
 */
public final class Filament {

    public final String id;
    public final String name;
    /** Solid filament density, g/cm3. */
    public final double densityGcm3;
    /** Printed density / solid density for foaming filaments; 1 for everything else. */
    public final double foamFactor;
    public final String source;
    public final boolean builtIn;

    public Filament(String id, String name, double densityGcm3, double foamFactor, String source, boolean builtIn) {
        if (densityGcm3 <= 0) throw new IllegalArgumentException("Filament density must be positive.");
        if (foamFactor <= 0 || foamFactor > 1) throw new IllegalArgumentException("Foam factor must be in (0, 1].");
        this.id = id;
        this.name = name;
        this.densityGcm3 = densityGcm3;
        this.foamFactor = foamFactor;
        this.source = source == null ? "" : source;
        this.builtIn = builtIn;
    }

    /** Density of the deposited plastic itself, before any infill or air gaps, g/cm3. */
    public double printedSolidGcm3() {
        return densityGcm3 * foamFactor;
    }

    private static final String BAMBU = "Bambu Lab technical data sheet, ISO 1183";

    static List<Filament> builtIns() {
        List<Filament> l = new ArrayList<>();
        l.add(new Filament("pla-basic", "Bambu PLA Basic", 1.24, 1.0, BAMBU + " (V3.0)", true));
        l.add(new Filament("pla-matte", "Bambu PLA Matte", 1.31, 1.0, BAMBU + " (V3.0)", true));
        l.add(new Filament("pla-glow", "Bambu PLA Glow", 1.26, 1.0, BAMBU + " (V1.0)", true));
        l.add(new Filament("pla-cf", "Bambu PLA-CF", 1.22, 1.0, BAMBU + " (V2.0)", true));
        l.add(new Filament("pla-aero", "Bambu PLA Aero (foamed)", 1.21, 0.605,
                "Filament 1.21 g/cm3 (TDS V4.0); foam factor from ARC V2 weigh-ins, 180.6 g Aero vs 306 g Basic", true));
        l.add(new Filament("petg-basic", "Bambu PETG Basic", 1.25, 1.0, BAMBU + " (V3.0)", true));
        l.add(new Filament("petg-hf", "Bambu PETG HF", 1.28, 1.0, BAMBU + " (V1.0)", true));
        l.add(new Filament("abs", "Bambu ABS", 1.05, 1.0, BAMBU + " (V3.0)", true));
        l.add(new Filament("asa", "Bambu ASA", 1.05, 1.0, BAMBU + " (V3.0)", true));
        l.add(new Filament("tpu-95a-hf", "Bambu TPU 95A HF", 1.22, 1.0, BAMBU + " (V1.0)", true));
        l.add(new Filament("tpu-ams", "Bambu TPU for AMS", 1.26, 1.0, BAMBU + " (V1.0)", true));
        l.add(new Filament("support-pla-petg", "Bambu Support for PLA/PETG", 1.28, 1.0, BAMBU + " (V1.0)", true));
        return l;
    }

    public Map<String, Object> toJson() {
        return Json.map("id", id, "name", name, "densityGcm3", densityGcm3, "foamFactor", foamFactor,
                "source", source, "builtIn", builtIn);
    }

    public static Filament fromJson(Map<String, Object> m) {
        return new Filament(Json.str(m, "id", "custom-" + System.nanoTime()), Json.str(m, "name", "Custom filament"),
                Json.num(m, "densityGcm3", 1.24), Json.num(m, "foamFactor", 1.0), Json.str(m, "source", "User defined"),
                false);
    }

    @Override
    public String toString() {
        return name + " (" + densityGcm3 + " g/cm³" + (foamFactor < 1 ? ", foam x" + foamFactor : "") + ")";
    }
}
