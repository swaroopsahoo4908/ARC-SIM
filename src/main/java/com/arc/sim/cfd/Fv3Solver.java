package com.arc.sim.cfd;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/**
 * Steady incompressible 3D finite-volume solver on a {@link Mesh3D}: the same simpleFoam algorithm as
 * {@link FvSolver} (SIMPLE or SIMPLEC, collocated Cartesian velocity, Rhie-Chow face fluxes, kinematic pressure,
 * Spalart-Allmaras with the Aupoix-Spalart rough-wall extension), written cell by cell so every loop runs on all
 * CPU cores.
 *
 * <p>Convection is in the bounded form (OpenFOAM's {@code bounded Gauss}): the cell's net outflow, zero at
 * convergence, is left out of the diagonal so every system stays diagonally dominant while continuity is still being
 * met. Thin cells beside the fins and the symmetry planes need that.
 *
 * <p>Linear systems: red-black line Gauss-Seidel along the wall-normal (j) lines for momentum and nuTilda, and
 * conjugate gradients for pressure, preconditioned by one symmetric red-black line Gauss-Seidel pass.
 *
 * <p>Freestream U (cos a, sin a, 0): the crossflow points along +y, the theta = 0 direction of the mesh. At zero
 * angle of attack the far-field boundary is a slip wall, as in the axisymmetric solver; at an angle of attack it is a
 * fixed freestream so the crossflow can enter and leave.
 */
public final class Fv3Solver {

    public static final class Monitor {
        public int iteration;
        public double continuity, momentum, nuTilda, cd, ca, cn, xcp;
    }

    public final Mesh3D m;
    public final FvSolver.Settings s;
    public final double alpha, uInf, vInf;
    public final double[] u, v, w, p, nut, nt, flux;
    final double[] gux, guy, guz, gvx, gvy, gvz, gwx, gwy, gwz, gpx, gpy, gpz, gtx, gty, gtz;
    private final double[] aP, aE, aW, aN, aS, aT, aB, rAU, bu, bv, bw, dU, dV, dW;
    public final List<Monitor> history = new ArrayList<>();
    /** True when the run stopped on the web's projected-settling check. */
    public boolean settledEarly;
    private int projectedStreak;
    public volatile boolean cancelled;
    public boolean converged;
    /** Averaged results after {@link #solve}. */
    public double cd, ca, cn, xcp, caBody, caFins, cnBody, cnFins, caBase, caPressure, caViscous;

    private static final double CB1 = 0.1355, SIGMA = 2.0 / 3.0, CB2 = 0.622, KAPPA = 0.41, CW2 = 0.3, CW3 = 2.0,
            CV1 = 7.1, CS = 0.3;
    private static final double CW1 = CB1 / (KAPPA * KAPPA) + (1 + CB2) / SIGMA;

    public Fv3Solver(Mesh3D mesh, FvSolver.Settings settings, double alphaDeg) {
        m = mesh;
        s = settings;
        alpha = Math.toRadians(alphaDeg);
        uInf = s.velocity * Math.cos(alpha);
        vInf = s.velocity * Math.sin(alpha);
        int n = m.nc;
        u = new double[n]; v = new double[n]; w = new double[n]; p = new double[n];
        nut = new double[n]; nt = new double[n];
        flux = new double[m.nf];
        gux = new double[n]; guy = new double[n]; guz = new double[n];
        gvx = new double[n]; gvy = new double[n]; gvz = new double[n];
        gwx = new double[n]; gwy = new double[n]; gwz = new double[n];
        gpx = new double[n]; gpy = new double[n]; gpz = new double[n];
        gtx = new double[n]; gty = new double[n]; gtz = new double[n];
        aP = new double[n]; aE = new double[n]; aW = new double[n]; aN = new double[n]; aS = new double[n];
        aT = new double[n]; aB = new double[n]; rAU = new double[n];
        bu = new double[n]; bv = new double[n]; bw = new double[n];
        dU = new double[n]; dV = new double[n]; dW = new double[n];
        double ntIn = s.turbulent ? s.nuTildaInlet * s.nu : 0;
        for (int c = 0; c < n; c++) {
            if (m.kind[c] != Mesh3D.FLUID) continue;
            u[c] = uInf;
            v[c] = vInf;
            nt[c] = ntIn;
        }
        updateNut();
        for (int f = 0; f < m.nf; f++) {
            byte t = m.type[f];
            if (t == Mesh3D.INTERIOR || t == Mesh3D.INLET || t == Mesh3D.OUTLET || (t == Mesh3D.TOP && farFieldFixed())) {
                flux[f] = uInf * m.sx[f] + vInf * m.sy[f];
            }
        }
    }

    /**
     * Starts from an axisymmetric solution of the same body on this mesh's meridian (the 3D mesh is that 2D mesh
     * swept in angle): every cell (i, j, k) takes the 2D cell (i, j), the radial velocity turned to the cell's angle,
     * with the cross-flow of the angle of attack added. The wake that takes the 3D solver thousands of iterations to
     * settle is then there from the start. The converged answer doesn't depend on where it starts.
     */
    public void startFrom(FvSolver axi) {
        AxiMesh a = axi.m;
        if (a.ni != m.ni || a.nj != m.nj) throw new IllegalArgumentException("2D mesh isn't this mesh's meridian");
        double ca = Math.cos(alpha);
        for (int i = 0; i < m.ni; i++) {
            for (int k = 0; k < m.nk; k++) {
                for (int j = 0; j < m.nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] != Mesh3D.FLUID) continue;
                    int src = a.id(i, j);
                    if (a.solid[src]) continue;
                    double rho = Math.hypot(m.cy[c], m.cz[c]);
                    double cosT = rho > 1e-12 ? m.cy[c] / rho : 1, sinT = rho > 1e-12 ? m.cz[c] / rho : 0;
                    double vr = axi.v[src];
                    u[c] = axi.u[src] * ca;
                    v[c] = vr * cosT + vInf;
                    w[c] = vr * sinT;
                    p[c] = axi.p[src];
                    nt[c] = axi.nuTilda[src];
                }
            }
        }
        updateNut();
        for (int f = 0; f < m.nf; f++) {
            if (m.type[f] != Mesh3D.INTERIOR) continue;
            int o = m.low[f], q = m.high[f];
            if (o < 0 || q < 0 || m.kind[o] != Mesh3D.FLUID || m.kind[q] != Mesh3D.FLUID) continue;
            double l = m.lam[f];
            flux[f] = (l * u[o] + (1 - l) * u[q]) * m.sx[f] + (l * v[o] + (1 - l) * v[q]) * m.sy[f]
                    + (l * w[o] + (1 - l) * w[q]) * m.sz[f];
        }
    }

    /**
     * Starts from a stored 3D flow on a mesh of the same size (CfdCache): velocities scaled by {@code scale}, pressure
     * by its square, and the cross-flow moved to this run's angle of attack.
     */
    void startFrom(float[] su, float[] sv, float[] sw, float[] sp, float[] snt, double scale, double vInfStored) {
        double shift = vInf - vInfStored * scale;
        for (int c = 0; c < m.nc; c++) {
            if (m.kind[c] != Mesh3D.FLUID) continue;
            u[c] = su[c] * scale;
            v[c] = sv[c] * scale + shift;
            w[c] = sw[c] * scale;
            p[c] = sp[c] * scale * scale;
            nt[c] = snt[c] * scale;
        }
        updateNut();
        for (int f = 0; f < m.nf; f++) {
            if (m.type[f] != Mesh3D.INTERIOR) continue;
            int o = m.low[f], q = m.high[f];
            if (o < 0 || q < 0 || m.kind[o] != Mesh3D.FLUID || m.kind[q] != Mesh3D.FLUID) continue;
            double l = m.lam[f];
            flux[f] = (l * u[o] + (1 - l) * u[q]) * m.sx[f] + (l * v[o] + (1 - l) * v[q]) * m.sy[f]
                    + (l * w[o] + (1 - l) * w[q]) * m.sz[f];
        }
    }

    private boolean farFieldFixed() {
        return Math.abs(alpha) > 1e-9;
    }

    private double ntInlet() {
        return s.turbulent ? s.nuTildaInlet * s.nu : 0;
    }

    // ------------------------------------------------------------------------------------------------- driver

    /** Where to save the state every {@link #checkpointEveryMs} (long runs survive a restart), or null. */
    public java.io.File checkpointFile;
    public long checkpointEveryMs = 10 * 60 * 1000;

    /** Picks up a checkpoint of this same run; the next solve() continues after its last iteration. */
    public boolean resume(java.io.File f) {
        boolean ok = CfdCache.load(f, in -> {
            CfdCache.readArray(in, u);
            CfdCache.readArray(in, v);
            CfdCache.readArray(in, w);
            CfdCache.readArray(in, p);
            CfdCache.readArray(in, nt);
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
                mon.ca = in.readDouble();
                mon.cn = in.readDouble();
                mon.xcp = in.readDouble();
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
            CfdCache.writeArray(out, w);
            CfdCache.writeArray(out, p);
            CfdCache.writeArray(out, nt);
            CfdCache.writeArray(out, flux);
            out.writeInt(history.size());
            for (Monitor mon : history) {
                out.writeInt(mon.iteration);
                out.writeDouble(mon.continuity);
                out.writeDouble(mon.momentum);
                out.writeDouble(mon.nuTilda);
                out.writeDouble(mon.cd);
                out.writeDouble(mon.ca);
                out.writeDouble(mon.cn);
                out.writeDouble(mon.xcp);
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
            int win = s.averageWindow;
            if (!Double.isNaN(s.settledTol) && mon.continuity < s.projectedContinuityTol
                    && FvSolver.settled(cdHist, it, win, s.firstOrderIterations, s.settledTol)) {
                converged = true;
                settledEarly = true;
                break;
            }
            if (!Double.isNaN(s.projectedTol)) {
                projectedStreak = FvSolver.projectedStreak(cdHist, it, win, s.firstOrderIterations, s.projectedTol,
                        mon.continuity < s.projectedContinuityTol, projectedStreak);
                if (projectedStreak >= 2) {
                    converged = true;
                    settledEarly = true;
                    break;
                }
            }
            if (it > s.firstOrderIterations + 2 * win && mon.continuity < s.continuityTol) {
                double a1 = avg(cdHist, it - win + 1, it), a0 = avg(cdHist, it - 2 * win + 1, it - win);
                if (Math.abs(a1 - a0) <= s.forceTol * Math.abs(a1)) {
                    converged = true;
                    break;
                }
            }
        }
        // Forces averaged over the last window, as the axisymmetric solver reports them.
        int last = history.size();
        if (last == 0) return;
        int win = Math.min(s.averageWindow, Math.max(1, last / 5));
        double[] acc = new double[11];
        // The breakdown is re-evaluated on the final field; the totals are window averages.
        double sc = 0, sa = 0, sn = 0, sx = 0;
        for (int k = last - win; k < last; k++) {
            Monitor h = history.get(k);
            sc += h.cd;
            sa += h.ca;
            sn += h.cn;
            sx += h.xcp;
        }
        double[] fin = forces(null);
        cd = sc / win;
        ca = sa / win;
        cn = sn / win;
        xcp = Math.abs(alpha) > 1e-9 ? sx / win : Double.NaN;
        caBody = fin[2];
        caFins = fin[3];
        cnBody = fin[4];
        cnFins = fin[5];
        caBase = fin[6];
        caPressure = fin[7];
        caViscous = fin[8];
    }

    private static double avg(double[] a, int from, int to) {
        double t = 0;
        for (int k = from; k <= to; k++) t += a[k];
        return t / (to - from + 1);
    }

    Monitor iterate(boolean highOrder) {
        Monitor mon = new Monitor();
        gradients(true);
        mon.momentum = momentum(highOrder);
        mon.continuity = pressureCorrection();
        if (s.turbulent) {
            gradients(true);
            mon.nuTilda = turbulence(highOrder);
            updateNut();
        }
        double[] f = forces(null);
        mon.ca = f[0];
        mon.cn = f[1];
        mon.cd = mon.ca * Math.cos(alpha) + mon.cn * Math.sin(alpha);
        mon.xcp = f[9];
        return mon;
    }

    // ------------------------------------------------------------------------------------------------- helpers

    private interface CellBody {
        void run(int i);
    }

    private void forEachPlane(CellBody body) {
        com.arc.sim.CpuLimit.parallelFor(0, m.ni, body::run);
    }

    /** The six faces of a cell: E W N S T B with the sign that makes the stored normal point out of the cell. */
    private void faces(int i, int j, int k, int[] f) {
        f[0] = m.fI(i + 1, j, k);
        f[1] = m.fI(i, j, k);
        f[2] = m.fJ(i, j + 1, k);
        f[3] = m.fJ(i, j, k);
        f[4] = m.fK(i, j, k + 1);
        f[5] = m.fK(i, j, k);
    }

    private static final double[] SIGN = {1, -1, 1, -1, 1, -1};

    private static boolean wall(byte t) {
        return t == Mesh3D.WALL || t == Mesh3D.FIN;
    }

    // ------------------------------------------------------------------------------------------------- gradients

    /** Green-Gauss gradients of u, v, w, p (all = true) or of nuTilda only. */
    void gradients(boolean all) {
        boolean fixedTop = farFieldFixed();
        double ntIn = ntInlet();
        forEachPlane(i -> {
            int[] fs = new int[6];
            for (int k = 0; k < m.nk; k++) {
                for (int j = 0; j < m.nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] != Mesh3D.FLUID) continue;
                    faces(i, j, k, fs);
                    double ux = 0, uy = 0, uz = 0, vx = 0, vy = 0, vz = 0, wx = 0, wy = 0, wz = 0, px = 0, py = 0, pz = 0,
                            tx = 0, ty = 0, tz = 0;
                    for (int q = 0; q < 6; q++) {
                        int f = fs[q];
                        double a = m.area[f];
                        if (a < 1e-30) continue;
                        double sg = SIGN[q];
                        double Sx = sg * m.sx[f], Sy = sg * m.sy[f], Sz = sg * m.sz[f];
                        byte t = m.type[f];
                        double uf, vf, wf, pf, tf;
                        if (t == Mesh3D.INTERIOR) {
                            int o = m.low[f] == c ? m.high[f] : m.low[f];
                            double l = m.low[f] == c ? m.lam[f] : 1 - m.lam[f];
                            uf = l * u[c] + (1 - l) * u[o];
                            vf = l * v[c] + (1 - l) * v[o];
                            wf = l * w[c] + (1 - l) * w[o];
                            pf = l * p[c] + (1 - l) * p[o];
                            tf = l * nt[c] + (1 - l) * nt[o];
                        } else if (t == Mesh3D.INLET || (t == Mesh3D.TOP && fixedTop)) {
                            uf = uInf; vf = vInf; wf = 0; pf = p[c]; tf = ntIn;
                        } else if (t == Mesh3D.OUTLET) {
                            uf = u[c]; vf = v[c]; wf = w[c]; pf = 0; tf = nt[c];
                        } else if (wall(t)) {
                            uf = 0; vf = 0; wf = 0; pf = p[c]; tf = 0;
                        } else {
                            // Symmetry or slip: remove the normal velocity component.
                            double nx = Sx / a, ny = Sy / a, nz = Sz / a;
                            double un = u[c] * nx + v[c] * ny + w[c] * nz;
                            uf = u[c] - un * nx; vf = v[c] - un * ny; wf = w[c] - un * nz;
                            pf = p[c];
                            tf = nt[c];
                        }
                        if (all) {
                            ux += uf * Sx; uy += uf * Sy; uz += uf * Sz;
                            vx += vf * Sx; vy += vf * Sy; vz += vf * Sz;
                            wx += wf * Sx; wy += wf * Sy; wz += wf * Sz;
                            px += pf * Sx; py += pf * Sy; pz += pf * Sz;
                        }
                        tx += tf * Sx; ty += tf * Sy; tz += tf * Sz;
                    }
                    double iv = 1.0 / m.vol[c];
                    if (all) {
                        gux[c] = ux * iv; guy[c] = uy * iv; guz[c] = uz * iv;
                        gvx[c] = vx * iv; gvy[c] = vy * iv; gvz[c] = vz * iv;
                        gwx[c] = wx * iv; gwy[c] = wy * iv; gwz[c] = wz * iv;
                        gpx[c] = px * iv; gpy[c] = py * iv; gpz[c] = pz * iv;
                    }
                    gtx[c] = tx * iv; gty[c] = ty * iv; gtz[c] = tz * iv;
                }
            }
        });
        if (all) {
            limit(u, gux, guy, guz);
            limit(v, gvx, gvy, gvz);
            limit(w, gwx, gwy, gwz);
            limit(p, gpx, gpy, gpz);
        }
        limit(nt, gtx, gty, gtz);
    }

    /**
     * Barth-Jespersen limiting (OpenFOAM's cellLimited Gauss linear 1): scales each cell gradient so the value it
     * extrapolates to every face centre stays between the cell's own value and its neighbours'. On the strongly
     * skewed cells at the nose tip and around the fin edges an unlimited Green-Gauss gradient can be far off, and
     * the explicit terms built on it then drive the solution away.
     */
    private void limit(double[] phi, double[] gx, double[] gy, double[] gz) {
        forEachPlane(i -> {
            int[] fs = new int[6];
            for (int k = 0; k < m.nk; k++) {
                for (int j = 0; j < m.nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] != Mesh3D.FLUID) continue;
                    faces(i, j, k, fs);
                    double pc = phi[c], lo = pc, hi = pc;
                    for (int q = 0; q < 6; q++) {
                        int f = fs[q];
                        if (m.type[f] != Mesh3D.INTERIOR) continue;
                        int o = m.low[f] == c ? m.high[f] : m.low[f];
                        lo = Math.min(lo, phi[o]);
                        hi = Math.max(hi, phi[o]);
                    }
                    double lim = 1;
                    for (int q = 0; q < 6; q++) {
                        int f = fs[q];
                        if (m.area[f] < 1e-30) continue;
                        double d = gx[c] * (m.fcx[f] - m.cx[c]) + gy[c] * (m.fcy[f] - m.cy[c]) + gz[c] * (m.fcz[f] - m.cz[c]);
                        if (d > 1e-300) lim = Math.min(lim, (hi - pc) / d);
                        else if (d < -1e-300) lim = Math.min(lim, (lo - pc) / d);
                    }
                    if (lim < 1) {
                        lim = Math.max(lim, 0);
                        gx[c] *= lim;
                        gy[c] *= lim;
                        gz[c] *= lim;
                    }
                }
            }
        });
    }

    // ------------------------------------------------------------------------------------------------- momentum

    private double momentum(boolean highOrder) {
        boolean fixedTop = farFieldFixed();
        double alphaU = s.relaxU;
        forEachPlane(i -> {
            int[] fs = new int[6];
            double[] nb = new double[6];
            for (int k = 0; k < m.nk; k++) {
                for (int j = 0; j < m.nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] != Mesh3D.FLUID) {
                        aP[c] = 1; aE[c] = aW[c] = aN[c] = aS[c] = aT[c] = aB[c] = 0;
                        bu[c] = bv[c] = bw[c] = 0;
                        dU[c] = dV[c] = dW[c] = 1;
                        rAU[c] = 0;
                        continue;
                    }
                    faces(i, j, k, fs);
                    double ap = 0, sumNb = 0, xu = 0, xv = 0, xw = 0, du = 0, dv = 0, dw = 0;
                    java.util.Arrays.fill(nb, 0);
                    for (int q = 0; q < 6; q++) {
                        int f = fs[q];
                        double a = m.area[f];
                        if (a < 1e-30) continue;
                        double sg = SIGN[q];
                        double Sx = sg * m.sx[f], Sy = sg * m.sy[f], Sz = sg * m.sz[f];
                        double F = sg * flux[f];
                        byte t = m.type[f];
                        if (t == Mesh3D.INTERIOR) {
                            int o = m.low[f] == c ? m.high[f] : m.low[f];
                            double l = m.low[f] == c ? m.lam[f] : 1 - m.lam[f];
                            double nuf = s.nu + l * nut[c] + (1 - l) * nut[o];
                            double D = nuf * m.dcoef[f];
                            nb[q] = D + Math.max(-F, 0);
                            sumNb += nb[q];
                            ap += nb[q];   // bounded: the cell's own net outflow is left out (zero when converged)
                            // Explicit transpose stress nu_eff (grad U)^T . S
                            double l1 = 1 - l;
                            double gUxx = l * gux[c] + l1 * gux[o], gVxx = l * gvx[c] + l1 * gvx[o], gWxx = l * gwx[c] + l1 * gwx[o];
                            double gUyy = l * guy[c] + l1 * guy[o], gVyy = l * gvy[c] + l1 * gvy[o], gWyy = l * gwy[c] + l1 * gwy[o];
                            double gUzz = l * guz[c] + l1 * guz[o], gVzz = l * gvz[c] + l1 * gvz[o], gWzz = l * gwz[c] + l1 * gwz[o];
                            xu += nuf * (gUxx * Sx + gVxx * Sy + gWxx * Sz);
                            xv += nuf * (gUyy * Sx + gVyy * Sy + gWyy * Sz);
                            xw += nuf * (gUzz * Sx + gVzz * Sy + gWzz * Sz);
                            double pf = l * p[c] + l1 * p[o];
                            xu -= pf * Sx; xv -= pf * Sy; xw -= pf * Sz;
                            if (highOrder) {
                                int up = F >= 0 ? c : o;
                                double rx = m.fcx[f] - m.cx[up], ry = m.fcy[f] - m.cy[up], rz = m.fcz[f] - m.cz[up];
                                xu -= F * (gux[up] * rx + guy[up] * ry + guz[up] * rz);
                                xv -= F * (gvx[up] * rx + gvy[up] * ry + gvz[up] * rz);
                                xw -= F * (gwx[up] * rx + gwy[up] * ry + gwz[up] * rz);
                            }
                        } else if (t == Mesh3D.INLET || (t == Mesh3D.TOP && fixedTop)) {
                            double D = (s.nu + nut[c]) * m.dcoef[f];
                            double inflow = D + Math.max(-F, 0);
                            ap += inflow;
                            xu += inflow * uInf;
                            xv += inflow * vInf;
                            xu -= p[c] * Sx; xv -= p[c] * Sy; xw -= p[c] * Sz;
                        } else if (t == Mesh3D.OUTLET) {
                            // Zero gradient: no coefficient in the bounded form.
                        } else if (wall(t)) {
                            double D = (t == Mesh3D.FIN ? finWallNu(f, c) : s.nu + wallNut(f, c)) * m.dcoef[f];
                            ap += D;
                            xu -= p[c] * Sx; xv -= p[c] * Sy; xw -= p[c] * Sz;
                        } else if (t != Mesh3D.NONE) {
                            // Symmetry / slip: implicit on each component's normal share, explicit cross terms.
                            double D = (s.nu + nut[c]) * m.dcoef[f];
                            double nx = Sx / a, ny = Sy / a, nz = Sz / a;
                            du += D * nx * nx;
                            dv += D * ny * ny;
                            dw += D * nz * nz;
                            xu -= D * nx * (ny * v[c] + nz * w[c]);
                            xv -= D * ny * (nx * u[c] + nz * w[c]);
                            xw -= D * nz * (nx * u[c] + ny * v[c]);
                            xu -= p[c] * Sx; xv -= p[c] * Sy; xw -= p[c] * Sz;
                        }
                    }
                    aE[c] = nb[0]; aW[c] = nb[1]; aN[c] = nb[2]; aS[c] = nb[3]; aT[c] = nb[4]; aB[c] = nb[5];
                    double aa = ap / alphaU;
                    rAU[c] = s.consistent ? m.vol[c] / Math.max(aa - sumNb, 0.05 * aa) : m.vol[c] / aa;
                    aP[c] = ap;
                    dU[c] = (ap + du) / alphaU;
                    dV[c] = (ap + dv) / alphaU;
                    dW[c] = (ap + dw) / alphaU;
                    bu[c] = xu + (1 - alphaU) * dU[c] * u[c];
                    bv[c] = xv + (1 - alphaU) * dV[c] * v[c];
                    bw[c] = xw + (1 - alphaU) * dW[c] * w[c];
                }
            }
        });
        double res = residualNorm(dU, bu, u);
        lineGS(dU, bu, u, s.momentumSweeps);
        lineGS(dV, bv, v, s.momentumSweeps);
        lineGS(dW, bw, w, s.momentumSweeps);
        return res;
    }

    // ------------------------------------------------------------------------------------------------- pressure

    private double pressureCorrection() {
        gradients(true);
        boolean fixedTop = farFieldFixed();
        double[] coef = new double[m.nf];
        com.arc.sim.CpuLimit.parallelFor(0, m.nf, f -> {
            byte t = m.type[f];
            if (t == Mesh3D.INTERIOR) {
                int lo = m.low[f], hi = m.high[f];
                double l = m.lam[f], l1 = 1 - l;
                double Sx = m.sx[f], Sy = m.sy[f], Sz = m.sz[f];
                double ub = l * u[lo] + l1 * u[hi], vb = l * v[lo] + l1 * v[hi], wb = l * w[lo] + l1 * w[hi];
                double db = l * rAU[lo] + l1 * rAU[hi];
                // Rhie-Chow along the centroid line: the compact pressure difference minus the interpolated gradient
                // projected on the same line, so the two terms stay consistent on skewed, thin cells.
                double ddx = m.cx[hi] - m.cx[lo], ddy = m.cy[hi] - m.cy[lo], ddz = m.cz[hi] - m.cz[lo];
                double gpd = (l * gpx[lo] + l1 * gpx[hi]) * ddx + (l * gpy[lo] + l1 * gpy[hi]) * ddy + (l * gpz[lo] + l1 * gpz[hi]) * ddz;
                flux[f] = ub * Sx + vb * Sy + wb * Sz - db * m.dcoef[f] * ((p[hi] - p[lo]) - gpd);
                coef[f] = db * m.dcoef[f];
            } else if (t == Mesh3D.INLET || (t == Mesh3D.TOP && fixedTop)) {
                flux[f] = uInf * m.sx[f] + vInf * m.sy[f];
            } else if (t == Mesh3D.OUTLET) {
                int c = m.low[f];   // outlet faces always have the fluid cell on the low side
                double gp = gpx[c] * m.sx[f] + gpy[c] * m.sy[f] + gpz[c] * m.sz[f];
                flux[f] = u[c] * m.sx[f] + v[c] * m.sy[f] + w[c] * m.sz[f] - rAU[c] * ((0 - p[c]) * m.dcoef[f] - gp);
                coef[f] = rAU[c] * m.dcoef[f];
            } else {
                flux[f] = 0;
            }
        });
        double[] bp = new double[m.nc];
        double[] inflowPart = new double[m.ni];
        double[] imbPart = new double[m.ni];
        forEachPlane(i -> {
            int[] fs = new int[6];
            double[] nb = new double[6];
            double imb = 0, in = 0;
            for (int k = 0; k < m.nk; k++) {
                for (int j = 0; j < m.nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] != Mesh3D.FLUID) {
                        aP[c] = 1; aE[c] = aW[c] = aN[c] = aS[c] = aT[c] = aB[c] = 0;
                        bp[c] = 0;
                        continue;
                    }
                    faces(i, j, k, fs);
                    double ap = 0, div = 0;
                    java.util.Arrays.fill(nb, 0);
                    for (int q = 0; q < 6; q++) {
                        int f = fs[q];
                        double F = SIGN[q] * flux[f];
                        div += F;
                        byte t = m.type[f];
                        if (t == Mesh3D.INTERIOR) {
                            nb[q] = coef[f];
                            ap += coef[f];
                        } else if (t == Mesh3D.OUTLET) {
                            ap += coef[f];
                        } else if (F < 0) {
                            in -= F;
                        }
                    }
                    aE[c] = nb[0]; aW[c] = nb[1]; aN[c] = nb[2]; aS[c] = nb[3]; aT[c] = nb[4]; aB[c] = nb[5];
                    aP[c] = Math.max(ap, 1e-300);
                    bp[c] = -div;
                    imb += Math.abs(div);
                }
            }
            imbPart[i] = imb;
            inflowPart[i] = in;
        });
        double imbalance = 0, inflow = 0;
        for (int i = 0; i < m.ni; i++) {
            imbalance += imbPart[i];
            inflow += inflowPart[i];
        }
        double[] pc = new double[m.nc];
        pcg(bp, pc, s.pressureRelTol, s.pressureMaxIter);
        com.arc.sim.CpuLimit.parallelFor(0, m.nf, f -> {
            byte t = m.type[f];
            if (t == Mesh3D.INTERIOR) flux[f] -= coef[f] * (pc[m.high[f]] - pc[m.low[f]]);
            else if (t == Mesh3D.OUTLET) flux[f] -= coef[f] * (0 - pc[m.low[f]]);
        });
        forEachPlane(i -> {
            int[] fs = new int[6];
            for (int k = 0; k < m.nk; k++) {
                for (int j = 0; j < m.nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] != Mesh3D.FLUID) continue;
                    faces(i, j, k, fs);
                    double gx = 0, gy = 0, gz = 0;
                    for (int q = 0; q < 6; q++) {
                        int f = fs[q];
                        if (m.area[f] < 1e-30) continue;
                        byte t = m.type[f];
                        double val;
                        if (t == Mesh3D.INTERIOR) {
                            int o = m.low[f] == c ? m.high[f] : m.low[f];
                            double l = m.low[f] == c ? m.lam[f] : 1 - m.lam[f];
                            val = l * pc[c] + (1 - l) * pc[o];
                        } else {
                            val = t == Mesh3D.OUTLET ? 0 : pc[c];
                        }
                        double sg = SIGN[q];
                        gx += val * sg * m.sx[f];
                        gy += val * sg * m.sy[f];
                        gz += val * sg * m.sz[f];
                    }
                    double r = rAU[c] / m.vol[c];
                    u[c] -= r * gx;
                    v[c] -= r * gy;
                    w[c] -= r * gz;
                    p[c] += s.relaxP * pc[c];
                }
            }
        });
        return imbalance / Math.max(inflow, 1e-30);
    }

    // ------------------------------------------------------------------------------------------------- turbulence

    private double turbulence(boolean highOrder) {
        boolean fixedTop = farFieldFixed();
        double ntIn = ntInlet();
        double d0 = d0();
        double[] bt = bu;   // reuse as the right-hand side
        forEachPlane(i -> {
            int[] fs = new int[6];
            double[] nb = new double[6];
            for (int k = 0; k < m.nk; k++) {
                for (int j = 0; j < m.nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] != Mesh3D.FLUID) {
                        aP[c] = 1; aE[c] = aW[c] = aN[c] = aS[c] = aT[c] = aB[c] = 0;
                        bt[c] = 0;
                        continue;
                    }
                    faces(i, j, k, fs);
                    double ap = 0, rhs = 0, finFixed = -1;
                    java.util.Arrays.fill(nb, 0);
                    for (int q = 0; q < 6; q++) {
                        int f = fs[q];
                        if (m.area[f] < 1e-30) continue;
                        double F = SIGN[q] * flux[f];
                        byte t = m.type[f];
                        if (t == Mesh3D.INTERIOR) {
                            int o = m.low[f] == c ? m.high[f] : m.low[f];
                            double l = m.low[f] == c ? m.lam[f] : 1 - m.lam[f];
                            double D = (s.nu + l * nt[c] + (1 - l) * nt[o]) / SIGMA * m.dcoef[f];
                            nb[q] = D + Math.max(-F, 0);
                            ap += nb[q];
                            if (highOrder) {
                                int up = F >= 0 ? c : o;
                                double cu = gtx[up] * (m.fcx[f] - m.cx[up]) + gty[up] * (m.fcy[f] - m.cy[up]) + gtz[up] * (m.fcz[f] - m.cz[up]);
                                double lo = Math.min(nt[c], nt[o]), hi = Math.max(nt[c], nt[o]);
                                double phiF = Math.max(lo, Math.min(hi, nt[up] + cu));
                                rhs -= F * (phiF - nt[up]);
                            }
                        } else if (t == Mesh3D.INLET || (t == Mesh3D.TOP && fixedTop)) {
                            double D = (s.nu + ntIn) / SIGMA * m.dcoef[f];
                            ap += D + Math.max(-F, 0);
                            rhs += (D + Math.max(-F, 0)) * ntIn;
                        } else if (t == Mesh3D.OUTLET) {
                            // Zero gradient.
                        } else if (t == Mesh3D.WALL) {
                            double g = (s.nu + Math.max(nt[c], 0) * d0 / (d0 + m.dn[f])) / SIGMA * m.dcoef[f];
                            ap += g * m.dn[f] / (d0 + m.dn[f]);
                        } else if (t == Mesh3D.FIN) {
                            // Log layer next to a fin: nuTilda = kappa u_tau y in the wall cell.
                            finFixed = Math.max(finFixed, KAPPA * finUtau(f, c) * m.dn[f]);
                        }
                    }
                    double ntc = Math.max(nt[c], 0);
                    double d = m.wallDist[c] + d0;
                    double chiR = ntc / s.nu + (s.roughness > 0 ? 0.5 * s.roughness / d : 0);
                    double fv1 = chiR * chiR * chiR / (chiR * chiR * chiR + CV1 * CV1 * CV1);
                    double chi = ntc / s.nu;
                    double fv2 = 1 - chi / (1 + chi * fv1);
                    double ox = gwy[c] - gvz[c], oy = guz[c] - gwx[c], oz = gvx[c] - guy[c];
                    double omega = Math.sqrt(ox * ox + oy * oy + oz * oz);
                    double kd2 = KAPPA * KAPPA * d * d;
                    double sTilda = Math.max(omega + fv2 * ntc / kd2, CS * omega);
                    double r = Math.min(ntc / (Math.max(sTilda, 1e-12) * kd2), 10);
                    double g = r + CW2 * (Math.pow(r, 6) - r);
                    double fw = g * Math.pow((1 + Math.pow(CW3, 6)) / (Math.pow(g, 6) + Math.pow(CW3, 6)), 1.0 / 6);
                    double V = m.vol[c];
                    rhs += CB1 * sTilda * ntc * V;
                    rhs += CB2 / SIGMA * (gtx[c] * gtx[c] + gty[c] * gty[c] + gtz[c] * gtz[c]) * V;
                    ap += CW1 * fw * ntc / (d * d) * V;
                    double a = ap / s.relaxNuTilda;
                    rhs += (1 - s.relaxNuTilda) * a * nt[c];
                    aE[c] = nb[0]; aW[c] = nb[1]; aN[c] = nb[2]; aS[c] = nb[3]; aT[c] = nb[4]; aB[c] = nb[5];
                    aP[c] = a;
                    bt[c] = rhs;
                    if (finFixed >= 0) {
                        aE[c] = aW[c] = aN[c] = aS[c] = aT[c] = aB[c] = 0;
                        aP[c] = 1;
                        bt[c] = finFixed;
                    }
                }
            }
        });
        double res = residualNorm(aP, bt, nt);
        lineGS(aP, bt, nt, s.momentumSweeps);
        com.arc.sim.CpuLimit.parallelFor(0, m.nc, c -> {
            if (nt[c] < 0) nt[c] = 0;
        });
        return res;
    }

    private static final double B_LOG = 5.2, E_LOG = Math.exp(KAPPA * B_LOG);

    /**
     * Friction velocity at a fin face from the rough-wall log law
     * U+ = ln(E y+) / kappa - dB, dB = ln(1 + 0.3 ks+) / kappa (Cebeci-Bradshaw form), or the viscous sublayer
     * U+ = y+ below y+ = 11.
     */
    double finUtau(int f, int c) {
        double a = m.area[f];
        double nx = m.sx[f] / a, ny = m.sy[f] / a, nz = m.sz[f] / a;
        double un = u[c] * nx + v[c] * ny + w[c] * nz;
        double tx = u[c] - un * nx, ty = v[c] - un * ny, tz = w[c] - un * nz;
        double ut = Math.sqrt(tx * tx + ty * ty + tz * tz);
        double y = m.dn[f];
        if (ut < 1e-12) return 0;
        double uLam = Math.sqrt(s.nu * ut / y);
        if (uLam * y / s.nu < 11) return uLam;
        double uTau = Math.max(uLam * 0.2, 0.04 * ut);
        for (int it = 0; it < 30; it++) {
            double yp = y * uTau / s.nu, ksp = s.roughness * uTau / s.nu;
            double uplus = Math.log(E_LOG * yp) / KAPPA - Math.log(1 + 0.3 * ksp) / KAPPA;
            double next = ut / Math.max(uplus, 2);
            if (Math.abs(next - uTau) < 1e-6 * uTau) {
                uTau = next;
                break;
            }
            uTau = 0.5 * (uTau + next);
        }
        return uTau;
    }

    /** Effective wall viscosity at a fin face: tau_w = nu_w U_t / y with tau_w = u_tau^2. */
    double finWallNu(int f, int c) {
        double a = m.area[f];
        double nx = m.sx[f] / a, ny = m.sy[f] / a, nz = m.sz[f] / a;
        double un = u[c] * nx + v[c] * ny + w[c] * nz;
        double tx = u[c] - un * nx, ty = v[c] - un * ny, tz = w[c] - un * nz;
        double ut = Math.sqrt(tx * tx + ty * ty + tz * tz);
        if (ut < 1e-9) return s.nu;
        double uTau = finUtau(f, c);
        return Math.max(s.nu, uTau * uTau * m.dn[f] / ut);
    }

    private double d0() {
        return 0.03 * s.roughness;
    }

    private double wallNut(int f, int c) {
        if (s.roughness <= 0 || !s.turbulent) return 0;
        double d0 = d0();
        double ntw = Math.max(nt[c], 0) * d0 / (d0 + m.dn[f]);
        double chi = ntw / s.nu + 0.5 * s.roughness / d0;
        double c3 = chi * chi * chi;
        return ntw * c3 / (c3 + CV1 * CV1 * CV1);
    }

    private void updateNut() {
        double d0 = d0();
        com.arc.sim.CpuLimit.parallelFor(0, m.nc, c -> {
            if (m.kind[c] != Mesh3D.FLUID || !s.turbulent) {
                nut[c] = 0;
                return;
            }
            double chi = nt[c] / s.nu + (s.roughness > 0 ? 0.5 * s.roughness / (m.wallDist[c] + d0) : 0);
            double c3 = chi * chi * chi;
            nut[c] = nt[c] * c3 / (c3 + CV1 * CV1 * CV1);
        });
    }

    // ------------------------------------------------------------------------------------------------- forces

    /**
     * Force coefficients on the whole rocket (the domain's share times its copies), referenced to s.refArea:
     * {CA, CN, CA body, CA fins, CN body, CN fins, CA base, CA pressure, CA viscous, Xcp from the nose (m)}.
     * When {@code out} is given it receives one row per wall face: the face's four corner points (x, y, z each,
     * wound so the normal points into the fluid), then Cp, Cf (signed by the axial direction of the shear), and 1 for
     * a fin face or 0 for the body.
     */
    public double[] forces(List<double[]> out) {
        double q = 0.5 * s.velocity * s.velocity;
        double fxB = 0, fxF = 0, fyB = 0, fyF = 0, fxBase = 0, fxP = 0, fxV = 0, mz = 0;
        double L = m.meridian.spec.bodyLength;
        for (int f = 0; f < m.nf; f++) {
            byte t = m.type[f];
            if (!wall(t)) continue;
            double a = m.area[f];
            if (a < 1e-30) continue;
            int c = m.kind[m.low[f]] == Mesh3D.FLUID ? m.low[f] : m.high[f];
            double sg = c == m.low[f] ? 1 : -1;      // outward from the fluid cell = into the wall
            double Sx = sg * m.sx[f], Sy = sg * m.sy[f], Sz = sg * m.sz[f];
            double nx = Sx / a, ny = Sy / a, nz = Sz / a;
            double un = u[c] * nx + v[c] * ny + w[c] * nz;
            double tx = u[c] - un * nx, ty = v[c] - un * ny;
            double tau = (t == Mesh3D.FIN ? finWallNu(f, c) : s.nu + wallNut(f, c)) / m.dn[f];
            double px = p[c] * Sx, py = p[c] * Sy;
            double vx = tau * tx * a, vy = tau * ty * a;
            double fx = px + vx, fy = py + vy;
            fxP += px;
            fxV += vx;
            if (t == Mesh3D.FIN) {
                fxF += fx;
                fyF += fy;
            } else {
                fxB += fx;
                fyB += fy;
                if (nx < -0.9 && m.fcx[f] > 0.5 * L) fxBase += px;
            }
            mz += m.fcx[f] * fy;
            if (out != null) {
                double tl = Math.hypot(Math.hypot(tx, ty), w[c] - un * nz);
                double cf = (tx >= 0 ? 1 : -1) * tau * tl / q;
                out.add(wallRow(f, -Sx, -Sy, -Sz, p[c] / q, cf, t == Mesh3D.FIN));
            }
        }
        double k = m.copies / (q * s.refArea);
        boolean pitch = Math.abs(alpha) > 1e-9;
        double fyT = fyB + fyF;
        double xcp = Math.abs(fyT) > 1e-30 ? mz / fyT : Double.NaN;
        return new double[]{(fxB + fxF) * k, pitch ? fyT * k : 0, fxB * k, fxF * k, pitch ? fyB * k : 0, pitch ? fyF * k : 0,
                fxBase * k, fxP * k, fxV * k, pitch ? xcp : Double.NaN};
    }

    /** Corners ordered so the quad's normal points into the fluid (nx, ny, nz), then Cp, Cf, fin flag. */
    private double[] wallRow(int f, double nx, double ny, double nz, double cp, double cf, boolean fin) {
        int[] ijk = faceCorners(f);
        double[] row = new double[15];
        for (int q = 0; q < 4; q++) {
            int i = ijk[q * 3], j = ijk[q * 3 + 1], k = ijk[q * 3 + 2];
            row[q * 3] = m.vx(i, j, k);
            row[q * 3 + 1] = m.vy(i, j, k);
            row[q * 3 + 2] = m.vz(i, j, k);
        }
        double d1x = row[6] - row[0], d1y = row[7] - row[1], d1z = row[8] - row[2];
        double d2x = row[9] - row[3], d2y = row[10] - row[4], d2z = row[11] - row[5];
        double cx = d1y * d2z - d1z * d2y, cy = d1z * d2x - d1x * d2z, cz = d1x * d2y - d1y * d2x;
        if (cx * nx + cy * ny + cz * nz < 0) {
            // Swap corners 1 and 3 to reverse the winding.
            for (int a = 0; a < 3; a++) {
                double t = row[3 + a];
                row[3 + a] = row[9 + a];
                row[9 + a] = t;
            }
        }
        row[12] = cp;
        row[13] = cf;
        row[14] = fin ? 1 : 0;
        return row;
    }

    /** Vertex (i, j, k) triples of a face's corners, in order around the face. */
    int[] faceCorners(int f) {
        int nj = m.nj, nk = m.nk;
        if (f < m.nI) {
            int i = f / (nk * nj), rem = f % (nk * nj), k = rem / nj, j = rem % nj;
            return new int[]{i, j, k, i, j + 1, k, i, j + 1, k + 1, i, j, k + 1};
        } else if (f < m.nI + m.nJ) {
            int g = f - m.nI, i = g / (nk * (nj + 1)), rem = g % (nk * (nj + 1)), k = rem / (nj + 1), j = rem % (nj + 1);
            return new int[]{i, j, k, i + 1, j, k, i + 1, j, k + 1, i, j, k + 1};
        }
        int g = f - m.nI - m.nJ, i = g / ((nk + 1) * nj), rem = g % ((nk + 1) * nj), k = rem / nj, j = rem % nj;
        return new int[]{i, j, k, i + 1, j, k, i + 1, j + 1, k, i, j + 1, k};
    }

    public List<double[]> wallFaces() {
        List<double[]> rows = new ArrayList<>();
        forces(rows);
        return rows;
    }

    /** Mean y+ of the first cells on the fins (wall-function cells), area-weighted. */
    public double finYPlus() {
        double sum = 0, ar = 0;
        for (int f = 0; f < m.nf; f++) {
            if (m.type[f] != Mesh3D.FIN) continue;
            int c = m.kind[m.low[f]] == Mesh3D.FLUID ? m.low[f] : m.high[f];
            sum += finUtau(f, c) * m.dn[f] / s.nu * m.area[f];
            ar += m.area[f];
        }
        return ar > 0 ? sum / ar : 0;
    }

    /** Largest first-cell y+ on the body (resolved to the wall). */
    public double maxYPlus() {
        double mx = 0;
        for (int f = 0; f < m.nf; f++) {
            if (m.type[f] != Mesh3D.WALL) continue;
            int c = m.kind[m.low[f]] == Mesh3D.FLUID ? m.low[f] : m.high[f];
            double sp = Math.sqrt(u[c] * u[c] + v[c] * v[c] + w[c] * w[c]);
            double ut = Math.sqrt(s.nu * sp / m.dn[f]);
            mx = Math.max(mx, ut * m.dn[f] / s.nu);
        }
        return mx;
    }

    // ------------------------------------------------------------------------------------------------- linear algebra

    /** a_P phi_P = sum a_nb phi_nb + b, solved by red-black line Gauss-Seidel along j. */
    private void lineGS(double[] diag, double[] rhs, double[] phi, int sweeps) {
        for (int sw = 0; sw < sweeps; sw++) {
            for (int color = 0; color <= 1; color++) {
                int col = sw % 2 == 0 ? color : 1 - color;
                sweepColor(diag, rhs, phi, col);
            }
        }
    }

    private void sweepColor(double[] diag, double[] rhs, double[] phi, int color) {
        sweepColor(diag, rhs, phi, color, null);
    }

    /**
     * One colour of red-black line Gauss-Seidel. With {@code dotPart}, each plane also sums rhs . phi over itself
     * once its lines are done (the last sweep of the preconditioner: the other colour's lines in the plane are
     * already final and no other plane writes here), which is exactly what a separate dot() pass would sum.
     */
    private void sweepColor(double[] diag, double[] rhs, double[] phi, int color, double[] dotPart) {
        int ni = m.ni, nj = m.nj, nk = m.nk, plane = nk * nj;
        com.arc.sim.CpuLimit.parallelFor(0, ni, i -> {
            double[] P = new double[nj], Q = new double[nj];
            for (int k = (i + color) & 1; k < nk; k += 2) {
                int base = m.id(i, 0, k);
                for (int j = 0; j < nj; j++) {
                    int c = base + j;
                    double r = rhs[c];
                    if (i + 1 < ni) r += aE[c] * phi[c + plane];
                    if (i > 0) r += aW[c] * phi[c - plane];
                    if (k + 1 < nk) r += aT[c] * phi[c + nj];
                    if (k > 0) r += aB[c] * phi[c - nj];
                    double cs = j > 0 ? aS[c] : 0;
                    double den = diag[c] - cs * (j > 0 ? P[j - 1] : 0);
                    if (Math.abs(den) < 1e-300) den = 1e-300;
                    P[j] = (j + 1 < nj ? aN[c] : 0) / den;
                    Q[j] = (r + cs * (j > 0 ? Q[j - 1] : 0)) / den;
                }
                phi[base + nj - 1] = Q[nj - 1];
                for (int j = nj - 2; j >= 0; j--) phi[base + j] = P[j] * phi[base + j + 1] + Q[j];
            }
            if (dotPart != null) {
                double t = 0;
                for (int c = i * plane, e = c + plane; c < e; c++) t += rhs[c] * phi[c];
                dotPart[i] = t;
            }
        });
    }

    private void matVec(double[] x, double[] y) {
        int ni = m.ni, nj = m.nj, nk = m.nk, plane = nk * nj;
        com.arc.sim.CpuLimit.parallelFor(0, ni, i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    double val = aP[c] * x[c];
                    if (i + 1 < ni) val -= aE[c] * x[c + plane];
                    if (i > 0) val -= aW[c] * x[c - plane];
                    if (j + 1 < nj) val -= aN[c] * x[c + 1];
                    if (j > 0) val -= aS[c] * x[c - 1];
                    if (k + 1 < nk) val -= aT[c] * x[c + nj];
                    if (k > 0) val -= aB[c] * x[c - nj];
                    y[c] = val;
                }
            }
        });
    }

    /** y = A x, returning x . y with the same per-plane partial sums dot(x, y) uses. */
    private double matVecDot(double[] x, double[] y) {
        int ni = m.ni, nj = m.nj, nk = m.nk, plane = nk * nj;
        double[] part = new double[ni];
        com.arc.sim.CpuLimit.parallelFor(0, ni, i -> {
            double t = 0;
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    double val = aP[c] * x[c];
                    if (i + 1 < ni) val -= aE[c] * x[c + plane];
                    if (i > 0) val -= aW[c] * x[c - plane];
                    if (j + 1 < nj) val -= aN[c] * x[c + 1];
                    if (j > 0) val -= aS[c] * x[c - 1];
                    if (k + 1 < nk) val -= aT[c] * x[c + nj];
                    if (k > 0) val -= aB[c] * x[c - nj];
                    y[c] = val;
                    t += x[c] * val;
                }
            }
            part[i] = t;
        });
        double t = 0;
        for (double d : part) t += d;
        return t;
    }

    private double residualNorm(double[] diag, double[] rhs, double[] phi) {
        int ni = m.ni, nj = m.nj, nk = m.nk, plane = nk * nj;
        double[] num = new double[ni], den = new double[ni];
        com.arc.sim.CpuLimit.parallelFor(0, ni, i -> {
            double a = 0, b = 0;
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = m.id(i, j, k);
                    if (m.kind[c] != Mesh3D.FLUID) continue;
                    double val = rhs[c] - diag[c] * phi[c];
                    if (i + 1 < ni) val += aE[c] * phi[c + plane];
                    if (i > 0) val += aW[c] * phi[c - plane];
                    if (j + 1 < nj) val += aN[c] * phi[c + 1];
                    if (j > 0) val += aS[c] * phi[c - 1];
                    if (k + 1 < nk) val += aT[c] * phi[c + nj];
                    if (k > 0) val += aB[c] * phi[c - nj];
                    a += Math.abs(val);
                    b += Math.abs(diag[c] * phi[c]);
                }
            }
            num[i] = a;
            den[i] = b;
        });
        double a = 0, b = 0;
        for (int i = 0; i < ni; i++) {
            a += num[i];
            b += den[i];
        }
        return a / Math.max(b, 1e-30);
    }

    private double dot(double[] a, double[] b) {
        int ni = m.ni, plane = m.nk * m.nj;
        double[] part = new double[ni];
        com.arc.sim.CpuLimit.parallelFor(0, ni, i -> {
            double t = 0;
            for (int c = i * plane, e = c + plane; c < e; c++) t += a[c] * b[c];
            part[i] = t;
        });
        double t = 0;
        for (double d : part) t += d;
        return t;
    }

    private double norm1(double[] a) {
        int ni = m.ni, plane = m.nk * m.nj;
        double[] part = new double[ni];
        com.arc.sim.CpuLimit.parallelFor(0, ni, i -> {
            double t = 0;
            for (int c = i * plane, e = c + plane; c < e; c++) t += Math.abs(a[c]);
            part[i] = t;
        });
        double t = 0;
        for (double d : part) t += d;
        return t;
    }

    /** Symmetric red-black line Gauss-Seidel from zero: z = M^-1 r. Returns r . z (as dot(r, z) would). */
    private double precondition(double[] r, double[] z) {
        java.util.Arrays.fill(z, 0);
        sweepColor(aP, r, z, 0);
        sweepColor(aP, r, z, 1);
        double[] part = new double[m.ni];
        sweepColor(aP, r, z, 0, part);
        double t = 0;
        for (double d : part) t += d;
        return t;
    }

    private int pcg(double[] b, double[] x, double relTol, int maxIter) {
        int n = m.nc, ni = m.ni, plane = m.nk * m.nj;
        double[] r = new double[n], z = new double[n], pp = new double[n], q = new double[n];
        matVec(x, r);
        com.arc.sim.CpuLimit.parallelFor(0, n, c -> r[c] = b[c] - r[c]);
        double r0 = norm1(r);
        if (r0 < 1e-300) return 0;
        double rz = precondition(r, z);
        System.arraycopy(z, 0, pp, 0, n);
        double[] part = new double[ni];
        int it;
        for (it = 1; it <= maxIter; it++) {
            double pq = matVecDot(pp, q);
            if (Math.abs(pq) < 1e-300) break;
            double al = rz / pq;
            // Update x and r and sum |r| per plane in one pass (norm1's partial sums, in its order).
            com.arc.sim.CpuLimit.parallelFor(0, ni, i -> {
                double t = 0;
                for (int c = i * plane, e = c + plane; c < e; c++) {
                    x[c] += al * pp[c];
                    r[c] -= al * q[c];
                    t += Math.abs(r[c]);
                }
                part[i] = t;
            });
            double rn = 0;
            for (double d : part) rn += d;
            if (rn <= relTol * r0) break;
            double rzNew = precondition(r, z);
            double beta = rzNew / rz;
            rz = rzNew;
            com.arc.sim.CpuLimit.parallelFor(0, n, c -> pp[c] = z[c] + beta * pp[c]);
        }
        return it;
    }

    /** Single-precision copy of the solution with the mesh layout, independent of the solver's working arrays. */
    public Field3D snapshot() {
        return new Field3D(this);
    }
}
