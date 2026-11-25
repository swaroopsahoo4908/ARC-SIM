package com.arc.sim.fin;

import java.util.Arrays;
import java.util.function.DoubleUnaryOperator;

/**
 * Unsteady incompressible flow past a fin section that rotates about its hinge, on an {@link OMesh2D}.
 *
 * <p>The mesh is fixed to the fin, so the equations are solved in the fin's rotating frame for the absolute
 * velocity (the formulation of OpenFOAM's SRFPimpleFoam, here with a time-varying rate):
 * <pre>
 *   dU/dt + div((U - W) U) + Omega x U = -grad p + div(nu_eff (grad U + grad U^T)),   div U = 0,
 *   W = Omega x r,  Omega = -d(delta)/dt  (deflection delta positive leading edge up)
 * </pre>
 * The fin surface moves with the frame (U = W on the wall), and the freestream, fixed in the tunnel, is turned into
 * fin axes: U_inf (cos delta, sin delta). Far-field faces take the freestream where it flows in and a fixed pressure
 * where it flows out.
 *
 * <p>Time stepping is second-order backward (BDF2) with PIMPLE outer iterations: momentum predictor, pressure
 * correction (SIMPLEC) with Rhie-Chow face fluxes along the centroid line, then Spalart-Allmaras (turbulent runs) or nothing
 * (laminar runs, the full Navier-Stokes equations with no model). Convection is upwind with a limited linear
 * correction (Barth-Jespersen), the same scheme family as the rest of the CFD tab.
 */
public final class AerofoilSolver {

    public static final class Settings {
        public double velocity = 11, nu = 1.5e-5;
        public boolean turbulent;
        /** Freestream nuTilda over nu for turbulent runs (3 is the standard fully turbulent value). */
        public double nuTildaRatio = 3;
        /** Spalart-Allmaras with the Bas-Cakmakcioglu algebraic transition model (SA-BCM); needs turbulent. */
        public boolean transition;
        /** Freestream turbulence intensity, percent (SA-BCM only: sets the critical Re_theta). */
        public double tu = 1.5;
        /** Point-vortex far field: the far-field velocity carries the circulation enclosed by the domain. */
        public boolean vortexFarField = true;
        /** Venkatakrishnan's smooth limiter instead of Barth-Jespersen (less clipping at smooth extrema). */
        public boolean smoothLimiter = true;
        public int outerIterations = 8;
        public double relaxU = 0.8, relaxP = 0.5, relaxNt = 0.8;
        public int momentumSweeps = 4, pressureMaxIter = 200;
        public double pressureRelTol = 0.01, continuityTol = 1e-7;
        public boolean parallel = true;
    }

    /** Forces at one instant. Coefficients per unit span on the chord; hinge moment positive nose-up. */
    public static final class Sample {
        public double time, delta, deltaRate, cn, ca, cl, cd, ch, continuity;
    }

    public final OMesh2D m;
    public final Settings s;
    private final int ni, nj, nc;
    public final double[] u, v, p, nt, nut;
    private final double[] uO, vO, ntO, uOO, vOO, ntOO;
    private final double[] fluxI, fluxJ;          // absolute volume flux through I and J faces (along the face normal)
    private final double[] gux, guy, gvx, gvy, gpx, gpy, gtx, gty;
    private final double[] aP, aE, aW, aN, aS, bU, bV, rAU, rAUc;
    private double time, dtPrev = -1, dt;
    private double delta, omega;                  // current deflection (rad) and frame rate (rad/s, counter-clockwise)
    private int step;

    private static final double CB1 = 0.1355, SIGMA = 2.0 / 3.0, CB2 = 0.622, KAPPA = 0.41, CW2 = 0.3, CW3 = 2.0,
            CV1 = 7.1, CS = 0.3;
    private static final double CW1 = CB1 / (KAPPA * KAPPA) + (1 + CB2) / SIGMA;

    public AerofoilSolver(OMesh2D mesh, Settings settings, double deltaDeg) {
        m = mesh;
        s = settings;
        ni = m.ni;
        nj = m.nj;
        nc = m.nc;
        u = new double[nc]; v = new double[nc]; p = new double[nc]; nt = new double[nc]; nut = new double[nc];
        uO = new double[nc]; vO = new double[nc]; ntO = new double[nc];
        uOO = new double[nc]; vOO = new double[nc]; ntOO = new double[nc];
        fluxI = new double[nc];
        fluxJ = new double[ni * (nj + 1)];
        gux = new double[nc]; guy = new double[nc]; gvx = new double[nc]; gvy = new double[nc];
        gpx = new double[nc]; gpy = new double[nc]; gtx = new double[nc]; gty = new double[nc];
        aP = new double[nc]; aE = new double[nc]; aW = new double[nc]; aN = new double[nc]; aS = new double[nc];
        bU = new double[nc]; bV = new double[nc]; rAU = new double[nc]; rAUc = new double[nc];
        delta = Math.toRadians(deltaDeg);
        double ui = s.velocity * Math.cos(delta), vi = s.velocity * Math.sin(delta);
        if (s.transition) s.nuTildaRatio = 0.02;     // SA-BCM freestream: 0.015 to 0.025 nu (NASA TMR)
        double nti = s.turbulent ? s.nuTildaRatio * s.nu : 0;
        Arrays.fill(u, ui);
        Arrays.fill(v, vi);
        Arrays.fill(nt, nti);
        for (int i = 0; i < ni; i++) {
            for (int j = 0; j < nj; j++) {
                int f = m.id(i, j);
                fluxI[f] = ui * m.isx[f] + vi * m.isy[f];
            }
            for (int j = 1; j <= nj; j++) {
                int f = m.fj(i, j);
                fluxJ[f] = ui * m.jsx[f] + vi * m.jsy[f];
            }
        }
        updateNut();
        System.arraycopy(u, 0, uO, 0, nc);
        System.arraycopy(v, 0, vO, 0, nc);
        System.arraycopy(nt, 0, ntO, 0, nc);
    }

    public double time() {
        return time;
    }

    public double deltaDeg() {
        return Math.toDegrees(delta);
    }

    // ------------------------------------------------------------------------------------------------- stepping

    /**
     * Advances one time step to t + dt with the deflection given by {@code deltaOfT} (radians as a function of
     * seconds). Returns the forces at the new time.
     */
    public Sample step(double dtStep, DoubleUnaryOperator deltaOfT) {
        dt = dtStep;
        double t1 = time + dt;
        double d1 = deltaOfT.applyAsDouble(t1);
        double eps = Math.min(1e-4, 0.5 * dt);
        double rate = (deltaOfT.applyAsDouble(t1 + eps) - deltaOfT.applyAsDouble(t1 - eps)) / (2 * eps);
        delta = d1;
        omega = -rate;
        // Shift time levels.
        System.arraycopy(uO, 0, uOO, 0, nc);
        System.arraycopy(vO, 0, vOO, 0, nc);
        System.arraycopy(ntO, 0, ntOO, 0, nc);
        System.arraycopy(u, 0, uO, 0, nc);
        System.arraycopy(v, 0, vO, 0, nc);
        System.arraycopy(nt, 0, ntO, 0, nc);
        boolean bdf2 = step > 0 && dtPrev > 0 && Math.abs(dtPrev - dt) < 1e-9 * dt;
        double cont = 0;
        for (int k = 0; k < s.outerIterations; k++) {
            gradients();
            if (k == 0) updateCirculation();
            momentum(bdf2);
            cont = pressure(bdf2);
            if (s.turbulent) {
                gradients();
                turbulence(bdf2);
                updateNut();
            }
            if (k > 0 && cont < s.continuityTol) break;
        }
        time = t1;
        dtPrev = dt;
        step++;
        Sample smp = forces();
        smp.continuity = cont;
        return smp;
    }

    // ------------------------------------------------------------------------------------------------- helpers

    private void loop(java.util.function.IntConsumer body) {
        if (s.parallel) com.arc.sim.CpuLimit.parallelFor(0, ni, body);
        else for (int i = 0; i < ni; i++) body.accept(i);
    }

    private int east(int i) {
        return i + 1 == ni ? 0 : i + 1;
    }

    private int west(int i) {
        return i == 0 ? ni - 1 : i - 1;
    }

    /** Frame velocity Omega x r at a point. */
    private double wx(double y) {
        return -omega * y;
    }

    private double wy(double x) {
        return omega * x;
    }

    /** Circulation enclosed by the domain (clockwise positive, m^2/s), lagged one outer iteration. */
    private double gamma;
    private double vortexX, vortexY;

    /** Far-field velocity at face f: the freestream in fin axes plus the point vortex of the enclosed circulation. */
    private double farU(int f) {
        double u0 = s.velocity * Math.cos(delta);
        if (!s.vortexFarField || gamma == 0) return u0;
        double dx = m.jfx[f] - vortexX, dy = m.jfy[f] - vortexY;
        return u0 + gamma / (2 * Math.PI * (dx * dx + dy * dy)) * dy;
    }

    private double farV(int f) {
        double v0 = s.velocity * Math.sin(delta);
        if (!s.vortexFarField || gamma == 0) return v0;
        double dx = m.jfx[f] - vortexX, dy = m.jfy[f] - vortexY;
        return v0 - gamma / (2 * Math.PI * (dx * dx + dy * dy)) * dx;
    }

    /** True when the far-field flow enters the domain through face f. */
    private boolean farInflow(int f) {
        return farU(f) * m.jsx[f] + farV(f) * m.jsy[f] < 0;
    }

    /**
     * Circulation enclosed by the outer boundary from the vorticity in the domain (Stokes), clockwise positive, and
     * its centroid. In steady flow this is the bound circulation; in unsteady flow it includes the shed wake still
     * inside the domain, which is what the far field sees.
     */
    private void updateCirculation() {
        if (!s.vortexFarField) return;
        double g = 0;
        for (int c = 0; c < nc; c++) g += (gvx[c] - guy[c]) * m.area[c];
        gamma = -g;
        // The vortex sits at the hinge-side quarter chord; at 25 chords the exact spot hardly matters.
        vortexX = (0.25 - m.hinge) * m.chord;
        vortexY = 0;
    }

    // ------------------------------------------------------------------------------------------------- gradients

    private void gradients() {
        loop(i -> {
            int e = east(i);
            for (int j = 0; j < nj; j++) {
                int c = m.id(i, j);
                double ux = 0, uy = 0, vx = 0, vy = 0, px = 0, py = 0, tx = 0, ty = 0;
                // West face (I face i) and east face (I face e), outward signs -1 and +1
                for (int side = 0; side < 2; side++) {
                    int f = side == 0 ? m.id(i, j) : m.id(e, j);
                    int o = side == 0 ? m.id(west(i), j) : m.id(e, j);
                    double sg = side == 0 ? -1 : 1;
                    double l = side == 0 ? 1 - m.ilam[f] : m.ilam[f];   // weight of cell c
                    double uf = l * u[c] + (1 - l) * u[o], vf = l * v[c] + (1 - l) * v[o];
                    double pf = l * p[c] + (1 - l) * p[o], tf = l * nt[c] + (1 - l) * nt[o];
                    double sx = sg * m.isx[f], sy = sg * m.isy[f];
                    ux += uf * sx; uy += uf * sy; vx += vf * sx; vy += vf * sy;
                    px += pf * sx; py += pf * sy; tx += tf * sx; ty += tf * sy;
                }
                // South (J face j) and north (J face j+1)
                for (int side = 0; side < 2; side++) {
                    int jf = side == 0 ? j : j + 1;
                    int f = m.fj(i, jf);
                    double sg = side == 0 ? -1 : 1;
                    double sx = sg * m.jsx[f], sy = sg * m.jsy[f];
                    double uf, vf, pf, tf;
                    if (jf == 0) {
                        uf = wx(m.jfy[f]); vf = wy(m.jfx[f]); pf = p[c]; tf = 0;
                    } else if (jf == nj) {
                        if (farInflow(f)) {
                            uf = farU(f); vf = farV(f); pf = p[c]; tf = s.turbulent ? s.nuTildaRatio * s.nu : 0;
                        } else {
                            uf = u[c]; vf = v[c]; pf = 0; tf = nt[c];
                        }
                    } else {
                        int o = m.id(i, side == 0 ? j - 1 : j + 1);
                        double l = side == 0 ? 1 - m.jlam[f] : m.jlam[f];
                        uf = l * u[c] + (1 - l) * u[o];
                        vf = l * v[c] + (1 - l) * v[o];
                        pf = l * p[c] + (1 - l) * p[o];
                        tf = l * nt[c] + (1 - l) * nt[o];
                    }
                    ux += uf * sx; uy += uf * sy; vx += vf * sx; vy += vf * sy;
                    px += pf * sx; py += pf * sy; tx += tf * sx; ty += tf * sy;
                }
                double ia = 1 / m.area[c];
                gux[c] = ux * ia; guy[c] = uy * ia; gvx[c] = vx * ia; gvy[c] = vy * ia;
                gpx[c] = px * ia; gpy[c] = py * ia; gtx[c] = tx * ia; gty[c] = ty * ia;
            }
        });
        limit(u, gux, guy, s.velocity);
        limit(v, gvx, gvy, s.velocity);

        limit(nt, gtx, gty, Math.max(s.nu, s.nuTildaRatio * s.nu) * 10);
    }

    /**
     * Gradient limiter over the four neighbours. Barth-Jespersen clips to the neighbour range exactly, which also
     * flattens smooth extrema (suction peaks, vortex cores) to first order. Venkatakrishnan's form (1995) blends
     * smoothly and leaves variations below (K h)^3 untouched; K = 5, h the cell size over the chord, scaled by a
     * reference magnitude of the variable.
     */
    private void limit(double[] phi, double[] gx, double[] gy, double ref) {
        final double K = 5;
        loop(i -> {
            int e = east(i), w = west(i);
            for (int j = 0; j < nj; j++) {
                int c = m.id(i, j);
                double pc = phi[c], lo = pc, hi = pc;
                int[] nb = {m.id(e, j), m.id(w, j), j + 1 < nj ? m.id(i, j + 1) : -1, j > 0 ? m.id(i, j - 1) : -1};
                for (int o : nb) {
                    if (o < 0) continue;
                    lo = Math.min(lo, phi[o]);
                    hi = Math.max(hi, phi[o]);
                }
                double lim = 1;
                double[][] fc = {{m.ifx[m.id(e, j)], m.ify[m.id(e, j)]}, {m.ifx[m.id(i, j)], m.ify[m.id(i, j)]},
                        {m.jfx[m.fj(i, j + 1)], m.jfy[m.fj(i, j + 1)]}, {m.jfx[m.fj(i, j)], m.jfy[m.fj(i, j)]}};
                double h = Math.sqrt(m.area[c]) / m.chord;
                double eps2 = Math.pow(K * h, 3) * ref * ref;
                for (double[] q : fc) {
                    double d = gx[c] * (q[0] - m.cx[c]) + gy[c] * (q[1] - m.cy[c]);
                    if (Math.abs(d) < 1e-300) continue;
                    double dp = d > 0 ? hi - pc : lo - pc;
                    double f;
                    if (s.smoothLimiter) {
                        f = ((dp * dp + eps2) * d + 2 * d * d * dp) / (d * (dp * dp + 2 * d * d + dp * d + eps2));
                    } else {
                        f = dp / d;
                    }
                    lim = Math.min(lim, f);
                }
                if (lim < 1) {
                    lim = Math.max(0, lim);
                    gx[c] *= lim;
                    gy[c] *= lim;
                }
            }
        });
    }

    // ------------------------------------------------------------------------------------------------- momentum

    private double timeCoef(boolean bdf2) {
        return bdf2 ? 1.5 / dt : 1 / dt;
    }

    private void momentum(boolean bdf2) {
        double tc = timeCoef(bdf2);
        double alpha = s.relaxU;
        loop(i -> {
            int e = east(i), w = west(i);
            for (int j = 0; j < nj; j++) {
                int c = m.id(i, j);
                double V = m.area[c];
                double ap = tc * V, bu = 0, bv = 0;
                if (bdf2) {
                    bu += V * (2 * uO[c] - 0.5 * uOO[c]) / dt;
                    bv += V * (2 * vO[c] - 0.5 * vOO[c]) / dt;
                } else {
                    bu += V * uO[c] / dt;
                    bv += V * vO[c] / dt;
                }
                // Coriolis-type term of the absolute formulation: -Omega x U = (omega v, -omega u), explicit.
                bu += V * omega * v[c];
                bv -= V * omega * u[c];
                double[] nb = new double[4];
                // I faces: west (face i, neighbour w) and east (face e, neighbour e)
                for (int side = 0; side < 2; side++) {
                    int f = side == 0 ? m.id(i, j) : m.id(e, j);
                    int o = side == 0 ? m.id(w, j) : m.id(e, j);
                    double sg = side == 0 ? -1 : 1;
                    double l = side == 0 ? 1 - m.ilam[f] : m.ilam[f];
                    double sx = sg * m.isx[f], sy = sg * m.isy[f];
                    double fr = sg * fluxI[f] - (wx(m.ify[f]) * sx + wy(m.ifx[f]) * sy);
                    double nuf = s.nu + l * nut[c] + (1 - l) * nut[o];
                    double D = nuf * m.idc[f];
                    double a = D + Math.max(-fr, 0);
                    nb[side] = a;
                    ap += a;
                    double[] r = faceTerms(c, o, l, nuf, sx, sy, fr, m.ifx[f], m.ify[f]);
                    bu += r[0];
                    bv += r[1];
                }
                // J faces: south (j) and north (j + 1)
                for (int side = 0; side < 2; side++) {
                    int jf = side == 0 ? j : j + 1;
                    int f = m.fj(i, jf);
                    double sg = side == 0 ? -1 : 1;
                    double sx = sg * m.jsx[f], sy = sg * m.jsy[f];
                    double fr = sg * fluxJ[f] - (wx(m.jfy[f]) * sx + wy(m.jfx[f]) * sy);
                    if (jf == 0) {
                        // Wall moving with the frame: U = Omega x r.
                        double D = (s.nu) * m.jdc[f];
                        ap += D;
                        bu += D * wx(m.jfy[f]) - p[c] * sx;
                        bv += D * wy(m.jfx[f]) - p[c] * sy;
                    } else if (jf == nj) {
                        if (farInflow(f)) {
                            double D = (s.nu + nut[c]) * m.jdc[f];
                            double a = D + Math.max(-fr, 0);
                            ap += a;
                            bu += a * farU(f) - p[c] * sx;
                            bv += a * farV(f) - p[c] * sy;
                        }
                        // Outflow: zero gradient, fixed pressure 0 (no pressure force term).
                    } else {
                        int o = m.id(i, side == 0 ? j - 1 : j + 1);
                        double l = side == 0 ? 1 - m.jlam[f] : m.jlam[f];
                        double nuf = s.nu + l * nut[c] + (1 - l) * nut[o];
                        double D = nuf * m.jdc[f];
                        double a = D + Math.max(-fr, 0);
                        nb[2 + side] = a;
                        ap += a;
                        double[] r = faceTerms(c, o, l, nuf, sx, sy, fr, m.jfx[f], m.jfy[f]);
                        bu += r[0];
                        bv += r[1];
                    }
                }
                aW[c] = nb[0]; aE[c] = nb[1]; aS[c] = nb[2]; aN[c] = nb[3];
                double sumNb = nb[0] + nb[1] + nb[2] + nb[3];
                // Bounded form: drop the cell's net relative outflow (zero at convergence) from the diagonal.
                double aa = ap / alpha;
                aP[c] = aa;
                rAU[c] = V / aa;
                rAUc[c] = V / Math.max(aa - sumNb, 1e-30);   // SIMPLEC
                bU[c] = bu + (1 - alpha) * aa * u[c];
                bV[c] = bv + (1 - alpha) * aa * v[c];
            }
        });
        lineGS(aP, bU, u, s.momentumSweeps);
        lineGS(aP, bV, v, s.momentumSweeps);
    }

    /** Explicit parts of an interior face for cell c: transpose stress, pressure force and the limited correction. */
    private double[] faceTerms(int c, int o, double l, double nuf, double sx, double sy, double fr, double fx, double fy) {
        double l1 = 1 - l;
        double gUx = l * gux[c] + l1 * gux[o], gUy = l * guy[c] + l1 * guy[o];
        double gVx = l * gvx[c] + l1 * gvx[o], gVy = l * gvy[c] + l1 * gvy[o];
        double bu = nuf * (gUx * sx + gVx * sy);
        double bv = nuf * (gUy * sx + gVy * sy);
        double pf = l * p[c] + l1 * p[o];
        bu -= pf * sx;
        bv -= pf * sy;
        int up = fr >= 0 ? c : o;
        double rx = fx - m.cx[up], ry = fy - m.cy[up];
        bu -= fr * (gux[up] * rx + guy[up] * ry);
        bv -= fr * (gvx[up] * rx + gvy[up] * ry);
        return new double[]{bu, bv};
    }

    // ------------------------------------------------------------------------------------------------- pressure

    private double pressure(boolean bdf2) {
        gradients();
        double[] cI = new double[nc];
        double[] cJ = new double[ni * (nj + 1)];
        // Face fluxes from the predicted velocity (Rhie-Chow along the centroid line).
        loop(i -> {
            int w = west(i);
            for (int j = 0; j < nj; j++) {
                int f = m.id(i, j), lo = m.id(w, j), hi = m.id(i, j);
                double l = m.ilam[f], l1 = 1 - l;
                double ub = l * u[lo] + l1 * u[hi], vb = l * v[lo] + l1 * v[hi];
                double db = l * rAU[lo] + l1 * rAU[hi];
                double ddx = m.cx[hi] - m.cx[lo], ddy = m.cy[hi] - m.cy[lo];
                double gpd = (l * gpx[lo] + l1 * gpx[hi]) * ddx + (l * gpy[lo] + l1 * gpy[hi]) * ddy;
                fluxI[f] = ub * m.isx[f] + vb * m.isy[f] - db * m.idc[f] * ((p[hi] - p[lo]) - gpd);
                cI[f] = (l * rAUc[lo] + l1 * rAUc[hi]) * m.idc[f];
            }
            for (int j = 0; j <= nj; j++) {
                int f = m.fj(i, j);
                if (j == 0) {
                    fluxJ[f] = wx(m.jfy[f]) * m.jsx[f] + wy(m.jfx[f]) * m.jsy[f];
                } else if (j == nj) {
                    int c = m.id(i, nj - 1);
                    if (farInflow(f)) {
                        fluxJ[f] = farU(f) * m.jsx[f] + farV(f) * m.jsy[f];
                    } else {
                        double gp = gpx[c] * m.jsx[f] + gpy[c] * m.jsy[f];
                        fluxJ[f] = u[c] * m.jsx[f] + v[c] * m.jsy[f] - rAU[c] * (m.jdc[f] * (0 - p[c]) - gp);
                        cJ[f] = rAUc[c] * m.jdc[f];
                    }
                } else {
                    int lo = m.id(i, j - 1), hi = m.id(i, j);
                    double l = m.jlam[f], l1 = 1 - l;
                    double ub = l * u[lo] + l1 * u[hi], vb = l * v[lo] + l1 * v[hi];
                    double db = l * rAU[lo] + l1 * rAU[hi];
                    double ddx = m.cx[hi] - m.cx[lo], ddy = m.cy[hi] - m.cy[lo];
                    double gpd = (l * gpx[lo] + l1 * gpx[hi]) * ddx + (l * gpy[lo] + l1 * gpy[hi]) * ddy;
                    fluxJ[f] = ub * m.jsx[f] + vb * m.jsy[f] - db * m.jdc[f] * ((p[hi] - p[lo]) - gpd);
                    cJ[f] = (l * rAUc[lo] + l1 * rAUc[hi]) * m.jdc[f];
                }
            }
        });
        double[] b = new double[nc];
        double[] imbPart = new double[ni], inPart = new double[ni];
        loop(i -> {
            int e = east(i);
            double imb = 0, in = 0;
            for (int j = 0; j < nj; j++) {
                int c = m.id(i, j);
                double div = fluxI[m.id(e, j)] - fluxI[m.id(i, j)] + fluxJ[m.fj(i, j + 1)] - fluxJ[m.fj(i, j)];
                aE[c] = cI[m.id(e, j)];
                aW[c] = cI[m.id(i, j)];
                aN[c] = j + 1 < nj ? cJ[m.fj(i, j + 1)] : 0;
                aS[c] = j > 0 ? cJ[m.fj(i, j)] : 0;
                aP[c] = aE[c] + aW[c] + aN[c] + aS[c] + (j + 1 == nj ? cJ[m.fj(i, nj)] : 0);
                b[c] = -div;
                imb += Math.abs(div);
                if (j == nj - 1 && fluxJ[m.fj(i, nj)] < 0) in -= fluxJ[m.fj(i, nj)];
            }
            imbPart[i] = imb;
            inPart[i] = in;
        });
        double imb = 0, in = 0;
        for (int i = 0; i < ni; i++) {
            imb += imbPart[i];
            in += inPart[i];
        }
        double[] pc = new double[nc];
        pcg(b, pc);
        loop(i -> {
            int w = west(i);
            for (int j = 0; j < nj; j++) {
                int f = m.id(i, j);
                fluxI[f] -= cI[f] * (pc[m.id(i, j)] - pc[m.id(w, j)]);
            }
            for (int j = 1; j <= nj; j++) {
                int f = m.fj(i, j);
                if (j == nj) {
                    if (cJ[f] > 0) fluxJ[f] -= cJ[f] * (0 - pc[m.id(i, nj - 1)]);
                } else {
                    fluxJ[f] -= cJ[f] * (pc[m.id(i, j)] - pc[m.id(i, j - 1)]);
                }
            }
        });
        // Cell velocity correction from the Green-Gauss gradient of pc.
        loop(i -> {
            int e = east(i), w = west(i);
            for (int j = 0; j < nj; j++) {
                int c = m.id(i, j);
                double gx = 0, gy = 0;
                int fw = m.id(i, j), fe = m.id(e, j);
                double lw = 1 - m.ilam[fw], le = m.ilam[fe];
                double pw = lw * pc[c] + (1 - lw) * pc[m.id(w, j)], pe = le * pc[c] + (1 - le) * pc[m.id(e, j)];
                gx += pe * m.isx[fe] - pw * m.isx[fw];
                gy += pe * m.isy[fe] - pw * m.isy[fw];
                int fs = m.fj(i, j), fn = m.fj(i, j + 1);
                double ps = j == 0 ? pc[c] : (1 - m.jlam[fs]) * pc[c] + m.jlam[fs] * pc[m.id(i, j - 1)];
                double pn;
                if (j + 1 == nj) pn = farInflow(fn) ? pc[c] : 0;
                else pn = m.jlam[fn] * pc[c] + (1 - m.jlam[fn]) * pc[m.id(i, j + 1)];
                gx += pn * m.jsx[fn] - ps * m.jsx[fs];
                gy += pn * m.jsy[fn] - ps * m.jsy[fs];
                double r = rAUc[c] / m.area[c];
                u[c] -= r * gx;
                v[c] -= r * gy;
                p[c] += s.relaxP * pc[c];
            }
        });
        return imb / Math.max(in, 1e-30);
    }

    // ------------------------------------------------------------------------------------------------- turbulence

    private void turbulence(boolean bdf2) {
        double tc = timeCoef(bdf2);
        double ntIn = s.nuTildaRatio * s.nu;
        double[] bt = bU;
        loop(i -> {
            int e = east(i), w = west(i);
            for (int j = 0; j < nj; j++) {
                int c = m.id(i, j);
                double V = m.area[c];
                double ap = tc * V;
                double rhs = bdf2 ? V * (2 * ntO[c] - 0.5 * ntOO[c]) / dt : V * ntO[c] / dt;
                double[] nb = new double[4];
                for (int side = 0; side < 2; side++) {
                    int f = side == 0 ? m.id(i, j) : m.id(e, j);
                    int o = side == 0 ? m.id(w, j) : m.id(e, j);
                    double sg = side == 0 ? -1 : 1;
                    double l = side == 0 ? 1 - m.ilam[f] : m.ilam[f];
                    double sx = sg * m.isx[f], sy = sg * m.isy[f];
                    double fr = sg * fluxI[f] - (wx(m.ify[f]) * sx + wy(m.ifx[f]) * sy);
                    double D = (s.nu + l * nt[c] + (1 - l) * nt[o]) / SIGMA * m.idc[f];
                    nb[side] = D + Math.max(-fr, 0);
                    ap += nb[side];
                }
                for (int side = 0; side < 2; side++) {
                    int jf = side == 0 ? j : j + 1;
                    int f = m.fj(i, jf);
                    double sg = side == 0 ? -1 : 1;
                    double sx = sg * m.jsx[f], sy = sg * m.jsy[f];
                    double fr = sg * fluxJ[f] - (wx(m.jfy[f]) * sx + wy(m.jfx[f]) * sy);
                    if (jf == 0) {
                        ap += s.nu / SIGMA * m.jdc[f];          // nuTilda = 0 at the wall
                    } else if (jf == nj) {
                        if (farInflow(f)) {
                            double a = (s.nu + ntIn) / SIGMA * m.jdc[f] + Math.max(-fr, 0);
                            ap += a;
                            rhs += a * ntIn;
                        }
                    } else {
                        int o = m.id(i, side == 0 ? j - 1 : j + 1);
                        double l = side == 0 ? 1 - m.jlam[f] : m.jlam[f];
                        double D = (s.nu + l * nt[c] + (1 - l) * nt[o]) / SIGMA * m.jdc[f];
                        nb[2 + side] = D + Math.max(-fr, 0);
                        ap += nb[2 + side];
                    }
                }
                double ntc = Math.max(nt[c], 0);
                double d = m.wallDist[c];
                double chi = ntc / s.nu;
                double fv1 = chi * chi * chi / (chi * chi * chi + CV1 * CV1 * CV1);
                double fv2 = 1 - chi / (1 + chi * fv1);
                double om = Math.abs(gvx[c] - guy[c]);
                double kd2 = KAPPA * KAPPA * d * d;
                double st = Math.max(om + fv2 * ntc / kd2, CS * om);
                double r = Math.min(ntc / (Math.max(st, 1e-12) * kd2), 10);
                double g = r + CW2 * (Math.pow(r, 6) - r);
                double fw = g * Math.pow((1 + Math.pow(CW3, 6)) / (Math.pow(g, 6) + Math.pow(CW3, 6)), 1.0 / 6);
                double gammaBC = 1;
                if (s.transition) {
                    // Bas-Cakmakcioglu intermittency (SA-BCM; Cakmakcioglu et al., AIAA 2020-2706).
                    double reV = d * d * om / s.nu, reT = reV / 2.193;
                    double reTc = 803.73 * Math.pow(s.tu + 0.6067, -1.027);
                    double t1 = Math.max(reT - reTc, 0) / (0.002 * reTc);
                    double t2 = Math.max(nut[c] / (0.02 * s.nu), 0);
                    gammaBC = 1 - Math.exp(-Math.sqrt(t1) - Math.sqrt(t2));
                }
                rhs += gammaBC * CB1 * st * ntc * V + CB2 / SIGMA * (gtx[c] * gtx[c] + gty[c] * gty[c]) * V;
                ap += CW1 * fw * ntc / (d * d) * V;
                double a = ap / s.relaxNt;
                rhs += (1 - s.relaxNt) * a * nt[c];
                aW[c] = nb[0]; aE[c] = nb[1]; aS[c] = nb[2]; aN[c] = nb[3];
                aP[c] = a;
                bt[c] = rhs;
            }
        });
        lineGS(aP, bt, nt, s.momentumSweeps);
        for (int c = 0; c < nc; c++) if (nt[c] < 0) nt[c] = 0;
    }

    private void updateNut() {
        for (int c = 0; c < nc; c++) {
            if (!s.turbulent) {
                nut[c] = 0;
                continue;
            }
            double chi = nt[c] / s.nu, c3 = chi * chi * chi;
            nut[c] = nt[c] * c3 / (c3 + CV1 * CV1 * CV1);
        }
    }

    // ------------------------------------------------------------------------------------------------- forces

    /** Pressure and viscous force on the fin, coefficients on q * chord, hinge moment on q * chord^2 about the hinge. */
    public Sample forces() {
        double fx = 0, fy = 0, mz = 0;
        for (int i = 0; i < ni; i++) {
            int f = m.fj(i, 0), c = m.id(i, 0);
            double sx = -m.jsx[f], sy = -m.jsy[f];             // from the fluid cell into the wall
            double a = Math.hypot(sx, sy);
            double nx = sx / a, ny = sy / a;
            double ur = u[c] - wx(m.cy[c]), vr = v[c] - wy(m.cx[c]);
            double un = ur * nx + vr * ny;
            double tx = ur - un * nx, ty = vr - un * ny;
            double tau = s.nu / m.jdn[f];
            double dfx = p[c] * sx + tau * tx * a, dfy = p[c] * sy + tau * ty * a;
            fx += dfx;
            fy += dfy;
            mz += m.jfx[f] * dfy - m.jfy[f] * dfx;
        }
        double q = 0.5 * s.velocity * s.velocity, c = m.chord;
        Sample smp = new Sample();
        smp.time = time;
        smp.delta = delta;
        smp.deltaRate = -omega;
        smp.cn = fy / (q * c);
        smp.ca = fx / (q * c);
        smp.cl = smp.cn * Math.cos(delta) - smp.ca * Math.sin(delta);
        smp.cd = smp.cn * Math.sin(delta) + smp.ca * Math.cos(delta);
        smp.ch = -mz / (q * c * c);
        return smp;
    }

    // ------------------------------------------------------------------------------------------------- linear algebra

    /** Red-black (in i) line Gauss-Seidel along j. ni is even, so the periodic colouring is consistent. */
    private void lineGS(double[] diag, double[] rhs, double[] phi, int sweeps) {
        for (int sw = 0; sw < sweeps; sw++) {
            for (int color = 0; color <= 1; color++) sweep(diag, rhs, phi, sw % 2 == 0 ? color : 1 - color);
        }
    }

    private void sweep(double[] diag, double[] rhs, double[] phi, int color) {
        java.util.function.IntConsumer body = k -> {
            int i = 2 * k + color;
            int e = east(i), w = west(i);
            double[] P = new double[nj], Q = new double[nj];
            for (int j = 0; j < nj; j++) {
                int c = m.id(i, j);
                double r = rhs[c] + aE[c] * phi[m.id(e, j)] + aW[c] * phi[m.id(w, j)];
                double sc = j > 0 ? aS[c] : 0;
                double den = diag[c] - sc * (j > 0 ? P[j - 1] : 0);
                P[j] = (j + 1 < nj ? aN[c] : 0) / den;
                Q[j] = (r + sc * (j > 0 ? Q[j - 1] : 0)) / den;
            }
            int base = m.id(i, 0);
            phi[base + nj - 1] = Q[nj - 1];
            for (int j = nj - 2; j >= 0; j--) phi[base + j] = P[j] * phi[base + j + 1] + Q[j];
        };
        int half = ni / 2;
        if (s.parallel) com.arc.sim.CpuLimit.parallelFor(0, half, body);
        else for (int k = 0; k < half; k++) body.accept(k);
    }

    private void matVec(double[] x, double[] y) {
        loop(i -> {
            int e = east(i), w = west(i);
            for (int j = 0; j < nj; j++) {
                int c = m.id(i, j);
                double val = aP[c] * x[c] - aE[c] * x[m.id(e, j)] - aW[c] * x[m.id(w, j)];
                if (j + 1 < nj) val -= aN[c] * x[c + 1];
                if (j > 0) val -= aS[c] * x[c - 1];
                y[c] = val;
            }
        });
    }

    private void precondition(double[] r, double[] z) {
        Arrays.fill(z, 0);
        sweep(aP, r, z, 0);
        sweep(aP, r, z, 1);
        sweep(aP, r, z, 0);
    }

    private static double dot(double[] a, double[] b) {
        double t = 0;
        for (int k = 0; k < a.length; k++) t += a[k] * b[k];
        return t;
    }

    private void pcg(double[] b, double[] x) {
        double[] r = b.clone(), z = new double[nc], pp = new double[nc], q = new double[nc];
        double r0 = 0;
        for (double d : r) r0 += Math.abs(d);
        if (r0 < 1e-300) return;
        precondition(r, z);
        System.arraycopy(z, 0, pp, 0, nc);
        double rz = dot(r, z);
        for (int it = 0; it < s.pressureMaxIter; it++) {
            matVec(pp, q);
            double pq = dot(pp, q);
            if (Math.abs(pq) < 1e-300) break;
            double al = rz / pq;
            double rn = 0;
            for (int k = 0; k < nc; k++) {
                x[k] += al * pp[k];
                r[k] -= al * q[k];
                rn += Math.abs(r[k]);
            }
            if (rn <= s.pressureRelTol * r0) break;
            precondition(r, z);
            double rzn = dot(r, z);
            double beta = rzn / rz;
            rz = rzn;
            for (int k = 0; k < nc; k++) pp[k] = z[k] + beta * pp[k];
        }
    }

    // ------------------------------------------------------------------------------------------------- output

    /** Speed in the tunnel frame (absolute velocity) at cell c, over the freestream. */
    public double speedRatio(int c) {
        return Math.hypot(u[c], v[c]) / s.velocity;
    }

    /** Vorticity (1/s) of the absolute velocity at cell c. */
    public double vorticity(int c) {
        return gvx[c] - guy[c];
    }

    public double cp(int c) {
        return p[c] / (0.5 * s.velocity * s.velocity);
    }
}
