package com.arc.sim.fin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleUnaryOperator;

/**
 * 3D fin runs on {@link FinSolver3D}: static deflection sweeps and commanded motions of the whole fin about its
 * hinge axis, with the vortex-lattice method as the linear reference. Motions reuse the 2D command laws
 * ({@link AerofoilStudy#law}).
 */
public final class FinStudy3D {

    public static final class Config {
        public FinSection.Kind kind = FinSection.Kind.DOUBLE_WEDGE;
        public double thickness = 0.06, plateThicknessMm = 2.4;
        public double rootChordMm = 60, heightMm = 40, hinge = 0.45;
        public double velocity = 11, nu = 1.5e-5, rho = 1.204;
        public boolean turbulent, transition;
        public double tu = 1.5;
        public boolean baseNoSlip;
        public int density = 1;
        public double sweepMaxDeg = 15, sweepStepDeg = 2.5, settleChords = 12, averageChords = 4, unsteadyChords = 6;
        public double fitRangeDeg = 10;
        public AerofoilStudy.Motion motion = AerofoilStudy.Motion.SINE;
        public double meanDeg = 0, amplitudeDeg = 5, frequency = 10, slewDegS = 600, holdS = 0.05, startChords = 6;
        public int cycles = 2;

        public FinPlanform planform() {
            double t = kind == FinSection.Kind.FLAT_PLATE ? plateThicknessMm / 1000 : thickness;
            return new FinPlanform(kind, t, rootChordMm / 1000, heightMm / 1000, hinge);
        }

        public double reynolds() {
            return velocity * rootChordMm / 1000 / nu;
        }

        public double convective() {
            return rootChordMm / 1000 / velocity;
        }

        public FinMesh3D.Spec spec() {
            FinMesh3D.Spec s = FinMesh3D.Spec.preset(density, turbulent);
            s.baseNoSlip = baseNoSlip;
            return s;
        }

        public String flowName() {
            return !turbulent ? "laminar" : transition ? String.format(Locale.ROOT, "SA-BCM, Tu %.2f%%", tu) : "SA";
        }

        public String describe() {
            return String.format(Locale.ROOT, "%s, V = %.1f m/s, Re = %.0f on the root chord, %s, %s base", planform().describe(),
                    velocity, reynolds(), !turbulent ? "laminar (no turbulence model)" : transition
                            ? String.format(Locale.ROOT, "transitional (SA-BCM, Tu %.2f%%)", tu) : "turbulent (Spalart-Allmaras)",
                    baseNoSlip ? "no-slip" : "reflection-plane");
        }

        /** Rough memory need in MB (about 75 doubles a cell for the mesh and the solver). */
        public double memoryMb() {
            return spec().cells() * 75.0 * 8 / 1e6;
        }
    }

    public static final class StaticPoint {
        public double deltaDeg, cn, ca, cl, cd, ch, zcp, xcp, cnRms;
        public boolean unsteady;
        public double[] stripZ, stripLoad;
    }

    public static final class StaticResult {
        public Config cfg;
        public final List<StaticPoint> points = new ArrayList<>();
        public double cnDelta, chDelta, fitR2;
        public VortexLattice.Result vlm;
        public FinSolver3D solver;
        public final List<float[]> snapshots = new ArrayList<>();
        public long wallMs;
    }

    public static final class DynamicResult {
        public Config cfg;
        public final List<FinSolver3D.Sample> samples = new ArrayList<>();
        public double[] refCn, refCh;
        public double cnAmplitude, cnPhaseDeg, refAmplitude, refPhaseDeg, chAmplitude, riseTime, overshoot;
        public VortexLattice.Result vlm;
        public FinSolver3D solver;
        public final List<float[]> snapshots = new ArrayList<>();
        public long wallMs;
    }

    private FinStudy3D() {
    }

    static FinSolver3D.Settings settings(Config cfg, boolean timeAccurate) {
        FinSolver3D.Settings s = new FinSolver3D.Settings();
        s.velocity = cfg.velocity;
        s.nu = cfg.nu;
        s.turbulent = cfg.turbulent;
        s.transition = cfg.turbulent && cfg.transition;
        s.tu = cfg.tu;
        s.relaxP = 0.3;
        if (timeAccurate) {
            s.outerIterations = 10;
            s.continuityTol = 1e-6;
        } else {
            s.outerIterations = 4;
            s.continuityTol = 1e-4;
        }
        return s;
    }

    private static double ramp(double x) {
        if (x <= 0) return 0;
        if (x >= 1) return 1;
        return 0.5 - 0.5 * Math.cos(Math.PI * x);
    }

    public static StaticResult staticSweep(Config cfg, AerofoilStudy.Listener l) {
        long t0 = System.currentTimeMillis();
        StaticResult r = new StaticResult();
        r.cfg = cfg;
        FinPlanform fin = cfg.planform();
        r.vlm = VortexLattice.solve(fin, 12, 40);
        FinMesh3D mesh = new FinMesh3D(fin, cfg.spec());
        FinSolver3D sol = new FinSolver3D(mesh, settings(cfg, false), 0);
        List<Double> angles = new ArrayList<>();
        for (double d = 0; d <= cfg.sweepMaxDeg + 1e-9; d += cfg.sweepStepDeg) angles.add(d);
        double T = cfg.convective(), dt = 0.25 * T;
        int settle = (int) Math.ceil(cfg.settleChords / 0.25), avg = (int) Math.ceil(cfg.averageChords / 0.25);
        int rampSteps = 6;
        int total = 0;
        for (int k = 0; k < angles.size(); k++) total += (k == 0 ? settle : rampSteps + settle * 2 / 3) + avg;
        int done = 0;
        double prev = 0;
        for (int k = 0; k < angles.size(); k++) {
            double target = Math.toRadians(angles.get(k)), from = Math.toRadians(prev);
            double tStart = sol.time(), rampT = k == 0 ? 0 : rampSteps * dt;
            DoubleUnaryOperator law = t -> from + (target - from) * (rampT == 0 ? 1 : ramp((t - tStart) / rampT));
            int n = k == 0 ? settle : rampSteps + settle * 2 / 3;
            double deg = angles.get(k);
            for (int s = 0; s < n; s++) {
                FinSolver3D.Sample q = sol.step(dt, law);
                done++;
                if (!ok(l, (double) done / total, String.format(Locale.ROOT, "3D: delta %.1f deg, settling, CN %.3f",
                        deg, q.cn))) return null;
            }
            double[] acc = new double[9];
            if (!average(sol, law, dt, avg, acc, l, done, total, deg, "averaging")) return null;
            done += avg;
            double mean = acc[0] / acc[8], rms = Math.sqrt(Math.max(0, acc[5] / acc[8] - mean * mean));
            boolean unsteady = rms > 0.03 * Math.abs(mean) + 0.005;
            if (unsteady) {
                FinSolver3D.Settings st = sol.s;
                int o = st.outerIterations;
                double tol = st.continuityTol;
                st.outerIterations = 10;
                st.continuityTol = 1e-6;
                java.util.Arrays.fill(acc, 0);
                int nU = (int) Math.ceil(cfg.unsteadyChords / 0.1);
                if (!average(sol, law, 0.1 * T, nU, acc, l, done, total, deg, "shedding, time-resolved average"))
                    return null;
                st.outerIterations = o;
                st.continuityTol = tol;
            }
            StaticPoint p = new StaticPoint();
            double nn = acc[8];
            p.deltaDeg = deg;
            p.cn = acc[0] / nn; p.ca = acc[1] / nn; p.cl = acc[2] / nn; p.cd = acc[3] / nn; p.ch = acc[4] / nn;
            p.zcp = acc[6] / nn; p.xcp = acc[7] / nn;
            p.cnRms = Math.sqrt(Math.max(0, acc[5] / nn - p.cn * p.cn));
            p.unsteady = unsteady;
            p.stripZ = sol.stripZ.clone();
            p.stripLoad = sol.stripFy.clone();
            r.points.add(p);
            r.snapshots.add(snapshot(sol, sol.forces()));
            prev = deg;
        }
        List<StaticPoint> neg = new ArrayList<>();
        for (StaticPoint p : r.points) {
            if (p.deltaDeg <= 0) continue;
            StaticPoint m = new StaticPoint();
            m.deltaDeg = -p.deltaDeg; m.cn = -p.cn; m.ca = p.ca; m.cl = -p.cl; m.cd = p.cd; m.ch = -p.ch;
            m.zcp = p.zcp; m.xcp = p.xcp; m.cnRms = p.cnRms; m.unsteady = p.unsteady;
            neg.add(0, m);
        }
        r.points.addAll(0, neg);
        double sxy = 0, sxx = 0, syy = 0, hxy = 0;
        for (StaticPoint p : r.points) {
            if (Math.abs(p.deltaDeg) > cfg.fitRangeDeg + 1e-9) continue;
            double x = Math.toRadians(p.deltaDeg);
            sxy += x * p.cn; sxx += x * x; syy += p.cn * p.cn; hxy += x * p.ch;
        }
        r.cnDelta = sxx > 0 ? sxy / sxx : Double.NaN;
        r.chDelta = sxx > 0 ? hxy / sxx : Double.NaN;
        r.fitR2 = syy > 0 ? 1 - (syy - 2 * r.cnDelta * sxy + r.cnDelta * r.cnDelta * sxx) / syy : 1;
        r.solver = sol;
        r.wallMs = System.currentTimeMillis() - t0;
        return r;
    }

    private static boolean ok(AerofoilStudy.Listener l, double f, String s) {
        return l == null || l.progress(Math.min(0.999, f), s);
    }

    private static boolean average(FinSolver3D sol, DoubleUnaryOperator law, double dt, int n, double[] acc,
                                   AerofoilStudy.Listener l, int done, int total, double deg, String what) {
        for (int s = 0; s < n; s++) {
            FinSolver3D.Sample q = sol.step(dt, law);
            acc[0] += q.cn; acc[1] += q.ca; acc[2] += q.cl; acc[3] += q.cd; acc[4] += q.ch; acc[5] += q.cn * q.cn;
            acc[6] += Double.isFinite(q.zcp) ? q.zcp : 0;
            acc[7] += Double.isFinite(q.xcp) ? q.xcp : 0;
            acc[8]++;
            if (!ok(l, (double) (done + Math.min(s, n)) / total, String.format(Locale.ROOT, "3D: delta %.1f deg, %s, CN %.3f",
                    deg, what, q.cn))) return false;
        }
        return true;
    }

    public static DynamicResult dynamic(Config cfg, AerofoilStudy.Listener l) {
        long t0w = System.currentTimeMillis();
        DynamicResult r = new DynamicResult();
        r.cfg = cfg;
        FinPlanform fin = cfg.planform();
        r.vlm = VortexLattice.solve(fin, 12, 40);
        FinMesh3D mesh = new FinMesh3D(fin, cfg.spec());
        double mean = Math.toRadians(cfg.meanDeg);
        FinSolver3D sol = new FinSolver3D(mesh, settings(cfg, true), cfg.meanDeg);
        double T = cfg.convective();
        int settle = (int) Math.ceil(cfg.startChords / 0.25);
        AerofoilStudy.Config c2 = asConfig2D(cfg);
        double dur = AerofoilStudy.motionDuration(c2);
        double dt = 0.08 * T;
        if (cfg.motion == AerofoilStudy.Motion.SINE) dt = Math.min(dt, 1 / cfg.frequency / 60);
        else dt = Math.min(dt, Math.max(Math.abs(Math.toRadians(cfg.amplitudeDeg)) / Math.toRadians(cfg.slewDegS) / 12,
                0.02 * T));
        int n = (int) Math.ceil(dur / dt), total = settle + n;
        // Settle in pseudo-time with the looser settings, then switch to the time-accurate ones.
        FinSolver3D.Settings st = sol.s;
        int o = st.outerIterations;
        double tol = st.continuityTol;
        st.outerIterations = 4;
        st.continuityTol = 1e-4;
        for (int s = 0; s < settle; s++) {
            sol.step(0.25 * T, t -> mean);
            if (!ok(l, (double) (s + 1) / total, "3D: settling at the mean deflection")) return null;
        }
        st.outerIterations = o;
        st.continuityTol = tol;
        double tStart = sol.time();
        DoubleUnaryOperator law = AerofoilStudy.law(c2, tStart);
        int snapEvery = Math.max(1, n / 32);
        for (int s = 0; s < n; s++) {
            FinSolver3D.Sample q = sol.step(dt, law);
            q.time -= tStart;
            r.samples.add(q);
            if (s % snapEvery == 0 || s == n - 1) r.snapshots.add(snapshot(sol, q));
            if (!ok(l, (double) (settle + s + 1) / total, String.format(Locale.ROOT, "3D: t = %.1f of %.1f ms, delta %.2f deg, CN %.3f",
                    q.time * 1000, dur * 1000, Math.toDegrees(q.delta), q.cn))) return null;
        }
        reference(r);
        if (cfg.motion == AerofoilStudy.Motion.SINE) harmonic(r);
        else stepMetrics(r);
        r.solver = sol;
        r.wallMs = System.currentTimeMillis() - t0w;
        return r;
    }

    static AerofoilStudy.Config asConfig2D(Config cfg) {
        AerofoilStudy.Config c = new AerofoilStudy.Config();
        c.motion = cfg.motion;
        c.meanDeg = cfg.meanDeg;
        c.amplitudeDeg = cfg.amplitudeDeg;
        c.frequency = cfg.frequency;
        c.cycles = cfg.cycles;
        c.slewDegS = cfg.slewDegS;
        c.holdS = cfg.holdS;
        c.chordMm = cfg.rootChordMm * 2.0 / 3.0;
        c.velocity = cfg.velocity;
        c.hinge = cfg.hinge;
        return c;
    }

    /**
     * Unsteady reference: the vortex-lattice slope driven through Wagner's indicial lift on the mean aerodynamic
     * chord (the 2D Theodorsen/Wagner model with 2 pi replaced by the 3D slope, a common strip approximation), plus
     * the apparent-mass terms for a pitching flat plate of that chord. Hinge moment from the VLM centre of pressure.
     */
    static void reference(DynamicResult r) {
        AerofoilStudy.DynamicResult d2 = new AerofoilStudy.DynamicResult();
        d2.cfg = asConfig2D(r.cfg);
        double mac = r.cfg.rootChordMm / 1000 * 2.0 / 3.0;
        // Hinge position as a fraction of the MAC: the MAC sits at a third of the height, LE at c_r / 3.
        double hingeX = r.cfg.hinge * r.cfg.rootChordMm / 1000, macLe = r.cfg.rootChordMm / 1000 / 3.0;
        d2.cfg.hinge = Math.min(0.95, Math.max(0.05, (hingeX - macLe) / mac));
        d2.cfg.chordMm = mac * 1000;
        for (FinSolver3D.Sample q : r.samples) {
            AerofoilSolver.Sample s = new AerofoilSolver.Sample();
            s.time = q.time;
            s.delta = q.delta;
            s.deltaRate = q.deltaRate;
            d2.samples.add(s);
        }
        AerofoilStudy.reference(d2);
        double scale = r.vlm.cnAlpha / (2 * Math.PI);
        int n = r.samples.size();
        r.refCn = new double[n];
        r.refCh = new double[n];
        for (int k = 0; k < n; k++) {
            r.refCn[k] = d2.refCn[k] * scale;
            r.refCh[k] = d2.refCn[k] * scale * (-r.vlm.xCp / mac);
        }
    }

    static void harmonic(DynamicResult r) {
        AerofoilStudy.DynamicResult d2 = new AerofoilStudy.DynamicResult();
        d2.cfg = asConfig2D(r.cfg);
        for (int k = 0; k < r.samples.size(); k++) {
            FinSolver3D.Sample q = r.samples.get(k);
            AerofoilSolver.Sample s = new AerofoilSolver.Sample();
            s.time = q.time; s.delta = q.delta; s.cn = q.cn; s.ch = q.ch;
            d2.samples.add(s);
        }
        d2.refCn = r.refCn;
        d2.refCh = r.refCh;
        AerofoilStudy.harmonic(d2);
        r.cnAmplitude = d2.cnAmplitude; r.cnPhaseDeg = d2.cnPhaseDeg; r.refAmplitude = d2.refAmplitude;
        r.refPhaseDeg = d2.refPhaseDeg; r.chAmplitude = d2.chAmplitude;
    }

    static void stepMetrics(DynamicResult r) {
        AerofoilStudy.DynamicResult d2 = new AerofoilStudy.DynamicResult();
        d2.cfg = asConfig2D(r.cfg);
        for (FinSolver3D.Sample q : r.samples) {
            AerofoilSolver.Sample s = new AerofoilSolver.Sample();
            s.time = q.time; s.delta = q.delta; s.cn = q.cn;
            d2.samples.add(s);
        }
        AerofoilStudy.stepMetrics(d2);
        r.riseTime = d2.riseTime;
        r.overshoot = d2.overshoot;
    }

    /**
     * Field snapshot: time, delta, CN, Ch, then two planes. Plane A is chordwise at mid-height (k = kTip / 2):
     * speed ratio and Cp per (i, j). Plane B is the crossflow plane at 80% of the root chord: streamwise vorticity per
     * (j, k), which shows the leading-edge and tip vortices. Then the upper-surface Cp on the fin per (i, k).
     */
    static float[] snapshot(FinSolver3D sol, FinSolver3D.Sample q) {
        FinMesh3D m = sol.m;
        int ni = m.ni, nj = m.nj, nk = m.nk;
        int kA = m.kTip / 2;
        int iB = m.iLe + (int) Math.round(0.8 * (m.iTe - m.iLe));
        int nA = ni * nj, nB = nj * nk, nC = (m.iTe - m.iLe) * m.kTip;
        float[] a = new float[4 + 3 * nA + 2 * nB + nC];
        a[0] = (float) q.time;
        a[1] = (float) q.delta;
        a[2] = (float) q.cn;
        a[3] = (float) q.ch;
        int o = 4;
        for (int i = 0; i < ni; i++)
            for (int j = 0; j < nj; j++) {
                int c = m.id(i, j, kA);
                boolean solid = m.kind[c] == FinMesh3D.SOLID;
                a[o + i * nj + j] = solid ? Float.NaN : (float) sol.speedRatio(c);
                a[o + nA + i * nj + j] = solid ? Float.NaN : (float) sol.cp(c);
                a[o + 2 * nA + i * nj + j] = solid ? Float.NaN : (float) sol.vorticityMag(c);
            }
        o += 3 * nA;
        for (int k = 0; k < nk; k++)
            for (int j = 0; j < nj; j++) {
                int c = m.id(iB, j, k);
                boolean solid = m.kind[c] == FinMesh3D.SOLID;
                a[o + k * nj + j] = solid ? Float.NaN : (float) sol.vorticityX(c);
                a[o + nB + k * nj + j] = solid ? Float.NaN : (float) sol.speedRatio(c);
            }
        o += 2 * nB;
        for (int i = m.iLe; i < m.iTe; i++)
            for (int k = 0; k < m.kTip; k++) a[o + (i - m.iLe) * m.kTip + k] = (float) sol.cp(m.id(i, m.jm + 1, k));
        return a;
    }

    // ------------------------------------------------------------------------------------------------ CSV

    public static String staticCsv(StaticResult r) {
        StringBuilder sb = new StringBuilder();
        Config c = r.cfg;
        sb.append("# ARC-SIM Fin Lab 3D, static sweep: ").append(c.describe()).append('\n');
        sb.append(String.format(Locale.ROOT, "# CNdelta (+/-%.0f deg fit) = %.4f /rad (vortex lattice %.4f), Ch_delta = %.4f /rad"
                        + " (VLM %.4f); planform area %.1f mm^2, MAC %.1f mm%n", c.fitRangeDeg, r.cnDelta, r.vlm.cnAlpha,
                r.chDelta, r.vlm.chAlpha, c.planform().area() * 1e6, c.planform().mac() * 1000));
        sb.append("delta_deg,CN,CA,CL,CD,Ch_hinge,zcp_over_H,xcp_from_hinge_mm,CN_rms,CN_vlm,normal_force_N,hinge_moment_Nmm,shedding\n");
        double q = 0.5 * c.rho * c.velocity * c.velocity, S = c.planform().area(), mac = c.planform().mac();
        for (StaticPoint p : r.points) {
            sb.append(String.format(Locale.ROOT, "%.2f,%.5f,%.5f,%.5f,%.5f,%.5f,%.4f,%.3f,%.5f,%.5f,%.5f,%.4f,%d%n", p.deltaDeg,
                    p.cn, p.ca, p.cl, p.cd, p.ch, p.zcp / (c.heightMm / 1000), p.xcp * 1000, p.cnRms,
                    r.vlm.cnAlpha * Math.toRadians(p.deltaDeg), p.cn * q * S, p.ch * q * S * mac * 1000, p.unsteady ? 1 : 0));
        }
        return sb.toString();
    }

    public static String dynamicCsv(DynamicResult r) {
        StringBuilder sb = new StringBuilder();
        Config c = r.cfg;
        sb.append("# ARC-SIM Fin Lab 3D, ").append(c.motion.name().toLowerCase(Locale.ROOT)).append(" motion: ")
                .append(c.describe()).append('\n');
        sb.append("time_s,delta_deg,delta_rate_deg_s,CN,CA,CL,CD,Ch_hinge,zcp_over_H,CN_reference,Ch_reference\n");
        for (int k = 0; k < r.samples.size(); k++) {
            FinSolver3D.Sample q = r.samples.get(k);
            sb.append(String.format(Locale.ROOT, "%.6f,%.4f,%.2f,%.5f,%.5f,%.5f,%.5f,%.5f,%.4f,%.5f,%.5f%n", q.time,
                    Math.toDegrees(q.delta), Math.toDegrees(q.deltaRate), q.cn, q.ca, q.cl, q.cd, q.ch,
                    q.zcp / (c.heightMm / 1000), r.refCn[k], r.refCh[k]));
        }
        return sb.toString();
    }
}
