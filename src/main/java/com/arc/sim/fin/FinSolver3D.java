package com.arc.sim.fin;

import com.arc.sim.CpuLimit;

import java.util.Arrays;
import java.util.function.DoubleUnaryOperator;
import java.util.function.IntConsumer;

/**
 * Unsteady incompressible flow around the 3D fin turning about its hinge axis, on a {@link FinMesh3D}.
 *
 * <p>Same formulation as {@link AerofoilSolver}, in three dimensions: the mesh turns with the fin about the z axis
 * (normal to the wall, through the hinge), the equations are solved for the absolute velocity in the fin's frame
 * with the source -Omega x U and convective fluxes relative to the grid velocity Omega x r, and the fin surface
 * moves at Omega x r. Because the rotation axis is normal to the wall, the wall maps onto itself as the fin turns.
 * BDF2 time stepping, PIMPLE outer iterations, SIMPLEC with Rhie-Chow fluxes, upwind convection with a
 * Venkatakrishnan-limited linear correction; laminar, Spalart-Allmaras, or SA with the BCM transition model.
 *
 * <p>Boundaries: the fin is a no-slip moving wall; the base (z = 0) is a reflection plane (slip) or, optionally, a
 * no-slip wall; the top is a slip plane; the four sides of the box take the freestream where it flows in and a fixed
 * pressure where it flows out.
 */
public final class FinSolver3D {

    public static final class Settings {
        public double velocity = 11, nu = 1.5e-5;
        public boolean turbulent, transition;
        public double tu = 1.5, nuTildaRatio = 3;
        public int outerIterations = 6, momentumSweeps = 2, pressureMaxIter = 150;
        public double relaxU = 0.8, relaxP = 0.3, relaxNt = 0.8;
        public double pressureRelTol = 0.02, continuityTol = 1e-6;
        public boolean parallel = true;
    }

    /** Forces at one instant; coefficients on q S (fin planform area) and q S MAC for the hinge moment. */
    public static final class Sample {
        public double time, delta, deltaRate, cn, ca, cl, cd, ch, zcp, xcp, continuity;
    }

    public final FinMesh3D m;
    public final Settings s;
    private final int ni, nj, nk, nc;
    public final double[] u, v, w, p, nt, nut;
    private final double[] uO, vO, wO, ntO, uOO, vOO, wOO, ntOO;
    private final double[] fluxI, fluxJ, fluxK;
    private final double[] gux, guy, guz, gvx, gvy, gvz, gwx, gwy, gwz, gpx, gpy, gpz, gtx, gty, gtz;
    private final double[] aP, aPw, aW, aE, aS, aN, aB, aT, bU, bV, bW, rAU, rAUc;
    private double time, dtPrev = -1, dt, delta, omega;
    private int step;

    private static final double CB1 = 0.1355, SIGMA = 2.0 / 3.0, CB2 = 0.622, KAPPA = 0.41, CW2 = 0.3, CW3 = 2.0,
            CV1 = 7.1, CS = 0.3;
    private static final double CW1 = CB1 / (KAPPA * KAPPA) + (1 + CB2) / SIGMA;

    public FinSolver3D(FinMesh3D mesh, Settings settings, double deltaDeg) {
        m = mesh;
        s = settings;
        ni = m.ni;
        nj = m.nj;
        nk = m.nk;
        nc = m.nc;
        if (s.transition) s.nuTildaRatio = 0.02;
        u = new double[nc]; v = new double[nc]; w = new double[nc]; p = new double[nc]; nt = new double[nc];
        nut = new double[nc];
        uO = new double[nc]; vO = new double[nc]; wO = new double[nc]; ntO = new double[nc];
        uOO = new double[nc]; vOO = new double[nc]; wOO = new double[nc]; ntOO = new double[nc];
        fluxI = new double[m.fI.n];
        fluxJ = new double[m.fJ.n];
        fluxK = new double[m.fK.n];
        gux = new double[nc]; guy = new double[nc]; guz = new double[nc];
        gvx = new double[nc]; gvy = new double[nc]; gvz = new double[nc];
        gwx = new double[nc]; gwy = new double[nc]; gwz = new double[nc];
        gpx = new double[nc]; gpy = new double[nc]; gpz = new double[nc];
        gtx = new double[nc]; gty = new double[nc]; gtz = new double[nc];
        aP = new double[nc]; aPw = new double[nc]; aW = new double[nc]; aE = new double[nc];
        aS = new double[nc]; aN = new double[nc]; aB = new double[nc]; aT = new double[nc];
        bU = new double[nc]; bV = new double[nc]; bW = new double[nc]; rAU = new double[nc]; rAUc = new double[nc];
        delta = Math.toRadians(deltaDeg);
        double ui = s.velocity * Math.cos(delta), vi = s.velocity * Math.sin(delta);
        double nti = s.turbulent ? s.nuTildaRatio * s.nu : 0;
        for (int c = 0; c < nc; c++) {
            boolean solid = m.kind[c] == FinMesh3D.SOLID;
            u[c] = solid ? 0 : ui;
            v[c] = solid ? 0 : vi;
            nt[c] = solid ? 0 : nti;
        }
        initFluxes(m.fI, fluxI, ui, vi);
        initFluxes(m.fJ, fluxJ, ui, vi);
        initFluxes(m.fK, fluxK, ui, vi);
        updateNut();
        System.arraycopy(u, 0, uO, 0, nc);
        System.arraycopy(v, 0, vO, 0, nc);
        System.arraycopy(w, 0, wO, 0, nc);
        System.arraycopy(nt, 0, ntO, 0, nc);
    }

    private static void initFluxes(FinMesh3D.Faces F, double[] flux, double ui, double vi) {
        for (int f = 0; f < F.n; f++) {
            byte t = F.type[f];
            flux[f] = (t == FinMesh3D.INTERIOR || t == FinMesh3D.FAR) ? ui * F.sx[f] + vi * F.sy[f] : 0;
        }
    }

    public double time() {
        return time;
    }

    // ------------------------------------------------------------------------------------------------ stepping

    public Sample step(double dtStep, DoubleUnaryOperator deltaOfT) {
        dt = dtStep;
        double t1 = time + dt;
        double eps = Math.min(1e-4, 0.5 * dt);
        delta = deltaOfT.applyAsDouble(t1);
        omega = -(deltaOfT.applyAsDouble(t1 + eps) - deltaOfT.applyAsDouble(t1 - eps)) / (2 * eps);
        System.arraycopy(uO, 0, uOO, 0, nc);
        System.arraycopy(vO, 0, vOO, 0, nc);
        System.arraycopy(wO, 0, wOO, 0, nc);
        System.arraycopy(ntO, 0, ntOO, 0, nc);
        System.arraycopy(u, 0, uO, 0, nc);
        System.arraycopy(v, 0, vO, 0, nc);
        System.arraycopy(w, 0, wO, 0, nc);
        System.arraycopy(nt, 0, ntO, 0, nc);
        boolean bdf2 = step > 0 && dtPrev > 0 && Math.abs(dtPrev - dt) < 1e-9 * dt;
        double cont = 0;
        for (int k = 0; k < s.outerIterations; k++) {
            gradients();
            momentum(bdf2);
            cont = pressure();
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
        Sample q = forces();
        q.continuity = cont;
        return q;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void loopI(IntConsumer body) {
        if (s.parallel) CpuLimit.parallelFor(0, ni, body);
        else for (int i = 0; i < ni; i++) body.accept(i);
    }

    private double ufar() {
        return s.velocity * Math.cos(delta);
    }

    private double vfar() {
        return s.velocity * Math.sin(delta);
    }

    /** Face family, index and outward sign of side q (0 W, 1 E, 2 S, 3 N, 4 B, 5 T) of cell (i, j, k). */
    private FinMesh3D.Faces fam(int q) {
        return q < 2 ? m.fI : q < 4 ? m.fJ : m.fK;
    }

    private double[] fluxOf(int q) {
        return q < 2 ? fluxI : q < 4 ? fluxJ : fluxK;
    }

    private int face(int q, int i, int j, int k) {
        return switch (q) {
            case 0 -> m.fi(i, j, k);
            case 1 -> m.fi(i + 1, j, k);
            case 2 -> m.fj(i, j, k);
            case 3 -> m.fj(i, j + 1, k);
            case 4 -> m.fk(i, j, k);
            default -> m.fk(i, j, k + 1);
        };
    }

    /** Neighbour cell across side q, or -1. */
    private int nbr(int q, int i, int j, int k) {
        return switch (q) {
            case 0 -> i > 0 ? m.id(i - 1, j, k) : -1;
            case 1 -> i + 1 < ni ? m.id(i + 1, j, k) : -1;
            case 2 -> j > 0 ? m.id(i, j - 1, k) : -1;
            case 3 -> j + 1 < nj ? m.id(i, j + 1, k) : -1;
            case 4 -> k > 0 ? m.id(i, j, k - 1) : -1;
            default -> k + 1 < nk ? m.id(i, j, k + 1) : -1;
        };
    }

    private static double sign(int q) {
        return (q & 1) == 0 ? -1 : 1;
    }

    private boolean slipBase() {
        return !m.baseNoSlip;
    }

    /**
     * Far-field face with outward area (sx, sy, sz): does it take the freestream (Dirichlet velocity)? Only faces the
     * flow clearly leaves through (U.n > 0.3 U) get the outflow condition; the box sides, which run nearly parallel to
     * the flow, keep the freestream instead of flipping between the two with round-off.
     */
    private boolean inflow(double sxo, double syo, double szo) {
        double a = Math.sqrt(sxo * sxo + syo * syo + szo * szo);
        return ufar() * sxo + vfar() * syo < 0.3 * s.velocity * a;
    }

    // ------------------------------------------------------------------------------------------------ gradients

    private void gradients() {
        loopI(i -> {
            double[] g = new double[15];
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] == FinMesh3D.SOLID) continue;
                    Arrays.fill(g, 0);
                    for (int q = 0; q < 6; q++) {
                        FinMesh3D.Faces F = fam(q);
                        int f = face(q, i, j, k);
                        double sg = sign(q), sx = sg * F.sx[f], sy = sg * F.sy[f], sz = sg * F.sz[f];
                        double uf, vf, wf, pf, tf;
                        byte t = F.type[f];
                        if (t == FinMesh3D.INTERIOR) {
                            int o = nbr(q, i, j, k);
                            double l = sg > 0 ? F.lam[f] : 1 - F.lam[f];
                            double l1 = 1 - l;
                            uf = l * u[c] + l1 * u[o]; vf = l * v[c] + l1 * v[o]; wf = l * w[c] + l1 * w[o];
                            pf = l * p[c] + l1 * p[o]; tf = l * nt[c] + l1 * nt[o];
                        } else if (t == FinMesh3D.FIN_WALL) {
                            uf = -omega * F.fy[f]; vf = omega * F.fx[f]; wf = 0; pf = p[c]; tf = 0;
                        } else if (t == FinMesh3D.BASE && !slipBase()) {
                            uf = 0; vf = 0; wf = 0; pf = p[c]; tf = 0;
                        } else if (t == FinMesh3D.BASE || t == FinMesh3D.TOP) {
                            uf = u[c]; vf = v[c]; wf = 0; pf = p[c]; tf = nt[c];
                        } else if (t == FinMesh3D.FAR) {
                            if (inflow(sx, sy, sz)) {
                                uf = ufar(); vf = vfar(); wf = 0; pf = p[c];
                                tf = s.turbulent ? s.nuTildaRatio * s.nu : 0;
                            } else {
                                uf = u[c]; vf = v[c]; wf = w[c]; pf = 0; tf = nt[c];
                            }
                        } else continue;
                        g[0] += uf * sx; g[1] += uf * sy; g[2] += uf * sz;
                        g[3] += vf * sx; g[4] += vf * sy; g[5] += vf * sz;
                        g[6] += wf * sx; g[7] += wf * sy; g[8] += wf * sz;
                        g[9] += pf * sx; g[10] += pf * sy; g[11] += pf * sz;
                        g[12] += tf * sx; g[13] += tf * sy; g[14] += tf * sz;
                    }
                    double iv = 1 / m.vol[c];
                    gux[c] = g[0] * iv; guy[c] = g[1] * iv; guz[c] = g[2] * iv;
                    gvx[c] = g[3] * iv; gvy[c] = g[4] * iv; gvz[c] = g[5] * iv;
                    gwx[c] = g[6] * iv; gwy[c] = g[7] * iv; gwz[c] = g[8] * iv;
                    gpx[c] = g[9] * iv; gpy[c] = g[10] * iv; gpz[c] = g[11] * iv;
                    gtx[c] = g[12] * iv; gty[c] = g[13] * iv; gtz[c] = g[14] * iv;
                }
            }
        });
        double ref = s.velocity;
        limit(u, gux, guy, guz, ref);
        limit(v, gvx, gvy, gvz, ref);
        limit(w, gwx, gwy, gwz, ref);
        if (s.turbulent) limit(nt, gtx, gty, gtz, Math.max(s.nu, s.nuTildaRatio * s.nu) * 10);
    }

    /** Venkatakrishnan limiter over the six neighbours (K = 5, cell size over the root chord). */
    private void limit(double[] phi, double[] gx, double[] gy, double[] gz, double ref) {
        final double K = 5;
        double L = m.fin.rootChord;
        loopI(i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] == FinMesh3D.SOLID) continue;
                    double pc = phi[c], lo = pc, hi = pc;
                    for (int q = 0; q < 6; q++) {
                        int o = nbr(q, i, j, k);
                        if (o < 0 || m.kind[o] == FinMesh3D.SOLID) continue;
                        lo = Math.min(lo, phi[o]);
                        hi = Math.max(hi, phi[o]);
                    }
                    double h = Math.cbrt(m.vol[c]) / L;
                    double eps2 = Math.pow(K * h, 3) * ref * ref;
                    double lim = 1;
                    for (int q = 0; q < 6; q++) {
                        FinMesh3D.Faces F = fam(q);
                        int f = face(q, i, j, k);
                        double d = gx[c] * (F.fx[f] - m.cx[c]) + gy[c] * (F.fy[f] - m.cy[c]) + gz[c] * (F.fz[f] - m.cz[c]);
                        if (Math.abs(d) < 1e-300) continue;
                        double dp = d > 0 ? hi - pc : lo - pc;
                        double fl = ((dp * dp + eps2) * d + 2 * d * d * dp) / (d * (dp * dp + 2 * d * d + dp * d + eps2));
                        lim = Math.min(lim, fl);
                    }
                    if (lim < 1) {
                        lim = Math.max(0, lim);
                        gx[c] *= lim;
                        gy[c] *= lim;
                        gz[c] *= lim;
                    }
                }
            }
        });
    }

    // ------------------------------------------------------------------------------------------------ momentum

    private void momentum(boolean bdf2) {
        double tc = bdf2 ? 1.5 / dt : 1 / dt;
        double alpha = s.relaxU;
        loopI(i -> {
            double[] nb = new double[6];
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] == FinMesh3D.SOLID) {
                        aP[c] = 1; aPw[c] = 1; aW[c] = aE[c] = aS[c] = aN[c] = aB[c] = aT[c] = 0;
                        double wx = -omega * m.cy[c], wy = omega * m.cx[c];
                        bU[c] = wx; bV[c] = wy; bW[c] = 0; rAU[c] = 0; rAUc[c] = 0;
                        continue;
                    }
                    double V = m.vol[c];
                    double ap = tc * V, extraW = 0;
                    double bu, bv, bw;
                    if (bdf2) {
                        bu = V * (2 * uO[c] - 0.5 * uOO[c]) / dt;
                        bv = V * (2 * vO[c] - 0.5 * vOO[c]) / dt;
                        bw = V * (2 * wO[c] - 0.5 * wOO[c]) / dt;
                    } else {
                        bu = V * uO[c] / dt;
                        bv = V * vO[c] / dt;
                        bw = V * wO[c] / dt;
                    }
                    bu += V * omega * v[c];
                    bv -= V * omega * u[c];
                    Arrays.fill(nb, 0);
                    for (int q = 0; q < 6; q++) {
                        FinMesh3D.Faces F = fam(q);
                        int f = face(q, i, j, k);
                        byte t = F.type[f];
                        double sg = sign(q), sx = sg * F.sx[f], sy = sg * F.sy[f], sz = sg * F.sz[f];
                        double fr = sg * fluxOf(q)[f] - (-omega * F.fy[f] * sx + omega * F.fx[f] * sy);
                        if (t == FinMesh3D.INTERIOR) {
                            int o = nbr(q, i, j, k);
                            double l = sg > 0 ? F.lam[f] : 1 - F.lam[f], l1 = 1 - l;
                            double nuf = s.nu + l * nut[c] + l1 * nut[o];
                            double a = nuf * F.dcoef[f] + Math.max(-fr, 0);
                            nb[q] = a;
                            ap += a;
                            // Transpose stress, pressure and the limited convective correction (explicit).
                            double gUx = l * gux[c] + l1 * gux[o], gUy = l * guy[c] + l1 * guy[o], gUz = l * guz[c] + l1 * guz[o];
                            double gVx = l * gvx[c] + l1 * gvx[o], gVy = l * gvy[c] + l1 * gvy[o], gVz = l * gvz[c] + l1 * gvz[o];
                            double gWx = l * gwx[c] + l1 * gwx[o], gWy = l * gwy[c] + l1 * gwy[o], gWz = l * gwz[c] + l1 * gwz[o];
                            bu += nuf * (gUx * sx + gVx * sy + gWx * sz);
                            bv += nuf * (gUy * sx + gVy * sy + gWy * sz);
                            bw += nuf * (gUz * sx + gVz * sy + gWz * sz);
                            double pf = l * p[c] + l1 * p[o];
                            bu -= pf * sx;
                            bv -= pf * sy;
                            bw -= pf * sz;
                            int up = fr >= 0 ? c : o;
                            double rx = F.fx[f] - m.cx[up], ry = F.fy[f] - m.cy[up], rz = F.fz[f] - m.cz[up];
                            bu -= fr * (gux[up] * rx + guy[up] * ry + guz[up] * rz);
                            bv -= fr * (gvx[up] * rx + gvy[up] * ry + gvz[up] * rz);
                            bw -= fr * (gwx[up] * rx + gwy[up] * ry + gwz[up] * rz);
                        } else if (t == FinMesh3D.FIN_WALL || (t == FinMesh3D.BASE && !slipBase())) {
                            double D = s.nu * F.dcoef[f];
                            ap += D;
                            if (t == FinMesh3D.FIN_WALL) {
                                bu += D * (-omega * F.fy[f]);
                                bv += D * (omega * F.fx[f]);
                            }
                            bu -= p[c] * sx;
                            bv -= p[c] * sy;
                            bw -= p[c] * sz;
                        } else if (t == FinMesh3D.BASE || t == FinMesh3D.TOP) {
                            // Slip plane: no shear, no normal velocity.
                            extraW += s.nu * F.dcoef[f];
                            bw -= p[c] * sz;
                            bu -= p[c] * sx;
                            bv -= p[c] * sy;
                        } else if (t == FinMesh3D.FAR) {
                            if (inflow(sx, sy, sz)) {
                                double a = (s.nu + nut[c]) * F.dcoef[f] + Math.max(-fr, 0);
                                ap += a;
                                bu += a * ufar() - p[c] * sx;
                                bv += a * vfar() - p[c] * sy;
                                bw -= p[c] * sz;
                            }
                        }
                    }
                    aW[c] = nb[0]; aE[c] = nb[1]; aS[c] = nb[2]; aN[c] = nb[3]; aB[c] = nb[4]; aT[c] = nb[5];
                    double sum = nb[0] + nb[1] + nb[2] + nb[3] + nb[4] + nb[5];
                    double aa = ap / alpha;
                    aP[c] = aa;
                    aPw[c] = (ap + extraW) / alpha;
                    rAU[c] = V / aa;
                    rAUc[c] = V / Math.max(aa - sum, 1e-30);
                    bU[c] = bu + (1 - alpha) * aa * u[c];
                    bV[c] = bv + (1 - alpha) * aa * v[c];
                    bW[c] = bw + (1 - alpha) * (ap + extraW) / alpha * w[c];
                }
            }
        });
        lineGS(aP, bU, u, s.momentumSweeps);
        lineGS(aP, bV, v, s.momentumSweeps);
        lineGS(aPw, bW, w, s.momentumSweeps);
    }

    // ------------------------------------------------------------------------------------------------ pressure

    private double pressure() {
        gradients();
        final double[] cI = new double[m.fI.n], cJ = new double[m.fJ.n], cK = new double[m.fK.n];
        // Predicted fluxes, Rhie-Chow along the centroid line, for every face once (owned by its high cell, or by
        // the low cell on the high boundary).
        predictFluxes(m.fI, fluxI, cI, 0);
        predictFluxes(m.fJ, fluxJ, cJ, 1);
        predictFluxes(m.fK, fluxK, cK, 2);
        double[] b = new double[nc];
        double[] imbPart = new double[ni], inPart = new double[ni];
        loopI(i -> {
            double imb = 0, in = 0;
            double[] co = new double[6];
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] == FinMesh3D.SOLID) {
                        aP[c] = 1; aW[c] = aE[c] = aS[c] = aN[c] = aB[c] = aT[c] = 0; b[c] = 0;
                        continue;
                    }
                    double div = 0, diag = 0;
                    Arrays.fill(co, 0);
                    for (int q = 0; q < 6; q++) {
                        int f = face(q, i, j, k);
                        double[] cf = q < 2 ? cI : q < 4 ? cJ : cK;
                        div += sign(q) * fluxOf(q)[f];
                        FinMesh3D.Faces F = fam(q);
                        if (F.type[f] == FinMesh3D.INTERIOR) co[q] = cf[f];
                        diag += cf[f];
                        if (F.type[f] == FinMesh3D.FAR) {
                            double fo = sign(q) * fluxOf(q)[f];
                            if (fo < 0) in -= fo;
                        }
                    }
                    aW[c] = co[0]; aE[c] = co[1]; aS[c] = co[2]; aN[c] = co[3]; aB[c] = co[4]; aT[c] = co[5];
                    aP[c] = Math.max(diag, 1e-30);
                    b[c] = -div;
                    imb += Math.abs(div);
                }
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
        correctFluxes(m.fI, fluxI, cI, pc, 0);
        correctFluxes(m.fJ, fluxJ, cJ, pc, 1);
        correctFluxes(m.fK, fluxK, cK, pc, 2);
        // Cell velocity and pressure correction.
        loopI(i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] == FinMesh3D.SOLID) continue;
                    double gx = 0, gy = 0, gz = 0;
                    for (int q = 0; q < 6; q++) {
                        FinMesh3D.Faces F = fam(q);
                        int f = face(q, i, j, k);
                        double sg = sign(q), pf;
                        byte t = F.type[f];
                        if (t == FinMesh3D.INTERIOR) {
                            int o = nbr(q, i, j, k);
                            double l = sg > 0 ? F.lam[f] : 1 - F.lam[f];
                            pf = l * pc[c] + (1 - l) * pc[o];
                        } else if (t == FinMesh3D.FAR) {
                            pf = inflow(sg * F.sx[f], sg * F.sy[f], sg * F.sz[f]) ? pc[c] : 0;
                        } else pf = pc[c];
                        gx += pf * sg * F.sx[f];
                        gy += pf * sg * F.sy[f];
                        gz += pf * sg * F.sz[f];
                    }
                    double r = rAUc[c] / m.vol[c];
                    u[c] -= r * gx;
                    v[c] -= r * gy;
                    w[c] -= r * gz;
                    p[c] += s.relaxP * pc[c];
                }
            }
        });
        return imb / Math.max(in, 1e-30);
    }

    /** Neighbouring cells of a face of family axis at linear face index (decoded), or the boundary. */
    private void predictFluxes(FinMesh3D.Faces F, double[] flux, double[] coef, int axis) {
        int n0 = axis == 0 ? ni + 1 : ni;
        CpuLimit.parallelFor(0, n0, i -> {
            int nkk = axis == 2 ? nk + 1 : nk, njj = axis == 1 ? nj + 1 : nj;
            for (int k = 0; k < nkk; k++) {
                for (int j = 0; j < njj; j++) {
                    int f = axis == 0 ? m.fi(i, j, k) : axis == 1 ? m.fj(i, j, k) : m.fk(i, j, k);
                    byte t = F.type[f];
                    int lo, hi;
                    if (axis == 0) { lo = i > 0 ? m.id(i - 1, j, k) : -1; hi = i < ni ? m.id(i, j, k) : -1; }
                    else if (axis == 1) { lo = j > 0 ? m.id(i, j - 1, k) : -1; hi = j < nj ? m.id(i, j, k) : -1; }
                    else { lo = k > 0 ? m.id(i, j, k - 1) : -1; hi = k < nk ? m.id(i, j, k) : -1; }
                    coef[f] = 0;
                    switch (t) {
                        case FinMesh3D.INTERIOR -> {
                            double l = F.lam[f], l1 = 1 - l;
                            double ub = l * u[lo] + l1 * u[hi], vb = l * v[lo] + l1 * v[hi], wb = l * w[lo] + l1 * w[hi];
                            double db = l * rAU[lo] + l1 * rAU[hi];
                            double dx = m.cx[hi] - m.cx[lo], dy = m.cy[hi] - m.cy[lo], dz = m.cz[hi] - m.cz[lo];
                            double gpd = (l * gpx[lo] + l1 * gpx[hi]) * dx + (l * gpy[lo] + l1 * gpy[hi]) * dy
                                    + (l * gpz[lo] + l1 * gpz[hi]) * dz;
                            flux[f] = ub * F.sx[f] + vb * F.sy[f] + wb * F.sz[f]
                                    - db * F.dcoef[f] * ((p[hi] - p[lo]) - gpd);
                            coef[f] = (l * rAUc[lo] + l1 * rAUc[hi]) * F.dcoef[f];
                        }
                        case FinMesh3D.FIN_WALL -> flux[f] = -omega * F.fy[f] * F.sx[f] + omega * F.fx[f] * F.sy[f];
                        case FinMesh3D.FAR -> {
                            int c = lo >= 0 ? lo : hi;
                            double sg = lo >= 0 ? 1 : -1;            // outward sign for the cell
                            double sxo = sg * F.sx[f], syo = sg * F.sy[f], szo = sg * F.sz[f];
                            if (inflow(sxo, syo, szo)) {
                                flux[f] = ufar() * F.sx[f] + vfar() * F.sy[f];
                            } else {
                                double gp = gpx[c] * sxo + gpy[c] * syo + gpz[c] * szo;
                                double fo = u[c] * sxo + v[c] * syo + w[c] * szo - rAU[c] * (F.dcoef[f] * (0 - p[c]) - gp);
                                flux[f] = sg * fo;
                                coef[f] = rAUc[c] * F.dcoef[f];
                            }
                        }
                        default -> flux[f] = 0;
                    }
                }
            }
        });
    }

    private void correctFluxes(FinMesh3D.Faces F, double[] flux, double[] coef, double[] pc, int axis) {
        int n0 = axis == 0 ? ni + 1 : ni;
        CpuLimit.parallelFor(0, n0, i -> {
            int nkk = axis == 2 ? nk + 1 : nk, njj = axis == 1 ? nj + 1 : nj;
            for (int k = 0; k < nkk; k++) {
                for (int j = 0; j < njj; j++) {
                    int f = axis == 0 ? m.fi(i, j, k) : axis == 1 ? m.fj(i, j, k) : m.fk(i, j, k);
                    if (coef[f] == 0) continue;
                    int lo, hi;
                    if (axis == 0) { lo = i > 0 ? m.id(i - 1, j, k) : -1; hi = i < ni ? m.id(i, j, k) : -1; }
                    else if (axis == 1) { lo = j > 0 ? m.id(i, j - 1, k) : -1; hi = j < nj ? m.id(i, j, k) : -1; }
                    else { lo = k > 0 ? m.id(i, j, k - 1) : -1; hi = k < nk ? m.id(i, j, k) : -1; }
                    if (F.type[f] == FinMesh3D.INTERIOR) flux[f] -= coef[f] * (pc[hi] - pc[lo]);
                    else if (lo >= 0) flux[f] += coef[f] * pc[lo];         // outflow on the high side
                    else flux[f] -= coef[f] * pc[hi];                        // outflow on the low side
                }
            }
        });
    }

    // ------------------------------------------------------------------------------------------------ turbulence

    private void turbulence(boolean bdf2) {
        double tc = bdf2 ? 1.5 / dt : 1 / dt;
        double ntIn = s.nuTildaRatio * s.nu;
        final double[] bt = bU;
        loopI(i -> {
            double[] nb = new double[6];
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] == FinMesh3D.SOLID) {
                        aP[c] = 1; aW[c] = aE[c] = aS[c] = aN[c] = aB[c] = aT[c] = 0; bt[c] = 0;
                        continue;
                    }
                    double V = m.vol[c];
                    double ap = tc * V;
                    double rhs = bdf2 ? V * (2 * ntO[c] - 0.5 * ntOO[c]) / dt : V * ntO[c] / dt;
                    Arrays.fill(nb, 0);
                    for (int q = 0; q < 6; q++) {
                        FinMesh3D.Faces F = fam(q);
                        int f = face(q, i, j, k);
                        byte t = F.type[f];
                        double sg = sign(q), sx = sg * F.sx[f], sy = sg * F.sy[f], sz = sg * F.sz[f];
                        double fr = sg * fluxOf(q)[f] - (-omega * F.fy[f] * sx + omega * F.fx[f] * sy);
                        if (t == FinMesh3D.INTERIOR) {
                            int o = nbr(q, i, j, k);
                            double l = sg > 0 ? F.lam[f] : 1 - F.lam[f];
                            double D = (s.nu + l * nt[c] + (1 - l) * nt[o]) / SIGMA * F.dcoef[f];
                            nb[q] = D + Math.max(-fr, 0);
                            ap += nb[q];
                        } else if (t == FinMesh3D.FIN_WALL || (t == FinMesh3D.BASE && !slipBase())) {
                            ap += s.nu / SIGMA * F.dcoef[f];
                        } else if (t == FinMesh3D.FAR && inflow(sx, sy, sz)) {
                            double a = (s.nu + ntIn) / SIGMA * F.dcoef[f] + Math.max(-fr, 0);
                            ap += a;
                            rhs += a * ntIn;
                        }
                    }
                    double ntc = Math.max(nt[c], 0), d = m.wallDist[c];
                    double chi = ntc / s.nu, fv1 = chi * chi * chi / (chi * chi * chi + CV1 * CV1 * CV1);
                    double fv2 = 1 - chi / (1 + chi * fv1);
                    double ox = gwy[c] - gvz[c], oy = guz[c] - gwx[c], oz = gvx[c] - guy[c];
                    double om = Math.sqrt(ox * ox + oy * oy + oz * oz);
                    double kd2 = KAPPA * KAPPA * d * d;
                    double st = Math.max(om + fv2 * ntc / kd2, CS * om);
                    double r = Math.min(ntc / (Math.max(st, 1e-12) * kd2), 10);
                    double g = r + CW2 * (Math.pow(r, 6) - r);
                    double fw = g * Math.pow((1 + Math.pow(CW3, 6)) / (Math.pow(g, 6) + Math.pow(CW3, 6)), 1.0 / 6);
                    double gam = 1;
                    if (s.transition) {
                        double reT = d * d * om / s.nu / 2.193;
                        double reTc = 803.73 * Math.pow(s.tu + 0.6067, -1.027);
                        double t1 = Math.max(reT - reTc, 0) / (0.002 * reTc), t2 = Math.max(nut[c] / (0.02 * s.nu), 0);
                        gam = 1 - Math.exp(-Math.sqrt(t1) - Math.sqrt(t2));
                    }
                    rhs += gam * CB1 * st * ntc * V
                            + CB2 / SIGMA * (gtx[c] * gtx[c] + gty[c] * gty[c] + gtz[c] * gtz[c]) * V;
                    ap += CW1 * fw * ntc / (d * d) * V;
                    double a = ap / s.relaxNt;
                    rhs += (1 - s.relaxNt) * a * nt[c];
                    aW[c] = nb[0]; aE[c] = nb[1]; aS[c] = nb[2]; aN[c] = nb[3]; aB[c] = nb[4]; aT[c] = nb[5];
                    aP[c] = a;
                    bt[c] = rhs;
                }
            }
        });
        lineGS(aP, bt, nt, 1);
        for (int c = 0; c < nc; c++) if (nt[c] < 0) nt[c] = 0;
    }

    private void updateNut() {
        for (int c = 0; c < nc; c++) {
            if (!s.turbulent || m.kind[c] == FinMesh3D.SOLID) {
                nut[c] = 0;
                continue;
            }
            double chi = nt[c] / s.nu, c3 = chi * chi * chi;
            nut[c] = nt[c] * c3 / (c3 + CV1 * CV1 * CV1);
        }
    }

    // ------------------------------------------------------------------------------------------------ forces

    /** Spanwise loading from the last forces() call: strip heights (m) and normal force per unit span (N/m per rho). */
    public double[] stripZ, stripFy;

    public Sample forces() {
        int strips = m.kTip;
        double[] sfy = new double[strips];
        double fx = 0, fy = 0, mz = 0, zm = 0;
        for (int axis = 0; axis < 3; axis++) {
            FinMesh3D.Faces F = axis == 0 ? m.fI : axis == 1 ? m.fJ : m.fK;
            for (int i = 0; i < (axis == 0 ? ni + 1 : ni); i++) {
                for (int k = 0; k < (axis == 2 ? nk + 1 : nk); k++) {
                    for (int j = 0; j < (axis == 1 ? nj + 1 : nj); j++) {
                        int f = axis == 0 ? m.fi(i, j, k) : axis == 1 ? m.fj(i, j, k) : m.fk(i, j, k);
                        if (F.type[f] != FinMesh3D.FIN_WALL) continue;
                        int lo, hi;
                        if (axis == 0) { lo = m.id(i - 1, j, k); hi = m.id(i, j, k); }
                        else if (axis == 1) { lo = m.id(i, j - 1, k); hi = m.id(i, j, k); }
                        else { lo = m.id(i, j, k - 1); hi = m.id(i, j, k); }
                        boolean loFluid = m.kind[lo] == FinMesh3D.FLUID;
                        int c = loFluid ? lo : hi;
                        double sg = loFluid ? 1 : -1;           // fluid cell's outward normal points into the fin
                        double sx = sg * F.sx[f], sy = sg * F.sy[f], sz = sg * F.sz[f];
                        double a = Math.sqrt(sx * sx + sy * sy + sz * sz);
                        double nx = sx / a, ny = sy / a, nz = sz / a;
                        double ur = u[c] - (-omega * F.fy[f]), vr = v[c] - omega * F.fx[f], wr = w[c];
                        double un = ur * nx + vr * ny + wr * nz;
                        double tx = ur - un * nx, ty = vr - un * ny;
                        double tau = s.nu / F.dn[f];
                        double dfx = p[c] * sx + tau * tx * a, dfy = p[c] * sy + tau * ty * a;
                        fx += dfx;
                        fy += dfy;
                        mz += F.fx[f] * dfy - F.fy[f] * dfx;
                        zm += F.fz[f] * dfy;
                        // Spanwise strips are the mesh's own layers; the tip face belongs to the top fin layer.
                        int layer = axis == 2 ? Math.min(k, m.kTip) - 1 : k;
                        if (layer >= 0 && layer < strips) sfy[layer] += dfy;
                    }
                }
            }
        }
        double q = 0.5 * s.velocity * s.velocity, S = m.fin.area();
        Sample smp = new Sample();
        smp.time = time;
        smp.delta = delta;
        smp.deltaRate = -omega;
        smp.cn = fy / (q * S);
        smp.ca = fx / (q * S);
        smp.cl = smp.cn * Math.cos(delta) - smp.ca * Math.sin(delta);
        smp.cd = smp.cn * Math.sin(delta) + smp.ca * Math.cos(delta);
        smp.ch = -mz / (q * S * m.fin.mac());
        smp.zcp = Math.abs(fy) > 1e-12 ? zm / fy : Double.NaN;
        smp.xcp = Math.abs(fy) > 1e-12 ? mz / fy : Double.NaN;
        stripZ = new double[strips];
        stripFy = new double[strips];
        for (int b = 0; b < strips; b++) {
            double z0 = m.vz[m.vid(0, 0, b)], z1 = m.vz[m.vid(0, 0, b + 1)];
            stripZ[b] = 0.5 * (z0 + z1);
            stripFy[b] = sfy[b] / (z1 - z0);
        }
        return smp;
    }

    // ------------------------------------------------------------------------------------------------ linear algebra

    /**
     * Alternating-direction line Gauss-Seidel: red-black lines along j (normal to the fin, the stiff direction at its
     * surface), then along k (spanwise, stiff where the cells are flattened toward the tip height).
     */
    private void lineGS(double[] diag, double[] rhs, double[] phi, int sweeps) {
        for (int sw = 0; sw < sweeps; sw++) {
            for (int color = 0; color <= 1; color++) sweep(diag, rhs, phi, sw % 2 == 0 ? color : 1 - color);
            for (int color = 0; color <= 1; color++) sweepZ(diag, rhs, phi, sw % 2 == 0 ? color : 1 - color);
        }
    }

    /** Lines along k at fixed (i, j), coloured by (i + j) parity; i and j neighbours explicit. */
    private void sweepZ(double[] diag, double[] rhs, double[] phi, int color) {
        IntConsumer body = i -> {
            double[] P = new double[nk], Q = new double[nk];
            for (int j = (i + color) & 1; j < nj; j += 2) {
                for (int k = 0; k < nk; k++) {
                    int c = m.id(i, j, k);
                    double r = rhs[c];
                    if (i > 0) r += aW[c] * phi[m.id(i - 1, j, k)];
                    if (i + 1 < ni) r += aE[c] * phi[m.id(i + 1, j, k)];
                    if (j > 0) r += aS[c] * phi[c - 1];
                    if (j + 1 < nj) r += aN[c] * phi[c + 1];
                    double sb = k > 0 ? aB[c] : 0;
                    double den = diag[c] - sb * (k > 0 ? P[k - 1] : 0);
                    P[k] = (k + 1 < nk ? aT[c] : 0) / den;
                    Q[k] = (r + sb * (k > 0 ? Q[k - 1] : 0)) / den;
                }
                phi[m.id(i, j, nk - 1)] = Q[nk - 1];
                for (int k = nk - 2; k >= 0; k--) phi[m.id(i, j, k)] = P[k] * phi[m.id(i, j, k + 1)] + Q[k];
            }
        };
        if (s.parallel) CpuLimit.parallelFor(0, ni, body);
        else for (int i = 0; i < ni; i++) body.accept(i);
    }

    private void sweep(double[] diag, double[] rhs, double[] phi, int color) {
        IntConsumer body = i -> {
            double[] P = new double[nj], Q = new double[nj];
            for (int k = (i + color) & 1; k < nk; k += 2) {
                int base = m.id(i, 0, k);
                for (int j = 0; j < nj; j++) {
                    int c = base + j;
                    double r = rhs[c];
                    if (i > 0) r += aW[c] * phi[m.id(i - 1, j, k)];
                    if (i + 1 < ni) r += aE[c] * phi[m.id(i + 1, j, k)];
                    if (k > 0) r += aB[c] * phi[m.id(i, j, k - 1)];
                    if (k + 1 < nk) r += aT[c] * phi[m.id(i, j, k + 1)];
                    double sc = j > 0 ? aS[c] : 0;
                    double den = diag[c] - sc * (j > 0 ? P[j - 1] : 0);
                    P[j] = (j + 1 < nj ? aN[c] : 0) / den;
                    Q[j] = (r + sc * (j > 0 ? Q[j - 1] : 0)) / den;
                }
                phi[base + nj - 1] = Q[nj - 1];
                for (int j = nj - 2; j >= 0; j--) phi[base + j] = P[j] * phi[base + j + 1] + Q[j];
            }
        };
        if (s.parallel) CpuLimit.parallelFor(0, ni, body);
        else for (int i = 0; i < ni; i++) body.accept(i);
    }

    private void matVec(double[] x, double[] y) {
        loopI(i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    double val = aP[c] * x[c];
                    if (i > 0) val -= aW[c] * x[m.id(i - 1, j, k)];
                    if (i + 1 < ni) val -= aE[c] * x[m.id(i + 1, j, k)];
                    if (j > 0) val -= aS[c] * x[c - 1];
                    if (j + 1 < nj) val -= aN[c] * x[c + 1];
                    if (k > 0) val -= aB[c] * x[m.id(i, j, k - 1)];
                    if (k + 1 < nk) val -= aT[c] * x[m.id(i, j, k + 1)];
                    y[c] = val;
                }
            }
        });
    }

    /** Symmetric preconditioner: forward line sweeps (j red, j black, k red, k black), then the same in reverse. */
    private void precondition(double[] r, double[] z) {
        Arrays.fill(z, 0);
        sweep(aP, r, z, 0);
        sweep(aP, r, z, 1);
        sweepZ(aP, r, z, 0);
        sweepZ(aP, r, z, 1);
        sweepZ(aP, r, z, 1);
        sweepZ(aP, r, z, 0);
        sweep(aP, r, z, 1);
        sweep(aP, r, z, 0);
    }

    private double dot(double[] a, double[] b) {
        double[] part = new double[ni];
        loopI(i -> {
            double t = 0;
            int c0 = m.id(i, 0, 0), c1 = c0 + nk * nj;
            for (int c = c0; c < c1; c++) t += a[c] * b[c];
            part[i] = t;
        });
        double t = 0;
        for (double x : part) t += x;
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
            final double al = rz / pq;
            double[] rnPart = new double[ni];
            loopI(i -> {
                int c0 = m.id(i, 0, 0), c1 = c0 + nk * nj;
                double rn = 0;
                for (int c = c0; c < c1; c++) {
                    x[c] += al * pp[c];
                    r[c] -= al * q[c];
                    rn += Math.abs(r[c]);
                }
                rnPart[i] = rn;
            });
            double rn = 0;
            for (double d : rnPart) rn += d;
            if (rn <= s.pressureRelTol * r0) break;
            precondition(r, z);
            double rzn = dot(r, z);
            final double beta = rzn / rz;
            rz = rzn;
            loopI(i -> {
                int c0 = m.id(i, 0, 0), c1 = c0 + nk * nj;
                for (int c = c0; c < c1; c++) pp[c] = z[c] + beta * pp[c];
            });
        }
    }

    // ------------------------------------------------------------------------------------------------ output

    public double speedRatio(int c) {
        return Math.sqrt(u[c] * u[c] + v[c] * v[c] + w[c] * w[c]) / s.velocity;
    }

    public double cp(int c) {
        return p[c] / (0.5 * s.velocity * s.velocity);
    }

    /** Streamwise (x) vorticity in c_r / U units, the leading-edge and tip vortices' signature. */
    public double vorticityX(int c) {
        return (gwy[c] - gvz[c]) * m.fin.rootChord / s.velocity;
    }

    public double vorticityMag(int c) {
        double ox = gwy[c] - gvz[c], oy = guz[c] - gwx[c], oz = gvx[c] - guy[c];
        return Math.sqrt(ox * ox + oy * oy + oz * oz) * m.fin.rootChord / s.velocity;
    }
}
