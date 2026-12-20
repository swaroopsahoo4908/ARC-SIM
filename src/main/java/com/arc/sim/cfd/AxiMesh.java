package com.arc.sim.cfd;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

/**
 * Structured body-fitted mesh in the (x, r) meridian plane, built the way blockMesh builds a graded block.
 *
 * <p>Vertex lines are vertical (constant x). Each vertex line runs from the axis (or symmetry plane) to the far
 * field and is split in two blocks at the "body line" r = h(x): a lower block below it and an upper block above it,
 * graded geometrically away from h(x) so the first cell over the wall sits at the requested y+. Cells inside the body
 * (x in [0, L], r below the profile) are marked solid; the faces between fluid and solid cells are walls. That gives
 * the nose, the side wall and the flat base face without a separate block topology.
 *
 * <p>Axisymmetric mode weights every face area and cell volume by its radius (per radian of revolution), so
 * the same arrays drive a planar 2D case (flat plate, fin section) when {@code axisymmetric} is false.
 */
public final class AxiMesh implements java.io.Serializable {

    public static final byte INTERIOR = 0, INLET = 1, OUTLET = 2, TOP = 3, AXIS = 4, WALL = 5;

    /** Mesh inputs. Lengths in metres. */
    public static final class Spec implements java.io.Serializable {
        public boolean axisymmetric = true;
        /** Body radius (or half-thickness) r = profile(x) for x in [0, bodyLength]. */
        public transient DoubleUnaryOperator profile; // not sent to or from a worker; only the mesh built from it is
        public double bodyLength;
        /** Extra x positions to refine around (shoulders, joints). */
        public List<Double> clusterX = new ArrayList<>();
        public double upstream = 2.0, wake = 4.0, farField = 3.0;   // in body lengths
        public double firstCell = 5e-6;                          // wall-normal first cell height
        public int lowerCells = 24, upperCells = 80;
        public double tipSpacing = 2.5e-4, baseSpacing = 1.5e-3, shoulderSpacing = 1.5e-3; // in body lengths
        public double bodyMaxSpacing = 6e-3, farMaxSpacing = 0.12;                         // in body lengths
        public double spacingGrowth = 0.08;
        /**
         * Shape of the body line ahead of a pointed nose: false = square-root ramp (vertical at the tip, as the
         * validated axisymmetric cases use), true = parabolic ramp with a finite slope, which keeps the cells at the
         * tip far less skewed. The 3D mesh uses the parabolic ramp, since crossflow crosses the tip there.
         */
        public boolean smoothTipRamp = false;
        /** Planar flat-plate test: the symmetry line y = 0 is a no-slip wall for x in [0, plateLength]. */
        public double plateLength = 0;
        /**
         * Optional solid region that replaces the default rule (inside the profile between x = 0 and L). Lets a
         * thin shell such as a parachute canopy be meshed with fluid on both sides of it.
         */
        public transient SolidRule solidRule;
    }

    /** Decides whether a cell is solid from its centroid, its extents in x and r, and whether it lies below the body line. */
    public interface SolidRule {
        boolean solid(double x, double r, double dx, double dr, boolean belowBodyLine);
    }

    public final Spec spec;
    public final boolean axisym;
    public final int ni, nj, nc;                 // cells in x, cells in r, total
    public final int jb;                         // index of the body line
    public final double[] xv;                    // vertex x, length ni + 1
    public final double[][] rv;                  // vertex r, [ni + 1][nj + 1]
    public final boolean[] solid;
    public final double[] vol, area, xc, rc;     // weighted volume, planar area, centroid

    // Faces
    public int nf;
    public int[] own, nei;                       // nei = -1 on boundaries
    public byte[] type, dirOwn;                  // dirOwn: 0 E, 1 W, 2 N, 3 S
    public double[] sx, sr;                      // area vector, radius-weighted, pointing out of owner
    public double[] px, pr;                      // planar normal * length, pointing out of owner
    public double[] fx, fr;                      // face centre
    public double[] lam;                         // interpolation weight of the owner
    public double[] dcoef;                       // |S|^2 / (S . d) for interior faces, |S| / dn for boundary faces
    public double[] dn;                          // owner centroid to face normal distance (boundary faces)
    public double[] wallDist;                    // per cell, distance to the nearest wall
    public final List<double[]> wallSegments = new ArrayList<>(); // x0, r0, x1, r1

    public AxiMesh(Spec s) {
        this.spec = s;
        this.axisym = s.axisymmetric;
        double L = s.bodyLength;
        xv = xDistribution(s);
        ni = xv.length - 1;
        jb = s.lowerCells;
        nj = s.lowerCells + s.upperCells;
        nc = ni * nj;
        rv = new double[ni + 1][nj + 1];
        double rf = s.farField * L;
        double[] firstCell = firstCellPerLine(s, xv);
        for (int i = 0; i <= ni; i++) {
            double h = bodyLine(s, xv[i]);
            double d1 = firstCell[i];
            double[] lower = graded(h, s.lowerCells, d1, true);
            double[] upper = graded(rf - h, s.upperCells, d1, false);
            for (int j = 0; j <= jb; j++) rv[i][j] = lower[j];
            for (int j = 0; j <= s.upperCells; j++) rv[i][jb + j] = h + upper[j];
        }
        solid = new boolean[nc];
        vol = new double[nc];
        area = new double[nc];
        xc = new double[nc];
        rc = new double[nc];
        for (int i = 0; i < ni; i++) {
            for (int j = 0; j < nj; j++) {
                int c = id(i, j);
                double[] qx = {xv[i], xv[i + 1], xv[i + 1], xv[i]};
                double[] qr = {rv[i][j], rv[i + 1][j], rv[i + 1][j + 1], rv[i][j + 1]};
                double a = 0, cx = 0, cr = 0;
                for (int k = 0; k < 4; k++) {
                    int k1 = (k + 1) % 4;
                    double cross = qx[k] * qr[k1] - qx[k1] * qr[k];
                    a += cross;
                    cx += (qx[k] + qx[k1]) * cross;
                    cr += (qr[k] + qr[k1]) * cross;
                }
                a *= 0.5;
                if (Math.abs(a) < 1e-30) {
                    cx = 0.25 * (qx[0] + qx[1] + qx[2] + qx[3]);
                    cr = 0.25 * (qr[0] + qr[1] + qr[2] + qr[3]);
                    a = 1e-30;
                } else {
                    cx /= 6 * a;
                    cr /= 6 * a;
                }
                area[c] = a;
                xc[c] = cx;
                rc[c] = cr;
                vol[c] = axisym ? a * Math.max(cr, 1e-12) : a;
                double xm = 0.5 * (xv[i] + xv[i + 1]);
                if (s.solidRule != null) {
                    double dr = 0.5 * (rv[i][j + 1] - rv[i][j] + rv[i + 1][j + 1] - rv[i + 1][j]);
                    solid[c] = s.solidRule.solid(cx, cr, xv[i + 1] - xv[i], dr, j < jb);
                } else solid[c] = j < jb && xm > 0 && xm < L && s.plateLength <= 0;
            }
        }
        buildFaces();
        buildWallDistance();
    }

    public int id(int i, int j) {
        return i * nj + j;
    }

    public int iOf(int c) {
        return c / nj;
    }

    public int jOf(int c) {
        return c % nj;
    }

    /**
     * Wall-normal first cell height per vertex line: the requested value along the body, growing exponentially with
     * distance ahead of the nose (e-folding 0.1 L) and behind the base (0.3 L), capped at L/500. Near the tip and base,
     * where columns are narrow, neighbouring columns stay nearly identical, so the mesh stays close to orthogonal while
     * the open-flow cells far from the body lose their extreme aspect ratios.
     */
    static double[] firstCellPerLine(Spec s, double[] xv) {
        double L = s.bodyLength, end = s.plateLength > 0 ? s.plateLength : L;
        double cap = Math.max(s.firstCell, 2e-3 * L);
        double[] d = new double[xv.length];
        int i0 = 0, i1 = xv.length - 1;
        while (i0 < xv.length && xv[i0] < -1e-12) i0++;
        while (i1 > 0 && xv[i1] > end + 1e-12) i1--;
        for (int i = i0; i <= i1; i++) d[i] = s.firstCell;
        for (int i = i0 - 1; i >= 0; i--) d[i] = Math.min(cap, d[i + 1] * Math.exp((xv[i + 1] - xv[i]) / (0.1 * L)));
        for (int i = i1 + 1; i < xv.length; i++) d[i] = Math.min(cap, d[i - 1] * Math.exp((xv[i] - xv[i - 1]) / (0.3 * L)));
        return d;
    }

    /** The body line: the profile on the body, a short taper ahead of a pointed nose, the base radius in the wake. */
    private static double bodyLine(Spec s, double x) {
        double L = s.bodyLength;
        if (s.plateLength > 0) return 0;
        double rTip = Math.max(0, s.profile.applyAsDouble(0));
        double rBase = Math.max(0, s.profile.applyAsDouble(L));
        if (x <= 0) {
            double hUp = Math.max(rTip, 0.25 * Math.max(rBase, maxProfile(s)));
            if (rTip >= hUp * 0.999) return rTip;
            double taper = 0.04 * L;
            double f = Math.min(1, -x / taper);
            return rTip + (hUp - rTip) * (s.smoothTipRamp ? 1 - (1 - f) * (1 - f) : Math.sqrt(f));
        }
        if (x >= L) return Math.max(rBase, 0.25 * maxProfile(s));
        return Math.max(0, s.profile.applyAsDouble(x));
    }

    static double maxProfile(Spec s) {
        double m = 0;
        for (int k = 0; k <= 400; k++) m = Math.max(m, s.profile.applyAsDouble(s.bodyLength * k / 400.0));
        return m;
    }

    static double[] uniform(double total, int n) {
        double[] p = new double[n + 1];
        for (int k = 0; k <= n; k++) p[k] = total * k / n;
        return p;
    }

    /** n + 1 points from 0 to total, geometric with first step d1 at the end nearest the body line. */
    public static double[] graded(double total, int n, double d1, boolean towardTop) {
        double[] p = new double[n + 1];
        if (total <= 0) return p;
        double g = growthFor(total, n, Math.min(d1, total / n));
        double step = Math.min(d1, total / n), acc = 0;
        double[] steps = new double[n];
        for (int k = 0; k < n; k++) {
            steps[k] = step;
            acc += step;
            step *= g;
        }
        double scale = total / acc;
        double pos = 0;
        for (int k = 0; k < n; k++) {
            double st = steps[towardTop ? n - 1 - k : k] * scale;
            pos += st;
            p[k + 1] = pos;
        }
        p[n] = total;
        return p;
    }

    static double growthFor(double total, int n, double d1) {
        if (d1 * n >= total) return 1.0;
        double lo = 1.0, hi = 3.0;
        for (int it = 0; it < 200; it++) {
            double g = 0.5 * (lo + hi);
            double sum = d1 * (Math.pow(g, n) - 1) / (g - 1);
            if (sum > total) hi = g; else lo = g;
        }
        return 0.5 * (lo + hi);
    }

    /** Streamwise vertex positions: marched with a spacing function refined at the tip, base and shoulders. */
    static double[] xDistribution(Spec s) {
        double L = s.bodyLength;
        double end = s.plateLength > 0 ? s.plateLength : L;
        double x0 = -s.upstream * L, x1 = end + s.wake * L;
        List<double[]> clusters = new ArrayList<>(); // x, spacing
        clusters.add(new double[]{0, s.tipSpacing * L});
        clusters.add(new double[]{end, (s.plateLength > 0 ? s.bodyMaxSpacing : s.baseSpacing) * L});
        for (double cx : s.clusterX) clusters.add(new double[]{cx, s.shoulderSpacing * L});
        double[] anchors = {x0, 0, end, x1};
        List<Double> out = new ArrayList<>();
        out.add(x0);
        for (int a = 0; a + 1 < anchors.length; a++) {
            double lo = anchors[a], hi = anchors[a + 1];
            // March from whichever end is finer so the clustering is honoured exactly there.
            boolean fromHi = spacing(s, clusters, hi) < spacing(s, clusters, lo);
            List<Double> raw = new ArrayList<>();
            double x = fromHi ? hi : lo;
            raw.add(x);
            while (fromHi ? x > lo : x < hi) {
                x += (fromHi ? -1 : 1) * spacing(s, clusters, x);
                raw.add(x);
            }
            int n = raw.size() - 1;
            double last = raw.get(n), prev = raw.get(n - 1);
            double target = fromHi ? lo : hi;
            // Drop the overshooting point if that leaves a better final step, then rescale to land on the anchor.
            if (n > 1 && Math.abs(prev - target) < 0.5 * Math.abs(last - prev)) {
                raw.remove(n);
                n--;
            }
            double start = raw.get(0), stop = raw.get(n);
            double[] seg = new double[n + 1];
            for (int k = 0; k <= n; k++) seg[k] = start + (raw.get(k) - start) * (target - start) / (stop - start);
            if (fromHi) {
                for (int k = n - 1; k >= 0; k--) out.add(seg[k]);
            } else {
                for (int k = 1; k <= n; k++) out.add(seg[k]);
            }
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static double spacing(Spec s, List<double[]> clusters, double x) {
        double L = s.bodyLength;
        boolean onBody = x >= 0 && x <= (s.plateLength > 0 ? s.plateLength : L);
        double ds = onBody ? s.bodyMaxSpacing * L : s.farMaxSpacing * L;
        for (double[] c : clusters) ds = Math.min(ds, c[1] + s.spacingGrowth * Math.abs(x - c[0]));
        if (!onBody) {
            double edge = x < 0 ? -x : x - (s.plateLength > 0 ? s.plateLength : L);
            ds = Math.min(ds, s.bodyMaxSpacing * L + s.spacingGrowth * edge);
        }
        return ds;
    }

    private void buildFaces() {
        // Count generously, then trim.
        int cap = (ni + 1) * nj + ni * (nj + 1);
        own = new int[cap];
        nei = new int[cap];
        type = new byte[cap];
        dirOwn = new byte[cap];
        sx = new double[cap];
        sr = new double[cap];
        px = new double[cap];
        pr = new double[cap];
        fx = new double[cap];
        fr = new double[cap];
        lam = new double[cap];
        dcoef = new double[cap];
        dn = new double[cap];
        nf = 0;
        // Vertical faces on vertex line i, between cells (i-1, j) and (i, j). Normal +x.
        for (int i = 0; i <= ni; i++) {
            for (int j = 0; j < nj; j++) {
                double r0 = rv[i][j], r1 = rv[i][j + 1];
                double len = r1 - r0;
                double rm = 0.5 * (r0 + r1);
                double w = axisym ? rm : 1;
                int west = i > 0 ? id(i - 1, j) : -1;
                int east = i < ni ? id(i, j) : -1;
                addFace(west, east, len * w, 0, len, 0, xv[i], rm, (byte) 0, i == 0 ? INLET : OUTLET);
            }
        }
        // Horizontal faces on vertex row j, between cells (i, j-1) and (i, j). Normal (-dr, dx).
        for (int i = 0; i < ni; i++) {
            for (int j = 0; j <= nj; j++) {
                double dx = xv[i + 1] - xv[i];
                double dr = rv[i + 1][j] - rv[i][j];
                double rm = 0.5 * (rv[i][j] + rv[i + 1][j]);
                double w = axisym ? rm : 1;
                int south = j > 0 ? id(i, j - 1) : -1;
                int north = j < nj ? id(i, j) : -1;
                double fxm = 0.5 * (xv[i] + xv[i + 1]);
                byte bt = j == 0 ? AXIS : TOP;
                if (j == 0 && spec.plateLength > 0 && fxm > 0 && fxm < spec.plateLength) bt = WALL;
                addFace(south, north, -dr * w, dx * w, -dr, dx, fxm, rm, (byte) 2, bt);
            }
        }
    }

    /** Adds a face between cell a (on the negative side) and cell b (positive side, along the normal). */
    private void addFace(int a, int b, double ax, double ar, double plx, double plr, double cx, double cr, byte dirA,
                         byte boundaryType) {
        boolean aFluid = a >= 0 && !solid[a];
        boolean bFluid = b >= 0 && !solid[b];
        if (!aFluid && !bFluid) return;
        int f = nf++;
        fx[f] = cx;
        fr[f] = cr;
        if (aFluid && bFluid) {
            own[f] = a;
            nei[f] = b;
            type[f] = INTERIOR;
            dirOwn[f] = dirA;
            sx[f] = ax;
            sr[f] = ar;
            px[f] = plx;
            pr[f] = plr;
            double dX = xc[b] - xc[a], dR = rc[b] - rc[a];
            double sd = ax * dX + ar * dR;
            double s2 = ax * ax + ar * ar;
            dcoef[f] = sd > 1e-30 ? s2 / sd : 0;
            double da = Math.hypot(cx - xc[a], cr - rc[a]);
            double db = Math.hypot(cx - xc[b], cr - rc[b]);
            lam[f] = db / Math.max(da + db, 1e-30);
            return;
        }
        // Boundary face, oriented out of the fluid cell.
        int p = aFluid ? a : b;
        double sgn = aFluid ? 1 : -1;
        own[f] = p;
        nei[f] = -1;
        dirOwn[f] = aFluid ? dirA : (byte) (dirA + 1);
        sx[f] = sgn * ax;
        sr[f] = sgn * ar;
        px[f] = sgn * plx;
        pr[f] = sgn * plr;
        boolean otherSolid = (aFluid ? b : a) >= 0;
        type[f] = otherSolid ? WALL : boundaryType;
        double plen = Math.hypot(plx, plr);
        double nx = plen > 0 ? px[f] / plen : 0, nr = plen > 0 ? pr[f] / plen : 0;
        dn[f] = Math.max(1e-12, Math.abs((cx - xc[p]) * nx + (cr - rc[p]) * nr));
        double s = Math.hypot(sx[f], sr[f]);
        dcoef[f] = s / dn[f];
        lam[f] = 1;
        if (type[f] == WALL && plen > 0) {
            // Planar face end points for the wall-distance field.
            double hx = -nr * plen * 0.5, hr = nx * plen * 0.5;
            wallSegments.add(new double[]{cx - hx, cr - hr, cx + hx, cr + hr});
        }
    }

    private void buildWallDistance() {
        wallDist = new double[nc];
        int ns = wallSegments.size();
        double[][] seg = wallSegments.toArray(new double[0][]);
        for (int c = 0; c < nc; c++) {
            if (solid[c]) continue;
            double best = 1e9;
            double x = xc[c], r = rc[c];
            for (int k = 0; k < ns; k++) {
                double[] s = seg[k];
                double ex = s[2] - s[0], er = s[3] - s[1];
                double l2 = ex * ex + er * er;
                double t = l2 > 0 ? ((x - s[0]) * ex + (r - s[1]) * er) / l2 : 0;
                t = Math.max(0, Math.min(1, t));
                double dx = x - (s[0] + t * ex), dr = r - (s[1] + t * er);
                double d = dx * dx + dr * dr;
                if (d < best) best = d;
            }
            wallDist[c] = Math.max(Math.sqrt(best), 1e-12);
        }
    }

    public int fluidCells() {
        int n = 0;
        for (boolean s : solid) if (!s) n++;
        return n;
    }
}
