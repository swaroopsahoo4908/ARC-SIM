package com.arc.sim.fin;

/**
 * Body-fitted O-grid around a fin section, in metres with the hinge at the origin and the chord along +x (leading
 * edge at x = -hinge * chord). Index i runs counter-clockwise around the section (periodic), j outward from the wall
 * (j = 0) to a circular far field of radius {@code farRadius} chords centred on mid-chord.
 *
 * <p>Each grid line leaves the surface along the local normal (the bisector at a corner) and turns smoothly towards
 * its far-field point, so cells next to the wall are orthogonal and the outer field is a plain polar grid. The first
 * cell height is set by the caller (y+ target), and the radial spacing grows geometrically from it.
 */
public final class OMesh2D {

    public final int ni, nj, nc;
    public final double chord, hinge, farRadius;
    /** Vertices [i][j], i = 0..ni-1 (periodic), j = 0..nj. */
    public final double[][] vx, vy;
    /** Cells, index c = i * nj + j. */
    public final double[] area, cx, cy, wallDist;
    /** I faces (between cell i-1 and i at vertex line i), index i * nj + j; normal towards +i. */
    public final double[] isx, isy, ifx, ify, ilam, idc;
    /** J faces (between cell j-1 and j at vertex row j), index i * (nj + 1) + j; normal towards +j. */
    public final double[] jsx, jsy, jfx, jfy, jlam, jdc, jdn;
    /** Section outline in metres (hinge at the origin), counter-clockwise. */
    public final double[][] outline;

    public OMesh2D(FinSection section, double chord, int ni, int nj, double firstCell, double farRadius) {
        if (ni % 2 == 1) ni++;
        this.ni = ni;
        this.nj = nj;
        this.nc = ni * nj;
        this.chord = chord;
        this.hinge = section.hinge;
        this.farRadius = farRadius;
        double[][] o = section.outline(ni);
        outline = new double[ni][];
        for (int i = 0; i < ni; i++) outline[i] = new double[]{(o[i][0] - hinge) * chord, o[i][1] * chord};

        // Surface normals: the average of the two adjacent edge normals (outward for a counter-clockwise outline).
        double[][] nrm = new double[ni][2];
        for (int i = 0; i < ni; i++) {
            double[] a = outline[(i - 1 + ni) % ni], p = outline[i], b = outline[(i + 1) % ni];
            double e1x = p[0] - a[0], e1y = p[1] - a[1], e2x = b[0] - p[0], e2y = b[1] - p[1];
            double l1 = Math.hypot(e1x, e1y), l2 = Math.hypot(e2x, e2y);
            double nx = e1y / l1 + e2y / l2, ny = -e1x / l1 - e2x / l2;
            double ln = Math.hypot(nx, ny);
            nrm[i][0] = nx / ln;
            nrm[i][1] = ny / ln;
        }
        // Far-field points by arc length, trailing edge at angle 0.
        double[] s = new double[ni + 1];
        for (int i = 1; i <= ni; i++) {
            double[] a = outline[i - 1], b = outline[i % ni];
            s[i] = s[i - 1] + Math.hypot(b[0] - a[0], b[1] - a[1]);
        }
        double xm = (0.5 - hinge) * chord;
        double R = farRadius * chord;
        double lambda = 0.15 * chord;
        vx = new double[ni][nj + 1];
        vy = new double[ni][nj + 1];
        for (int i = 0; i < ni; i++) {
            double phi = 2 * Math.PI * s[i] / s[ni];
            double fx = xm + R * Math.cos(phi), fy = R * Math.sin(phi);
            double px = outline[i][0], py = outline[i][1];
            double D = Math.hypot(fx - px, fy - py);
            double ex = (fx - px) / D, ey = (fy - py) / D;
            double[] d = com.arc.sim.cfd.AxiMesh.graded(D, nj, firstCell, false);
            for (int j = 0; j <= nj; j++) {
                double w = Math.exp(-d[j] / lambda);
                double ux = w * nrm[i][0] + (1 - w) * ex, uy = w * nrm[i][1] + (1 - w) * ey;
                double ul = Math.hypot(ux, uy);
                vx[i][j] = px + d[j] * ux / ul;
                vy[i][j] = py + d[j] * uy / ul;
            }
            vx[i][nj] = fx;
            vy[i][nj] = fy;
        }
        smoothOuter();

        area = new double[nc];
        cx = new double[nc];
        cy = new double[nc];
        wallDist = new double[nc];
        isx = new double[nc];
        isy = new double[nc];
        ifx = new double[nc];
        ify = new double[nc];
        ilam = new double[nc];
        idc = new double[nc];
        int nJ = ni * (nj + 1);
        jsx = new double[nJ];
        jsy = new double[nJ];
        jfx = new double[nJ];
        jfy = new double[nJ];
        jlam = new double[nJ];
        jdc = new double[nJ];
        jdn = new double[nJ];
        geometry();
    }

    /** Laplace smoothing of the outer two thirds of the grid; the near-wall layers keep their normal lines. */
    private void smoothOuter() {
        int j0 = Math.max(2, nj / 3);
        for (int it = 0; it < 40; it++) {
            for (int i = 0; i < ni; i++) {
                int ip = (i + 1) % ni, im = (i - 1 + ni) % ni;
                for (int j = j0; j < nj; j++) {
                    double bx = 0.25 * (vx[ip][j] + vx[im][j] + vx[i][j + 1] + vx[i][j - 1]);
                    double by = 0.25 * (vy[ip][j] + vy[im][j] + vy[i][j + 1] + vy[i][j - 1]);
                    double f = Math.min(1, (double) (j - j0) / (nj - j0)) * 0.5;
                    vx[i][j] += f * (bx - vx[i][j]);
                    vy[i][j] += f * (by - vy[i][j]);
                }
            }
        }
    }

    public int id(int i, int j) {
        return i * nj + j;
    }

    public int fj(int i, int j) {
        return i * (nj + 1) + j;
    }

    private void geometry() {
        for (int i = 0; i < ni; i++) {
            int ip = (i + 1) % ni;
            for (int j = 0; j < nj; j++) {
                double[] px = {vx[i][j], vx[ip][j], vx[ip][j + 1], vx[i][j + 1]};
                double[] py = {vy[i][j], vy[ip][j], vy[ip][j + 1], vy[i][j + 1]};
                double a = 0, mx = 0, my = 0;
                for (int k = 0; k < 4; k++) {
                    int k1 = (k + 1) % 4;
                    double cr = px[k] * py[k1] - px[k1] * py[k];
                    a += cr;
                    mx += (px[k] + px[k1]) * cr;
                    my += (py[k] + py[k1]) * cr;
                }
                a *= 0.5;
                int c = id(i, j);
                // The vertex order (i, j), (i+1, j), (i+1, j+1), (i, j+1) runs clockwise, so a valid cell has a < 0.
                area[c] = -a;
                cx[c] = mx / (6 * a);
                cy[c] = my / (6 * a);
            }
        }
        // I faces: edge (i, j) -> (i, j + 1), normal rotated counter-clockwise points towards +i.
        for (int i = 0; i < ni; i++) {
            int im = (i - 1 + ni) % ni;
            for (int j = 0; j < nj; j++) {
                int f = id(i, j);
                double ex = vx[i][j + 1] - vx[i][j], ey = vy[i][j + 1] - vy[i][j];
                isx[f] = -ey;
                isy[f] = ex;
                ifx[f] = 0.5 * (vx[i][j + 1] + vx[i][j]);
                ify[f] = 0.5 * (vy[i][j + 1] + vy[i][j]);
                int lo = id(im, j), hi = id(i, j);
                setInterior(isx[f], isy[f], ifx[f], ify[f], lo, hi, ilam, idc, f);
            }
        }
        // J faces: edge (i, j) -> (i + 1, j), normal rotated clockwise points outward (+j).
        for (int i = 0; i < ni; i++) {
            int ip = (i + 1) % ni;
            for (int j = 0; j <= nj; j++) {
                int f = fj(i, j);
                double ex = vx[ip][j] - vx[i][j], ey = vy[ip][j] - vy[i][j];
                jsx[f] = ey;
                jsy[f] = -ex;
                jfx[f] = 0.5 * (vx[ip][j] + vx[i][j]);
                jfy[f] = 0.5 * (vy[ip][j] + vy[i][j]);
                if (j > 0 && j < nj) {
                    setInterior(jsx[f], jsy[f], jfx[f], jfy[f], id(i, j - 1), id(i, j), jlam, jdc, f);
                } else {
                    int c = j == 0 ? id(i, 0) : id(i, nj - 1);
                    double a = Math.hypot(jsx[f], jsy[f]);
                    double dn = Math.abs((jfx[f] - cx[c]) * jsx[f] + (jfy[f] - cy[c]) * jsy[f]) / a;
                    jdn[f] = Math.max(dn, 1e-15);
                    jdc[f] = a / jdn[f];
                    jlam[f] = 1;
                }
            }
        }
        // Wall distance: nearest point on the outline.
        for (int c = 0; c < nc; c++) {
            double best = Double.MAX_VALUE;
            for (int k = 0; k < ni; k++) {
                double[] a = outline[k], b = outline[(k + 1) % ni];
                double ex = b[0] - a[0], ey = b[1] - a[1];
                double l2 = ex * ex + ey * ey;
                double t = l2 > 0 ? Math.max(0, Math.min(1, ((cx[c] - a[0]) * ex + (cy[c] - a[1]) * ey) / l2)) : 0;
                double dx = cx[c] - a[0] - t * ex, dy = cy[c] - a[1] - t * ey;
                best = Math.min(best, dx * dx + dy * dy);
            }
            wallDist[c] = Math.max(Math.sqrt(best), 1e-15);
        }
    }

    private void setInterior(double sx, double sy, double fx, double fy, int lo, int hi, double[] lam, double[] dc, int f) {
        double dx = cx[hi] - cx[lo], dy = cy[hi] - cy[lo];
        double a2 = sx * sx + sy * sy, a = Math.sqrt(a2), d = Math.hypot(dx, dy);
        double sd = sx * dx + sy * dy;
        dc[f] = a2 / Math.max(sd, 0.2 * a * d);
        double da = Math.hypot(fx - cx[lo], fy - cy[lo]), db = Math.hypot(fx - cx[hi], fy - cy[hi]);
        lam[f] = db / Math.max(da + db, 1e-30);
    }

    /** Smallest cell area over the largest (negative means a folded cell). */
    public double minAreaRatio() {
        double mn = Double.MAX_VALUE, mx = 0;
        for (double a : area) {
            mn = Math.min(mn, a);
            mx = Math.max(mx, a);
        }
        return mn / mx;
    }

    /** Worst angle between a face normal and the line joining the cell centres, degrees. */
    public double maxNonOrthogonality() {
        double worst = 0;
        for (int i = 0; i < ni; i++) {
            int im = (i - 1 + ni) % ni;
            for (int j = 0; j < nj; j++) {
                int f = id(i, j), lo = id(im, j), hi = id(i, j);
                worst = Math.max(worst, angle(isx[f], isy[f], cx[hi] - cx[lo], cy[hi] - cy[lo]));
                if (j > 0) {
                    int g = fj(i, j);
                    worst = Math.max(worst, angle(jsx[g], jsy[g], cx[id(i, j)] - cx[id(i, j - 1)], cy[id(i, j)] - cy[id(i, j - 1)]));
                }
            }
        }
        return worst;
    }

    private static double angle(double ax, double ay, double bx, double by) {
        double c = (ax * bx + ay * by) / (Math.hypot(ax, ay) * Math.hypot(bx, by));
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, c))));
    }
}
