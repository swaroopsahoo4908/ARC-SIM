package com.arc.sim.fin;

import com.arc.sim.ProgressListener;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The WYVERN bench wind tunnel, simulated: a Java version of the fin study's {@code wt_sim.py}, {@code bench.py} and
 * {@code vlm.py}. One right-triangular fin (60 mm root, hinge at 45%) stands on the floor of a 100 x 100 x 175 mm test
 * section and is swept from -15 to +15 degrees. Its servo cradle rests on two 1 kg load cells 60 mm apart: their sum is
 * the normal force and their split is the centre of pressure. An AS5600 reads the fin angle and an inclined water
 * manometer the dynamic pressure.
 *
 * <p>What the air does comes from a vortex lattice for the triangle, scaled by the section's own 2D slope through
 * Helmbold's equation, with Polhamus vortex lift for the leading-edge suction that is lost, a floor boundary layer and,
 * for round noses, a dead zone near zero at low Reynolds number. What the bench does to it (servo gain, trim and
 * backlash, cell noise, creep and hysteresis, crosstalk, drift, turbulence, manometer reading) is drawn once per rig
 * from the seed, as in the study. Everything here is simulated; {@link #readLog} loads a real balance log to set beside it.
 */
public final class WindTunnel {

    public static final double ROOT_MM = 60, HINGE = 0.45, CELL_PITCH_MM = 60, TEST_SECTION_MM = 100;
    public static final double DEG_MAX = 15, DEG_STEP = 0.5, FIT_DEG = 10;
    public static final double MIN_HEIGHT = 15, MAX_HEIGHT = 50;
    public static final int[] HEIGHTS = {20, 25, 30, 35, 40}, FANS = {55, 70, 85, 100};
    /** Leading edge of the floor panel to the fin, m: the floor's boundary layer grows over it. */
    private static final double PLATE_M = 0.090;
    private static final double G = 9.80665, RHO_WATER = 998.0, MANO_SIN = 0.1;
    private static final double SPS = 10;
    private static final int DWELL = 30, SKIP = 10;

    private WindTunnel() {
    }

    public enum Section {
        FLAT_PLATE("Flat plate", "FP", FinSection.Kind.FLAT_PLATE, 0.0024 / 0.060, 0.5, 0),
        DOUBLE_WEDGE("Double wedge 6%", "DW", FinSection.Kind.DOUBLE_WEDGE, 0.06, 0.0, 0),
        NACA0006("NACA 0006", "N06", FinSection.Kind.NACA00, 0.06, 0.6, 0.45),
        NACA0012("NACA 0012", "N12", FinSection.Kind.NACA00, 0.12, 0.9, 1.0);

        public final String label, code;
        final FinSection.Kind kind;
        final double thickness, suctionKept, roundNose;
        private double slope2d = Double.NaN;

        Section(String label, String code, FinSection.Kind kind, double thickness, double suctionKept, double roundNose) {
            this.label = label;
            this.code = code;
            this.kind = kind;
            this.thickness = thickness;
            this.suctionKept = suctionKept;
            this.roundNose = roundNose;
        }

        /** The section at the root, for drawing. */
        public FinSection section() {
            return new FinSection(kind, thickness, HINGE);
        }

        /** Inviscid 2D lift slope, per radian. */
        synchronized double slope2d() {
            if (Double.isNaN(slope2d)) slope2d = new PanelMethod2D(section(), 200).liftSlope();
            return slope2d;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    // ------------------------------------------------------------------ the fin in clean air

    /** Potential slope and vortex constant (per radian), centre of pressure aft of the hinge and above the floor. */
    public record Fin(Section section, double heightMm, double slope, double vortex, double xCpMm, double yCpMm, double aspect) {
        public double areaM2() {
            return 0.5 * ROOT_MM * heightMm * 1e-6;
        }
    }

    private static final Map<String, Fin> FINS = new ConcurrentHashMap<>();

    public static Fin fin(Section s, double heightMm) {
        if (!(heightMm >= MIN_HEIGHT && heightMm <= MAX_HEIGHT)) {
            throw new IllegalArgumentException(String.format(Locale.ROOT, "The tunnel takes fins %.0f to %.0f mm high.", MIN_HEIGHT, MAX_HEIGHT));
        }
        return FINS.computeIfAbsent(s.code + heightMm, k -> {
            double[] v = lattice(heightMm, 8, 24);
            double ar = 4 * heightMm / ROOT_MM, eta = s.slope2d() / (2 * Math.PI);
            double slope = v[0] * helmbold(ar, eta) / helmbold(ar, 1);
            double sweep = Math.atan(ROOT_MM / heightMm);
            double vortex = (slope - slope * slope / (Math.PI * ar)) / Math.cos(sweep) * (1 - s.suctionKept);
            return new Fin(s, heightMm, slope, vortex, v[1] - HINGE * ROOT_MM, 1 + 0.33 * heightMm, ar);
        });
    }

    static double helmbold(double ar, double eta) {
        return 2 * Math.PI * ar / (2 + Math.sqrt(ar * ar / (eta * eta) + 4));
    }

    /** Vortex lattice of the full-chord triangle and its mirror image in the floor: {slope per radian, centre of pressure from the leading edge, mm}. */
    static double[] lattice(double h, int nc, int ns) {
        int n = nc * ns;
        double[][] a = new double[n][], b = new double[n][], c = new double[n][];
        double[] dy = new double[n], xb = new double[n];
        for (int j = 0; j < ns; j++) {
            double ya = 0.5 * h * (1 - Math.cos(Math.PI * j / ns)), yb = 0.5 * h * (1 - Math.cos(Math.PI * (j + 1) / ns)), ym = 0.5 * (ya + yb);
            for (int i = 0; i < nc; i++) {
                int p = j * nc + i;
                double q = (i + 0.25) / nc, r = (i + 0.75) / nc;
                a[p] = new double[]{at(ya, h, q), ya};
                b[p] = new double[]{at(yb, h, q), yb};
                c[p] = new double[]{at(ym, h, r), ym};
                xb[p] = at(ym, h, q);
                dy[p] = yb - ya;
            }
        }
        double[][] m = new double[n][n + 1];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                m[i][j] = horseshoe(c[i], a[j], b[j]) + horseshoe(c[i], new double[]{b[j][0], -b[j][1]}, new double[]{a[j][0], -a[j][1]});
            }
            m[i][n] = -1;
        }
        double[] g = solve(m);
        double sum = 0, mom = 0;
        for (int p = 0; p < n; p++) {
            sum += g[p] * dy[p];
            mom += g[p] * dy[p] * xb[p];
        }
        return new double[]{4 * sum / (ROOT_MM * h), mom / sum};
    }

    private static double at(double y, double h, double f) {
        double le = ROOT_MM * y / h;
        return le + (ROOT_MM - le) * f;
    }

    /** Downwash at p of a unit horseshoe with its bound leg a to b, all in the plane of the fin. */
    private static double horseshoe(double[] p, double[] a, double[] b) {
        double far = 1000 * ROOT_MM;
        return segment(p, far, a[1], a[0], a[1]) + segment(p, a[0], a[1], b[0], b[1]) + segment(p, b[0], b[1], far, b[1]);
    }

    private static double segment(double[] p, double ax, double ay, double bx, double by) {
        double x1 = p[0] - ax, y1 = p[1] - ay, x2 = p[0] - bx, y2 = p[1] - by, c = x1 * y2 - y1 * x2;
        if (c * c < 1e-12) return 0;
        double n1 = Math.hypot(x1, y1), n2 = Math.hypot(x2, y2);
        return ((bx - ax) * (x1 / n1 - x2 / n2) + (by - ay) * (y1 / n1 - y2 / n2)) / (4 * Math.PI * c);
    }

    private static double[] solve(double[][] m) {
        int n = m.length;
        for (int k = 0; k < n; k++) {
            int piv = k;
            for (int i = k + 1; i < n; i++) if (Math.abs(m[i][k]) > Math.abs(m[piv][k])) piv = i;
            double[] t = m[k];
            m[k] = m[piv];
            m[piv] = t;
            for (int i = k + 1; i < n; i++) {
                double f = m[i][k] / m[k][k];
                if (f != 0) for (int j = k; j <= n; j++) m[i][j] -= f * m[k][j];
            }
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double s = m[i][n];
            for (int j = i + 1; j < n; j++) s -= m[i][j] * x[j];
            x[i] = s / m[i][i];
        }
        return x;
    }

    /** Normal-force coefficient of the prediction: attached flow plus vortex lift, no Reynolds number effect. */
    public static double cnModel(Fin f, double deg) {
        double a = Math.toRadians(Math.abs(deg)), s = Math.sin(a), c = Math.cos(a);
        return Math.signum(deg) * (f.slope * s * c * c + f.vortex * c * s * s);
    }

    /** {CN, centre of pressure in mm behind the hinge} in the tunnel's air, with the round-nose loss near zero. */
    static double[] cn(Fin f, double deg, double re, double scatter) {
        double a = Math.toRadians(Math.abs(deg)), s = Math.sin(a), c = Math.cos(a);
        double k = f.section.roundNose * 0.28 * Math.max(0, Math.min(1, 1 - re / 9e4));
        double lin = f.slope * s * c * c * (1 - k * Math.exp(-Math.pow(Math.abs(deg) / 3.2, 2))) * scatter, vor = f.vortex * c * s * s * scatter;
        double sum = lin + vor;
        return new double[]{Math.signum(deg) * sum, sum <= 0 ? f.xCpMm : (lin * f.xCpMm + vor * (f.xCpMm + 3)) / sum};
    }

    /** Share of the free-stream dynamic pressure the fin sees, standing in the floor's turbulent boundary layer. */
    public static double floorFactor(double heightMm, double v) {
        double re = 1.225 * Math.max(v, 1) * PLATE_M / 1.81e-5, d = 0.37 * PLATE_M * Math.pow(re, -0.2) * 1000, sum = 0, all = 0;
        int n = 400;
        for (int i = 0; i < n; i++) {
            double y = heightMm * (i + 0.5) / n, w = 1 - y / heightMm;
            sum += w * (y < d ? Math.pow(y / d, 2.0 / 7) : 1);
            all += w;
        }
        return sum / all;
    }

    /** Solid blockage: a quarter of the frontal area over the test section's. */
    static double blockage(double heightMm, double deg) {
        double frontal = 0.5 * ROOT_MM * heightMm * Math.abs(Math.sin(Math.toRadians(deg))) + 2.4 * heightMm * 0.5;
        return 0.25 * frontal / (TEST_SECTION_MM * TEST_SECTION_MM);
    }

    /** Speed in the test section at a fan setting, warm, for the study's typical fan. */
    public static double speed(double fanPct) {
        return 11.6 * Math.pow(fanPct / 100, 0.92) * 1.02;
    }

    /** Fan setting (percent) for a speed, 40 to 100. */
    public static double fanFor(double v) {
        return Math.max(40, Math.min(100, 100 * Math.pow(v / (11.6 * 1.02), 1 / 0.92)));
    }

    static double airDensity(double pPa, double tC, double rh) {
        double es = 611.2 * Math.exp(17.62 * tC / (243.12 + tC));
        return (pPa - 0.378 * rh / 100 * es) / (287.058 * (tC + 273.15));
    }

    static double viscosity(double tC) {
        double t = tC + 273.15;
        return 1.716e-5 * Math.pow(t / 273.15, 1.5) * (273.15 + 110.4) / (t + 110.4);
    }

    // ------------------------------------------------------------------ the bench

    /** One build of the tunnel with its own small faults, plus a day's air. {@code perfect}: no faults and no noise. */
    public static final class Rig {
        final Random rng;
        final boolean perfect;
        final double servoGain, servoTrim, backlash, meshPhase, vMax, turbulence, leak, angleZero, pPa, rh;
        double tC;
        final Cell fore, aft;
        private final Map<String, Double> prints = new LinkedHashMap<>();
        /** Pulley calibration: grams on the two cells to force (mN) and moment about the hinge (mN mm). */
        final double[][] cal;

        public Rig(long seed, boolean perfect) {
            rng = new Random(seed * 0x9E3779B97F4A7C15L + 17);
            this.perfect = perfect;
            double k = perfect ? 0 : 1;
            servoGain = 1 + k * 0.02 * rng.nextGaussian();
            servoTrim = k * 0.25 * rng.nextGaussian();
            backlash = k * uniform(0.45, 0.75);
            meshPhase = uniform(0, 2 * Math.PI);
            vMax = 11.6 + k * 0.25 * rng.nextGaussian();
            turbulence = k * uniform(0.012, 0.018);
            leak = k * (0.03 + 0.006 * rng.nextGaussian());
            angleZero = k * 0.06 * rng.nextGaussian();
            tC = perfect ? 20 : uniform(17.5, 23.5);
            pPa = perfect ? 101325 : uniform(100400, 102600);
            rh = perfect ? 40 : uniform(28, 62);
            fore = new Cell(this, k);
            aft = new Cell(this, k);
            cal = perfect ? new double[][]{{G, G}, {-G * CELL_PITCH_MM / 2, G * CELL_PITCH_MM / 2}} : calibrate();
        }

        double uniform(double a, double b) {
            return a + (b - a) * rng.nextDouble();
        }

        double noise(double sd) {
            return perfect ? 0 : sd * rng.nextGaussian();
        }

        /** Print-to-print scatter of one fin, the same every time that print is tested on this rig. */
        double print(Section s, double h, int print) {
            return prints.computeIfAbsent(s.code + h + "P" + print, x -> 1 + noise(0.015));
        }

        /** Known masses over a pulley at three places along the fin, 0 to 50 g and back; least squares for the 2 x 2. */
        private double[][] calibrate() {
            double[] xs = {-15, 0, 20}, g = {0, 2, 5, 10, 20, 50, 20, 10, 5, 2, 0};
            double aa = 0, ab = 0, bb = 0, an = 0, bn = 0, am = 0, bm = 0, z0 = Double.NaN, z1 = 0;
            for (double x : xs) {
                for (double m : g) {
                    double[] l = loads(m * G, x, 20);
                    double f = fore.average(l[0], 30, SKIP), r = aft.average(l[1], 30, SKIP);
                    if (Double.isNaN(z0)) {
                        z0 = f;
                        z1 = r;
                    }
                    f -= z0;
                    r -= z1;
                    double n = m * G, mom = n * x;
                    aa += f * f;
                    ab += f * r;
                    bb += r * r;
                    an += f * n;
                    bn += r * n;
                    am += f * mom;
                    bm += r * mom;
                }
            }
            double d = aa * bb - ab * ab;
            return new double[][]{{(an * bb - bn * ab) / d, (bn * aa - an * ab) / d}, {(am * bb - bm * ab) / d, (bm * aa - am * ab) / d}};
        }

        /** Grams on the fore and aft cell for a force (mN) at x behind the hinge and y above the floor. */
        double[] loads(double mN, double x, double y) {
            double lk = leak * mN * y / CELL_PITCH_MM;
            return new double[]{(mN * (0.5 - x / CELL_PITCH_MM) + lk) / G, (mN * (0.5 + x / CELL_PITCH_MM) + lk) / G};
        }
    }

    /** A 1 kg bar cell on an HX711: noise, 0.1 to 0.3% creep over 30 s, hysteresis, zero drift with temperature. */
    static final class Cell {
        private final Rig rig;
        private final double creepShare, hystG, drift;
        private double creep, hist, last, dT;

        Cell(Rig rig, double k) {
            this.rig = rig;
            creepShare = k * rig.uniform(0.001, 0.003);
            hystG = k * rig.uniform(0.12, 0.25);
            drift = k * 0.02 * rig.rng.nextGaussian();
        }

        double read(double g) {
            creep += (creepShare * g - creep) * (1 - Math.exp(-1 / SPS / 30));
            hist = Math.max(-1, Math.min(1, hist + (g - last) / 20));
            last = g;
            return g + creep + hystG * hist + drift * dT + rig.noise(0.015);
        }

        double average(double g, int n, int skip) {
            double s = 0;
            for (int i = 0; i < n; i++) {
                double r = read(g);
                if (i >= skip) s += r;
            }
            return s / (n - skip);
        }
    }

    // ------------------------------------------------------------------ a sweep

    public static final class Point {
        /** Angle commanded, read by the AS5600, and (simulated only) really there. */
        public double cmd, meas, real = Double.NaN;
        public double foreG, aftG, nMn, seMn = Double.NaN, xCpMm = Double.NaN, cn, model = Double.NaN;
    }

    public static final class Sweep {
        public Section section;
        public double heightMm;
        public int print = 1;
        /** Swept from -15 up, or from +15 down. */
        public boolean up = true;
        /** From a file instead of the simulated bench. */
        public boolean fromLog;
        public String label = "", note = "";
        public double fanPct, v = Double.NaN, q = Double.NaN, rho = Double.NaN, re = Double.NaN, manoMm = Double.NaN;
        public final List<Point> points = new ArrayList<>();
        /** Control authority CN per radian over +-10 deg with its standard error, the offset at zero, and the predicted value. */
        public double cnd = Double.NaN, cndSe = Double.NaN, cn0 = Double.NaN, r2 = Double.NaN, cndModel = Double.NaN, cndCommand = Double.NaN;
        /** Force at 10 deg over what the slope near zero gives, the force there at 11 m/s, mean centre of pressure, hinge moment at 15 deg. */
        public double lift10 = Double.NaN, n10Mn = Double.NaN, xCpMm = Double.NaN, hinge15 = Double.NaN;

        public String id() {
            return section == null ? label : String.format(Locale.ROOT, "%s-H%.0f", section.code, heightMm);
        }

        void reduce() {
            points.sort((a, b) -> Double.compare(a.cmd, b.cmd));
            double[] fit = line(points, FIT_DEG, p -> p.meas, p -> p.cn);
            if (fit == null) return;
            cnd = fit[0];
            cn0 = fit[1];
            cndSe = fit[2];
            r2 = fit[3];
            double[] cmd = line(points, FIT_DEG, p -> p.cmd, p -> p.cn);
            cndCommand = cmd == null ? Double.NaN : cmd[0];
            if (section != null) {
                Fin f = fin(section, heightMm);
                double bl = floorFactor(heightMm, Double.isNaN(v) ? 11 : v);
                for (Point p : points) p.model = bl * cnModel(f, p.meas);
                double[] m = line(points, FIT_DEG, p -> p.cmd, p -> bl * cnModel(f, p.cmd));
                cndModel = m == null ? Double.NaN : m[0];
            }
            // The two halves' mean takes out a zero offset.
            double at10 = 0.5 * (at(10) - at(-10));
            double[] near = line(points, 5, p -> p.meas, p -> p.cn);
            if (near != null) lift10 = at10 / (near[0] * Math.toRadians(10));
            double area = 0.5 * ROOT_MM * heightMm * 1e-6;
            n10Mn = at10 * 0.5 * 1.204 * 121 * area * 1000;
            double sx = 0;
            int nx = 0;
            for (Point p : points) {
                if (Math.abs(p.cmd) >= 5 && !Double.isNaN(p.xCpMm)) {
                    sx += p.xCpMm;
                    nx++;
                }
                if (Math.abs(p.cmd) >= DEG_MAX - 0.01 && !Double.isNaN(p.xCpMm)) hinge15 = Double.isNaN(hinge15) ? Math.abs(p.nMn * p.xCpMm) : 0.5 * (hinge15 + Math.abs(p.nMn * p.xCpMm));
            }
            if (nx > 0) xCpMm = sx / nx;
        }

        /** CN at a measured angle, interpolated. */
        double at(double deg) {
            for (int i = 1; i < points.size(); i++) {
                Point a = points.get(i - 1), b = points.get(i);
                if ((a.meas - deg) * (b.meas - deg) <= 0 && a.meas != b.meas) return a.cn + (b.cn - a.cn) * (deg - a.meas) / (b.meas - a.meas);
            }
            return Double.NaN;
        }

        public String text() {
            StringBuilder s = new StringBuilder(label + (fromLog ? "" : " (simulated)") + ": ");
            if (!Double.isNaN(v)) s.append(String.format(Locale.ROOT, "%.1f m/s, q %.1f Pa%s. ", v, q, Double.isNaN(re) ? "" : String.format(Locale.ROOT, ", Re %,.0f", re)));
            s.append(String.format(Locale.ROOT, "control authority %.3f per rad (standard error %.3f)", cnd, cndSe));
            if (!Double.isNaN(cndModel)) s.append(String.format(Locale.ROOT, ", predicted %.3f (%+.1f%%)", cndModel, 100 * (cndModel / cnd - 1)));
            s.append(String.format(Locale.ROOT, ". %.1f mN at 10 deg and 11 m/s, %.2f of a straight line", n10Mn, lift10));
            if (!Double.isNaN(xCpMm)) s.append(String.format(Locale.ROOT, "; centre of pressure %.1f mm behind the hinge", xCpMm));
            if (!Double.isNaN(hinge15)) s.append(String.format(Locale.ROOT, "; hinge moment %.0f mN mm at 15 deg", hinge15));
            return s.append(".").append(note.isEmpty() ? "" : " " + note).toString();
        }
    }

    /** {slope per radian, intercept, standard error, r2} over |cmd| up to the limit, or null with under 5 points. */
    private static double[] line(List<Point> pts, double limit, java.util.function.ToDoubleFunction<Point> xDeg, java.util.function.ToDoubleFunction<Point> yf) {
        double sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0;
        int n = 0;
        for (Point p : pts) {
            if (Math.abs(p.cmd) > limit + 1e-9) continue;
            double x = Math.toRadians(xDeg.applyAsDouble(p)), y = yf.applyAsDouble(p);
            if (Double.isNaN(x) || Double.isNaN(y)) continue;
            sx += x;
            sy += y;
            sxx += x * x;
            sxy += x * y;
            syy += y * y;
            n++;
        }
        double vx = sxx - sx * sx / n, vy = syy - sy * sy / n, vxy = sxy - sx * sy / n;
        if (n < 5 || vx <= 0) return null;
        double b = vxy / vx, res = Math.max(0, vy - b * vxy);
        return new double[]{b, (sy - b * sx) / n, Math.sqrt(res / (n - 2) / vx), vy <= 0 ? 1 : 1 - res / vy};
    }

    /** Fan on, tare, 61 steps of 3 s with the last 2 s averaged, tare again, and the study's reduction. Null when cancelled. */
    public static Sweep sweep(Rig rig, Section sec, double heightMm, int print, double fanPct, boolean up, ProgressListener progress) {
        Fin f = fin(sec, heightMm);
        double scatter = rig.print(sec, heightMm, print), tC = rig.tC + (rig.perfect ? 0 : 0.2);
        rig.fore.dT = rig.aft.dT = tC - rig.tC;
        double v = rig.vMax * Math.pow(fanPct / 100, 0.92) * 1.02, rho = airDensity(rig.pPa, tC, rig.rh), q = 0.5 * rho * v * v;
        double column = q / (RHO_WATER * G * MANO_SIN) * 1000;
        Sweep s = new Sweep();
        s.section = sec;
        s.heightMm = heightMm;
        s.print = print;
        s.up = up;
        s.fanPct = fanPct;
        s.label = String.format(Locale.ROOT, "%s, %.0f mm, print %d, %s", sec.label, heightMm, print, up ? "upward sweep" : "downward sweep");
        s.manoMm = rig.perfect ? column : Math.round((column + rig.noise(0.35)) * 2) / 2.0;
        s.q = RHO_WATER * G * MANO_SIN * s.manoMm / 1000;
        s.rho = rho;
        s.v = Math.sqrt(2 * s.q / rho);
        s.re = rho * v * 0.040 / viscosity(tC);
        double area = f.areaM2(), bl = floorFactor(heightMm, v), gust = 0, phi = Math.exp(-0.1 / 0.3);
        int n = (int) Math.round(2 * DEG_MAX / DEG_STEP) + 1;
        double tf = rig.fore.average(0, 30, 0), ta = rig.aft.average(0, 30, 0), prev = up ? -DEG_MAX - DEG_STEP : DEG_MAX + DEG_STEP;
        double[][][] g = new double[n][][];
        for (int i = 0; i < n; i++) {
            if (Thread.currentThread().isInterrupted()) return null;
            double cmd = (up ? 1 : -1) * (-DEG_MAX + DEG_STEP * i);
            double hinge = cn(f, cmd, s.re, scatter)[0] * q * area * 1000 * bl * f.xCpMm;
            // Air load holds the gear against one side of its play; with none, the last move does.
            double real = cmd * rig.servoGain + rig.servoTrim - rig.backlash / 2 * Math.signum(Math.abs(hinge) > 0.08 ? hinge : cmd - prev) + rig.noise(0.02);
            prev = cmd;
            Point p = new Point();
            p.cmd = cmd;
            p.real = real;
            g[i] = new double[2][DWELL - SKIP];
            double angle = 0;
            for (int k = 0; k < DWELL; k++) {
                gust = phi * gust + Math.sqrt(1 - phi * phi) * rig.noise(rig.turbulence);
                double[] c = cn(f, real, s.re, scatter);
                double mN = c[0] * q * (1 + gust) * (1 + gust) * (1 + 2 * blockage(heightMm, real)) * area * 1000 * bl * (1 + rig.noise(0.006));
                double[] l = rig.loads(mN, c[1], f.yCpMm);
                double fg = rig.fore.read(l[0]), ag = rig.aft.read(l[1]);
                if (k < SKIP) continue;
                g[i][0][k - SKIP] = fg;
                g[i][1][k - SKIP] = ag;
                double tooth = rig.perfect ? 0 : 0.03 * Math.sin(2 * Math.PI * real / 9 + rig.meshPhase), lsb = 360.0 / 4096;
                double sensor = 2 * (real + tooth - rig.angleZero) + rig.noise(0.02);
                angle += rig.perfect ? real : Math.round(sensor / lsb) * lsb / 2;
            }
            p.meas = angle / (DWELL - SKIP);
            s.points.add(p);
            if (progress != null) progress.onProgress(i + 1, n, 0);
        }
        double tf1 = rig.fore.average(0, 30, 0), ta1 = rig.aft.average(0, 30, 0);
        for (int i = 0; i < n; i++) {
            Point p = s.points.get(i);
            double w = (i + 0.5) / n, zf = tf + w * (tf1 - tf), za = ta + w * (ta1 - ta), sn = 0, snn = 0, sm = 0, sf = 0, sa = 0;
            int m = DWELL - SKIP;
            for (int k = 0; k < m; k++) {
                double fg = g[i][0][k] - zf, ag = g[i][1][k] - za, nk = rig.cal[0][0] * fg + rig.cal[0][1] * ag;
                sn += nk;
                snn += nk * nk;
                sm += rig.cal[1][0] * fg + rig.cal[1][1] * ag;
                sf += fg;
                sa += ag;
            }
            p.foreG = sf / m;
            p.aftG = sa / m;
            p.nMn = sn / m;
            p.seMn = Math.sqrt(Math.max(0, snn / m - p.nMn * p.nMn) / (m - 1));
            if (Math.abs(p.nMn) > 4 * p.seMn && Math.abs(p.nMn) > 0.5) p.xCpMm = sm / sn;
            p.cn = p.nMn / 1000 / (s.q * area * (1 + 2 * blockage(heightMm, p.meas)));
        }
        s.reduce();
        return s;
    }

    // ------------------------------------------------------------------ the campaign

    /** One fin's result over its prints and sweeps. */
    public static final class Row {
        public Section section;
        public double heightMm, cnd, ci95, model, lift10, n10Mn, xCpMm;
        public int sweeps;

        public String id() {
            return String.format(Locale.ROOT, "%s-H%.0f", section.code, heightMm);
        }
    }

    public static final class Campaign {
        /** Highest control authority first. */
        public final List<Row> rows = new ArrayList<>();
        public final List<Sweep> sweeps = new ArrayList<>();
        /** Check fin (NACA 0006, 30 mm), first and last pair of every session, percent off their median. */
        public final List<Double> checkPct = new ArrayList<>();
        /** Agreement in order between measured and predicted (Spearman), and the mean size of the error, percent. */
        public double rank, meanErrorPct;

        public String text() {
            StringBuilder s = new StringBuilder(String.format(Locale.ROOT, "Simulated campaign: %d fins, %d sweeps, fan 100%%.%n%-22s %9s %8s %9s %7s %8s%n",
                    rows.size(), sweeps.size(), "Fin", "CN/rad", "+/- 95%", "Predicted", "Error", "N at 10"));
            for (Row r : rows) {
                s.append(String.format(Locale.ROOT, "%-22s %9.3f %8.3f %9.3f %+6.1f%% %5.1f mN%n", r.section.label + ", " + Math.round(r.heightMm) + " mm", r.cnd, r.ci95, r.model,
                        100 * (r.model / r.cnd - 1), r.n10Mn));
            }
            double worst = 0;
            for (double c : checkPct) worst = Math.max(worst, Math.abs(c));
            return s.append(String.format(Locale.ROOT, "The prediction is off by %.1f%% on average and puts the fins in %s order (Spearman %.3f). Check fin: up to %.1f%% from its median (the study flags 2%%).",
                    meanErrorPct, rank > 0.99999 ? "the same" : rank > 0.98 ? "nearly the same" : "a different", rank, worst)).toString();
        }
    }

    /** The study's plan: every section and height, two prints, one sweep each way, in random order, eight sessions. Null when cancelled. */
    public static Campaign campaign(long seed, ProgressListener progress) {
        Campaign c = new Campaign();
        List<int[]> plan = new ArrayList<>();
        for (Section s : Section.values()) for (int h : HEIGHTS) for (int p = 1; p <= 2; p++) plan.add(new int[]{s.ordinal(), h, p});
        Rig rig = new Rig(seed, false);
        Collections.shuffle(plan, rig.rng);
        List<Double> check = new ArrayList<>();
        int done = 0, total = 2 * plan.size() + 32;
        for (int i = 0; i < plan.size(); i++) {
            boolean first = i % 5 == 0, last = i % 5 == 4;
            if (first) {
                Double k = checkFin(rig);
                if (k == null) return null;
                check.add(k);
                done += 2;
            }
            int[] p = plan.get(i);
            for (boolean up : new boolean[]{true, false}) {
                Sweep s = sweep(rig, Section.values()[p[0]], p[1], p[2], 100, up, null);
                if (s == null) return null;
                c.sweeps.add(s);
                if (progress != null) progress.onProgress(++done, total, 0);
            }
            if (last) {
                Double k = checkFin(rig);
                if (k == null) return null;
                check.add(k);
                done += 2;
                rig.tC += rig.noise(1);
            }
        }
        List<Double> sorted = new ArrayList<>(check);
        Collections.sort(sorted);
        double mid = 0.5 * (sorted.get((sorted.size() - 1) / 2) + sorted.get(sorted.size() / 2));
        for (double k : check) c.checkPct.add(100 * (k / mid - 1));
        for (Section s : Section.values()) {
            for (int h : HEIGHTS) {
                List<Sweep> mine = c.sweeps.stream().filter(x -> x.section == s && x.heightMm == h).toList();
                Row r = new Row();
                r.section = s;
                r.heightMm = h;
                r.sweeps = mine.size();
                r.cnd = mean(mine, x -> x.cnd);
                double var = 0;
                for (Sweep x : mine) var += Math.pow(x.cnd - r.cnd, 2);
                r.ci95 = 3.182 * Math.sqrt(var / (mine.size() - 1) / mine.size()); // t for 3 degrees of freedom
                r.model = mean(mine, x -> x.cndModel);
                r.lift10 = mean(mine, x -> x.lift10);
                r.n10Mn = mean(mine, x -> x.n10Mn);
                r.xCpMm = mean(mine, x -> x.xCpMm);
                c.rows.add(r);
                c.meanErrorPct += Math.abs(100 * (r.model / r.cnd - 1)) / 20;
            }
        }
        c.rank = spearman(c.rows.stream().mapToDouble(r -> r.cnd).toArray(), c.rows.stream().mapToDouble(r -> r.model).toArray());
        c.rows.sort((a, b) -> Double.compare(b.cnd, a.cnd));
        return c;
    }

    private static Double checkFin(Rig rig) {
        Sweep a = sweep(rig, Section.NACA0006, 30, 0, 100, true, null), b = a == null ? null : sweep(rig, Section.NACA0006, 30, 0, 100, false, null);
        return b == null ? null : 0.5 * (a.cnd + b.cnd);
    }

    private static double mean(List<Sweep> l, java.util.function.ToDoubleFunction<Sweep> f) {
        return l.stream().mapToDouble(f).average().orElse(Double.NaN);
    }

    static double spearman(double[] a, double[] b) {
        double[] x = ranks(a), y = ranks(b);
        double d = 0;
        for (int i = 0; i < x.length; i++) d += (x[i] - y[i]) * (x[i] - y[i]);
        int n = x.length;
        return 1 - 6 * d / (n * ((double) n * n - 1));
    }

    private static double[] ranks(double[] v) {
        double[] r = new double[v.length];
        for (int i = 0; i < v.length; i++) for (double w : v) if (w < v[i]) r[i]++;
        return r;
    }

    // ------------------------------------------------------------------ files

    /** In the balance firmware's own columns (wt_balance_daq 3.1), so one reader takes both. */
    public static String csv(Sweep s) {
        StringBuilder b = new StringBuilder(s.fromLog ? "" : "# SIMULATED by Arc-Sim's wind tunnel, not measured\n");
        b.append(String.format(Locale.ROOT, "# fin %s-P%d dir %s%n# R,deg_cmd,deg_meas,fore_g,aft_g,N_mN,xcp_mm,q_Pa,V_ms,CN%n", s.id(), s.print, s.up ? "s" : "r"));
        List<Point> pts = new ArrayList<>(s.points);
        if (!s.up) Collections.reverse(pts);
        for (Point p : pts) {
            b.append(String.format(Locale.ROOT, "R,%.1f,%.3f,%.4f,%.4f,%.3f,%s,%.2f,%.2f,%.5f%n", p.cmd, p.meas, p.foreG, p.aftG, p.nMn,
                    Double.isNaN(p.xCpMm) ? "nan" : String.format(Locale.ROOT, "%.2f", p.xCpMm), s.q, s.v, p.cn));
        }
        return b.toString();
    }

    public static String csv(Campaign c) {
        StringBuilder b = new StringBuilder("# SIMULATED by Arc-Sim's wind tunnel, not measured\nconfig,section,H_mm,sweeps,CNd_per_rad,CNd_ci95,CNd_predicted,CN10_over_linear,N10_mN_at_11ms,xcp_mm\n");
        for (Row r : c.rows) {
            b.append(String.format(Locale.ROOT, "%s,%s,%.0f,%d,%.4f,%.4f,%.4f,%.4f,%.2f,%.2f%n", r.id(), r.section.label, r.heightMm, r.sweeps, r.cnd, r.ci95, r.model, r.lift10, r.n10Mn, r.xCpMm));
        }
        return b.toString();
    }

    private static final Pattern FIN_ID = Pattern.compile("(?i)(FP|DW|N06|N12)[-_ ]?H(\\d{2})(?:[-_ ]?P(\\d))?");

    /**
     * A log from the bench: the firmware's "R" lines, whatever else is in the file. The fin is read from a name like
     * DW-H25-P2 in the file's first lines or its name; without one, there is no prediction to compare with.
     */
    public static Sweep readLog(File file) throws IOException {
        if (file.length() > 20_000_000) throw new IOException(file.getName() + " is too big for a balance log.");
        List<String> lines = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).lines().toList();
        Sweep s = new Sweep();
        s.fromLog = true;
        s.label = file.getName();
        StringBuilder head = new StringBuilder();
        double sq = 0, sv = 0;
        int nq = 0, nv = 0;
        for (String raw : lines) {
            String line = raw.trim();
            if (!line.startsWith("R,")) {
                if (line.startsWith("#") && head.length() < 4000) head.append(line).append('\n');
                continue;
            }
            String[] c = line.split(",");
            if (c.length < 10) continue;
            Point p = new Point();
            p.cmd = num(c[1]);
            p.meas = Double.isNaN(num(c[2])) ? p.cmd : num(c[2]);
            p.foreG = num(c[3]);
            p.aftG = num(c[4]);
            p.nMn = num(c[5]);
            p.xCpMm = num(c[6]);
            p.cn = num(c[9]);
            if (Double.isNaN(p.cmd) || Double.isNaN(p.cn)) continue;
            double q = num(c[7]), v = num(c[8]);
            if (!Double.isNaN(q)) {
                sq += q;
                nq++;
            }
            if (!Double.isNaN(v)) {
                sv += v;
                nv++;
            }
            s.points.add(p);
        }
        if (s.points.size() < 5) {
            throw new IOException(file.getName() + " has no sweep in it. It needs the balance's result lines, R,deg_cmd,deg_meas,..., with the manometer reading typed in (m) so CN is filled.");
        }
        s.up = s.points.get(0).cmd < s.points.get(s.points.size() - 1).cmd;
        if (nq > 0) s.q = sq / nq;
        if (nv > 0) s.v = sv / nv;
        Matcher m = FIN_ID.matcher(head + "\n" + file.getName());
        if (m.find()) {
            double h = Double.parseDouble(m.group(2));
            for (Section x : Section.values()) if (x.code.equalsIgnoreCase(m.group(1)) && h >= MIN_HEIGHT && h <= MAX_HEIGHT) s.section = x;
            if (s.section != null) s.heightMm = h;
            if (m.group(3) != null) s.print = Integer.parseInt(m.group(3));
        }
        if ((head + file.getName()).matches("(?is).*(synthetic|simulated|generat|noise \\d|\\bSYN_|\\bSIM_).*")) s.note = "The file says it is simulated, not measured.";
        s.reduce();
        if (Double.isNaN(s.cnd)) throw new IOException(file.getName() + " needs at least 5 angles within 10 degrees of zero.");
        return s;
    }

    private static double num(String t) {
        try {
            return Double.parseDouble(t.trim());
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** "NACA 0012", "wedge", "flat plate" and the study's codes; null if it names none. */
    public static Section find(String text) {
        String t = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (t.contains("0012") || t.contains("n12")) return Section.NACA0012;
        if (t.contains("0006") || t.contains("n06")) return Section.NACA0006;
        if (t.contains("wedge") || t.contains("diamond")) return Section.DOUBLE_WEDGE;
        if (t.contains("flat") || t.contains("plate")) return Section.FLAT_PLATE;
        return Arrays.stream(Section.values()).filter(s -> t.equals(s.code.toLowerCase(Locale.ROOT))).findFirst().orElse(null);
    }
}
