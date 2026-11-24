package com.arc.sim.cfd;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Structured 3D mesh around the rocket with the fins in it: the body-fitted meridian grid of an {@link AxiMesh},
 * swept about the axis over a sector, the way blockMesh extrudes a wedge but with many cells around.
 *
 * <p>Two layouts. At zero angle of attack the flow repeats every fin, so the domain is the sector from one fin's
 * mid-plane to the mid-plane between fins (45 degrees for four fins); both sides are symmetry planes and the forces
 * are multiplied by 2N. At an angle of attack the domain is the half rocket on one side of the pitch plane (180
 * degrees) with the pitch plane as the symmetry boundary; forces are doubled.
 *
 * <p>Each fin is one layer of solid cells. The layer's angular width follows the fin section's thickness at every
 * vertex, so the fin surface carries the real section (rounded leading edge, flat middle, tapered trailing edge) and
 * the blunt trailing edge is a wall face. Around each fin the angular spacing is graded from a first cell sized for
 * wall functions (y+ of a few tens): cells a few microns thin across tens of millimetres of open flow, which a
 * y+ = 1 fin mesh would need, stall the pressure-velocity coupling, so the fins use the rough-wall log law while
 * the body stays resolved to the wall. Cells are indexed c = (i * nk + k) * nj + j, so j (wall-normal) lines
 * are contiguous.
 */
public final class Mesh3D {

    public static final byte INTERIOR = 0, INLET = 1, OUTLET = 2, TOP = 3, AXIS = 4, WALL = 5, FIN = 6, SYM = 7,
            NONE = 8;
    public static final byte FLUID = 0, BODY_SOLID = 1, FIN_SOLID = 2;

    public final AxiMesh meridian;
    public final FinSpec fins;
    public final boolean halfModel;
    public final double thetaMax;           // domain spans [0, thetaMax]
    public final double copies;             // domain copies in the full rocket (forces scale by this)
    public final double[] finAngles;        // centre angle of every fin of the full rocket, rad
    public final int ni, nj, nk, nc;
    public final int[] finLayers;           // k index of each fin layer inside the domain
    public final double[] theta;            // vertex angle, [(i * (nk + 1) + k) * (nj + 1) + j]
    /** Height of the first cell off a fin face (fins use wall functions, so this sits at y+ of about 30 to 60). */
    public final double finFirstCell;

    // Cells
    public final byte[] kind;
    public final double[] vol, cx, cy, cz, wallDist;

    // Faces: I family (constant i) first, then J, then K
    public final int nI, nJ, nK, nf;
    public final int[] low, high;           // cells on the negative / positive side of the face normal, -1 if none
    public final byte[] type;
    public final double[] sx, sy, sz, area; // area vector, from low to high
    public final double[] fcx, fcy, fcz;    // face centre
    public final double[] lam;              // interpolation weight of the low cell
    public final double[] dcoef;            // |S|^2 / (S . d) interior, |S| / dn on boundaries
    public final double[] dn;               // boundary faces: cell centroid to face plane distance

    /**
     * @param meridian  the meridian grid; its x clustering should already include the fin edges
     * @param fins      fin set, or null for a bare body
     * @param halfModel false: one-fin sector (zero angle of attack only); true: half rocket
     * @param rollOffset fin roll angle from the pitch plane, rad (half model; 0 puts a fin in the pitch plane)
     * @param gapCells  cells around the domain outside the fin layers
     * @param finFirstCell height of the first cell off a fin face, m (sized for wall functions; 0 = the body's)
     */
    public Mesh3D(AxiMesh meridian, FinSpec fins, boolean halfModel, double rollOffset, int gapCells, double finFirstCell) {
        this.meridian = meridian;
        this.fins = fins;
        this.halfModel = halfModel;
        int nFins = fins == null ? 4 : fins.count;
        finAngles = new double[fins == null ? 0 : nFins];
        for (int n = 0; n < finAngles.length; n++) finAngles[n] = (halfModel ? rollOffset : 0) + 2 * Math.PI * n / nFins;
        thetaMax = halfModel ? Math.PI : Math.PI / nFins;
        copies = halfModel ? 2 : 2 * nFins;
        ni = meridian.ni;
        nj = meridian.nj;
        this.finFirstCell = finFirstCell > 0 ? finFirstCell : meridian.spec.firstCell;

        Layout lay = Layout.of(fins, finAngles, thetaMax, gapCells, this.finFirstCell);
        List<double[]> layers = lay.layers, gaps = lay.gaps;
        List<int[]> segs = lay.segs;
        int[] gapN = lay.gapN;
        int finCount = lay.finCount;
        int nkCount = lay.nk;
        nk = nkCount;
        nc = ni * nj * nk;
        finLayers = new int[finCount];

        // Vertex angles
        theta = new double[(ni + 1) * (nk + 1) * (nj + 1)];
        double L = meridian.spec.bodyLength;
        IntStream.rangeClosed(0, ni).parallel().forEach(i -> {
            double[] ks = new double[nk + 1];
            for (int j = 0; j <= nj; j++) {
                double x = meridian.xv[i], r = meridian.rv[i][j];
                double delta = layerHalfAngle(x, r);
                double first = firstSpacingAngle(x, r, L);
                int k = 0, f = 0;
                ks[0] = 0;
                for (int[] s : segs) {
                    if (s[0] == 0) {
                        double[] Ly = layers.get(s[1]);
                        if (Ly[1] == 0) ks[++k] = delta;
                        else if (Ly[1] == 2) ks[++k] = thetaMax;
                        else {
                            // Interior fin: the layer spans [c - delta, c + delta]; the gap before ended at c - delta.
                            ks[k] = Ly[0] - delta;
                            ks[++k] = Ly[0] + delta;
                        }
                        if (i == 0 && j == 0) finLayers[f] = k - 1;
                        f++;
                    } else {
                        double[] g = gaps.get(s[1]);
                        double a = ks[k];
                        double b = g[1];
                        boolean nextIsInteriorFin = g[3] > 0 && b < thetaMax - 1e-12 && b > 1e-12;
                        if (nextIsInteriorFin) b -= delta;
                        if (g[3] > 0 && b >= thetaMax - 1e-12) b = thetaMax - delta;
                        int n = gapN[s[1]];
                        double[] pts = gradedSegment(b - a, n, first, g[2] > 0, g[3] > 0);
                        for (int q = 1; q <= n; q++) ks[k + q] = a + pts[q];
                        k += n;
                    }
                }
                ks[nk] = thetaMax;
                for (int kk = 0; kk <= nk; kk++) theta[vid(i, j, kk)] = ks[kk];
            }
        });

        // Cell geometry and solid flags
        kind = new byte[nc];
        vol = new double[nc];
        cx = new double[nc];
        cy = new double[nc];
        cz = new double[nc];
        wallDist = new double[nc];
        nI = (ni + 1) * nk * nj;
        nJ = ni * nk * (nj + 1);
        nK = ni * (nk + 1) * nj;
        nf = nI + nJ + nK;
        low = new int[nf];
        high = new int[nf];
        type = new byte[nf];
        sx = new double[nf];
        sy = new double[nf];
        sz = new double[nf];
        area = new double[nf];
        fcx = new double[nf];
        fcy = new double[nf];
        fcz = new double[nf];
        lam = new double[nf];
        dcoef = new double[nf];
        dn = new double[nf];
        computeFaceGeometry();
        computeCells();
        classifyFaces();
        computeWallDistance();
    }

    /** Arrangement of fin layers and graded gaps around the domain. */
    static final class Layout {
        final List<double[]> layers = new ArrayList<>();   // {centre angle, 0 lower boundary / 1 interior / 2 upper}
        final List<double[]> gaps = new ArrayList<>();     // {start, end, clusterStart, clusterEnd}
        final List<int[]> segs = new ArrayList<>();        // {0 fin layer | 1 gap, index}
        int[] gapN;
        int finCount, nk;

        /**
         * Cells per gap: in proportion to its width, but never fewer than keep the geometric growth from the first
         * cell off a fin at or below 1.3 at mid-span (fewer cells make neighbours differ several-fold in size, which
         * stalls the solver).
         */
        static Layout of(FinSpec fins, double[] finAngles, double thetaMax, int gapCells, double finFirst) {
            Layout L = new Layout();
            for (double a : finAngles) {
                double t = wrap(a);
                if (Math.abs(t) < 1e-9 || Math.abs(t - 2 * Math.PI) < 1e-9) L.layers.add(new double[]{0, 0});
                else if (Math.abs(t - thetaMax) < 1e-9) L.layers.add(new double[]{thetaMax, 2});
                else if (t > 0 && t < thetaMax) L.layers.add(new double[]{t, 1});
            }
            L.layers.sort((p, q) -> Double.compare(p[0], q[0]));
            double cursor = 0;
            boolean prevFin = false;
            for (int n = 0; n < L.layers.size(); n++) {
                double[] ly = L.layers.get(n);
                if (ly[1] == 0) {
                    L.segs.add(new int[]{0, n});
                    prevFin = true;
                    continue;
                }
                L.gaps.add(new double[]{cursor, ly[0], prevFin ? 1 : 0, 1});
                L.segs.add(new int[]{1, L.gaps.size() - 1});
                L.segs.add(new int[]{0, n});
                cursor = ly[0];
                prevFin = true;
            }
            boolean endsWithFin = !L.layers.isEmpty() && L.layers.get(L.layers.size() - 1)[1] == 2;
            if (!endsWithFin) {
                L.gaps.add(new double[]{cursor, thetaMax, prevFin ? 1 : 0, 0});
                L.segs.add(new int[]{1, L.gaps.size() - 1});
            }
            L.gapN = new int[L.gaps.size()];
            double totalW = 0;
            for (double[] g : L.gaps) totalW += g[1] - g[0];
            double rRef = fins == null ? 0 : fins.bodyRadius + 0.5 * fins.span;
            int count = 0;
            for (int gI = 0; gI < L.gaps.size(); gI++) {
                double[] g = L.gaps.get(gI);
                boolean two = g[2] > 0 && g[3] > 0, one = g[2] > 0 || g[3] > 0;
                int n = Math.max(6, (int) Math.round(gapCells * (g[1] - g[0]) / totalW));
                if (one && rRef > 0) {
                    double width = (g[1] - g[0]) * rRef / (two ? 2 : 1);
                    double ratio = 1.3;
                    int need = (int) Math.ceil(Math.log(1 + width * (ratio - 1) / finFirst) / Math.log(ratio));
                    n = Math.max(n, two ? 2 * need : need);
                }
                if (two && n % 2 == 1) n++;
                L.gapN[gI] = n;
                count += n;
            }
            for (int[] sg : L.segs) if (sg[0] == 0) L.finCount++;
            L.nk = count + L.finCount;
            return L;
        }
    }

    // ------------------------------------------------------------------------------------------------- indexing

    public int id(int i, int j, int k) {
        return (i * nk + k) * nj + j;
    }

    public int vid(int i, int j, int k) {
        return (i * (nk + 1) + k) * (nj + 1) + j;
    }

    public int fI(int i, int j, int k) {
        return (i * nk + k) * nj + j;
    }

    public int fJ(int i, int j, int k) {
        return nI + (i * nk + k) * (nj + 1) + j;
    }

    public int fK(int i, int j, int k) {
        return nI + nJ + (i * (nk + 1) + k) * nj + j;
    }

    public double vx(int i, int j, int k) {
        return meridian.xv[i];
    }

    public double vy(int i, int j, int k) {
        return meridian.rv[i][j] * Math.cos(theta[vid(i, j, k)]);
    }

    public double vz(int i, int j, int k) {
        return meridian.rv[i][j] * Math.sin(theta[vid(i, j, k)]);
    }

    static double wrap(double a) {
        double t = a % (2 * Math.PI);
        return t < 0 ? t + 2 * Math.PI : t;
    }

    // ------------------------------------------------------------------------------------------------- fin geometry

    private double rootR() {
        return fins.bodyRadius;
    }

    private double tipR() {
        return fins.bodyRadius + fins.span;
    }

    /**
     * Half-thickness of the fin layer at (x, r). On the planform it is the fin section (never below 15% of the flat
     * thickness, so the rounded leading edge keeps a sliver of cell). Off the planform the layer is fluid and shrinks
     * to the first gap spacing within a few millimetres of the edge, so the cells on either side of the layer stay
     * about the same size instead of a millimetre-thick layer sitting against micron-thin neighbours.
     */
    double layerHalfThickness(double x, double r) {
        if (fins == null) return 0;
        double L = meridian.spec.bodyLength;
        double eta = Math.max(0, Math.min(1, (r - rootR()) / fins.span));
        double xle = fins.rootLeadingEdgeX + fins.leadingEdgeAt(eta);
        double c = fins.chordAt(eta);
        double xi = Math.max(0, Math.min(1, (x - xle) / c));
        double hMin = 0.15 * 0.5 * fins.thickness;
        double edge = Math.max(fins.halfThickness(xi, c), hMin);
        double out = outsideDistance(x, r);
        if (out <= 0) return edge;
        double s1 = 0.5 * firstSpacingPhysical(x, r, L);
        double lambda = 0.004 * L;
        return s1 + (edge - s1) * Math.exp(-out / lambda);
    }

    /** Distance from (x, r) to the fin planform in the meridian plane, 0 on it (the body side counts as on it). */
    private double outsideDistance(double x, double r) {
        double eta = Math.max(0, Math.min(1, (r - rootR()) / fins.span));
        double xle = fins.rootLeadingEdgeX + fins.leadingEdgeAt(eta);
        double xte = xle + fins.chordAt(eta);
        double dx = Math.max(0, Math.max(xle - x, x - xte));
        double dr = Math.max(0, r - tipR());
        return Math.hypot(dx, dr);
    }

    private double layerHalfAngle(double x, double r) {
        if (fins == null) return 1e-3;
        double h = layerHalfThickness(x, r);
        return Math.min(h / Math.max(r, rootR()), 0.05 * thetaMax);
    }

    /**
     * First cell off a fin face: the wall-normal first cell on the planform, growing with the distance from it
     * (e-folding 0.05 L ahead, 0.15 L behind, 0.03 L beyond the tip) so open-flow cells grade back to normal sizes.
     */
    private double firstSpacingPhysical(double x, double r, double L) {
        double first = finFirstCell;
        double eta = Math.max(0, Math.min(1, (r - rootR()) / fins.span));
        double xle = fins.rootLeadingEdgeX + fins.leadingEdgeAt(eta);
        double xte = xle + fins.chordAt(eta);
        double up = Math.max(0, xle - x), down = Math.max(0, x - xte), out = Math.max(0, r - tipR());
        double g = Math.min(30, up / (0.05 * L) + down / (0.15 * L) + out / (0.03 * L));
        return first * Math.exp(g);
    }

    private double firstSpacingAngle(double x, double r, double L) {
        if (fins == null) return meridian.spec.firstCell / Math.max(r, 0.02);
        return firstSpacingPhysical(x, r, L) / Math.max(r, rootR());
    }

    /** n + 1 points over [0, total], geometric from the clustered end(s); uniform if neither end is clustered. */
    static double[] gradedSegment(double total, int n, double d1, boolean clusterStart, boolean clusterEnd) {
        if (!clusterStart && !clusterEnd) return AxiMesh.uniform(total, n);
        if (clusterStart && clusterEnd) {
            int h = n / 2;
            double[] a = AxiMesh.graded(total / 2, h, d1, false);
            double[] p = new double[n + 1];
            for (int q = 0; q <= h; q++) p[q] = a[q];
            for (int q = 1; q <= n - h; q++) p[h + q] = total - a[n - h - q] * ((total / 2) / a[h]);
            p[n] = total;
            return p;
        }
        return AxiMesh.graded(total, n, d1, !clusterStart);
    }

    /** True when (x, r) lies inside the fin planform (r measured from the axis along the fin). */
    boolean inPlanform(double x, double r) {
        if (fins == null) return false;
        if (r > tipR()) return false;
        double eta = Math.max(0, (r - rootR()) / fins.span);
        double xle = fins.rootLeadingEdgeX + fins.leadingEdgeAt(eta);
        return x >= xle && x <= xle + fins.chordAt(eta);
    }

    /** Distance from (x, s) in the fin plane to the trapezoidal planform (0 inside). */
    double planformDistance(double x, double s) {
        double r0 = rootR(), r1 = tipR();
        double[] px = {fins.rootLeadingEdgeX, fins.rootLeadingEdgeX + fins.rootChord,
                fins.rootLeadingEdgeX + fins.sweep + fins.tipChord, fins.rootLeadingEdgeX + fins.sweep};
        double[] ps = {r0, r0, r1, r1};
        if (s >= r0 && inPlanform(x, s)) return 0;
        double best = Double.MAX_VALUE;
        for (int e = 0; e < 4; e++) {
            int e1 = (e + 1) % 4;
            double ex = px[e1] - px[e], es = ps[e1] - ps[e];
            double l2 = ex * ex + es * es;
            double t = l2 > 0 ? Math.max(0, Math.min(1, ((x - px[e]) * ex + (s - ps[e]) * es) / l2)) : 0;
            double dx = x - (px[e] + t * ex), ds = s - (ps[e] + t * es);
            best = Math.min(best, dx * dx + ds * ds);
        }
        return Math.sqrt(best);
    }

    // ------------------------------------------------------------------------------------------------- geometry

    /** Area vector and centroid of the quad a-b-c-d as two triangles (exact for the degenerate faces at the axis). */
    private void quad(int f, double[] a, double[] b, double[] c, double[] d, double rx, double ry, double rz) {
        double ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2];
        double vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
        double wx = d[0] - a[0], wy = d[1] - a[1], wz = d[2] - a[2];
        double s1x = 0.5 * (uy * vz - uz * vy), s1y = 0.5 * (uz * vx - ux * vz), s1z = 0.5 * (ux * vy - uy * vx);
        double s2x = 0.5 * (vy * wz - vz * wy), s2y = 0.5 * (vz * wx - vx * wz), s2z = 0.5 * (vx * wy - vy * wx);
        double nx = s1x + s2x, ny = s1y + s2y, nz = s1z + s2z;
        double a1 = Math.sqrt(s1x * s1x + s1y * s1y + s1z * s1z), a2 = Math.sqrt(s2x * s2x + s2y * s2y + s2z * s2z);
        if (nx * rx + ny * ry + nz * rz < 0) {
            nx = -nx;
            ny = -ny;
            nz = -nz;
        }
        sx[f] = nx;
        sy[f] = ny;
        sz[f] = nz;
        area[f] = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (a1 + a2 > 1e-300) {
            double w1 = a1 / (a1 + a2), w2 = a2 / (a1 + a2);
            fcx[f] = w1 * (a[0] + b[0] + c[0]) / 3 + w2 * (a[0] + c[0] + d[0]) / 3;
            fcy[f] = w1 * (a[1] + b[1] + c[1]) / 3 + w2 * (a[1] + c[1] + d[1]) / 3;
            fcz[f] = w1 * (a[2] + b[2] + c[2]) / 3 + w2 * (a[2] + c[2] + d[2]) / 3;
        } else {
            fcx[f] = 0.25 * (a[0] + b[0] + c[0] + d[0]);
            fcy[f] = 0.25 * (a[1] + b[1] + c[1] + d[1]);
            fcz[f] = 0.25 * (a[2] + b[2] + c[2] + d[2]);
        }
    }

    private double[] v(int i, int j, int k) {
        double r = meridian.rv[i][j], t = theta[vid(i, j, k)];
        return new double[]{meridian.xv[i], r * Math.cos(t), r * Math.sin(t)};
    }

    private void computeFaceGeometry() {
        // I faces: normal +x
        IntStream.rangeClosed(0, ni).parallel().forEach(i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    quad(fI(i, j, k), v(i, j, k), v(i, j + 1, k), v(i, j + 1, k + 1), v(i, j, k + 1), 1, 0, 0);
                }
            }
        });
        // J faces: normal outward in r
        IntStream.range(0, ni).parallel().forEach(i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j <= nj; j++) {
                    double[] a = v(i, j, k), b = v(i + 1, j, k), c = v(i + 1, j, k + 1), d = v(i, j, k + 1);
                    double tm = 0.5 * (theta[vid(i, j, k)] + theta[vid(i, j, k + 1)]);
                    quad(fJ(i, j, k), a, b, c, d, 0, Math.cos(tm), Math.sin(tm));
                }
            }
        });
        // K faces: normal +theta
        IntStream.range(0, ni).parallel().forEach(i -> {
            for (int k = 0; k <= nk; k++) {
                for (int j = 0; j < nj; j++) {
                    double[] a = v(i, j, k), b = v(i + 1, j, k), c = v(i + 1, j + 1, k), d = v(i, j + 1, k);
                    double tm = theta[vid(i, j, k)];
                    quad(fK(i, j, k), a, b, c, d, 0, -Math.sin(tm), Math.cos(tm));
                }
            }
        });
    }

    private void computeCells() {
        IntStream.range(0, ni).parallel().forEach(i -> {
            int[] fs = new int[6];
            double[] sg = new double[6];
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = id(i, j, k);
                    double ax = 0, ay = 0, az = 0;
                    for (int di = 0; di <= 1; di++) {
                        for (int dj = 0; dj <= 1; dj++) {
                            for (int dk = 0; dk <= 1; dk++) {
                                double r = meridian.rv[i + di][j + dj], t = theta[vid(i + di, j + dj, k + dk)];
                                ax += meridian.xv[i + di];
                                ay += r * Math.cos(t);
                                az += r * Math.sin(t);
                            }
                        }
                    }
                    ax /= 8;
                    ay /= 8;
                    az /= 8;
                    fs[0] = fI(i + 1, j, k); sg[0] = 1;
                    fs[1] = fI(i, j, k); sg[1] = -1;
                    fs[2] = fJ(i, j + 1, k); sg[2] = 1;
                    fs[3] = fJ(i, j, k); sg[3] = -1;
                    fs[4] = fK(i, j, k + 1); sg[4] = 1;
                    fs[5] = fK(i, j, k); sg[5] = -1;
                    double V = 0, mx = 0, my = 0, mz = 0;
                    for (int q = 0; q < 6; q++) {
                        int f = fs[q];
                        double s = sg[q];
                        double pv = s * (sx[f] * (fcx[f] - ax) + sy[f] * (fcy[f] - ay) + sz[f] * (fcz[f] - az)) / 3;
                        V += pv;
                        mx += pv * (ax + 0.75 * (fcx[f] - ax));
                        my += pv * (ay + 0.75 * (fcy[f] - ay));
                        mz += pv * (az + 0.75 * (fcz[f] - az));
                    }
                    if (V > 1e-30) {
                        cx[c] = mx / V;
                        cy[c] = my / V;
                        cz[c] = mz / V;
                    } else {
                        cx[c] = ax;
                        cy[c] = ay;
                        cz[c] = az;
                    }
                    vol[c] = Math.max(V, 1e-30);
                    byte kd = meridian.solid[meridian.id(i, j)] ? BODY_SOLID : FLUID;
                    if (kd == FLUID && fins != null && isFinLayer(k)) {
                        double rho = Math.hypot(cy[c], cz[c]);
                        if (inPlanform(cx[c], rho)) kd = FIN_SOLID;
                    }
                    kind[c] = kd;
                }
            }
        });
    }

    public boolean isFinLayer(int k) {
        for (int fl : finLayers) if (fl == k) return true;
        return false;
    }

    private void classifyFaces() {
        IntStream.range(0, nf).parallel().forEach(f -> {
            int lo, hi;
            byte bt;
            if (f < nI) {
                int i = f / (nk * nj), rem = f % (nk * nj), k = rem / nj, j = rem % nj;
                lo = i > 0 ? id(i - 1, j, k) : -1;
                hi = i < ni ? id(i, j, k) : -1;
                bt = i == 0 ? INLET : OUTLET;
            } else if (f < nI + nJ) {
                int g = f - nI, i = g / (nk * (nj + 1)), rem = g % (nk * (nj + 1)), k = rem / (nj + 1), j = rem % (nj + 1);
                lo = j > 0 ? id(i, j - 1, k) : -1;
                hi = j < nj ? id(i, j, k) : -1;
                bt = j == 0 ? AXIS : TOP;
            } else {
                int g = f - nI - nJ, i = g / ((nk + 1) * nj), rem = g % ((nk + 1) * nj), k = rem / nj, j = rem % nj;
                lo = k > 0 ? id(i, j, k - 1) : -1;
                hi = k < nk ? id(i, j, k) : -1;
                bt = SYM;
            }
            boolean lf = lo >= 0 && kind[lo] == FLUID, hf = hi >= 0 && kind[hi] == FLUID;
            if (!lf && !hf) {
                type[f] = NONE;
                low[f] = lo;
                high[f] = hi;
                return;
            }
            low[f] = lo;
            high[f] = hi;
            if (lf && hf) {
                type[f] = INTERIOR;
                double dx = cx[hi] - cx[lo], dy = cy[hi] - cy[lo], dz = cz[hi] - cz[lo];
                double sd = sx[f] * dx + sy[f] * dy + sz[f] * dz;
                double dd = Math.sqrt(dx * dx + dy * dy + dz * dz);
                double s2 = area[f] * area[f];
                dcoef[f] = s2 < 1e-60 ? 0 : s2 / Math.max(sd, 0.2 * area[f] * dd);
                double da = Math.sqrt(sq(fcx[f] - cx[lo]) + sq(fcy[f] - cy[lo]) + sq(fcz[f] - cz[lo]));
                double db = Math.sqrt(sq(fcx[f] - cx[hi]) + sq(fcy[f] - cy[hi]) + sq(fcz[f] - cz[hi]));
                lam[f] = db / Math.max(da + db, 1e-30);
                return;
            }
            int p = lf ? lo : hi, other = lf ? hi : lo;
            if (other >= 0) bt = kind[other] == FIN_SOLID ? FIN : WALL;
            type[f] = bt;
            double a = area[f];
            double d = a > 0 ? Math.abs((fcx[f] - cx[p]) * sx[f] + (fcy[f] - cy[p]) * sy[f] + (fcz[f] - cz[p]) * sz[f]) / a : 0;
            dn[f] = Math.max(d, 1e-12);
            dcoef[f] = a / dn[f];
            lam[f] = 1;
        });
    }

    private static double sq(double v) {
        return v * v;
    }

    /**
     * Wall distance for Spalart-Allmaras: the body (exact for a body of revolution, measured in each column's facet
     * frame), the fins that are meshed in this domain (in a column that holds fin cells, the distance to the plane of
     * the fin's side face in that column, so it matches the meshed surface) and the fins outside the domain (a thick
     * plate of the fin's planform).
     */
    private void computeWallDistance() {
        // Fin angles represented by a layer of this mesh; the other fins are measured as plates.
        boolean[] meshed = new boolean[finAngles.length];
        for (int n = 0; n < finAngles.length; n++) {
            double t = wrap(finAngles[n]);
            meshed[n] = t <= thetaMax + 1e-9 || Math.abs(t - 2 * Math.PI) < 1e-9;
        }
        IntStream.range(0, ni).parallel().forEach(i -> {
            for (int k = 0; k < nk; k++) {
                for (int j = 0; j < nj; j++) {
                    int c = id(i, j, k);
                    if (kind[c] != FLUID) continue;
                    double dth = theta[vid(i, j, k + 1)] - theta[vid(i, j, k)];
                    double cf = Math.cos(0.5 * dth);
                    double d = cf * bodyDistance(cx[c], Math.hypot(cy[c], cz[c]) / cf);
                    if (fins != null) {
                        boolean finColumn = false;
                        for (int fl : finLayers) {
                            int fc = id(i, j, fl);
                            if (kind[fc] != FIN_SOLID) continue;
                            finColumn = true;
                            int f = k > fl ? fK(i, j, fl + 1) : fK(i, j, fl);
                            double a = area[f];
                            if (a > 0) {
                                double pd = Math.abs((cx[c] - fcx[f]) * sx[f] + (cy[c] - fcy[f]) * sy[f] + (cz[c] - fcz[f]) * sz[f]) / a;
                                d = Math.min(d, pd);
                            }
                        }
                        for (int n = 0; n < finAngles.length; n++) {
                            if (meshed[n] && finColumn) continue;
                            double phi = finAngles[n];
                            double sp = cy[c] * Math.cos(phi) + cz[c] * Math.sin(phi);
                            if (sp < 0) continue;
                            double nn = -cy[c] * Math.sin(phi) + cz[c] * Math.cos(phi);
                            double h = meshed[n] ? layerHalfThickness(cx[c], sp) : 0.5 * fins.thickness;
                            double dp = planformDistance(cx[c], sp);
                            double dnrm = Math.max(0, Math.abs(nn) - h);
                            double dd = Math.sqrt(dp * dp + dnrm * dnrm);
                            // Inside the ideal plate but not in a fin column: a staircase step at the leading or
                            // trailing edge, whose meshed wall is the next column's edge face.
                            if (dd < 1e-9) dd = 0.5 * (meridian.xv[i + 1] - meridian.xv[i]);
                            d = Math.min(d, dd);
                        }
                    }
                    wallDist[c] = Math.max(d, 1e-12);
                }
            }
        });
    }

    /** Distance in the meridian plane from (x, r) to the body's wall segments (exact for a body of revolution). */
    private double bodyDistance(double x, double r) {
        double best = Double.MAX_VALUE;
        for (double[] s : meridian.wallSegments) {
            double ex = s[2] - s[0], er = s[3] - s[1];
            double l2 = ex * ex + er * er;
            double t = l2 > 0 ? Math.max(0, Math.min(1, ((x - s[0]) * ex + (r - s[1]) * er) / l2)) : 0;
            double dx = x - (s[0] + t * ex), dr = r - (s[1] + t * er);
            best = Math.min(best, dx * dx + dr * dr);
        }
        return Math.sqrt(best);
    }

    public int fluidCells() {
        int n = 0;
        for (byte b : kind) if (b == FLUID) n++;
        return n;
    }

    /** Index of the cell layer nearest a given angle (rad) at mid-radius. */
    public int layerAt(double angle) {
        int i = ni / 2, j = Math.min(nj - 1, meridian.jb + 4);
        int best = 0;
        double bd = Double.MAX_VALUE;
        for (int k = 0; k < nk; k++) {
            double t = 0.5 * (theta[vid(i, j, k)] + theta[vid(i, j, k + 1)]);
            if (Math.abs(t - angle) < bd) {
                bd = Math.abs(t - angle);
                best = k;
            }
        }
        return best;
    }
}
