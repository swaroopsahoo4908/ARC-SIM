package com.arc.sim.fin;

import java.util.Locale;

/**
 * The WYVERN control fin in 3D: a right-triangular planform on a wall, root chord c_r at the wall (z = 0), leading
 * edge swept straight to the tip at height H, trailing edge perpendicular to the wall. The fin turns about a hinge
 * axis perpendicular to the wall, a fraction h of the root chord behind the root leading edge.
 *
 * <p>Body axes, metres: x along the root chord with the hinge at x = 0, y normal to the fin, z out from the wall.
 * The section ({@link FinSection}) applies to the local chord at every height, except the flat plate, which keeps
 * its absolute thickness. The tip is cut where the local chord falls to {@link #tipChord}, so the mesh never has to
 * resolve a zero-chord point: 1.5 mm for a 60 mm root, 2.5% of the height. A slender fin's lift scales with its
 * span, so the cut costs about 4% of the potential-flow slope; the vortex-lattice reference uses the same cut.
 */
public final class FinPlanform {

    public final FinSection.Kind kind;
    /** Thickness over chord for wedge and NACA sections; absolute thickness (m) for the flat plate. */
    public final double thickness;
    public final double rootChord, height, hinge, tipChord;
    private final FinSection unit;

    public FinPlanform(FinSection.Kind kind, double thickness, double rootChord, double height, double hinge) {
        this.kind = kind;
        this.thickness = thickness;
        this.rootChord = rootChord;
        this.height = height;
        this.hinge = hinge;
        this.tipChord = Math.max(0.0015, 0.025 * rootChord);
        this.unit = kind == FinSection.Kind.FLAT_PLATE ? null : new FinSection(kind, thickness, 0.5);
    }

    /** Height of the cut tip, m. */
    public double zTip() {
        return height * (1 - tipChord / rootChord);
    }

    public double chordAt(double z) {
        return rootChord * (1 - z / height);
    }

    public double xLe(double z) {
        return -hinge * rootChord + rootChord * z / height;
    }

    public double xTe() {
        return (1 - hinge) * rootChord;
    }

    /** True planform area (cut tip), m^2. */
    public double area() {
        double zt = zTip();
        return 0.5 * (rootChord + chordAt(zt)) * zt;
    }

    /** Mean aerodynamic chord of the full triangle (2/3 c_r), the reference length for the hinge moment. */
    public double mac() {
        return 2.0 / 3.0 * rootChord;
    }

    /** Half-thickness of the fin at (x, z), m; 0 outside the planform. */
    public double halfThickness(double x, double z) {
        if (z < 0 || z > zTip()) return 0;
        double le = xLe(z), c = chordAt(z);
        double u = (x - le) / c;
        if (u < 0 || u > 1) return 0;
        if (kind == FinSection.Kind.FLAT_PLATE) return 0.5 * thickness;
        return unit.halfThickness(u) * c;
    }

    /** Section with the local chord's proportions (for 2D references). */
    public FinSection rootSection() {
        double t = kind == FinSection.Kind.FLAT_PLATE ? thickness / rootChord : thickness;
        return new FinSection(kind, t, hinge);
    }

    public String sectionName() {
        return kind == FinSection.Kind.FLAT_PLATE ? String.format(Locale.ROOT, "%.1f mm flat plate", thickness * 1000)
                : rootSection().name;
    }

    public String describe() {
        return String.format(Locale.ROOT, "%s, right-triangular fin, root %.0f mm, H = %.0f mm, hinge %.0f%% of the root",
                sectionName(), rootChord * 1000, height * 1000, hinge * 100);
    }
}
