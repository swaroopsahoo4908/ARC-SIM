package com.arc.sim.lib;

import info.openrocket.core.material.Material;

import java.util.Locale;
import java.util.Map;

/**
 * How a part is printed, and what that does to its mass.
 *
 * <p>OpenRocket computes a shell's mass as (solid volume of the wall) x (density). A printed wall is not solid: it
 * has solid skins on both faces (perimeters, plus top and bottom layers on flat parts) and sparse infill between
 * them. For a wall of thickness t this profile gives the solid fraction
 *
 * <pre>
 *   f(t) = 1                                   if t &lt;= 2 s
 *   f(t) = (2 s + i (t - 2 s)) / t              otherwise
 * </pre>
 *
 * where s is the solid skin on each face and i the infill fraction. The density handed to OpenRocket is
 * filament density x foam factor x f(t) x calibration.
 *
 * <p>Default skin: {@code walls x lineWidth x 1.112}. The 1.112 comes from the ARC V2 weigh-ins: with two 0.42 mm
 * walls and 15 % infill, the V2 fins (2.66 mm effective thickness) came out at 0.747 of solid, which needs a skin of
 * 0.934 mm per face (two perimeters plus the top/bottom layers that a flat fin also gets). The airframe walls
 * (0.84 to 1.26 mm) are thinner than two skins, so they print solid, which matches the 0.98 to 0.995 extruded/solid
 * ratios measured on those parts.
 */
public final class PrintProfile {

    public static final double SKIN_CALIBRATION = 1.112;

    public final String id;
    public final String name;
    public final Filament filament;
    public final int walls;
    public final double lineWidthMm;
    /** Sparse infill, 0..1. */
    public final double infill;
    /** Solid skin per face in mm; NaN means walls x lineWidth x {@link #SKIN_CALIBRATION}. */
    public final double skinPerFaceMm;
    /** Multiplies the final density; use it to match a weighed print. */
    public final double calibration;

    public PrintProfile(String id, String name, Filament filament, int walls, double lineWidthMm, double infill,
                        double skinPerFaceMm, double calibration) {
        if (filament == null) throw new IllegalArgumentException("Filament is required.");
        if (walls < 1) throw new IllegalArgumentException("At least one wall is required.");
        if (lineWidthMm <= 0) throw new IllegalArgumentException("Line width must be positive.");
        if (infill < 0 || infill > 1) throw new IllegalArgumentException("Infill must be between 0 and 100 %.");
        if (calibration <= 0) throw new IllegalArgumentException("Calibration must be positive.");
        this.id = id;
        this.name = name;
        this.filament = filament;
        this.walls = walls;
        this.lineWidthMm = lineWidthMm;
        this.infill = infill;
        this.skinPerFaceMm = skinPerFaceMm;
        this.calibration = calibration;
    }

    public static PrintProfile of(Filament f, int walls, double lineWidthMm, double infill) {
        String id = String.format(Locale.ROOT, "%s-%dw-%.0fpct", f.id, walls, infill * 100);
        String name = String.format(Locale.ROOT, "%s, %d walls, %.0f%% infill", f.name, walls, infill * 100);
        return new PrintProfile(id, name, f, walls, lineWidthMm, infill, Double.NaN, 1.0);
    }

    public double skinMm() {
        return Double.isNaN(skinPerFaceMm) ? walls * lineWidthMm * SKIN_CALIBRATION : skinPerFaceMm;
    }

    /** Fraction of a wall of thickness {@code tMm} that is plastic. */
    public double solidFraction(double tMm) {
        if (!(tMm > 0)) return 1.0;
        double skins = 2 * skinMm();
        if (tMm <= skins) return 1.0;
        return (skins + infill * (tMm - skins)) / tMm;
    }

    /** Density OpenRocket should use for a wall of this thickness, kg/m3. */
    public double effectiveDensityKgM3(double thicknessM) {
        return filament.printedSolidGcm3() * 1000.0 * solidFraction(thicknessM * 1000.0) * calibration;
    }

    /** An OpenRocket bulk material carrying the effective density, named so the print settings are visible in the file. */
    public Material materialFor(double thicknessM) {
        double rho = effectiveDensityKgM3(thicknessM);
        String label = String.format(Locale.ROOT, "%s, %dw %.0f%% @ %.2f mm (%.0f kg/m3)",
                filament.name, walls, infill * 100, thicknessM * 1000, rho);
        return Material.newMaterial(Material.Type.BULK, label, rho, true);
    }

    public Map<String, Object> toJson() {
        return Json.map("id", id, "name", name, "filament", filament.id, "walls", walls, "lineWidthMm", lineWidthMm,
                "infill", infill, "skinPerFaceMm", Double.isNaN(skinPerFaceMm) ? null : skinPerFaceMm,
                "skinMm", skinMm(), "calibration", calibration);
    }

    public static PrintProfile fromJson(Map<String, Object> mm, java.util.function.Function<String, Filament> filaments) {
        Filament f = filaments.apply(Json.str(mm, "filament", "pla-basic"));
        if (f == null) f = filaments.apply("pla-basic");
        return new PrintProfile(Json.str(mm, "id", "profile-" + System.nanoTime()), Json.str(mm, "name", "Custom profile"),
                f, (int) Json.num(mm, "walls", 2), Json.num(mm, "lineWidthMm", 0.42), Json.num(mm, "infill", 0.15),
                Json.num(mm, "skinPerFaceMm", Double.NaN), Json.num(mm, "calibration", 1.0));
    }

    @Override
    public String toString() {
        return name;
    }
}
