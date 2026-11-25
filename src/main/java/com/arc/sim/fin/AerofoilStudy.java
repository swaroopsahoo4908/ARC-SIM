package com.arc.sim.fin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleUnaryOperator;

/**
 * Active control fin study: one fin section rotating about its hinge, in laminar or turbulent flow.
 *
 * <p>Two kinds of run:
 * <ul>
 *   <li>Static sweep. The fin is held at each deflection until the forces settle, then the forces are averaged.
 *   The sections are symmetric, so only positive deflections are solved and the polar is mirrored. Each angle starts
 *   from the previous one, with the deflection ramped smoothly between them.</li>
 *   <li>Active motion. The fin follows a commanded deflection history (sine, servo step or doublet) and the forces
 *   are recorded every time step. The same history is run through Theodorsen's thin-aerofoil theory (Wagner
 *   indicial lift with R. T. Jones' exponential fit, plus the apparent-mass terms) as a reference.</li>
 * </ul>
 * A rough three-dimensional estimate for a right-triangular fin of height H is added from the 2D slope with the
 * Helmbold/DATCOM lifting-surface formula.
 */
public final class AerofoilStudy {

    public enum Motion { SINE, STEP, DOUBLET }

    public static final class Config {
        public FinSection.Kind kind = FinSection.Kind.DOUBLE_WEDGE;
        /** Thickness over chord. The flat plate's thickness is fixed in mm by {@link #plateThicknessMm}. */
        public double thickness = 0.06;
        public double plateThicknessMm = 2.4;
        public double chordMm = 40, hinge = 0.45, velocity = 11, nu = 1.5e-5, rho = 1.204;
        public boolean turbulent;
        /** SA-BCM transition model (turbulent must be on). */
        public boolean transition;
        /** Freestream turbulence intensity, percent (the proposal's tunnel: 1.2 to 1.8%). */
        public double tu = 1.5;
        public double nuTildaRatio = 3;
        /** Mesh: 0 coarse, 1 medium, 2 fine. */
        public int density = 1;
        public double farRadius = 25;

        public double farRadiusFor() {
            return density >= 2 ? Math.max(farRadius, 40) : farRadius;
        }
        // Static sweep
        public double sweepMaxDeg = 15, sweepStepDeg = 2.5, settleChords = 30, averageChords = 10, unsteadyChords = 20;
        public double fitRangeDeg = 10;
        // Active motion
        public Motion motion = Motion.SINE;
        public double meanDeg = 0, amplitudeDeg = 5;
        /** Sine frequency, Hz. */
        public double frequency = 10;
        public int cycles = 3;
        /** Servo slew rate for the step and doublet, degrees per second. */
        public double slewDegS = 600;
        /** Doublet: time held at each side, seconds. Step: time recorded after the command. */
        public double holdS = 0.05;
        public double startChords = 10;
        // 3D estimate
        public double heightMm = 40, rootChordMm = 60;

        public double chord() {
            return chordMm / 1000;
        }

        public FinSection section() {
            double t = kind == FinSection.Kind.FLAT_PLATE ? plateThicknessMm / chordMm : thickness;
            return new FinSection(kind, t, hinge);
        }

        public double reynolds() {
            return velocity * chord() / nu;
        }

        public int[] grid() {
            return switch (density) {
                case 0 -> new int[]{160, 72};
                case 2 -> new int[]{360, 140};
                case 3 -> new int[]{480, 180};
                default -> new int[]{240, 100};
            };
        }

        /** First cell height: about 1 wall unit for turbulent runs, c/1000 for laminar runs. */
        public double firstCell() {
            double c = chord();
            if (!turbulent) return c / 1000 / (density >= 2 ? 1.5 * (density - 1) : 1);
            double re = reynolds();
            double cf = 0.026 / Math.pow(re, 1.0 / 7);
            double ut = velocity * Math.sqrt(cf / 2);
            return Math.max(nu / ut, c * 2e-6);
        }

        /** Convective time c/V, seconds. */
        public double convective() {
            return chord() / velocity;
        }

        public double reducedFrequency() {
            return Math.PI * frequency * chord() / velocity;
        }

        public String describe() {
            return String.format(Locale.ROOT, "%s, c = %.1f mm, hinge %.0f%% c, V = %.1f m/s, Re = %.0f, %s",
                    section().name, chordMm, hinge * 100, velocity, reynolds(),
                    !turbulent ? "laminar (no turbulence model)" : transition
                            ? String.format(Locale.ROOT, "transitional (SA-BCM, Tu %.2f%%)", tu)
                            : "turbulent (Spalart-Allmaras)");
        }
    }

    public interface Listener {
        /** Fraction done 0..1 and a short status line. Return false to cancel. */
        boolean progress(double fraction, String status);
    }

    /** One averaged static point. */
    public static final class StaticPoint {
        public double deltaDeg, cn, ca, cl, cd, ch, cnRms, panelCn, panelCh;
        public boolean unsteady;
    }

    public static final class StaticResult {
        public Config cfg;
        public final List<StaticPoint> points = new ArrayList<>();
        public double cnDelta, chDelta, panelCnDelta, cnDelta3D, panelCnDelta3D, fitR2;
        public AerofoilSolver solver;
        /** Field at the end of each angle's averaging window (positive angles), same layout as dynamic snapshots. */
        public final List<float[]> snapshots = new ArrayList<>();
        public long wallMs;
    }

    public static final class DynamicResult {
        public Config cfg;
        public final List<AerofoilSolver.Sample> samples = new ArrayList<>();
        /** Theodorsen/Wagner reference at the same times: cn and ch. */
        public double[] refCn, refCh;
        public double cnDeltaStatic;
        /** Sine runs: amplitude and phase lag (deg) of CN against the deflection over the last cycle. */
        public double cnAmplitude, cnPhaseDeg, refAmplitude, refPhaseDeg, chAmplitude;
        /** Step and doublet runs: CN rise time 10-90% (s) and overshoot over the settled value. */
        public double riseTime, overshoot;
        public AerofoilSolver solver;
        public List<float[]> snapshots = new ArrayList<>();
        public long wallMs;
    }

    private AerofoilStudy() {
    }

    public static OMesh2D mesh(Config cfg) {
        int[] g = cfg.grid();
        return new OMesh2D(cfg.section(), cfg.chord(), g[0], g[1], cfg.firstCell(), cfg.farRadiusFor());
    }

    /** Solver settings. Dynamic runs converge every time step fully (8 PIMPLE iterations); the static sweep only
     *  needs the settled state, so it marches in pseudo-time with fewer iterations per step. */
    public static AerofoilSolver.Settings settings(Config cfg, boolean timeAccurate) {
        AerofoilSolver.Settings s = new AerofoilSolver.Settings();
        if (!timeAccurate) {
            s.outerIterations = 4;
            s.momentumSweeps = 2;
            s.continuityTol = 1e-4;
        }
        s.velocity = cfg.velocity;
        s.nu = cfg.nu;
        s.turbulent = cfg.turbulent;
        s.nuTildaRatio = cfg.nuTildaRatio;
        s.transition = cfg.turbulent && cfg.transition;
        s.tu = cfg.tu;
        return s;
    }

    /** Smooth 0..1 ramp (cosine) over [0, 1]. */
    private static double ramp(double x) {
        if (x <= 0) return 0;
        if (x >= 1) return 1;
        return 0.5 - 0.5 * Math.cos(Math.PI * x);
    }

    // ------------------------------------------------------------------------------------------------- static

    public static StaticResult staticSweep(Config cfg, Listener l) {
        long t0 = System.currentTimeMillis();
        StaticResult r = new StaticResult();
        r.cfg = cfg;
        OMesh2D mesh = mesh(cfg);
        AerofoilSolver sol = new AerofoilSolver(mesh, settings(cfg, false), 0);
        PanelReference panel = new PanelReference(cfg.section());
        List<Double> angles = new ArrayList<>();
        for (double d = 0; d <= cfg.sweepMaxDeg + 1e-9; d += cfg.sweepStepDeg) angles.add(d);
        double T = cfg.convective();
        double dt = 0.25 * T;
        int settle = (int) Math.ceil(cfg.settleChords / 0.25), avg = (int) Math.ceil(cfg.averageChords / 0.25);
        int rampSteps = 8;
        int total = 0;
        for (int k = 0; k < angles.size(); k++) total += (k == 0 ? settle : rampSteps + settle * 2 / 3) + avg;
        int done = 0;
        double prev = 0;
        FinSection sec = cfg.section();
        for (int k = 0; k < angles.size(); k++) {
            double target = Math.toRadians(angles.get(k));
            double from = Math.toRadians(prev);
            double tStart = sol.time();
            double rampT = k == 0 ? 0 : rampSteps * dt;
            DoubleUnaryOperator law = t -> from + (target - from) * (rampT == 0 ? 1 : ramp((t - tStart) / rampT));
            int n = (k == 0 ? settle : rampSteps + settle * 2 / 3);
            for (int s = 0; s < n; s++) {
                sol.step(dt, law);
                done++;
                if (l != null && !l.progress((double) done / total, String.format(Locale.ROOT,
                        "delta %.1f deg, settling (t = %.0f c/V)", angles.get(k), (sol.time() - tStart) / T)))
                    return null;
            }
            double[] acc = new double[7];
            if (!average(sol, law, dt, avg, acc, l, done, total, angles.get(k), "averaging")) return null;
            done += avg;
            double mean = acc[0] / acc[6], rms = Math.sqrt(Math.max(0, acc[5] / acc[6] - mean * mean));
            boolean unsteady = rms > 0.03 * Math.abs(mean) + 0.005;
            if (unsteady) {
                // Separated, shedding flow: resolve it in time and average over a longer window.
                AerofoilSolver.Settings st = sol.s;
                int o = st.outerIterations, sw = st.momentumSweeps;
                double tol = st.continuityTol;
                st.outerIterations = 8;
                st.momentumSweeps = 4;
                st.continuityTol = 1e-7;
                java.util.Arrays.fill(acc, 0);
                int nU = (int) Math.ceil(cfg.unsteadyChords / 0.1);
                if (!average(sol, law, 0.1 * T, nU, acc, l, done, total, angles.get(k), "shedding, time-resolved average"))
                    return null;
                st.outerIterations = o;
                st.momentumSweeps = sw;
                st.continuityTol = tol;
            }
            StaticPoint p = new StaticPoint();
            p.deltaDeg = angles.get(k);
            double nn = acc[6];
            p.cn = acc[0] / nn; p.ca = acc[1] / nn; p.cl = acc[2] / nn; p.cd = acc[3] / nn; p.ch = acc[4] / nn;
            p.cnRms = Math.sqrt(Math.max(0, acc[5] / nn - p.cn * p.cn));
            p.unsteady = unsteady;
            double[] pr = panel.cnCh(p.deltaDeg);
            p.panelCn = pr[0];
            p.panelCh = pr[1];
            r.points.add(p);
            r.snapshots.add(snapshot(sol, sol.forces()));
            prev = angles.get(k);
        }
        // Mirror (symmetric sections): CN, CL, Ch odd in delta; CA, CD even.
        List<StaticPoint> neg = new ArrayList<>();
        for (StaticPoint p : r.points) {
            if (p.deltaDeg <= 0) continue;
            StaticPoint m = new StaticPoint();
            m.deltaDeg = -p.deltaDeg; m.cn = -p.cn; m.ca = p.ca; m.cl = -p.cl; m.cd = p.cd; m.ch = -p.ch;
            m.cnRms = p.cnRms; m.unsteady = p.unsteady; m.panelCn = -p.panelCn; m.panelCh = -p.panelCh;
            neg.add(0, m);
        }
        r.points.addAll(0, neg);
        double[] fit = slope(r.points, cfg.fitRangeDeg, false);
        r.cnDelta = fit[0];
        r.fitR2 = fit[1];
        r.panelCnDelta = slope(r.points, cfg.fitRangeDeg, true)[0];
        r.chDelta = chSlope(r.points, cfg.fitRangeDeg);
        r.cnDelta3D = finSlope3D(r.cnDelta, cfg);
        r.panelCnDelta3D = finSlope3D(r.panelCnDelta, cfg);
        r.solver = sol;
        r.wallMs = System.currentTimeMillis() - t0;
        return r;
    }

    /**
     * Inviscid reference from the panel method. The pressure-integrated hinge moment converges only to first order in
     * the panel count at a sharp leading edge or ridge (the suction peak is singular there), so it is extrapolated
     * from 400 and 800 panels: Ch = 2 Ch(800) - Ch(400). The normal force comes from the circulation, which converges
     * fast.
     */
    public static final class PanelReference {
        private final PanelMethod2D coarse, fine;

        public PanelReference(FinSection s) {
            coarse = new PanelMethod2D(s, 400);
            fine = new PanelMethod2D(s, 800);
        }

        public double[] cnCh(double deg) {
            PanelMethod2D.Result a = coarse.solve(deg), b = fine.solve(deg);
            return new double[]{b.cn, 2 * b.cmHinge - a.cmHinge};
        }
    }

    /** Steps n times, adding CN, CA, CL, CD, Ch, CN^2 and the count to acc. False if cancelled. */
    private static boolean average(AerofoilSolver sol, DoubleUnaryOperator law, double dt, int n, double[] acc,
                                   Listener l, int done, int total, double deg, String what) {
        for (int s = 0; s < n; s++) {
            AerofoilSolver.Sample q = sol.step(dt, law);
            acc[0] += q.cn; acc[1] += q.ca; acc[2] += q.cl; acc[3] += q.cd; acc[4] += q.ch; acc[5] += q.cn * q.cn;
            acc[6]++;
            if (l != null && !l.progress(Math.min(0.999, (double) (done + Math.min(s, n)) / total),
                    String.format(Locale.ROOT, "delta %.1f deg, %s", deg, what))) return false;
        }
        return true;
    }

    /** Least-squares slope through the origin per radian over |delta| <= range, and R^2. */
    static double[] slope(List<StaticPoint> pts, double rangeDeg, boolean panel) {
        double sxy = 0, sxx = 0, syy = 0;
        int n = 0;
        for (StaticPoint p : pts) {
            if (Math.abs(p.deltaDeg) > rangeDeg + 1e-9) continue;
            double x = Math.toRadians(p.deltaDeg), y = panel ? p.panelCn : p.cn;
            sxy += x * y;
            sxx += x * x;
            syy += y * y;
            n++;
        }
        if (n < 2 || sxx == 0) return new double[]{Double.NaN, Double.NaN};
        double k = sxy / sxx;
        double r2 = syy > 0 ? 1 - (syy - 2 * k * sxy + k * k * sxx) / syy : 1;
        return new double[]{k, r2};
    }

    static double chSlope(List<StaticPoint> pts, double rangeDeg) {
        double sxy = 0, sxx = 0;
        for (StaticPoint p : pts) {
            if (Math.abs(p.deltaDeg) > rangeDeg + 1e-9) continue;
            double x = Math.toRadians(p.deltaDeg);
            sxy += x * p.ch;
            sxx += x * x;
        }
        return sxx > 0 ? sxy / sxx : Double.NaN;
    }

    /**
     * Normal-force slope (per radian, on the fin's own area) of a right-triangular fin of height H mounted on a
     * wall, from the 2D section slope: Helmbold/DATCOM with the wall image (aspect ratio of the panel pair, 2H^2/S)
     * and the mid-chord sweep of the triangle (tan = (c_r/2)/H). Incompressible.
     */
    public static double finSlope3D(double a2d, Config cfg) {
        if (!Double.isFinite(a2d) || a2d <= 0) return Double.NaN;
        double h = cfg.heightMm, cr = cfg.rootChordMm;
        double ar = 2 * h * h / (0.5 * cr * h);
        double tanL = 0.5 * cr / h;
        double kappa = a2d / (2 * Math.PI);
        return 2 * Math.PI * ar / (2 + Math.sqrt(4 + ar * ar / (kappa * kappa) * (1 + tanL * tanL)));
    }

    // ------------------------------------------------------------------------------------------------- dynamic

    /** The commanded deflection history (radians) for the configured motion, and its length in seconds. */
    public static DoubleUnaryOperator law(Config cfg, double t0) {
        double mean = Math.toRadians(cfg.meanDeg), amp = Math.toRadians(cfg.amplitudeDeg);
        double w = 2 * Math.PI * cfg.frequency;
        double slew = Math.toRadians(cfg.slewDegS);
        return switch (cfg.motion) {
            case SINE -> t -> {
                double x = t - t0;
                if (x <= 0) return mean;
                // Half-cycle cosine envelope on the first quarter period so the start is smooth.
                double env = ramp(x * cfg.frequency * 2);
                return mean + env * amp * Math.sin(w * x);
            };
            case STEP -> t -> mean + slewed(t - t0, 0, amp, slew);
            case DOUBLET -> t -> {
                double x = t - t0;
                double tr = Math.abs(amp) / slew;
                double t1 = tr + cfg.holdS, t2 = t1 + 2 * tr + cfg.holdS;
                if (x < t1) return mean + slewed(x, 0, amp, slew);
                if (x < t2) return mean + slewed(x - t1, amp, -amp, slew);
                return mean + slewed(x - t2, -amp, 0, slew);
            };
        };
    }

    /**
     * A servo move from a to b at a fixed slew rate with short acceleration rounding (5% of the move time each end),
     * started at x = 0.
     */
    static double slewed(double x, double a, double b, double slew) {
        if (x <= 0) return a;
        double T = Math.abs(b - a) / slew;
        if (T <= 0) return b;
        if (x >= T) return b;
        return a + (b - a) * smoothRamp(x / T, 0.05);
    }

    /** Ramp 0..1 with constant rate in the middle and cosine-blended ends of width e. */
    private static double smoothRamp(double s, double e) {
        // Integral of a trapezoidal rate profile with sinusoidal shoulders, normalised to 1.
        double rate = 1 / (1 - e);
        if (s < e) return rate * (s - e / Math.PI * Math.sin(Math.PI * s / e)) / 2;
        if (s > 1 - e) return 1 - smoothRamp(1 - s, e);
        return rate * (e / 2 + (s - e));
    }

    public static double motionDuration(Config cfg) {
        double amp = Math.abs(Math.toRadians(cfg.amplitudeDeg)), slew = Math.toRadians(cfg.slewDegS);
        double tr = amp / slew;
        return switch (cfg.motion) {
            case SINE -> cfg.cycles / cfg.frequency;
            case STEP -> tr + cfg.holdS;
            case DOUBLET -> 4 * tr + 2 * cfg.holdS + cfg.holdS;
        };
    }

    public static DynamicResult dynamic(Config cfg, Listener l) {
        long t0w = System.currentTimeMillis();
        DynamicResult r = new DynamicResult();
        r.cfg = cfg;
        OMesh2D mesh = mesh(cfg);
        double mean = Math.toRadians(cfg.meanDeg);
        AerofoilSolver sol = new AerofoilSolver(mesh, settings(cfg, true), cfg.meanDeg);
        double T = cfg.convective();
        // Settle at the mean deflection first.
        double dtS = 0.25 * T;
        int settle = (int) Math.ceil(cfg.startChords / 0.25);
        double dur = motionDuration(cfg);
        double dt = 0.05 * T;
        if (cfg.motion == Motion.SINE) dt = Math.min(0.1 * T, 1 / cfg.frequency / 100);
        else dt = Math.min(dt, Math.max(Math.abs(Math.toRadians(cfg.amplitudeDeg)) / Math.toRadians(cfg.slewDegS) / 20,
                0.01 * T));
        int n = (int) Math.ceil(dur / dt);
        int total = settle + n;
        for (int s = 0; s < settle; s++) {
            sol.step(dtS, t -> mean);
            if (l != null && !l.progress((double) (s + 1) / total, "settling at the mean deflection")) return null;
        }
        double tStart = sol.time();
        DoubleUnaryOperator law = law(cfg, tStart);
        int snapEvery = Math.max(1, n / 48);
        for (int s = 0; s < n; s++) {
            AerofoilSolver.Sample q = sol.step(dt, law);
            q.time -= tStart;
            r.samples.add(q);
            if (s % snapEvery == 0 || s == n - 1) r.snapshots.add(snapshot(sol, q));
            if (l != null && !l.progress((double) (settle + s + 1) / total, String.format(Locale.ROOT,
                    "t = %.1f ms of %.1f ms, delta %.2f deg, CN %.3f", q.time * 1000, dur * 1000,
                    Math.toDegrees(q.delta), q.cn))) return null;
        }
        PanelMethod2D pm = new PanelMethod2D(cfg.section(), 200);
        r.cnDeltaStatic = pm.liftSlope() * Math.cos(0);
        reference(r);
        if (cfg.motion == Motion.SINE) harmonic(r);
        else stepMetrics(r);
        r.solver = sol;
        r.wallMs = System.currentTimeMillis() - t0w;
        return r;
    }

    /** Field snapshot: time, delta, CN, Ch, then per cell the speed ratio, Cp and vorticity in c/V units. */
    static float[] snapshot(AerofoilSolver sol, AerofoilSolver.Sample q) {
        int nc = sol.m.nc;
        float[] a = new float[4 + 3 * nc];
        a[0] = (float) q.time;
        a[1] = (float) q.delta;
        a[2] = (float) q.cn;
        a[3] = (float) q.ch;
        for (int c = 0; c < nc; c++) {
            a[4 + c] = (float) sol.speedRatio(c);
            a[4 + nc + c] = (float) sol.cp(c);
            a[4 + 2 * nc + c] = (float) (sol.vorticity(c) * sol.m.chord / sol.s.velocity);
        }
        return a;
    }

    /**
     * Thin-aerofoil unsteady reference for an arbitrary pitch history about the hinge: Wagner indicial circulatory
     * lift (R. T. Jones: phi(s) = 1 - 0.165 e^(-0.0455 s) - 0.335 e^(-0.3 s), s = U t / b) driven by the 3/4-chord
     * downwash, plus the apparent-mass lift and moment (Theodorsen 1935; Bisplinghoff, Ashley and Halfman 1955).
     * With a sine input this is Theodorsen's solution with Jones' C(k). Normal force per q c, hinge moment per
     * q c^2 (nose-up positive).
     */
    static void reference(DynamicResult r) {
        Config cfg = r.cfg;
        int n = r.samples.size();
        r.refCn = new double[n];
        r.refCh = new double[n];
        double U = cfg.velocity, b = cfg.chord() / 2, a = 2 * cfg.hinge - 1;
        double[] A = {0.165, 0.335}, B = {0.0455, 0.3};
        double[] y = new double[2];
        double mean = Math.toRadians(cfg.meanDeg);
        double wPrev = U * mean, tPrev = 0;
        double ratePrev = 0;
        for (int k = 0; k < n; k++) {
            AerofoilSolver.Sample q = r.samples.get(k);
            double t = q.time;
            double al = q.delta, ad = q.deltaRate;
            double add = k > 0 ? (ad - ratePrev) / Math.max(t - tPrev, 1e-12) : 0;
            double w = U * al + b * (0.5 - a) * ad;
            double dtk = k > 0 ? t - tPrev : t;
            for (int j = 0; j < 2; j++) {
                double lam = B[j] * U / b;
                double e = Math.exp(-lam * dtk);
                // Exact update for a linear change of w over the step.
                y[j] = y[j] * e + (w - wPrev) * (1 - e) / Math.max(lam * dtk, 1e-12);
            }
            double wc = w - A[0] * y[0] - A[1] * y[1];
            // Lift per unit span over rho: 2 pi U b wc (circulatory) + pi b^2 (U ad - b a add) (apparent mass).
            double lc = 2 * Math.PI * U * b * wc;
            double lnc = Math.PI * b * b * (U * ad - b * a * add);
            double mz = Math.PI * b * b * (-U * b * (0.5 - a) * ad - b * b * (0.125 + a * a) * add)
                    + (a + 0.5) * b * lc;
            double q0 = 0.5 * U * U;
            r.refCn[k] = (lc + lnc) / (q0 * 2 * b);
            r.refCh[k] = mz / (q0 * 4 * b * b);
            wPrev = w;
            tPrev = t;
            ratePrev = ad;
        }
    }

    /** First-harmonic fit of CN, Ch and the reference over the last full cycle. */
    static void harmonic(DynamicResult r) {
        Config cfg = r.cfg;
        double period = 1 / cfg.frequency, tEnd = r.samples.get(r.samples.size() - 1).time;
        double t1 = tEnd - period;
        double w = 2 * Math.PI * cfg.frequency;
        double[] cn = fit(r, t1, w, 0), ref = fit(r, t1, w, 1), ch = fit(r, t1, w, 2), dl = fit(r, t1, w, 3);
        double phD = Math.atan2(dl[1], dl[0]);
        r.cnAmplitude = Math.hypot(cn[0], cn[1]) / Math.hypot(dl[0], dl[1]);
        r.refAmplitude = Math.hypot(ref[0], ref[1]) / Math.hypot(dl[0], dl[1]);
        r.chAmplitude = Math.hypot(ch[0], ch[1]) / Math.hypot(dl[0], dl[1]);
        r.cnPhaseDeg = Math.toDegrees(wrap(Math.atan2(cn[1], cn[0]) - phD));
        r.refPhaseDeg = Math.toDegrees(wrap(Math.atan2(ref[1], ref[0]) - phD));
    }

    private static double wrap(double x) {
        while (x > Math.PI) x -= 2 * Math.PI;
        while (x < -Math.PI) x += 2 * Math.PI;
        return x;
    }

    /** Least-squares a sin + b cos + c over t >= t1; returns {a, b} as (in-phase, quadrature) of sin(wt). */
    private static double[] fit(DynamicResult r, double t1, double w, int which) {
        double[][] M = new double[3][3];
        double[] v = new double[3];
        for (int k = 0; k < r.samples.size(); k++) {
            AerofoilSolver.Sample q = r.samples.get(k);
            if (q.time < t1) continue;
            double y = switch (which) {
                case 0 -> q.cn;
                case 1 -> r.refCn[k];
                case 2 -> q.ch;
                default -> q.delta;
            };
            double[] f = {Math.sin(w * q.time), Math.cos(w * q.time), 1};
            for (int i = 0; i < 3; i++) {
                v[i] += f[i] * y;
                for (int j = 0; j < 3; j++) M[i][j] += f[i] * f[j];
            }
        }
        double[] x = solve3(M, v);
        // Amplitude/phase as complex number re = a (sin), im = b (cos): y = Im[(a + i b) e^{iwt}]
        return new double[]{x[0], x[1]};
    }

    private static double[] solve3(double[][] A, double[] b) {
        int n = 3;
        double[][] M = new double[n][n + 1];
        for (int i = 0; i < n; i++) {
            System.arraycopy(A[i], 0, M[i], 0, n);
            M[i][n] = b[i];
        }
        for (int c = 0; c < n; c++) {
            int piv = c;
            for (int i = c + 1; i < n; i++) if (Math.abs(M[i][c]) > Math.abs(M[piv][c])) piv = i;
            double[] tmp = M[c]; M[c] = M[piv]; M[piv] = tmp;
            if (Math.abs(M[c][c]) < 1e-300) return new double[n];
            for (int i = c + 1; i < n; i++) {
                double f = M[i][c] / M[c][c];
                for (int j = c; j <= n; j++) M[i][j] -= f * M[c][j];
            }
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double s = M[i][n];
            for (int j = i + 1; j < n; j++) s -= M[i][j] * x[j];
            x[i] = s / M[i][i];
        }
        return x;
    }

    /** Rise time 10-90% and overshoot of CN for the first move of a step or doublet. */
    static void stepMetrics(DynamicResult r) {
        Config cfg = r.cfg;
        double tr = Math.abs(Math.toRadians(cfg.amplitudeDeg)) / Math.toRadians(cfg.slewDegS);
        double tHoldEnd = tr + cfg.holdS;
        double c0 = r.samples.get(0).cn;
        // Settled value: mean over the last 20% of the first hold.
        double s = 0;
        int n = 0;
        for (AerofoilSolver.Sample q : r.samples) {
            if (q.time > tHoldEnd) break;
            if (q.time >= tHoldEnd - 0.2 * cfg.holdS) {
                s += q.cn;
                n++;
            }
        }
        double cs = n > 0 ? s / n : r.samples.get(r.samples.size() - 1).cn;
        double d = cs - c0;
        double t10 = Double.NaN, t90 = Double.NaN, peak = 0;
        for (AerofoilSolver.Sample q : r.samples) {
            if (q.time > tHoldEnd) break;
            double f = d != 0 ? (q.cn - c0) / d : 0;
            if (Double.isNaN(t10) && f >= 0.1) t10 = q.time;
            if (Double.isNaN(t90) && f >= 0.9) t90 = q.time;
            peak = Math.max(peak, f);
        }
        r.riseTime = t90 - t10;
        r.overshoot = peak - 1;
    }

    // ------------------------------------------------------------------------------------------------- CSV

    public static String staticCsv(StaticResult r) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ARC-SIM Fin Lab 2D, static sweep: ").append(r.cfg.describe()).append('\n');
        sb.append(String.format(Locale.ROOT, "# CNdelta (+/-%.0f deg fit) = %.4f /rad (panel method %.4f), Ch_delta = %.4f /rad,"
                        + " 3D fin H = %.0f mm: %.4f /rad (panel %.4f)%n", r.cfg.fitRangeDeg, r.cnDelta, r.panelCnDelta,
                r.chDelta, r.cfg.heightMm, r.cnDelta3D, r.panelCnDelta3D));
        sb.append("delta_deg,CN,CA,CL,CD,Ch_hinge,CN_rms,CN_panel,Ch_panel,normal_force_N_per_m,hinge_moment_Nmm_per_m,shedding\n");
        double q = 0.5 * r.cfg.rho * r.cfg.velocity * r.cfg.velocity, c = r.cfg.chord();
        for (StaticPoint p : r.points) {
            sb.append(String.format(Locale.ROOT, "%.2f,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,%.4f,%.3f,%d%n", p.deltaDeg,
                    p.cn, p.ca, p.cl, p.cd, p.ch, p.cnRms, p.panelCn, p.panelCh, p.cn * q * c, p.ch * q * c * c * 1000,
                    p.unsteady ? 1 : 0));
        }
        return sb.toString();
    }

    public static String dynamicCsv(DynamicResult r) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ARC-SIM Fin Lab 2D, ").append(r.cfg.motion.name().toLowerCase(Locale.ROOT))
                .append(" motion: ").append(r.cfg.describe()).append('\n');
        if (r.cfg.motion == Motion.SINE)
            sb.append(String.format(Locale.ROOT, "# f = %.2f Hz, k = %.4f, |CN/delta| = %.4f /rad at %.1f deg"
                            + " (Theodorsen %.4f at %.1f deg)%n", r.cfg.frequency, r.cfg.reducedFrequency(),
                    r.cnAmplitude, r.cnPhaseDeg, r.refAmplitude, r.refPhaseDeg));
        else
            sb.append(String.format(Locale.ROOT, "# slew %.0f deg/s, CN rise time 10-90%% = %.2f ms, overshoot %.1f%%%n",
                    r.cfg.slewDegS, r.riseTime * 1000, r.overshoot * 100));
        sb.append("time_s,delta_deg,delta_rate_deg_s,CN,CA,CL,CD,Ch_hinge,CN_theodorsen,Ch_theodorsen\n");
        for (int k = 0; k < r.samples.size(); k++) {
            AerofoilSolver.Sample q = r.samples.get(k);
            sb.append(String.format(Locale.ROOT, "%.6f,%.4f,%.2f,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f%n", q.time,
                    Math.toDegrees(q.delta), Math.toDegrees(q.deltaRate), q.cn, q.ca, q.cl, q.cd, q.ch, r.refCn[k],
                    r.refCh[k]));
        }
        return sb.toString();
    }
}
