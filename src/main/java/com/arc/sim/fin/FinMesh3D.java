package com.arc.sim.fin;

import com.arc.sim.CpuLimit;
import com.arc.sim.cfd.AxiMesh;

/**
 * Structured hexahedral mesh around the 3D fin in its own (rotating) axes: a sheared H-grid.
 *
 * <p>x runs chordwise with the hinge at 0, y normal to the fin, z out from the wall (z = 0). At every height the
 * chordwise grid lines land exactly on the local leading and trailing edges, and the y-surfaces next to the fin
 * follow its upper and lower faces, so the fin surface is a set of grid faces and the boundary layer is resolved on
 * it directly. The fin interior is one layer of cells, {@code jm}, marked solid inside the planform; outside the
 * planform the same layer is thin fluid, its thickness relaxing to a fraction of a millimetre away from blunt
 * edges. Above the tip the chordwise lines fan back out to the root spacing. Blunt edges (the flat plate) appear as
 * wall faces on the solid layer's ends.
 *
 * <p>Cells are indexed (i, k, j) with j fastest, so lines normal to the fin are contiguous for the line solver.
 */
public final class FinMesh3D {

    public static final byte FLUID = 0, SOLID = 1;
    /** Face types. */
    public static final byte INTERIOR = 0, FIN_WALL = 1, BASE = 2, TOP = 3, FAR = 4, NONE = 5;

    public final FinPlanform fin;
    public final int ni, nj, nk, nc, jm, iLe, iTe, kTip;
    public final double xMin, xMax, yMax, zTop, firstCell;
    /** True when the base wall is no-slip (boundary layer on the reflection plane resolved). */
    public final boolean baseNoSlip;

    public final double[] vx, vy, vz;               // vertices
    public final byte[] kind;
    public final double[] vol, cx, cy, cz, wallDist;

    /** Faces of family I (normal ~ +x), J (~ +y), K (~ +z); low cell is at index - 1 along the family. */
    public final Faces fI, fJ, fK;

    public static final class Faces {
        public final int n;
        public final double[] sx, sy, sz, fx, fy, fz, lam, dcoef, dn;
        public final byte[] type;

        Faces(int n) {
            this.n = n;
            sx = new double[n]; sy = new double[n]; sz = new double[n];
            fx = new double[n]; fy = new double[n]; fz = new double[n];
            lam = new double[n]; dcoef = new double[n]; dn = new double[n];
            type = new byte[n];
        }
    }

    public static final class Spec {
        public int niUp = 22, niChord = 40, niDown = 26, njSide = 30, nkFin = 26, nkAbove = 14;
        /** Distances in root chords. */
        public double upstream = 4, downstream = 7, side = 4, above = 2.5;
        public double firstCell = 4e-5;
        public boolean baseNoSlip;

        public static Spec preset(int level, boolean turbulent) {
            Spec s = new Spec();
            switch (level) {
                case 0 -> { s.niUp = 16; s.niChord = 28; s.niDown = 18; s.njSide = 22; s.nkFin = 18; s.nkAbove = 10; }
                case 2 -> { s.niUp = 30; s.niChord = 60; s.niDown = 36; s.njSide = 42; s.nkFin = 38; s.nkAbove = 18; }
                default -> { }
            }
            s.firstCell = turbulent ? 2e-5 : 5e-5;
            return s;
        }

        public long cells() {
            return (long) (niUp + niChord + niDown) * (2L * njSide + 1) * (nkFin + nkAbove);
        }
    }

    public FinMesh3D(FinPlanform fin, Spec sp) {
        this.fin = fin;
        this.baseNoSlip = sp.baseNoSlip;
        double cr = fin.rootChord;
        ni = sp.niUp + sp.niChord + sp.niDown;
        nj = 2 * sp.njSide + 1;
        jm = sp.njSide;
        nk = sp.nkFin + sp.nkAbove;
        nc = ni * nj * nk;
        iLe = sp.niUp;
        iTe = sp.niUp + sp.niChord;
        kTip = sp.nkFin;
        firstCell = sp.firstCell;
        xMin = fin.xLe(0) - sp.upstream * cr;
        xMax = fin.xTe() + sp.downstream * cr;
        yMax = sp.side * cr;
        double zt = fin.zTip();
        zTop = zt + sp.above * cr;

        // Heights: clustered to the tip (and to the wall when it is no-slip), then graded out to the top.
        double[] z = new double[nk + 1];
        double dTip = Math.max(sp.firstCell * 6, zt / sp.nkFin * 0.25);
        double[] lower = sp.baseNoSlip ? twoSided(zt, sp.nkFin, sp.firstCell * 2, dTip)
                : twoSided(zt, sp.nkFin, zt / sp.nkFin * 1.2, dTip);
        System.arraycopy(lower, 0, z, 0, sp.nkFin + 1);
        double[] up = cappedGrading(zTop - zt, sp.nkAbove, dTip, 0.25 * cr);
        for (int k = 1; k <= sp.nkAbove; k++) z[sp.nkFin + k] = zt + up[k];

        // Chordwise stations per height.
        double dLe = Math.max(sp.firstCell * 4, 2.5e-4), dTe = Math.max(sp.firstCell * 4, 3e-4);
        double[][] xs = new double[nk + 1][];
        double rootLe = fin.xLe(0), te = fin.xTe();
        for (int k = 0; k <= nk; k++) {
            double zk = z[k];
            double le;
            if (zk <= zt) le = fin.xLe(zk);
            else {
                // Fan back out above the tip so the chordwise cells regain their root size.
                double s = smoothstep(Math.min(1, (zk - zt) / (1.2 * cr)));
                le = fin.xLe(zt) + (rootLe - fin.xLe(zt)) * s;
            }
            double chord = te - le;
            double[] x = new double[ni + 1];
            double dl = Math.min(dLe, chord / sp.niChord), dt = Math.min(dTe, chord / sp.niChord);
            // Outside the chord the first spacing is the root's at every height, so neighbouring layers stay aligned.
            double[] a = reverse(cappedGrading(le - xMin, sp.niUp, dLe, 0.5 * cr));
            for (int i = 0; i <= sp.niUp; i++) x[i] = xMin + a[i];
            double[] b = twoSided(chord, sp.niChord, dl, dt);
            for (int i = 0; i <= sp.niChord; i++) x[sp.niUp + i] = le + b[i];
            double[] c = cappedGrading(xMax - te, sp.niDown, dTe, 0.35 * cr);
            for (int i = 0; i <= sp.niDown; i++) x[iTe + i] = te + c[i];
            xs[k] = x;
        }

        // Vertices. The fin layer (jm .. jm+1) follows the surfaces; outside it the grid grades out to +/- yMax.
        int nv = (ni + 1) * (nj + 1) * (nk + 1);
        vx = new double[nv];
        vy = new double[nv];
        vz = new double[nv];
        double eps = Math.max(2 * sp.firstCell, 1e-4);
        double[] eta = cappedGrading(yMax, sp.njSide, sp.firstCell, 0.5 * cr);
        for (int i = 0; i <= ni; i++) {
            for (int k = 0; k <= nk; k++) {
                double x = xs[k][i], zk = z[k];
                double T = slotHalf(x, zk, eps);
                for (int j = 0; j <= nj; j++) {
                    double y;
                    if (j <= jm) {
                        // From -yMax (j = 0) to -T (j = jm), dense at the surface.
                        double e = eta[jm - j];
                        y = -T - (yMax - T) * e / yMax;
                    } else {
                        double e = eta[j - jm - 1];
                        y = T + (yMax - T) * e / yMax;
                    }
                    int v = vid(i, j, k);
                    vx[v] = x;
                    vy[v] = y;
                    vz[v] = zk;
                }
            }
        }

        kind = new byte[nc];
        for (int i = iLe; i < iTe; i++)
            for (int k = 0; k < kTip; k++) kind[id(i, jm, k)] = SOLID;

        vol = new double[nc];
        cx = new double[nc];
        cy = new double[nc];
        cz = new double[nc];
        wallDist = new double[nc];
        fI = new Faces((ni + 1) * nj * nk);
        fJ = new Faces(ni * (nj + 1) * nk);
        fK = new Faces(ni * nj * (nk + 1));
        build();
    }

    // ------------------------------------------------------------------------------------------------ indexing

    public int id(int i, int j, int k) {
        return (i * nk + k) * nj + j;
    }

    public int vid(int i, int j, int k) {
        return (i * (nk + 1) + k) * (nj + 1) + j;
    }

    /** I face between cells (i-1, j, k) and (i, j, k), i in [0, ni]. */
    public int fi(int i, int j, int k) {
        return (i * nk + k) * nj + j;
    }

    /** J face between (i, j-1, k) and (i, j, k), j in [0, nj]. */
    public int fj(int i, int j, int k) {
        return (i * nk + k) * (nj + 1) + j;
    }

    /** K face between (i, j, k-1) and (i, j, k), k in [0, nk]. */
    public int fk(int i, int j, int k) {
        return (i * (nk + 1) + k) * nj + j;
    }

    // ------------------------------------------------------------------------------------------------ geometry

    /** Half-thickness of the fin layer: the fin's own inside the planform, relaxing to eps/2 away from it. */
    private double slotHalf(double x, double z, double eps) {
        double zt = fin.zTip();
        double zc = Math.min(Math.max(z, 0), zt);
        double le = fin.xLe(zc), te = fin.xTe();
        double xc = Math.min(Math.max(x, le), te);
        double t = fin.halfThickness(xc + (xc == te ? -1e-12 : 0) + (xc == le ? 1e-12 : 0), zc);
        double dist = Math.hypot(x - xc, z - zc);
        double h = Math.max(t, 0.5 * eps);
        if (dist <= 0) return h;
        double lambda = Math.max(2.5 * t, 4 * eps);
        return 0.5 * eps + (h - 0.5 * eps) * Math.exp(-dist / lambda);
    }

    /**
     * n cells over [0, L] growing geometrically from first cell d1, but no cell larger than cap: the grading switches
     * to uniform cells of the size it reached once it hits the cap (the domain end then moves in if needed, so L is
     * kept by rescaling the geometric part).
     */
    static double[] cappedGrading(double L, int n, double d1, double cap) {
        double[] p = AxiMesh.graded(L, n, d1, false);
        double max = 0;
        for (int i = 0; i < n; i++) max = Math.max(max, p[i + 1] - p[i]);
        if (max <= cap * 1.0001) return p;
        // Find the growth rate g and switch index m so that d1 g^m <= cap and the sum hits L.
        double lo = 1.0, hi = 2.5;
        for (int it = 0; it < 100; it++) {
            double g = 0.5 * (lo + hi);
            if (cappedLength(d1, g, cap, n) > L) hi = g;
            else lo = g;
        }
        double g = 0.5 * (lo + hi);
        double[] q = new double[n + 1];
        double step = d1;
        for (int i = 0; i < n; i++) {
            q[i + 1] = q[i] + Math.min(step, cap);
            step *= g;
        }
        double sc = L / q[n];
        for (int i = 0; i <= n; i++) q[i] *= sc;
        q[n] = L;
        return q;
    }

    private static double cappedLength(double d1, double g, double cap, int n) {
        double s = 0, step = d1;
        for (int i = 0; i < n; i++) {
            s += Math.min(step, cap);
            step *= g;
        }
        return s;
    }

    private static double[] reverse(double[] p) {
        int n = p.length - 1;
        double L = p[n];
        double[] q = new double[n + 1];
        for (int i = 0; i <= n; i++) q[i] = L - p[n - i];
        return q;
    }

    private static double smoothstep(double s) {
        return s * s * (3 - 2 * s);
    }

    /** n cells over [0, L] with first cell a at 0 and last cell b at L (tanh-like two-sided stretching). */
    static double[] twoSided(double L, int n, double a, double b) {
        // Vinokur-style: blend two geometric gradings meeting in the middle, then rescale.
        int n1 = n / 2, n2 = n - n1;
        double[] p1 = AxiMesh.graded(0.5 * L, n1, a, false);
        double[] p2 = AxiMesh.graded(0.5 * L, n2, b, true);
        double[] p = new double[n + 1];
        for (int i = 0; i <= n1; i++) p[i] = p1[i];
        for (int i = 1; i <= n2; i++) p[n1 + i] = 0.5 * L + p2[i];
        p[n] = L;
        return p;
    }

    private void build() {
        // Cell centroids (vertex average) and volumes from the divergence theorem.
        CpuLimit.parallelFor(0, ni, i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = id(i, j, k);
                    double sx = 0, sy = 0, sz = 0;
                    for (int a = 0; a < 2; a++)
                        for (int b = 0; b < 2; b++)
                            for (int d = 0; d < 2; d++) {
                                int v = vid(i + a, j + b, k + d);
                                sx += vx[v];
                                sy += vy[v];
                                sz += vz[v];
                            }
                    cx[c] = sx / 8;
                    cy[c] = sy / 8;
                    cz[c] = sz / 8;
                }
            }
        });
        // Faces.
        CpuLimit.parallelFor(0, ni + 1, i -> {
            for (int k = 0; k <= nk; k++) {
                for (int j = 0; j <= nj; j++) {
                    if (k < nk && j < nj) quad(fI, fi(i, j, k), vid(i, j, k), vid(i, j + 1, k), vid(i, j + 1, k + 1), vid(i, j, k + 1), 0);
                    if (i < ni && k < nk) quad(fJ, fj(i, j, k), vid(i, j, k), vid(i, j, k + 1), vid(i + 1, j, k + 1), vid(i + 1, j, k), 1);
                    if (i < ni && j < nj) quad(fK, fk(i, j, k), vid(i, j, k), vid(i + 1, j, k), vid(i + 1, j + 1, k), vid(i, j + 1, k), 2);
                }
            }
        });
        // Volumes: V = (1/3) sum (fc . S_out).
        CpuLimit.parallelFor(0, ni, i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = id(i, j, k);
                    double v = 0;
                    v += dotF(fI, fi(i + 1, j, k)) - dotF(fI, fi(i, j, k));
                    v += dotF(fJ, fj(i, j + 1, k)) - dotF(fJ, fj(i, j, k));
                    v += dotF(fK, fk(i, j, k + 1)) - dotF(fK, fk(i, j, k));
                    vol[c] = v / 3;
                }
            }
        });
        classify();
        wallDistances();
    }

    private static double dotF(Faces f, int k) {
        return f.fx[k] * f.sx[k] + f.fy[k] * f.sy[k] + f.fz[k] * f.sz[k];
    }

    /** Area vector of a quad (half the cross product of its diagonals), oriented along +axis. */
    private void quad(Faces f, int k, int a, int b, int c, int d, int axis) {
        double d1x = vx[c] - vx[a], d1y = vy[c] - vy[a], d1z = vz[c] - vz[a];
        double d2x = vx[d] - vx[b], d2y = vy[d] - vy[b], d2z = vz[d] - vz[b];
        double sx = 0.5 * (d1y * d2z - d1z * d2y), sy = 0.5 * (d1z * d2x - d1x * d2z), sz = 0.5 * (d1x * d2y - d1y * d2x);
        double comp = axis == 0 ? sx : axis == 1 ? sy : sz;
        if (comp < 0) {
            sx = -sx;
            sy = -sy;
            sz = -sz;
        }
        f.sx[k] = sx;
        f.sy[k] = sy;
        f.sz[k] = sz;
        f.fx[k] = 0.25 * (vx[a] + vx[b] + vx[c] + vx[d]);
        f.fy[k] = 0.25 * (vy[a] + vy[b] + vy[c] + vy[d]);
        f.fz[k] = 0.25 * (vz[a] + vz[b] + vz[c] + vz[d]);
    }

    /** Face types and interpolation coefficients. */
    private void classify() {
        CpuLimit.parallelFor(0, ni + 1, i -> {
            for (int k = 0; k <= nk; k++) {
                for (int j = 0; j <= nj; j++) {
                    if (k < nk && j < nj) {
                        int f = fi(i, j, k);
                        int lo = i > 0 ? id(i - 1, j, k) : -1, hi = i < ni ? id(i, j, k) : -1;
                        setFace(fI, f, lo, hi, (lo < 0 || hi < 0) ? FAR : INTERIOR);
                    }
                    if (i < ni && k < nk) {
                        int f = fj(i, j, k);
                        int lo = j > 0 ? id(i, j - 1, k) : -1, hi = j < nj ? id(i, j, k) : -1;
                        setFace(fJ, f, lo, hi, (lo < 0 || hi < 0) ? FAR : INTERIOR);
                    }
                    if (i < ni && j < nj) {
                        int f = fk(i, j, k);
                        int lo = k > 0 ? id(i, j, k - 1) : -1, hi = k < nk ? id(i, j, k) : -1;
                        setFace(fK, f, lo, hi, lo < 0 ? BASE : hi < 0 ? TOP : INTERIOR);
                    }
                }
            }
        });
    }

    private void setFace(Faces F, int f, int lo, int hi, byte boundary) {
        boolean sLo = lo >= 0 && kind[lo] == SOLID, sHi = hi >= 0 && kind[hi] == SOLID;
        byte t;
        int fluid;
        if (lo >= 0 && hi >= 0) {
            if (sLo && sHi) t = NONE;
            else if (sLo || sHi) t = FIN_WALL;
            else t = INTERIOR;
            fluid = sLo ? hi : lo;
        } else {
            t = (lo >= 0 ? sLo : sHi) ? NONE : boundary;
            fluid = lo >= 0 ? lo : hi;
        }
        F.type[f] = t;
        double s2 = F.sx[f] * F.sx[f] + F.sy[f] * F.sy[f] + F.sz[f] * F.sz[f], a = Math.sqrt(s2);
        if (t == INTERIOR) {
            double dlx = F.fx[f] - cx[lo], dly = F.fy[f] - cy[lo], dlz = F.fz[f] - cz[lo];
            double dhx = cx[hi] - F.fx[f], dhy = cy[hi] - F.fy[f], dhz = cz[hi] - F.fz[f];
            double dl = Math.sqrt(dlx * dlx + dly * dly + dlz * dlz), dh = Math.sqrt(dhx * dhx + dhy * dhy + dhz * dhz);
            F.lam[f] = dh / (dl + dh);
            double dx = cx[hi] - cx[lo], dy = cy[hi] - cy[lo], dz = cz[hi] - cz[lo];
            double sd = F.sx[f] * dx + F.sy[f] * dy + F.sz[f] * dz, d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            F.dcoef[f] = s2 / Math.max(sd, 0.2 * a * d);
        } else if (t != NONE) {
            double nx = F.sx[f] / a, ny = F.sy[f] / a, nz = F.sz[f] / a;
            double dn = Math.abs((F.fx[f] - cx[fluid]) * nx + (F.fy[f] - cy[fluid]) * ny + (F.fz[f] - cz[fluid]) * nz);
            F.dn[f] = Math.max(dn, 1e-9);
            F.dcoef[f] = a / F.dn[f];
        }
    }

    /** Distance to the fin surface (and to the base wall when it is no-slip), for Spalart-Allmaras. */
    private void wallDistances() {
        double zt = fin.zTip();
        CpuLimit.parallelFor(0, ni, i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = id(i, j, k);
                    double x = cx[c], y = cy[c], zz = cz[c];
                    double zc = Math.min(Math.max(zz, 0), zt);
                    double le = fin.xLe(zc), te = fin.xTe();
                    double xc = Math.min(Math.max(x, le + 1e-12), te - 1e-12);
                    double t = fin.halfThickness(xc, zc);
                    double dIn = Math.hypot(x - xc, zz - zc);
                    double dy = Math.max(Math.abs(y) - t, 0);
                    double d = Math.sqrt(dIn * dIn + dy * dy);
                    if (dIn == 0 && dy == 0) d = 1e-9;
                    if (baseNoSlip) d = Math.min(d, zz);
                    wallDist[c] = Math.max(d, 1e-9);
                }
            }
        });
    }

    public double minVolume() {
        double m = Double.MAX_VALUE;
        for (int c = 0; c < nc; c++) if (kind[c] == FLUID) m = Math.min(m, vol[c]);
        return m;
    }

    public int fluidCells() {
        int n = 0;
        for (byte b : kind) if (b == FLUID) n++;
        return n;
    }

    /** Wetted area of the fin's wall faces, m^2 (both sides, edges and tip). */
    public double wettedArea() {
        double a = 0;
        for (Faces F : new Faces[]{fI, fJ, fK})
            for (int f = 0; f < F.n; f++)
                if (F.type[f] == FIN_WALL) a += Math.sqrt(F.sx[f] * F.sx[f] + F.sy[f] * F.sy[f] + F.sz[f] * F.sz[f]);
        return a;
    }
}
