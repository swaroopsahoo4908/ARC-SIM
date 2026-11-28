package com.arc.sim.cfd;

import com.arc.sim.RocketGeometryExtractor;

import java.util.ArrayList;
import java.util.List;

/** The rocket's outer mould line as r(x), plus the reference values the solvers share. */
public final class BodyProfile {

    public final double length;
    public final double maxRadius;
    public final double baseRadius;
    public final double refArea;
    public final List<Double> joints = new ArrayList<>();
    /** A thin shell open at x = 0 (a parachute canopy): the profile is its outer surface, with fluid inside. */
    public boolean hollow;
    private final double[] xs, rs;

    public BodyProfile(double[] xs, double[] rs) {
        this.xs = xs;
        this.rs = rs;
        this.length = xs[xs.length - 1];
        double mx = 0;
        for (double r : rs) mx = Math.max(mx, r);
        this.maxRadius = mx;
        this.baseRadius = rs[rs.length - 1];
        this.refArea = Math.PI * mx * mx;
    }

    public static BodyProfile of(RocketGeometryExtractor.Geometry g) {
        List<Double> x = new ArrayList<>(), r = new ArrayList<>();
        List<Double> joints = new ArrayList<>();
        for (RocketGeometryExtractor.BodyShape b : g.bodies) {
            int n = b.profileR.length - 1;
            for (int k = 0; k <= n; k++) {
                double xx = b.xStart + b.length * k / n;
                if (!x.isEmpty() && xx <= x.get(x.size() - 1) + 1e-9) {
                    // Keep the larger radius at a joint so a shoulder never dips.
                    r.set(r.size() - 1, Math.max(r.get(r.size() - 1), b.profileR[k]));
                    continue;
                }
                x.add(xx);
                r.add(b.profileR[k]);
            }
            joints.add(b.xStart);
        }
        double[] xa = x.stream().mapToDouble(Double::doubleValue).toArray();
        double[] ra = r.stream().mapToDouble(Double::doubleValue).toArray();
        BodyProfile p = new BodyProfile(xa, ra);
        for (double j : joints) if (j > 1e-6 && j < p.length - 1e-6) p.joints.add(j);
        return p;
    }

    public double radius(double x) {
        if (x <= xs[0]) return rs[0];
        if (x >= length) return rs[rs.length - 1];
        int lo = 0, hi = xs.length - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (xs[mid] <= x) lo = mid; else hi = mid;
        }
        double t = (x - xs[lo]) / Math.max(xs[hi] - xs[lo], 1e-15);
        return rs[lo] + t * (rs[hi] - rs[lo]);
    }

    public double slope(double x) {
        double h = Math.max(1e-5, length * 1e-4);
        return (radius(Math.min(length, x + h)) - radius(Math.max(0, x - h))) / (Math.min(length, x + h) - Math.max(0, x - h));
    }

    /** Wetted area of the body of revolution (side only, no base). */
    public double wettedArea() {
        double a = 0;
        int n = 2000;
        for (int k = 0; k < n; k++) {
            double x0 = length * k / n, x1 = length * (k + 1) / n;
            double r0 = radius(x0), r1 = radius(x1);
            a += Math.PI * (r0 + r1) * Math.hypot(x1 - x0, r1 - r0);
        }
        return a;
    }

    public double[] xs() {
        return xs.clone();
    }

    public double[] rs() {
        return rs.clone();
    }
}
