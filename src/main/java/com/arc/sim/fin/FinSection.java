package com.arc.sim.fin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Cross-section of a control fin: a closed polygon in chord units, counter-clockwise from the trailing edge along
 * the upper surface to the leading edge and back along the lower surface. x runs from 0 (leading edge) to 1
 * (trailing edge); the hinge sits on the chord line at {@code hinge}.
 */
public final class FinSection {

    public enum Kind {
        FLAT_PLATE("Flat plate"), DOUBLE_WEDGE("Double wedge"), NACA00("NACA 00xx");

        public final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    public final Kind kind;
    /** Thickness over chord. */
    public final double thickness;
    /** Hinge position over chord. */
    public final double hinge;
    public final String name;

    public FinSection(Kind kind, double thickness, double hinge) {
        this.kind = kind;
        this.thickness = thickness;
        this.hinge = hinge;
        switch (kind) {
            case FLAT_PLATE: name = String.format(Locale.ROOT, "Flat plate %.1f%%", thickness * 100); break;
            case DOUBLE_WEDGE: name = String.format(Locale.ROOT, "Double wedge %.0f%%", thickness * 100); break;
            default: name = String.format(Locale.ROOT, "NACA 00%02d", Math.round(thickness * 100)); break;
        }
    }

    /** The four sections of the GTR70E WYVERN fin study, for a chord in metres. */
    public static List<FinSection> wyvernSet(double chord, double hinge) {
        List<FinSection> l = new ArrayList<>();
        l.add(new FinSection(Kind.FLAT_PLATE, 0.0024 / chord, hinge));
        l.add(new FinSection(Kind.DOUBLE_WEDGE, 0.06, hinge));
        l.add(new FinSection(Kind.NACA00, 0.06, hinge));
        l.add(new FinSection(Kind.NACA00, 0.12, hinge));
        return l;
    }

    /** Half-thickness at x (chord units). */
    public double halfThickness(double x) {
        x = Math.max(0, Math.min(1, x));
        switch (kind) {
            case FLAT_PLATE:
                return 0.5 * thickness;
            case DOUBLE_WEDGE:
                return thickness * (x <= 0.5 ? x : 1 - x);
            default: {
                // NACA 4-digit thickness with the closed-trailing-edge coefficient (-0.1036).
                double t = thickness;
                return 5 * t * (0.2969 * Math.sqrt(x) - 0.1260 * x - 0.3516 * x * x + 0.2843 * x * x * x - 0.1036 * x * x * x * x);
            }
        }
    }

    /** True when the section has corners that need extra points (flat plate edges, wedge apexes). */
    boolean sharpEdges() {
        return kind != Kind.NACA00;
    }

    /**
     * Closed outline with n points, counter-clockwise starting at the trailing edge (the middle of the trailing-edge
     * face for the plate) going over the upper surface. Points are spaced evenly in a weighted arc length that packs
     * them towards the leading edge, the trailing edge and every corner. Chord units; the first point is not
     * repeated at the end.
     */
    public double[][] outline(int n) {
        List<double[]> dense = new ArrayList<>();
        List<double[]> features = new ArrayList<>();      // points that attract clustering: {x, y, strength}
        int m = 4000;
        if (kind == Kind.FLAT_PLATE) {
            double h = 0.5 * thickness, r = 0.03 * thickness;
            double[][] path = {{1, 0}, {1, h - r}, {1 - r, h}, {r, h}, {0, h - r}, {0, -h + r}, {r, -h}, {1 - r, -h}, {1, -h + r}};
            for (int k = 0; k < path.length; k++) {
                double[] a = path[k], b = path[(k + 1) % path.length];
                int seg = Math.max(4, (int) Math.round(m * Math.hypot(b[0] - a[0], b[1] - a[1]) / 2.2));
                for (int q = 0; q < seg; q++) {
                    double t = (double) q / seg;
                    dense.add(new double[]{a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])});
                }
            }
            for (double[] c : new double[][]{{1, h}, {0, h}, {0, -h}, {1, -h}}) features.add(new double[]{c[0], c[1], 4});
        } else {
            for (int q = 0; q < m; q++) {
                double s = (double) q / m;              // 0..0.5 upper TE->LE, 0.5..1 lower LE->TE
                double x = s < 0.5 ? 0.5 * (1 + Math.cos(2 * Math.PI * s)) : 0.5 * (1 - Math.cos(2 * Math.PI * (s - 0.5)));
                dense.add(new double[]{x, (s < 0.5 ? 1 : -1) * halfThickness(x)});
            }
            features.add(new double[]{0, 0, kind == Kind.NACA00 ? 6 : 4});
            if (kind == Kind.DOUBLE_WEDGE) {
                features.add(new double[]{0.5, halfThickness(0.5), 4});
                features.add(new double[]{0.5, -halfThickness(0.5), 4});
            }
        }
        features.add(new double[]{1, 0, 8});
        int md = dense.size();
        double[] cum = new double[md + 1];
        double[] arc = new double[md + 1];
        for (int k = 1; k <= md; k++) {
            double[] a = dense.get(k - 1), b = dense.get(k % md);
            arc[k] = arc[k - 1] + Math.hypot(b[0] - a[0], b[1] - a[1]);
        }
        for (int k = 1; k <= md; k++) {
            double[] a = dense.get(k - 1), b = dense.get(k % md);
            double mx = 0.5 * (a[0] + b[0]), my = 0.5 * (a[1] + b[1]);
            double w = 1;
            for (double[] f : features) w += f[2] * Math.exp(-Math.hypot(mx - f[0], my - f[1]) / 0.03);
            cum[k] = cum[k - 1] + w * (arc[k] - arc[k - 1]);
        }
        double[][] out = new double[n][];
        int seg = 0;
        for (int k = 0; k < n; k++) {
            double target = cum[md] * k / n;
            while (seg < md - 1 && cum[seg + 1] < target) seg++;
            double f = (target - cum[seg]) / Math.max(cum[seg + 1] - cum[seg], 1e-300);
            double[] a = dense.get(seg), b = dense.get((seg + 1) % md);
            out[k] = new double[]{a[0] + f * (b[0] - a[0]), a[1] + f * (b[1] - a[1])};
        }
        // Keep corners and sharp apexes exactly on a point.
        for (double[] f : features) {
            if (kind == Kind.NACA00 && f[0] == 0) continue;
            if (kind == Kind.FLAT_PLATE && f[1] != 0) continue;   // plate corners are rounded, not snapped
            int best = 0;
            for (int k = 1; k < n; k++) {
                if (Math.hypot(out[k][0] - f[0], out[k][1] - f[1]) < Math.hypot(out[best][0] - f[0], out[best][1] - f[1])) best = k;
            }
            out[best][0] = f[0];
            out[best][1] = f[1];
        }
        return out;
    }
}
