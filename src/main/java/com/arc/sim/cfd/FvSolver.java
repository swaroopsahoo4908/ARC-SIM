package com.arc.sim.cfd;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Steady incompressible finite-volume solver on an {@link AxiMesh}: the simpleFoam algorithm (SIMPLE pressure-velocity
 * coupling, collocated variables with Rhie-Chow face fluxes, kinematic pressure) with the Spalart-Allmaras
 * one-equation turbulence model, in axisymmetric or planar 2D form.
 *
 * <p>Discretisation follows the usual OpenFOAM choices: Gauss upwind or linearUpwind (deferred correction) for
 * convection, Gauss linear corrected-style Laplacians on the face-normal direction, implicit under-relaxation of the
 * transported fields and explicit relaxation of pressure. Units are SI with density 1 (kinematic), as in simpleFoam.
 */
public final class FvSolver {

    /** Solver controls, mirrored from controlDict / fvSchemes / fvSolution of a case. */
    public static final class Settings {
        public double velocity = 50;          // freestream, m/s
        public double nu = 1.5e-5;            // kinematic viscosity, m^2/s
        public boolean turbulent = true;
        public double nuTildaInlet = 3;       // in multiples of nu
        public boolean secondOrder = true;    // linearUpwind on U and nuTilda once started
        public int firstOrderIterations = 300;
        public int maxIterations = 4000;
        public double relaxU = 0.7, relaxP = 0.3, relaxNuTilda = 0.7;
        /** SIMPLEC (OpenFOAM "consistent yes"): rAU uses aP - sum(a_nb), pressure under-relaxation near 1. */
        public boolean consistent = false;
        /** Equivalent sand-grain roughness of the wall, m (Aupoix-Spalart rough-wall extension of SA). 0 = smooth. */
        public double roughness = 0;
        /**
         * Roughness applies from this x on (cells by centroid, wall faces by centre). The rough-wall model assumes the
         * grains sit inside a developed boundary layer; at the stagnation point of a rounded fin leading edge the layer
         * is microns thick, the model does not hold and the solution diverges, so a fin section starts it where the
         * leading-edge circle ends.
         */
        public double roughnessFromX = Double.NEGATIVE_INFINITY;
        public double continuityTol = 1e-5;   // residualControl, normalised
        /**
         * Optional: also require the total x-momentum imbalance ({@link #xMomentumResidual}) to be below this fraction
         * of the drag. The wall force settles long before a large separated wake does; this holds the run until the
         * wake carries its share of the momentum too. NaN to skip.
         */
        public double momentumTol = Double.NaN;
        public double forceTol = 2e-4;        // relative change of Cd over the averaging window
        /**
         * Optional (web runs): also stop once Cd is projected to be within this fraction of where it is heading.
         * Cd settles roughly geometrically, so three window averages give the ratio r between successive changes and
         * the change still to come, |d| r / (1 - r). Two checks in a row must agree. NaN to skip.
         */
        public double projectedTol = Double.NaN;
        public double projectedContinuityTol = 1e-4;
        /**
         * Optional (web runs): stop once the last four window averages of Cd lie within this fraction of each other
         * (continuity below {@link #projectedContinuityTol}). Unlike two windows, four span a full swing of the slow
         * wake oscillation, so a turning point can't pass for convergence. NaN to skip.
         */
        public double settledTol = Double.NaN;
        public int averageWindow = 300;
        public int pressureMaxIter = 300;
        public double pressureRelTol = 0.02;
        public int momentumSweeps = 2;
        public double refArea = 1, refLength = 1;
    }

    /** Per-iteration monitor values. */
    public static final class Monitor {
        public int iteration;
        public double continuity, momentum, nuTilda, cd, cdPressure, cdViscous;
    }

    public final AxiMesh m;
    public final Settings s;
    public final double[] u, v, p, nut, nuTilda;
    public final double[] flux;
    final double[] gux, gur, gvx, gvr, gpx, gpr, gnx, gnr;
    private final double[] aP, aE, aW, aN, aS, b, rAU;
    public final List<Monitor> history = new ArrayList<>();
    public double cd, cdPressure, cdViscous, cdBase;
    public boolean converged;
    /** True when the run stopped on {@link Settings#projectedTol} (web runs) rather than the full criterion. */
    public boolean settledEarly;
    private int projectedStreak;
    public volatile boolean cancelled;

    private static final double CB1 = 0.1355, SIGMA = 2.0 / 3.0, CB2 = 0.622, KAPPA = 0.41, CW2 = 0.3, CW3 = 2.0,
            CV1 = 7.1, CS = 0.3;
    private static final double CW1 = CB1 / (KAPPA * KAPPA) + (1 + CB2) / SIGMA;

    public FvSolver(AxiMesh mesh, Settings settings) {
        this.m = mesh;
        this.s = settings;
        int n = mesh.nc;
        u = new double[n];
        v = new double[n];
        p = new double[n];
        nut = new double[n];
        nuTilda = new double[n];
        flux = new double[mesh.nf];
        gux = new double[n];
        gur = new double[n];
        gvx = new double[n];
        gvr = new double[n];
        gpx = new double[n];
        gpr = new double[n];
        gnx = new double[n];
        gnr = new double[n];
        aP = new double[n];
        aE = new double[n];
        aW = new double[n];
        aN = new double[n];
        aS = new double[n];
        b = new double[n];
        rAU = new double[n];
        for (int c = 0; c < n; c++) {
            if (m.solid[c]) continue;
            u[c] = s.velocity;
            nuTilda[c] = s.turbulent ? s.nuTildaInlet * s.nu : 0;
        }
        updateNut();
        for (int f = 0; f < m.nf; f++) {
            if (m.type[f] == AxiMesh.INTERIOR || m.type[f] == AxiMesh.INLET || m.type[f] == AxiMesh.OUTLET) {
                flux[f] = s.velocity * m.sx[f];
            }
        }
    }

    /**
     * Starts from another solution of the same body (usually a coarser mesh) instead of free stream: each cell takes
     * the value of the cell of {@code from} it lies in (by x, then by r within that column). The answer it converges
     * to is the same; only the starting point changes, so the wake has less to settle.
     */
    public void startFrom(FvSolver from) {
        startFrom(from, 1);
    }

    /** As {@link #startFrom(FvSolver)}, with velocities scaled by {@code scale} (pressure by its square). */
    public void startFrom(FvSolver from, double scale) {
        AxiMesh a = from.m;
        int ci = 0;
        for (int i = 0; i < m.ni; i++) {
            for (int j = 0; j < m.nj; j++) {
                int c = i * m.nj + j;
                if (m.solid[c]) continue;
                double x = m.xc[c], r = m.rc[c];
                int ic = Math.max(0, Math.min(a.ni - 1, lowerIndex(a.xv, x)));
                double[] rv = a.rv[ic];
                double[] rmid = new double[a.nj + 1];
                for (int k = 0; k <= a.nj; k++) rmid[k] = 0.5 * (rv[k] + a.rv[ic + 1][k]);
                int jc = Math.max(0, Math.min(a.nj - 1, lowerIndex(rmid, r)));
                int src = ic * a.nj + jc;
                if (a.solid[src]) {
                    // Fine wall cells can fall in a coarse solid cell: take the nearest fluid cell outward.
                    while (jc + 1 < a.nj && a.solid[ic * a.nj + jc]) jc++;
                    src = ic * a.nj + jc;
                }
                u[c] = from.u[src] * scale;
                v[c] = from.v[src] * scale;
                p[c] = from.p[src] * scale * scale;
                nuTilda[c] = from.nuTilda[src] * scale;
                ci++;
            }
        }
        updateNut();
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            if (q >= 0 && !m.solid[o] && !m.solid[q]) {
                double l = m.lam[f];
                flux[f] = (l * u[o] + (1 - l) * u[q]) * m.sx[f] + (l * v[o] + (1 - l) * v[q]) * m.sr[f];
            }
        }
    }

    private static int lowerIndex(double[] edges, double x) {
        int lo = 0, hi = edges.length - 1;
        if (x <= edges[0]) return 0;
        if (x >= edges[hi]) return hi - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (edges[mid] <= x) lo = mid;
            else hi = mid;
        }
        return lo;
    }

    /** Runs SIMPLE iterations until converged, cancelled or out of iterations. */
    /** Where to save the state every {@link #checkpointEveryMs} (long runs survive a restart), or null. */
    public java.io.File checkpointFile;
    public long checkpointEveryMs = 10 * 60 * 1000;

    /** Picks up a checkpoint of this same run; the next solve() continues after its last iteration. */
    public boolean resume(java.io.File f) {
        boolean ok = CfdCache.load(f, in -> {
            CfdCache.readArray(in, u);
            CfdCache.readArray(in, v);
            CfdCache.readArray(in, p);
            CfdCache.readArray(in, nuTilda);
            CfdCache.readArray(in, flux);
            int n = in.readInt();
            history.clear();
            for (int k = 0; k < n; k++) {
                Monitor mon = new Monitor();
                mon.iteration = in.readInt();
                mon.continuity = in.readDouble();
                mon.momentum = in.readDouble();
                mon.nuTilda = in.readDouble();
                mon.cd = in.readDouble();
                mon.cdPressure = in.readDouble();
                mon.cdViscous = in.readDouble();
                history.add(mon);
            }
        });
        if (ok) updateNut();
        else history.clear();
        return ok;
    }

    private void saveCheckpoint() {
        CfdCache.save(checkpointFile, out -> {
            CfdCache.writeArray(out, u);
            CfdCache.writeArray(out, v);
            CfdCache.writeArray(out, p);
            CfdCache.writeArray(out, nuTilda);
            CfdCache.writeArray(out, flux);
            out.writeInt(history.size());
            for (Monitor mon : history) {
                out.writeInt(mon.iteration);
                out.writeDouble(mon.continuity);
                out.writeDouble(mon.momentum);
                out.writeDouble(mon.nuTilda);
                out.writeDouble(mon.cd);
                out.writeDouble(mon.cdPressure);
                out.writeDouble(mon.cdViscous);
            }
        });
    }

    public void solve(Consumer<Monitor> onIteration) {
        double[] cdHist = new double[s.maxIterations + 1];
        int start = 1;
        for (Monitor h : history) {
            if (h.iteration <= s.maxIterations) cdHist[h.iteration] = h.cd;
            start = h.iteration + 1;
        }
        long lastSave = System.currentTimeMillis();
        for (int it = start; it <= s.maxIterations; it++) {
            if (checkpointFile != null && System.currentTimeMillis() - lastSave > checkpointEveryMs) {
                saveCheckpoint();
                lastSave = System.currentTimeMillis();
            }
            if (cancelled || Thread.currentThread().isInterrupted()) {
                cancelled = true;
                break;
            }
            boolean ho = s.secondOrder && it > s.firstOrderIterations;
            Monitor mon = iterate(ho);
            mon.iteration = it;
            history.add(mon);
            cdHist[it] = mon.cd;
            if (onIteration != null) onIteration.accept(mon);
            if (!Double.isFinite(mon.cd) || !Double.isFinite(mon.continuity)) {
                throw new IllegalStateException("solution diverged at iteration " + it);
            }
            int w = s.averageWindow;
            if (!Double.isNaN(s.settledTol) && mon.continuity < s.projectedContinuityTol
                    && settled(cdHist, it, w, s.firstOrderIterations, s.settledTol)) {
                converged = true;
                settledEarly = true;
                break;
            }
            if (!Double.isNaN(s.projectedTol)) {
                projectedStreak = projectedStreak(cdHist, it, w, s.firstOrderIterations, s.projectedTol,
                        mon.continuity < s.projectedContinuityTol, projectedStreak);
                if (projectedStreak >= 2) {
                    converged = true;
                    settledEarly = true;
                    break;
                }
            }
            if (it > s.firstOrderIterations + 2 * w && mon.continuity < s.continuityTol) {
                double a1 = avg(cdHist, it - w + 1, it), a0 = avg(cdHist, it - 2 * w + 1, it - w);
                if (Math.abs(a1 - a0) <= s.forceTol * Math.abs(a1) && (it % w == 0 || it == s.maxIterations)) {
                    if (!Double.isNaN(s.momentumTol)) {
                        momentumImbalance = momentumImbalanceCd() / Math.max(1e-12, Math.abs(a1));
                        if (momentumImbalance > s.momentumTol) continue;
                    }
                    converged = true;
                    break;
                }
            }
        }
        // Report forces averaged over the last window (steady RANS behind a blunt base keeps a small oscillation).
        int last = history.size();
        int w = Math.min(s.averageWindow, Math.max(1, last / 5));
        double sum = 0, sp = 0, sv = 0;
        for (int k = last - w; k < last; k++) {
            sum += history.get(k).cd;
            sp += history.get(k).cdPressure;
            sv += history.get(k).cdViscous;
        }
        cd = sum / w;
        cdPressure = sp / w;
        cdViscous = sv / w;
        computeForces(null);
    }

    /**
     * The projected-settling check, every {@code w} iterations once three windows of second-order iterations exist.
     * Returns the new count of checks in a row that passed (unchanged between checks).
     */
    static int projectedStreak(double[] cdHist, int it, int w, int firstOrder, double tol, boolean continuityOk, int streak) {
        if (it % w != 0 || it < firstOrder + 3 * w) return streak;
        double x0 = avg(cdHist, it - 3 * w + 1, it - 2 * w), x1 = avg(cdHist, it - 2 * w + 1, it - w), x2 = avg(cdHist, it - w + 1, it);
        double d1 = x1 - x0, d2 = x2 - x1, mag = Math.max(1e-12, Math.abs(x2));
        double r = d1 != 0 ? d2 / d1 : 1;
        double remaining;
        if (r >= 0 && r < 0.95) remaining = Math.abs(d2) * r / (1 - r) / mag;
        else remaining = Math.abs(d2) / mag < tol / 20 ? 0 : Double.POSITIVE_INFINITY; // oscillating, but barely moving
        return remaining < tol && continuityOk ? streak + 1 : 0;
    }

    /** Every {@code w} iterations: are the last four window averages of Cd within {@code tol} of each other? */
    static boolean settled(double[] cdHist, int it, int w, int firstOrder, double tol) {
        if (it % w != 0 || it < firstOrder + 4 * w) return false;
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (int k = 0; k < 4; k++) {
            double a = avg(cdHist, it - (k + 1) * w + 1, it - k * w);
            lo = Math.min(lo, a);
            hi = Math.max(hi, a);
        }
        return hi - lo <= tol * Math.max(1e-12, Math.abs(hi));
    }

    /** For tests outside the package. */
    public static boolean settledForTest(double[] cdHist, int it, int w, int firstOrder, double tol) {
        return settled(cdHist, it, w, firstOrder, tol);
    }

    /** For tests outside the package. */
    public static int projectedStreakForTest(double[] cdHist, int it, int w, int firstOrder, double tol, boolean continuityOk, int streak) {
        return projectedStreak(cdHist, it, w, firstOrder, tol, continuityOk, streak);
    }

    private static double avg(double[] a, int from, int to) {
        double s = 0;
        for (int k = from; k <= to; k++) s += a[k];
        return s / (to - from + 1);
    }

    /** One SIMPLE iteration. */
    Monitor iterate(boolean highOrder) {
        Monitor mon = new Monitor();
        gradients();
        // Momentum predictor (u and v share the diagonal, as in simpleFoam's UEqn).
        double resU = momentum(highOrder);
        // Pressure correction.
        double cont = pressureCorrection();
        if (s.turbulent) {
            gradients();
            mon.nuTilda = turbulence(highOrder);
            updateNut();
        }
        double[] f = computeForces(null);
        mon.cd = f[0];
        mon.cdPressure = f[1];
        mon.cdViscous = f[2];
        mon.continuity = cont;
        mon.momentum = resU;
        return mon;
    }

    // ------------------------------------------------------------------------------------------------- gradients

    void gradients() {
        int n = m.nc;
        java.util.Arrays.fill(gux, 0);
        java.util.Arrays.fill(gur, 0);
        java.util.Arrays.fill(gvx, 0);
        java.util.Arrays.fill(gvr, 0);
        java.util.Arrays.fill(gpx, 0);
        java.util.Arrays.fill(gpr, 0);
        java.util.Arrays.fill(gnx, 0);
        java.util.Arrays.fill(gnr, 0);
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            double nx = m.px[f], nr = m.pr[f];
            double uf, vf, pf, tf;
            if (q >= 0) {
                double l = m.lam[f];
                uf = l * u[o] + (1 - l) * u[q];
                vf = l * v[o] + (1 - l) * v[q];
                pf = l * p[o] + (1 - l) * p[q];
                tf = l * nuTilda[o] + (1 - l) * nuTilda[q];
            } else {
                double[] bv = boundaryValues(f);
                uf = bv[0];
                vf = bv[1];
                pf = bv[2];
                tf = bv[3];
            }
            gux[o] += uf * nx; gur[o] += uf * nr;
            gvx[o] += vf * nx; gvr[o] += vf * nr;
            gpx[o] += pf * nx; gpr[o] += pf * nr;
            gnx[o] += tf * nx; gnr[o] += tf * nr;
            if (q >= 0) {
                gux[q] -= uf * nx; gur[q] -= uf * nr;
                gvx[q] -= vf * nx; gvr[q] -= vf * nr;
                gpx[q] -= pf * nx; gpr[q] -= pf * nr;
                gnx[q] -= tf * nx; gnr[q] -= tf * nr;
            }
        }
        for (int c = 0; c < n; c++) {
            if (m.solid[c]) continue;
            double ia = 1.0 / m.area[c];
            gux[c] *= ia; gur[c] *= ia; gvx[c] *= ia; gvr[c] *= ia;
            gpx[c] *= ia; gpr[c] *= ia; gnx[c] *= ia; gnr[c] *= ia;
        }
    }

    /** Face values on a boundary: u, v, p, nuTilda. */
    private double[] boundaryValues(int f) {
        int o = m.own[f];
        switch (m.type[f]) {
            case AxiMesh.INLET:
                return new double[]{s.velocity, 0, p[o], s.turbulent ? s.nuTildaInlet * s.nu : 0};
            case AxiMesh.OUTLET:
                return new double[]{u[o], v[o], 0, nuTilda[o]};
            case AxiMesh.WALL:
                return new double[]{0, 0, p[o], 0};
            default: // AXIS, TOP: symmetry plane y/r = const
                return new double[]{u[o], 0, p[o], nuTilda[o]};
        }
    }

    // ------------------------------------------------------------------------------------------------- momentum

    private double momentum(boolean highOrder) {
        int n = m.nc;
        double[] bu = new double[n], bv = new double[n];
        java.util.Arrays.fill(aP, 0);
        java.util.Arrays.fill(aE, 0);
        java.util.Arrays.fill(aW, 0);
        java.util.Arrays.fill(aN, 0);
        java.util.Arrays.fill(aS, 0);
        double[] diagV = new double[n];
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            double F = flux[f];
            double sxf = m.sx[f], srf = m.sr[f];
            if (q >= 0) {
                double l = m.lam[f];
                double nuf = s.nu + l * nut[o] + (1 - l) * nut[q];
                double D = nuf * m.dcoef[f];
                double ao = D + Math.max(-F, 0), aq = D + Math.max(F, 0);
                addNeighbour(o, m.dirOwn[f], ao);
                addNeighbour(q, opposite(m.dirOwn[f]), aq);
                aP[o] += D + Math.max(F, 0);
                aP[q] += D + Math.max(-F, 0);
                // Explicit transpose part of the stress: nu_eff (grad U)^T . S
                double gx_ux = l * gux[o] + (1 - l) * gux[q], gx_vx = l * gvx[o] + (1 - l) * gvx[q];
                double gr_ur = l * gur[o] + (1 - l) * gur[q], gr_vr = l * gvr[o] + (1 - l) * gvr[q];
                double tu = nuf * (gx_ux * sxf + gx_vx * srf);
                double tv = nuf * (gr_ur * sxf + gr_vr * srf);
                bu[o] += tu; bu[q] -= tu;
                bv[o] += tv; bv[q] -= tv;
                // Pressure force on the cell faces.
                double pf = l * p[o] + (1 - l) * p[q];
                bu[o] -= pf * sxf; bu[q] += pf * sxf;
                bv[o] -= pf * srf; bv[q] += pf * srf;
                if (highOrder) {
                    int up = F >= 0 ? o : q;
                    double dxu = m.fx[f] - m.xc[up], dru = m.fr[f] - m.rc[up];
                    double cu = F * (gux[up] * dxu + gur[up] * dru);
                    double cv = F * (gvx[up] * dxu + gvr[up] * dru);
                    bu[o] -= cu; bu[q] += cu;
                    bv[o] -= cv; bv[q] += cv;
                }
            } else {
                byte t = m.type[f];
                double nuf = s.nu + (t == AxiMesh.WALL ? wallNut(f) : nut[o]);
                double D = nuf * m.dcoef[f];
                double[] bvals = boundaryValues(f);
                switch (t) {
                    case AxiMesh.INLET:
                        aP[o] += D + Math.max(F, 0);
                        bu[o] += (D + Math.max(-F, 0)) * s.velocity;
                        diagV[o] += 0;
                        break;
                    case AxiMesh.OUTLET:
                        aP[o] += Math.max(F, 0);
                        break;
                    case AxiMesh.WALL:
                        aP[o] += D;
                        break;
                    default:
                        // Symmetry: zero normal velocity. Normal is radial for the axis and the top boundary.
                        diagV[o] += D;
                        break;
                }
                bu[o] -= bvals[2] * sxf;
                bv[o] -= bvals[2] * srf;
            }
        }
        double alpha = s.relaxU;
        double res = 0;
        double[] apV = new double[n];
        for (int c = 0; c < n; c++) {
            if (m.solid[c]) {
                aP[c] = 1;
                bu[c] = 0;
                bv[c] = 0;
                apV[c] = 1;
                continue;
            }
            if (m.axisym) {
                bv[c] += p[c] * m.area[c];
                double r = Math.max(m.rc[c], 1e-9);
                diagV[c] += 2 * (s.nu + nut[c]) * m.vol[c] / (r * r);
            }
            double a = aP[c] / alpha;
            double sumNb = aE[c] + aW[c] + aN[c] + aS[c];
            rAU[c] = s.consistent ? m.vol[c] / Math.max(a - sumNb, 0.05 * a) : m.vol[c] / a;
            apV[c] = (aP[c] + diagV[c]) / alpha;
            bu[c] += (1 - alpha) * a * u[c];
            bv[c] += (1 - alpha) / alpha * (aP[c] + diagV[c]) * v[c];
        }
        double[] diagU = new double[n];
        for (int c = 0; c < n; c++) diagU[c] = m.solid[c] ? 1 : aP[c] / alpha;
        res += residualNorm(diagU, bu, u);
        LinearSolvers.lineGaussSeidel(m.ni, m.nj, diagU, aE, aW, aN, aS, bu, u, s.momentumSweeps);
        LinearSolvers.lineGaussSeidel(m.ni, m.nj, apV, aE, aW, aN, aS, bv, v, s.momentumSweeps);
        return res;
    }

    private double residualNorm(double[] diag, double[] rhs, double[] phi) {
        double[] r = new double[m.nc];
        LinearSolvers.residual(m.ni, m.nj, diag, aE, aW, aN, aS, rhs, phi, r);
        double num = 0, den = 0;
        for (int c = 0; c < m.nc; c++) {
            if (m.solid[c]) continue;
            num += Math.abs(r[c]);
            den += Math.abs(diag[c] * phi[c]);
        }
        return num / Math.max(den, 1e-30);
    }

    private void addNeighbour(int c, byte dir, double a) {
        switch (dir) {
            case 0: aE[c] += a; break;
            case 1: aW[c] += a; break;
            case 2: aN[c] += a; break;
            default: aS[c] += a; break;
        }
    }

    private static byte opposite(byte dir) {
        return (byte) (dir ^ 1);
    }

    // ------------------------------------------------------------------------------------------------- pressure

    private double pressureCorrection() {
        int n = m.nc;
        gradients(); // fresh pressure gradient for Rhie-Chow with the predicted velocity
        java.util.Arrays.fill(aP, 0);
        java.util.Arrays.fill(aE, 0);
        java.util.Arrays.fill(aW, 0);
        java.util.Arrays.fill(aN, 0);
        java.util.Arrays.fill(aS, 0);
        java.util.Arrays.fill(b, 0);
        double[] coef = new double[m.nf];
        double inflow = 0;
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            double sxf = m.sx[f], srf = m.sr[f];
            if (q >= 0) {
                double l = m.lam[f];
                double ub = l * u[o] + (1 - l) * u[q], vb = l * v[o] + (1 - l) * v[q];
                double db = l * rAU[o] + (1 - l) * rAU[q];
                double gpb = (l * gpx[o] + (1 - l) * gpx[q]) * sxf + (l * gpr[o] + (1 - l) * gpr[q]) * srf;
                double F = ub * sxf + vb * srf - db * ((p[q] - p[o]) * m.dcoef[f] - gpb);
                flux[f] = F;
                double cf = db * m.dcoef[f];
                coef[f] = cf;
                addNeighbour(o, m.dirOwn[f], cf);
                addNeighbour(q, opposite(m.dirOwn[f]), cf);
                aP[o] += cf;
                aP[q] += cf;
            } else {
                switch (m.type[f]) {
                    case AxiMesh.INLET:
                        flux[f] = s.velocity * sxf;
                        inflow += -flux[f];
                        break;
                    case AxiMesh.OUTLET: {
                        double gp = gpx[o] * sxf + gpr[o] * srf;
                        double F = u[o] * sxf + v[o] * srf - rAU[o] * ((0 - p[o]) * m.dcoef[f] - gp);
                        flux[f] = F;
                        double cf = rAU[o] * m.dcoef[f];
                        coef[f] = cf;
                        aP[o] += cf;
                        break;
                    }
                    default:
                        flux[f] = 0;
                }
            }
        }
        double imbalance = 0;
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            b[o] -= flux[f];
            if (q >= 0) b[q] += flux[f];
        }
        for (int c = 0; c < n; c++) {
            if (m.solid[c]) {
                aP[c] = 1;
                b[c] = 0;
            }
            imbalance += Math.abs(b[c]);
        }
        double[] pc = new double[n];
        LinearSolvers.pcgDic(m.ni, m.nj, aP, aE, aW, aN, aS, b, pc, s.pressureRelTol, s.pressureMaxIter);
        // Correct face fluxes exactly (keeps the faces mass-conservative), then cell velocities and pressure.
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            if (q >= 0) flux[f] -= coef[f] * (pc[q] - pc[o]);
            else if (m.type[f] == AxiMesh.OUTLET) flux[f] -= coef[f] * (0 - pc[o]);
        }
        double[] gx = new double[n], gr = new double[n];
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            double val;
            if (q >= 0) val = m.lam[f] * pc[o] + (1 - m.lam[f]) * pc[q];
            else val = m.type[f] == AxiMesh.OUTLET ? 0 : pc[o];
            gx[o] += val * m.sx[f];
            gr[o] += val * m.sr[f];
            if (q >= 0) {
                gx[q] -= val * m.sx[f];
                gr[q] -= val * m.sr[f];
            }
        }
        for (int c = 0; c < n; c++) {
            if (m.solid[c]) continue;
            double rhs = 0;
            if (m.axisym) rhs = pc[c] * m.area[c]; // the azimuthal faces' share of the pressure force
            u[c] -= rAU[c] / m.vol[c] * gx[c];
            v[c] -= rAU[c] / m.vol[c] * (gr[c] - rhs);
            p[c] += s.relaxP * pc[c];
        }
        return imbalance / Math.max(inflow, 1e-30);
    }

    // ------------------------------------------------------------------------------------------------- turbulence

    private double turbulence(boolean highOrder) {
        int n = m.nc;
        java.util.Arrays.fill(aP, 0);
        java.util.Arrays.fill(aE, 0);
        java.util.Arrays.fill(aW, 0);
        java.util.Arrays.fill(aN, 0);
        java.util.Arrays.fill(aS, 0);
        java.util.Arrays.fill(b, 0);
        double inlet = s.nuTildaInlet * s.nu;
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            double F = flux[f];
            if (q >= 0) {
                double l = m.lam[f];
                double g = (s.nu + l * nuTilda[o] + (1 - l) * nuTilda[q]) / SIGMA;
                double D = g * m.dcoef[f];
                addNeighbour(o, m.dirOwn[f], D + Math.max(-F, 0));
                addNeighbour(q, opposite(m.dirOwn[f]), D + Math.max(F, 0));
                aP[o] += D + Math.max(F, 0);
                aP[q] += D + Math.max(-F, 0);
                if (highOrder) {
                    int up = F >= 0 ? o : q;
                    double cu = F * (gnx[up] * (m.fx[f] - m.xc[up]) + gnr[up] * (m.fr[f] - m.rc[up]));
                    // Limit the correction so the face value stays between the two cell values (bounded scheme).
                    double lo = Math.min(nuTilda[o], nuTilda[q]), hi = Math.max(nuTilda[o], nuTilda[q]);
                    double phiF = nuTilda[up] + cu / (Math.abs(F) > 1e-300 ? F : 1e-300);
                    phiF = Math.max(lo, Math.min(hi, phiF));
                    double corr = F * (phiF - nuTilda[up]);
                    b[o] -= corr;
                    b[q] += corr;
                }
            } else {
                switch (m.type[f]) {
                    case AxiMesh.INLET: {
                        double D = (s.nu + inlet) / SIGMA * m.dcoef[f];
                        aP[o] += D + Math.max(F, 0);
                        b[o] += (D + Math.max(-F, 0)) * inlet;
                        break;
                    }
                    case AxiMesh.OUTLET:
                        aP[o] += Math.max(F, 0);
                        break;
                    case AxiMesh.WALL: {
                        // Smooth wall: nuTilda = 0. Rough wall (Aupoix-Spalart): d(nuTilda)/dn = nuTilda / d0, so the
                        // wall value is nuTilda_P * d0 / (d0 + dn) and the flux shrinks by dn / (d0 + dn).
                        double d0 = m.fx[f] >= s.roughnessFromX ? d0() : 0;
                        double g = (s.nu + Math.max(nuTilda[o], 0) * d0 / (d0 + m.dn[f])) / SIGMA * m.dcoef[f];
                        aP[o] += g * m.dn[f] / (d0 + m.dn[f]);
                        break;
                    }
                    default:
                        break;
                }
            }
        }
        for (int c = 0; c < n; c++) {
            if (m.solid[c]) {
                aP[c] = 1;
                b[c] = 0;
                continue;
            }
            double nt = Math.max(nuTilda[c], 0);
            boolean rough = s.roughness > 0 && m.xc[c] >= s.roughnessFromX;
            double d = m.wallDist[c] + (rough ? d0() : 0);
            double chiR = nt / s.nu + (rough ? 0.5 * s.roughness / d : 0);
            double fv1 = chiR * chiR * chiR / (chiR * chiR * chiR + CV1 * CV1 * CV1);
            double chi = nt / s.nu;
            double fv2 = 1 - chi / (1 + chi * fv1);
            double omega = Math.abs(gur[c] - gvx[c]);
            double kd2 = KAPPA * KAPPA * d * d;
            double sTilda = Math.max(omega + fv2 * nt / kd2, CS * omega);
            double r = Math.min(nt / (Math.max(sTilda, 1e-12) * kd2), 10);
            double g = r + CW2 * (Math.pow(r, 6) - r);
            double fw = g * Math.pow((1 + Math.pow(CW3, 6)) / (Math.pow(g, 6) + Math.pow(CW3, 6)), 1.0 / 6);
            double vol = m.vol[c];
            b[c] += CB1 * sTilda * nt * vol;
            b[c] += CB2 / SIGMA * (gnx[c] * gnx[c] + gnr[c] * gnr[c]) * vol;
            aP[c] += CW1 * fw * nt / (d * d) * vol;
            double a = aP[c] / s.relaxNuTilda;
            b[c] += (1 - s.relaxNuTilda) * a * nuTilda[c];
            aP[c] = a;
        }
        double res = residualNorm(aP, b, nuTilda);
        LinearSolvers.lineGaussSeidel(m.ni, m.nj, aP, aE, aW, aN, aS, b, nuTilda, s.momentumSweeps);
        for (int c = 0; c < n; c++) if (nuTilda[c] < 0) nuTilda[c] = 0;
        return res;
    }

    /** Wall-normal offset of the rough-wall model: d0 = 0.03 ks. */
    private double d0() {
        return 0.03 * s.roughness;
    }

    /** Eddy viscosity on a wall face under the rough-wall model (zero on a smooth wall). */
    private double wallNut(int f) {
        if (s.roughness <= 0 || !s.turbulent || m.fx[f] < s.roughnessFromX) return 0;
        int o = m.own[f];
        double d0 = d0();
        double ntw = Math.max(nuTilda[o], 0) * d0 / (d0 + m.dn[f]);
        double chi = ntw / s.nu + 0.5 * s.roughness / d0;
        double c3 = chi * chi * chi;
        return ntw * c3 / (c3 + CV1 * CV1 * CV1);
    }

    private void updateNut() {
        for (int c = 0; c < m.nc; c++) {
            if (m.solid[c] || !s.turbulent) {
                nut[c] = 0;
                continue;
            }
            double chi = nuTilda[c] / s.nu + (s.roughness > 0 && m.xc[c] >= s.roughnessFromX
                    ? 0.5 * s.roughness / (m.wallDist[c] + d0()) : 0);
            double c3 = chi * chi * chi;
            nut[c] = nuTilda[c] * c3 / (c3 + CV1 * CV1 * CV1);
        }
    }

    // ------------------------------------------------------------------------------------------------- forces

    /**
     * Drag coefficient from the wall faces: {total, pressure, viscous, base}. When {@code wallOut} is given it
     * receives one row per wall face: x, r, Cp, Cf (signed along the local surface tangent toward +x).
     */
    public double[] computeForces(List<double[]> wallOut) {
        double q = 0.5 * s.velocity * s.velocity;
        double ring = m.axisym ? 2 * Math.PI : 1;
        double fp = 0, fv = 0, fb = 0;
        for (int f = 0; f < m.nf; f++) {
            if (m.type[f] != AxiMesh.WALL) continue;
            int o = m.own[f];
            double sxf = m.sx[f], srf = m.sr[f];
            double smag = Math.hypot(sxf, srf);
            if (smag < 1e-30) continue;
            double nx = sxf / smag, nr = srf / smag;
            // Tangential velocity of the wall-adjacent cell.
            double un = u[o] * nx + v[o] * nr;
            double tx = u[o] - un * nx, tr = v[o] - un * nr;
            double tau = (s.nu + wallNut(f)) / m.dn[f];
            double pressureX = p[o] * sxf;           // force on the wall from the fluid, x part
            double viscX = tau * tx * smag;
            fp += pressureX;
            fv += viscX;
            if (nx < -0.9 && m.fx[f] > 0.5 * m.spec.bodyLength) fb += pressureX;
            if (wallOut != null) {
                double tl = Math.hypot(tx, tr);
                double sign = tx >= 0 ? 1 : -1;
                wallOut.add(new double[]{m.fx[f], m.fr[f], p[o] / q, sign * tau * tl / q, nx, nr});
            }
        }
        double den = q * s.refArea;
        return new double[]{(fp + fv) * ring / den, fp * ring / den, fv * ring / den, fb * ring / den};
    }

    /**
     * Diagnostic: residual of the steady x-momentum equation in each fluid cell, assembled from the same face terms as
     * the solver (upwind convection with the linear-upwind correction when second order, diffusion with the explicit
     * transpose part, interpolated face pressure, the boundary conditions) and no under-relaxation. It is the net
     * outflow of x-momentum plus the x-force the faces exert, per radian in axisymmetric meshes, so its sum over any
     * group of cells is that group's momentum imbalance; at convergence every entry is zero to rounding.
     */
    public double[] xMomentumResidual() {
        gradients();
        double[] r = new double[m.nc];
        for (int f = 0; f < m.nf; f++) {
            double out = faceXMomentum(f);
            r[m.own[f]] += out;
            if (m.nei[f] >= 0) r[m.nei[f]] -= out;
        }
        for (int c = 0; c < m.nc; c++) if (m.solid[c]) r[c] = 0;
        return r;
    }

    /**
     * Control-volume drag coefficient on the box of cells i1 <= i < i2, j < J: the x-momentum leaving through the box
     * faces, with each face term exactly as the solver discretises it, so D = (inflow - outflow) of momentum + face
     * forces. By construction it equals the momentum-equation wall force inside the box minus the residual summed over
     * the box's cells, which tests the scheme's conservation to rounding error; at convergence it equals the drag.
     *
     * @return {box drag, wall force inside the box from the momentum equation, residual summed over the box}, as Cd
     */
    public double[] controlVolumeDrag(int i1, int i2, int J) {
        gradients();
        double box = 0, wall = 0, res = 0;
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            boolean in = inBox(o, i1, i2, J), qin = q >= 0 && inBox(q, i1, i2, J);
            double out = faceXMomentum(f);
            if (q < 0) {
                if (!in) continue;
                if (m.type[f] == AxiMesh.WALL) wall += out;
                else box += out;
            } else if (in && !qin) box += out;
            else if (!in && qin) box -= out;
            if (in) res += out;
            if (qin) res -= out;
        }
        double ring = m.axisym ? 2 * Math.PI : 1, den = 0.5 * s.velocity * s.velocity * s.refArea;
        // Drag on the body = -(momentum out + force through the box surface) + residual: written with signs so that
        // box + wall force = residual.
        return new double[]{-box * ring / den, wall * ring / den, res * ring / den};
    }

    private boolean inBox(int c, int i1, int i2, int J) {
        int i = c / m.nj, j = c % m.nj;
        return i >= i1 && i < i2 && j < J && !m.solid[c];
    }

    /** x-momentum leaving the face's owner through it (convection, diffusion with the transpose part, pressure). */
    private double faceXMomentum(int f) {
            int o = m.own[f], q = m.nei[f];
            double F = flux[f], sxf = m.sx[f], srf = m.sr[f];
            if (q >= 0) {
                double l = m.lam[f];
                double nuf = s.nu + l * nut[o] + (1 - l) * nut[q];
                int up = F >= 0 ? o : q;
                double uf = u[up];
                if (s.secondOrder) uf += gux[up] * (m.fx[f] - m.xc[up]) + gur[up] * (m.fr[f] - m.rc[up]);
                double gx_ux = l * gux[o] + (1 - l) * gux[q], gx_vx = l * gvx[o] + (1 - l) * gvx[q];
                return F * uf - nuf * m.dcoef[f] * (u[q] - u[o]) - nuf * (gx_ux * sxf + gx_vx * srf)
                        + (l * p[o] + (1 - l) * p[q]) * sxf;
            }
            byte t = m.type[f];
            double nuf = s.nu + (t == AxiMesh.WALL ? wallNut(f) : nut[o]);
            double D = nuf * m.dcoef[f];
            double[] b = boundaryValues(f);
            double out = b[2] * sxf;
            switch (t) {
                case AxiMesh.INLET -> out += F * s.velocity - D * (s.velocity - u[o]);
                case AxiMesh.OUTLET -> out += F * u[o];
                case AxiMesh.WALL -> out += D * u[o];
                default -> { }
            }
            return out;
    }

    /** Total x-momentum imbalance as a drag coefficient (absolute value), from {@link #xMomentumResidual}. */
    public double momentumImbalanceCd() {
        double t = 0;
        for (double x : xMomentumResidual()) t += x;
        double ring = m.axisym ? 2 * Math.PI : 1;
        return Math.abs(t) * ring / (0.5 * s.velocity * s.velocity * s.refArea);
    }

    /** Last momentum imbalance checked by the convergence test, as a fraction of the drag (NaN if never checked). */
    public double momentumImbalance = Double.NaN;

    /** Surface rows (x, r, Cp, Cf, nx, nr) for every wall face, sorted along the body. */
    public List<double[]> surface() {
        List<double[]> rows = new ArrayList<>();
        computeForces(rows);
        return rows;
    }

    public double maxYPlus() {
        double mx = 0;
        for (int f = 0; f < m.nf; f++) {
            if (m.type[f] != AxiMesh.WALL) continue;
            int o = m.own[f];
            double ut = Math.sqrt(s.nu * Math.hypot(u[o], v[o]) / m.dn[f]);
            mx = Math.max(mx, ut * m.dn[f] / s.nu);
        }
        return mx;
    }
}
