package com.arc.sim.cfd;

import com.arc.sim.RocketGeometryExtractor;

/**
 * A trapezoidal fin set and its section. Lengths in metres. The default section is the ARC V2 CAD fin: rounded
 * leading edge, constant thickness to 35% chord, then a straight taper to a 0.6 mm blunt trailing edge.
 */
public final class FinSpec implements Cloneable {
    public double rootChord, tipChord, sweep, span, thickness = 0.0024;
    public double teThickness = 0.0006, flatFraction = 0.35;
    public boolean roundedLeadingEdge = true;
    public int count = 4;
    public double rootLeadingEdgeX;   // from the nose tip
    public double bodyRadius;

    public static FinSpec of(RocketGeometryExtractor.FinShape f) {
        FinSpec s = new FinSpec();
        s.rootChord = f.rootChord;
        s.tipChord = f.tipChord;
        s.sweep = f.sweep;
        s.span = f.height;
        s.count = f.finCount;
        s.rootLeadingEdgeX = f.xStart;
        s.bodyRadius = f.parentRadius;
        return s;
    }

    public double area() {
        return 0.5 * (rootChord + tipChord) * span;
    }

    /** Mean aerodynamic chord of the trapezoid. */
    public double mac() {
        double lam = tipChord / rootChord;
        return 2.0 / 3.0 * rootChord * (1 + lam + lam * lam) / (1 + lam);
    }

    public double chordAt(double eta) {
        return rootChord + (tipChord - rootChord) * eta;
    }

    public double leadingEdgeAt(double eta) {
        return sweep * eta;
    }

    /** Section half-thickness at chord fraction xc for a chord c. */
    public double halfThickness(double xc, double c) {
        double h = 0.5 * thickness, hte = 0.5 * teThickness;
        double x = xc * c;
        if (roundedLeadingEdge && x < h) return Math.sqrt(Math.max(0, h * h - (h - x) * (h - x)));
        if (xc <= flatFraction) return h;
        double t = (xc - flatFraction) / (1 - flatFraction);
        return h + (hte - h) * t;
    }

    @Override
    public FinSpec clone() {
        try {
            return (FinSpec) super.clone();
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT, "%d fins, root %.1f mm, tip %.1f mm, sweep %.1f mm, span %.1f mm, t %.1f mm",
                count, rootChord * 1000, tipChord * 1000, sweep * 1000, span * 1000, thickness * 1000);
    }
}
