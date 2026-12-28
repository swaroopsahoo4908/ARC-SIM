package com.arc.sim.cfd;

import java.util.ArrayList;
import java.util.List;

/**
 * Fast subsonic aerodynamics for a finned body of revolution, in seconds:
 * <ul>
 *   <li>Body pressure field: Hess-Smith axisymmetric source panels (ring sources integrated numerically), with a
 *       cylindrical extension behind the base standing in for the separated wake.</li>
 *   <li>Boundary layer: Thwaites (Rott-Crabtree axisymmetric form) to transition (Michel criterion or a roughness
 *       Reynolds number), then Head's entrainment method with Ludwieg-Tillmann skin friction and a rough-wall floor.
 *       Body drag from the base momentum thickness by Squire-Young; base drag from Hoerner's correlation.</li>
 *   <li>Fins: vortex-lattice lift slope and centre of pressure, Barrowman body interference, skin friction with a
 *       thickness form factor and trailing-edge base drag.</li>
 *   <li>Normal force and centre of pressure: slender-body terms for the nose and transitions (Barrowman's general
 *       volume form), fins from the lattice, and Jorgensen crossflow body lift at angle of attack.</li>
 * </ul>
 * Compressibility: Prandtl-Glauert on pressure and lift terms, Mach scaling on skin friction. Valid to about M 0.8.
 */
public final class FastAero {

    public static final class Options {
        public double roughness = 20e-6;      // equivalent sand-grain roughness, m (FDM PLA print: 10 to 50 um)
        public boolean trippedAtNose = false; // force turbulent flow from the tip
        public double criticalRoughnessRe = 600;
        public int bodyPanels = 140;
        public double crossflowCd = 1.2, crossflowEta = 0.65;
    }

    public static final class Result {
        public double mach, velocity, reynoldsL;
        public double cd, cdBodyFriction, cdBase, cdFinFriction, cdFinPressure, cdAppendages;
        public double cnAlpha, xcp, cnAlphaNose, cnAlphaTransitions, cnAlphaFins, xcpFins, finCLaWing;
        public double transitionX, separationX = Double.NaN;
        public double baseTheta, baseH;
        public double[] sx, sr, cp, ue, cf;   // along the body surface (collocation points)
        public List<String> notes = new ArrayList<>();
    }

    private final BodyProfile body;
    private FinSpec fins;
    private Options opt;
    private final List<double[]> appendages; // x, protrusion height, frontal area

    // Panel geometry (body + wake extension).
    private double[] px0, pr0, px1, pr1, cx, cr, nx, nr, tx, tr, len;
    private int nBody, nTot;
    private double[][] An, At; // normal and tangential influence per unit source strength
    private double[] sigma;

    public FastAero(BodyProfile body, FinSpec fins, List<double[]> appendages, Options opt) {
        this.body = body;
        this.fins = fins;
        this.opt = opt == null ? new Options() : opt;
        this.appendages = appendages == null ? List.of() : appendages;
        buildPanels();
        solvePanels();
    }

    private FastAero(FastAero base) {
        body = base.body;
        appendages = base.appendages;
        px0 = base.px0; pr0 = base.pr0; px1 = base.px1; pr1 = base.pr1;
        cx = base.cx; cr = base.cr; nx = base.nx; nr = base.nr; tx = base.tx; tr = base.tr; len = base.len;
        nBody = base.nBody;
        nTot = base.nTot;
        An = base.An;
        At = base.At;
        sigma = base.sigma;
    }

    /** Same body panel solution with different fins and options (the body potential flow does not depend on them). */
    public FastAero with(FinSpec newFins, Options newOptions) {
        FastAero f = new FastAero(this);
        f.fins = newFins;
        f.opt = newOptions == null ? opt : newOptions;
        return f;
    }

    public FinSpec fins() {
        return fins;
    }

    public Options options() {
        return opt;
    }

    // ------------------------------------------------------------------------------------------------- panels

    private void buildPanels() {
        double L = body.length, rb = body.baseRadius;
        List<double[]> nodes = new ArrayList<>();
        int n = opt.bodyPanels;
        // Cosine clustering toward the tip and the base, plus extra nodes near joints.
        for (int k = 0; k <= n; k++) {
            double t = 0.5 * (1 - Math.cos(Math.PI * k / n));
            double x = L * t;
            nodes.add(new double[]{x, body.radius(x)});
        }
        for (double j : body.joints) {
            for (double d : new double[]{-0.004, 0, 0.004}) {
                double x = j + d * L;
                if (x > 0 && x < L) nodes.add(new double[]{x, body.radius(x)});
            }
        }
        nodes.sort((a, b) -> Double.compare(a[0], b[0]));
        List<double[]> clean = new ArrayList<>();
        for (double[] p : nodes) {
            if (!clean.isEmpty() && p[0] - clean.get(clean.size() - 1)[0] < 1e-5 * L) continue;
            clean.add(p);
        }
        nBody = clean.size() - 1;
        // Wake extension: base radius continued 10 body lengths, geometric spacing.
        double step = Math.max(L - clean.get(clean.size() - 2)[0], 1e-3 * L);
        double x = L;
        List<double[]> wake = new ArrayList<>();
        while (x < 11 * L) {
            x += step;
            step *= 1.18;
            wake.add(new double[]{x, rb});
        }
        List<double[]> all = new ArrayList<>(clean);
        all.addAll(wake);
        nTot = all.size() - 1;
        px0 = new double[nTot];
        pr0 = new double[nTot];
        px1 = new double[nTot];
        pr1 = new double[nTot];
        cx = new double[nTot];
        cr = new double[nTot];
        nx = new double[nTot];
        nr = new double[nTot];
        tx = new double[nTot];
        tr = new double[nTot];
        len = new double[nTot];
        for (int k = 0; k < nTot; k++) {
            double[] a = all.get(k), b = all.get(k + 1);
            px0[k] = a[0];
            pr0[k] = a[1];
            px1[k] = b[0];
            pr1[k] = b[1];
            cx[k] = 0.5 * (a[0] + b[0]);
            cr[k] = 0.5 * (a[1] + b[1]);
            double dx = b[0] - a[0], dr = b[1] - a[1];
            len[k] = Math.hypot(dx, dr);
            tx[k] = dx / len[k];
            tr[k] = dr / len[k];
            nx[k] = -tr[k];    // outward normal (body above the axis, panels run tip to tail)
            nr[k] = tx[k];
        }
    }

    /** Velocity (u, v_r) at (x, r) induced by panel j with unit source density. */
    private double[] induced(int j, double x, double r, boolean self) {
        double dist = Math.hypot(x - cx[j], r - cr[j]);
        boolean near = self || dist < 3 * len[j];
        int ns = self ? 24 : near ? 12 : 4;
        int nt = self ? 96 : near ? 64 : 24;
        double[] gs = GAUSS_X[ns], gw = GAUSS_W[ns];
        double u = 0, v = 0;
        for (int a = 0; a < ns; a++) {
            double s = 0.5 * (gs[a] + 1);
            double xq = px0[j] + s * (px1[j] - px0[j]);
            double rq = pr0[j] + s * (pr1[j] - pr0[j]);
            double ws = 0.5 * gw[a] * len[j] * rq;
            for (int b = 0; b < nt; b++) {
                double th = Math.PI * (b + 0.5) / nt;
                double c = Math.cos(th), sn = Math.sin(th);
                double dx = x - xq, dy = r - rq * c, dz = -rq * sn;
                double R2 = dx * dx + dy * dy + dz * dz;
                double inv = 1.0 / (R2 * Math.sqrt(R2));
                double w = ws * (Math.PI / nt) * 2; // both halves of the ring
                u += dx * inv * w;
                v += dy * inv * w;
            }
        }
        double k = 1.0 / (4 * Math.PI);
        return new double[]{u * k, v * k};
    }

    private void solvePanels() {
        int n = nTot;
        An = new double[n][n];
        At = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double[] vel = induced(j, cx[i], cr[i], i == j);
                An[i][j] = vel[0] * nx[i] + vel[1] * nr[i];
                At[i][j] = vel[0] * tx[i] + vel[1] * tr[i];
            }
            An[i][i] += 0.5;
        }
        double[][] a = new double[n][];
        double[] rhs = new double[n];
        for (int i = 0; i < n; i++) {
            a[i] = An[i].clone();
            rhs[i] = -nx[i]; // unit freestream along +x
        }
        sigma = gauss(a, rhs);
    }

    /** Surface speed ratio Ue/V at body collocation points (incompressible). */
    private double[] surfaceSpeed() {
        double[] ue = new double[nBody];
        for (int i = 0; i < nBody; i++) {
            double ut = tx[i];
            for (int j = 0; j < nTot; j++) ut += At[i][j] * sigma[j];
            ue[i] = Math.abs(ut);
        }
        return ue;
    }

    // ------------------------------------------------------------------------------------------------- analysis

    /** Full analysis at a speed, altitude conditions and Mach number. */
    public Result analyse(double velocity, Atmosphere atm) {
        Result res = new Result();
        double nu = atm.kinematicViscosity;
        double mach = velocity / atm.speedOfSound;
        res.mach = mach;
        res.velocity = velocity;
        res.reynoldsL = velocity * body.length / nu;
        if (mach > 0.8) res.notes.add(String.format("Mach %.2f is past the subsonic range of this model.", mach));
        double beta = Math.sqrt(Math.max(1 - mach * mach, 0.04));
        double frictionMach = Math.pow(1 + 0.144 * mach * mach, -0.65);
        double aRef = body.refArea;

        double[] ueRatio = surfaceSpeed();
        res.sx = new double[nBody];
        res.sr = new double[nBody];
        res.cp = new double[nBody];
        res.ue = new double[nBody];
        res.cf = new double[nBody];
        for (int i = 0; i < nBody; i++) {
            res.sx[i] = cx[i];
            res.sr[i] = cr[i];
            double cpi = 1 - ueRatio[i] * ueRatio[i];
            res.cp[i] = cpi / beta;
            res.ue[i] = ueRatio[i] * velocity;
        }

        // ---------------- boundary layer
        double[] s = new double[nBody];
        for (int i = 1; i < nBody; i++) s[i] = s[i - 1] + Math.hypot(cx[i] - cx[i - 1], cr[i] - cr[i - 1]);
        // A trip is applied just behind the stagnation region (2% of the length), where a turbulent layer can exist.
        double tripX = opt.trippedAtNose ? 0.02 * body.length : Double.POSITIVE_INFINITY;
        boolean turbulent = false;
        double theta = 0, H = 2.59, thwaitesIntegral = 0, xTurbStart = 0;
        double H1 = 0;
        res.transitionX = Double.NaN;
        double sepX = Double.NaN;
        // The speed at the edge of the layer. A layer about to separate can't follow the ideal-flow speed down a corner:
        // the pressure recovers only as fast as holds H at H_SEP, and the edge speed meets the ideal one further on.
        // Followed blindly, a sharp boattail multiplied theta (and the friction drag) by ten to a thousand.
        double edge = Double.NaN;
        for (int i = 0; i < nBody; i++) {
            double ue = Math.max(res.ue[i], 1e-3 * velocity);
            double r = Math.max(cr[i], 1e-6);
            double ds = i == 0 ? s[0] + 0.5 * len[0] : s[i] - s[i - 1];
            double dUe = i == 0 ? 0 : (res.ue[i] - res.ue[i - 1]) / Math.max(ds, 1e-12);
            double cf;
            if (!turbulent) {
                double uePrev = i == 0 ? ue : Math.max(res.ue[i - 1], 1e-3 * velocity);
                double rPrev = i == 0 ? r : Math.max(cr[i - 1], 1e-6);
                if (i == 0) {
                    // Near the tip Ue and r both grow linearly with s, so the integral of Ue^5 r^2 is s Ue^5 r^2 / 8.
                    thwaitesIntegral += ds * Math.pow(ue, 5) * r * r / 8;
                } else {
                    thwaitesIntegral += 0.5 * ds * (Math.pow(ue, 5) * r * r + Math.pow(uePrev, 5) * rPrev * rPrev);
                }
                theta = Math.sqrt(0.45 * nu * thwaitesIntegral / (r * r * Math.pow(ue, 6)));
                double lam = theta * theta * dUe / nu;
                lam = Math.max(-0.1, Math.min(0.1, lam));
                double ell;
                if (lam >= 0) {
                    ell = 0.22 + 1.57 * lam - 1.8 * lam * lam;
                    H = 2.61 - 3.75 * lam + 5.24 * lam * lam;
                } else {
                    ell = 0.22 + 1.402 * lam + 0.018 * lam / (lam + 0.107);
                    H = 2.088 + 0.0731 / (lam + 0.14);
                }
                cf = 2 * nu * ell / (ue * theta);
                double reX = ue * cx[i] / nu, reTh = ue * theta / nu;
                boolean michel = reX > 1e4 && reTh > 1.174 * (1 + 22400 / reX) * Math.pow(reX, 0.46);
                boolean rough = ue * opt.roughness / nu > opt.criticalRoughnessRe;
                boolean lamSep = lam <= -0.09;
                boolean trip = cx[i] >= tripX;
                if (michel || rough || lamSep || trip) {
                    turbulent = true;
                    res.transitionX = cx[i];
                    xTurbStart = cx[i];
                    H = 1.4;
                    if (lamSep) res.notes.add(String.format("Laminar separation bubble assumed to trip at x = %.3f m.", cx[i]));
                }
                H1 = h1OfH(H);
            } else {
                if (theta <= 0) {
                    // Tripped at the tip: start from a small turbulent momentum thickness.
                    theta = 1e-6;
                    H = 1.4;
                    H1 = h1OfH(H);
                }
                // Head's method, integrated with sub-steps (RK2) across the panel spacing.
                int sub = 8;
                double h = ds / sub;
                double uePrev = i == 0 ? ue : Math.max(res.ue[i - 1], 1e-3 * velocity);
                double rPrev = i == 0 ? r : Math.max(cr[i - 1], 1e-6);
                if (Double.isNaN(edge)) edge = uePrev;
                double dr = (r - rPrev) / Math.max(ds, 1e-12), xt = Math.max(cx[i] - xTurbStart, 1e-4);
                boolean held = false;
                for (int k = 0; k < sub; k++) {
                    double f0 = (double) k / sub, f1 = (k + 0.5) / sub;
                    double g = (lerp(uePrev, ue, (k + 1.0) / sub) - edge) / Math.max(h, 1e-12);
                    double[] d2 = step(theta, H1, edge, g, lerp(rPrev, r, f0), lerp(rPrev, r, f1), dr, nu, xt, h);
                    if (H1 + h * d2[1] < H1_SEP) {
                        double steepest = holdSlope(theta, edge, nu, xt);
                        if (g < steepest) {
                            g = steepest;
                            held = true;
                            d2 = step(theta, H1, edge, g, lerp(rPrev, r, f0), lerp(rPrev, r, f1), dr, nu, xt, h);
                        }
                    }
                    theta = Math.max(1e-8, theta + h * d2[0]);
                    H1 = Math.max(H1_SEP, H1 + h * d2[1]);
                    edge = Math.max(1e-3 * velocity, edge + h * g);
                }
                H = hOfH1(H1);
                cf = turbCf(theta, H, edge, nu, xt);
                if (held && Double.isNaN(sepX) && cx[i] < 0.98 * body.length && cx[i] > 0.05 * body.length) {
                    sepX = cx[i];
                    res.notes.add(String.format("Turbulent separation predicted at x = %.3f m (H = %.2f).", cx[i], H));
                }
            }
            res.cf[i] = cf * frictionMach;
        }
        res.separationX = sepX;
        res.baseTheta = theta;
        res.baseH = H;
        double ueBase = (Double.isNaN(edge) ? res.ue[nBody - 1] : edge) / velocity;
        double rb = body.baseRadius;
        double cdSY = 4 * Math.PI * rb * theta * Math.pow(Math.max(ueBase, 0.3), (H + 5) / 2) / aRef;
        res.cdBodyFriction = cdSY * frictionMach;
        double aBase = Math.PI * rb * rb;
        if (aBase > 1e-12) {
            double cdForeBase = Math.max(res.cdBodyFriction * aRef / aBase, 1e-3);
            // Hoerner's incompressible base drag, scaled with Mach like Barrowman's subsonic fit 0.12 + 0.13 M^2.
            double cdBaseLocal = 0.029 / Math.sqrt(cdForeBase) * (1 + 0.13 / 0.12 * mach * mach);
            res.cdBase = cdBaseLocal * aBase / aRef;
        }

        // ---------------- fins
        if (fins != null && fins.count > 0 && fins.span > 0) {
            double c = fins.mac();
            double reC = velocity * c / nu;
            // Turbulent skin friction with a rough-wall floor (Schlichting); laminar run ahead of Re 5e5 only when
            // transition is natural and the roughness does not trip it (Prandtl-Schlichting mixed formula).
            double cfRough = Math.pow(1.89 + 1.62 * Math.log10(c / Math.max(opt.roughness, 1e-7)), -2.5);
            double cfTurb = Math.max(0.455 / Math.pow(Math.log10(reC), 2.58), opt.roughness > 0 ? cfRough : 0);
            double reCrit = 5e5;
            boolean roughTrip = velocity * opt.roughness / nu > opt.criticalRoughnessRe;
            double cfFin;
            if (opt.trippedAtNose || roughTrip) {
                cfFin = cfTurb;
            } else if (reC <= reCrit) {
                cfFin = 1.328 / Math.sqrt(reC);
            } else {
                double cfTurbCrit = Math.max(0.455 / Math.pow(Math.log10(reCrit), 2.58), opt.roughness > 0 ? cfRough : 0);
                cfFin = cfTurb - reCrit / reC * (cfTurbCrit - 1.328 / Math.sqrt(reCrit));
            }
            cfFin *= frictionMach;
            double tc = fins.thickness / c;
            double ff = 1 + 2 * tc + 60 * Math.pow(tc, 4);
            double wetted = fins.count * 2 * fins.area();
            res.cdFinFriction = cfFin * ff * wetted / aRef;
            double teArea = fins.count * fins.teThickness * fins.span;
            double leArea = fins.count * fins.thickness * fins.span;
            // Leading edge, on its frontal area times cos^2 of the LE sweep: rounded (1 - M^2)^-0.417 - 1 (Barrowman,
            // as in the OpenRocket technical documentation, subsonic); square, Hoerner's 0.8.
            // Blunt trailing edge: the base-drag fit 0.12 + 0.13 M^2 on its frontal area.
            double leSweep = Math.atan2(fins.sweep, fins.span);
            double cos2 = Math.cos(leSweep) * Math.cos(leSweep);
            double cdLe = fins.roundedLeadingEdge ? Math.pow(1 - mach * mach, -0.417) - 1 : 0.8;
            res.cdFinPressure = ((0.12 + 0.13 * mach * mach) * teArea + cdLe * cos2 * leArea) / aRef;
            double[] vlm = vortexLattice(beta);
            res.finCLaWing = vlm[0];
            double ktb = 1 + fins.bodyRadius / (fins.span + fins.bodyRadius);
            // N fins act as N/2 single fins at their best roll orientation (Barrowman: sum of sin^2 over the fins = N/2).
            res.cnAlphaFins = fins.count / 2.0 * vlm[0] * fins.area() / aRef * ktb;
            res.xcpFins = fins.rootLeadingEdgeX + vlm[1];
        }
        // ---------------- appendages (rail buttons, lugs): protuberance drag in the boundary layer
        for (double[] ap : appendages) {
            double x = Math.max(ap[0], 1e-3), h = ap[1], frontal = ap[2];
            double delta = 0.37 * x / Math.pow(velocity * x / nu, 0.2);
            double cdp = 0.8 * Math.pow(Math.min(1, h / Math.max(delta, 1e-6)), 0.33);
            res.cdAppendages += cdp * frontal / aRef;
        }
        res.cd = res.cdBodyFriction + res.cdBase + res.cdFinFriction + res.cdFinPressure + res.cdAppendages;

        // ---------------- normal force slope and centre of pressure
        // Slender-body theory: CN_alpha = (2 / Aref) dA/dx integrated, CP moment = (2 / Aref) x dA/dx integrated.
        // Over a section from x0 to x1 that is 2 (A1 - A0) / Aref at x = (x1 A1 - x0 A0 - V) / (A1 - A0), which is
        // Barrowman's form for noses, shoulders and boattails.
        double xNose = body.joints.isEmpty() ? body.length : body.joints.get(0);
        double[] nose = slenderSection(0, xNose, aRef);
        double[] rest = slenderSection(xNose, body.length, aRef);
        // Slender-body normal force is independent of Mach number (no Prandtl-Glauert factor).
        res.cnAlphaNose = nose[0];
        res.cnAlphaTransitions = rest[0];
        double sum = nose[0] + rest[0];
        double mom = nose[1] + rest[1];
        sum += res.cnAlphaFins;
        mom += res.cnAlphaFins * res.xcpFins;
        res.cnAlpha = sum;
        res.xcp = sum > 0 ? mom / sum : Double.NaN;
        return res;
    }

    /** Normal force coefficient and CP at an angle of attack, including Jorgensen crossflow body lift. */
    public double[] normalForce(Result r, double alphaRad) {
        double lin = r.cnAlpha * Math.sin(alphaRad) * Math.cos(alphaRad);
        double planform = 0, planMoment = 0;
        double[] xs = body.xs(), rs = body.rs();
        for (int k = 1; k < xs.length; k++) {
            double a = (rs[k] + rs[k - 1]) * (xs[k] - xs[k - 1]);
            planform += a;
            planMoment += a * 0.5 * (xs[k] + xs[k - 1]);
        }
        double cross = opt.crossflowEta * opt.crossflowCd * planform / body.refArea * Math.sin(alphaRad) * Math.sin(alphaRad);
        double cn = lin + cross;
        double xcp = cn > 0 ? (lin * r.xcp + cross * planMoment / planform) / cn : r.xcp;
        return new double[]{cn, xcp};
    }

    /** {CN_alpha, CN_alpha * x_cp} of the body between x0 and x1 by slender-body theory. */
    private double[] slenderSection(double x0, double x1, double aRef) {
        double a0 = Math.PI * Math.pow(body.radius(x0), 2), a1 = Math.PI * Math.pow(body.radius(x1), 2);
        double v = sectionVolume(body.xs(), body.rs(), x0, x1);
        double cn = 2 * (a1 - a0) / aRef;
        double m = 2 * (x1 * a1 - x0 * a0 - v) / aRef;
        return new double[]{cn, m};
    }

    private static double sectionVolume(double[] xs, double[] rs, double x0, double x1) {
        double v = 0;
        for (int k = 1; k < xs.length; k++) {
            double a = Math.max(xs[k - 1], x0), b = Math.min(xs[k], x1);
            if (b <= a) continue;
            double ra = interp(xs, rs, a), rb = interp(xs, rs, b);
            v += Math.PI * (ra * ra + ra * rb + rb * rb) / 3 * (b - a);
        }
        return v;
    }

    private static double interp(double[] xs, double[] rs, double x) {
        for (int k = 1; k < xs.length; k++) {
            if (x <= xs[k]) {
                double t = (x - xs[k - 1]) / Math.max(xs[k] - xs[k - 1], 1e-15);
                return rs[k - 1] + t * (rs[k] - rs[k - 1]);
            }
        }
        return rs[rs.length - 1];
    }

    // ------------------------------------------------------------------------------------------------- VLM

    /**
     * Lift slope (per radian, referenced to the two-fin planform) and centre of pressure (from the root leading
     * edge) of two fins joined at the root, by a horseshoe vortex lattice on the Prandtl-Glauert stretched planform.
     */
    public double[] vortexLattice(double beta) {
        int nc = 8, nsHalf = 10;
        int ns = 2 * nsHalf;
        double b = fins.span;
        // Spanwise stations with cosine spacing on each half.
        double[] y = new double[ns + 1];
        for (int k = 0; k <= ns; k++) y[k] = -b * Math.cos(Math.PI * k / ns);
        int n = nc * ns;
        double[] xa = new double[n], ya = new double[n], xb = new double[n], yb = new double[n], xc = new double[n], yc = new double[n];
        double[] area = new double[n];
        int idx = 0;
        for (int j = 0; j < ns; j++) {
            double y0 = y[j], y1 = y[j + 1], ym = 0.5 * (y0 + y1);
            for (int i = 0; i < nc; i++) {
                double f0 = (double) i / nc, f1 = (i + 1.0) / nc, fq = f0 + 0.25 / nc, fc = f0 + 0.75 / nc;
                xa[idx] = stretched(y0, fq, beta);
                ya[idx] = y0;
                xb[idx] = stretched(y1, fq, beta);
                yb[idx] = y1;
                xc[idx] = stretched(ym, fc, beta);
                yc[idx] = ym;
                area[idx] = (chord(ym) * (f1 - f0)) * (y1 - y0);
                idx++;
            }
        }
        double[][] A = new double[n][n];
        double[] rhs = new double[n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) A[i][j] = horseshoeW(xc[i], yc[i], xa[j], ya[j], xb[j], yb[j]);
            rhs[i] = -1.0; // unit angle of attack, unit speed: w = -alpha
        }
        double[] gam = gauss(A, rhs);
        double lift = 0, mom = 0, sArea = 0;
        for (int j = 0; j < n; j++) {
            double dy = yb[j] - ya[j];
            double l = gam[j] * dy;
            lift += l;
            // Bound vortex mid-point, back in physical (unstretched) coordinates.
            double xm = 0.5 * (xa[j] + xb[j]) * beta;
            mom += l * xm;
            sArea += area[j];
        }
        double cla = 2 * lift / sArea;  // CL per radian on the stretched planform at unit alpha
        double xcp = lift != 0 ? mom / lift : fins.rootChord * 0.25;
        return new double[]{cla, xcp};
    }

    private double chord(double y) {
        double eta = Math.abs(y) / fins.span;
        return fins.chordAt(eta);
    }

    /** Planform x (from root LE) at spanwise y and chord fraction f, stretched by 1/beta (Prandtl-Glauert). */
    private double stretched(double y, double f, double beta) {
        double eta = Math.abs(y) / fins.span;
        return (fins.leadingEdgeAt(eta) + f * fins.chordAt(eta)) / beta;
    }

    /** Downwash (z) at (x, y) from a unit horseshoe vortex with bound leg A-B and trailing legs to +infinity in x. */
    private static double horseshoeW(double x, double y, double xa, double ya, double xb, double yb) {
        return segW(x, y, xa, ya, xb, yb) + semiInfinite(x, y, xa, ya, -1) + semiInfinite(x, y, xb, yb, +1);
    }

    private static double segW(double x, double y, double x1, double y1, double x2, double y2) {
        // Biot-Savart for a finite segment in the z=0 plane, z-component at a point in the plane.
        double r1x = x - x1, r1y = y - y1, r2x = x - x2, r2y = y - y2;
        double cross = r1x * r2y - r1y * r2x;
        if (Math.abs(cross) < 1e-12) return 0;
        double r1 = Math.hypot(r1x, r1y), r2 = Math.hypot(r2x, r2y);
        double r0x = x2 - x1, r0y = y2 - y1;
        double dot = r0x * (r1x / r1 - r2x / r2) + r0y * (r1y / r1 - r2y / r2);
        return dot / (4 * Math.PI) * cross / (cross * cross);
    }

    private static double semiInfinite(double x, double y, double xv, double yv, int sgn) {
        // Leg from (xv, yv) toward +infinity along x induces w = (1 + dx / r) / (4 pi dy) at (x, y), dy = y - yv.
        // sgn +1: the leg leaves B toward infinity; sgn -1: the leg comes from infinity into A (opposite sense).
        double dy = y - yv;
        if (Math.abs(dy) < 1e-12) return 0;
        double dx = x - xv;
        double val = (1 + dx / Math.hypot(dx, dy)) / (4 * Math.PI * dy);
        return sgn > 0 ? val : -val;
    }

    // ------------------------------------------------------------------------------------------------- helpers

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static double h1OfH(double H) {
        return H <= 1.6 ? 3.3 + 0.8234 * Math.pow(H - 1.1, -1.287) : 3.3 + 1.5501 * Math.pow(H - 0.6778, -3.064);
    }

    /** The slopes at the middle of a step (RK2). */
    private double[] step(double theta, double h1, double ue, double dUe, double r0, double r1, double dr, double nu, double xTurb, double h) {
        double[] d = headRhs(theta, h1, ue, dUe, r0, dr, nu, xTurb);
        return headRhs(theta + 0.5 * h * d[0], h1 + 0.5 * h * d[1], ue + 0.5 * h * dUe, dUe, r1, dr, nu, xTurb);
    }

    /** Shape factor a turbulent layer separates at, and its H1. */
    private static final double H_SEP = 2.4, H1_SEP = h1OfH(H_SEP);

    /** The steepest slowing of the edge speed (negative, per metre) that leaves H at {@link #H_SEP}: Head's equation with dH1/ds = 0. */
    private double holdSlope(double theta, double ue, double nu, double xTurb) {
        double cf = turbCf(theta, H_SEP, ue, nu, xTurb), F = 0.0306 * Math.pow(H1_SEP - 3, -0.6169);
        return ue * (cf / 2 - F / H1_SEP) / (theta * (H_SEP + 1));
    }

    private static double hOfH1(double h1) {
        double d = Math.max(h1 - 3.3, 1e-6);
        return h1 < 5.3 ? 0.6778 + 1.1536 * Math.pow(d, -0.326) : 1.1 + 0.86 * Math.pow(d, -0.777);
    }

    private double turbCf(double theta, double H, double ue, double nu, double xTurb) {
        double reTh = Math.max(ue * theta / nu, 50);
        double lt = 0.246 * Math.pow(10, -0.678 * H) * Math.pow(reTh, -0.268);
        double rough = Math.pow(2.87 + 1.58 * Math.log10(Math.max(xTurb, 1e-4) / Math.max(opt.roughness, 1e-7)), -2.5);
        return Math.max(lt, opt.roughness > 0 ? rough : 0);
    }

    /** Head's method right-hand side: d(theta)/ds and d(H1)/ds, axisymmetric. */
    private double[] headRhs(double theta, double h1, double ue, double dUe, double r, double dr, double nu, double xTurb) {
        double H = hOfH1(h1);
        double cf = turbCf(theta, H, ue, nu, xTurb);
        double dTheta = cf / 2 - theta / ue * dUe * (H + 2) - theta / Math.max(r, 1e-6) * dr;
        double F = 0.0306 * Math.pow(Math.max(h1 - 3, 1e-6), -0.6169);
        // d(r ue theta H1)/ds = r ue F
        double d = r * ue * theta;
        double dd = dr * ue * theta + r * dUe * theta + r * ue * dTheta;
        double dH1 = (r * ue * F - h1 * dd) / Math.max(d, 1e-30);
        return new double[]{dTheta, dH1};
    }

    static double[] gauss(double[][] a, double[] b) {
        int n = b.length;
        double[] x = b.clone();
        for (int c = 0; c < n; c++) {
            int piv = c;
            for (int r = c + 1; r < n; r++) if (Math.abs(a[r][c]) > Math.abs(a[piv][c])) piv = r;
            double[] t = a[c];
            a[c] = a[piv];
            a[piv] = t;
            double tb = x[c];
            x[c] = x[piv];
            x[piv] = tb;
            double d = a[c][c];
            for (int r = c + 1; r < n; r++) {
                double f = a[r][c] / d;
                if (f == 0) continue;
                for (int k = c; k < n; k++) a[r][k] -= f * a[c][k];
                x[r] -= f * x[c];
            }
        }
        for (int r = n - 1; r >= 0; r--) {
            double s = x[r];
            for (int k = r + 1; k < n; k++) s -= a[r][k] * x[k];
            x[r] = s / a[r][r];
        }
        return x;
    }

    private static final double[][] GAUSS_X = new double[25][], GAUSS_W = new double[25][];

    static {
        for (int n : new int[]{4, 12, 24}) {
            double[][] xw = legendre(n);
            GAUSS_X[n] = xw[0];
            GAUSS_W[n] = xw[1];
        }
    }

    private static double[][] legendre(int n) {
        double[] x = new double[n], w = new double[n];
        for (int i = 0; i < n; i++) {
            double z = Math.cos(Math.PI * (i + 0.75) / (n + 0.5));
            for (int it = 0; it < 100; it++) {
                double p0 = 1, p1 = z;
                for (int k = 2; k <= n; k++) {
                    double p2 = ((2 * k - 1) * z * p1 - (k - 1) * p0) / k;
                    p0 = p1;
                    p1 = p2;
                }
                double dp = n * (z * p1 - p0) / (z * z - 1);
                double dz = p1 / dp;
                z -= dz;
                if (Math.abs(dz) < 1e-15) break;
            }
            double p0 = 1, p1 = z;
            for (int k = 2; k <= n; k++) {
                double p2 = ((2 * k - 1) * z * p1 - (k - 1) * p0) / k;
                p0 = p1;
                p1 = p2;
            }
            double dp = n * (z * p1 - p0) / (z * z - 1);
            x[i] = z;
            w[i] = 2 / ((1 - z * z) * dp * dp);
        }
        return new double[][]{x, w};
    }
}
