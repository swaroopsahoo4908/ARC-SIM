package com.arc.sim.cfd;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Watertight outer mould line for 3D CFD, as an ASCII STL in metres: a closed body of revolution (flat base disc)
 * plus one closed solid per fin with the real section (rounded leading edge, taper to a blunt trailing edge). Each
 * fin root sinks 2 mm into the body so the solids overlap; snappyHexMesh keeps only the region connected to
 * locationInMesh, so overlapping closed solids mesh as one outer surface.
 */
public final class OuterMouldLine {

    private OuterMouldLine() {
    }

    public static byte[] stl(BodyProfile body, FinSpec fins, int nAround, int nAlong) {
        StringBuilder sb = new StringBuilder("solid rocket\n");
        double L = body.length;
        double[] xs = new double[nAlong + 1];
        for (int k = 0; k <= nAlong; k++) xs[k] = L * 0.5 * (1 - Math.cos(Math.PI * k / nAlong));
        for (int k = 0; k < nAlong; k++) {
            double x0 = xs[k], x1 = xs[k + 1], r0 = body.radius(x0), r1 = body.radius(x1);
            for (int a = 0; a < nAround; a++) {
                double t0 = 2 * Math.PI * a / nAround, t1 = 2 * Math.PI * (a + 1) / nAround;
                double[] p00 = ring(x0, r0, t0), p01 = ring(x0, r0, t1), p10 = ring(x1, r1, t0), p11 = ring(x1, r1, t1);
                if (r0 > 1e-9) tri(sb, p00, p10, p01);
                tri(sb, p01, p10, p11);
            }
        }
        double rb = body.radius(L);
        if (rb > 1e-9) {
            double[] c = {L, 0, 0};
            for (int a = 0; a < nAround; a++) {
                double t0 = 2 * Math.PI * a / nAround, t1 = 2 * Math.PI * (a + 1) / nAround;
                tri(sb, c, ring(L, rb, t0), ring(L, rb, t1));
            }
        }
        if (fins != null && fins.count > 0 && fins.span > 0) {
            int nc = 40, ns = 12;
            for (int f = 0; f < fins.count; f++) {
                double phi = 2 * Math.PI * f / fins.count + Math.PI / 4;
                double[][][] up = new double[ns + 1][nc + 1][], lo = new double[ns + 1][nc + 1][];
                for (int j = 0; j <= ns; j++) {
                    double eta = (double) j / ns;
                    double c = fins.chordAt(eta);
                    double le = fins.rootLeadingEdgeX + fins.leadingEdgeAt(eta);
                    double rad = fins.bodyRadius - 0.002 + (fins.span + 0.002) * eta;
                    for (int i = 0; i <= nc; i++) {
                        double xc = 0.5 * (1 - Math.cos(Math.PI * i / nc));
                        double h = Math.max(fins.halfThickness(xc, c), i == nc ? 0.5 * fins.teThickness : 1e-5);
                        up[j][i] = fin(le + xc * c, rad, h, phi);
                        lo[j][i] = fin(le + xc * c, rad, -h, phi);
                    }
                }
                for (int j = 0; j < ns; j++) {
                    for (int i = 0; i < nc; i++) {
                        quad(sb, up[j][i], up[j][i + 1], up[j + 1][i + 1], up[j + 1][i]);
                        quad(sb, lo[j][i], lo[j + 1][i], lo[j + 1][i + 1], lo[j][i + 1]);
                    }
                    quad(sb, up[j][nc], lo[j][nc], lo[j + 1][nc], up[j + 1][nc]);   // blunt trailing edge
                    quad(sb, lo[j][0], up[j][0], up[j + 1][0], lo[j + 1][0]);       // leading edge (zero-height seam)
                }
                for (int i = 0; i < nc; i++) {                                        // tip and root caps
                    quad(sb, up[ns][i], up[ns][i + 1], lo[ns][i + 1], lo[ns][i]);
                    quad(sb, up[0][i], lo[0][i], lo[0][i + 1], up[0][i + 1]);
                }
            }
        }
        sb.append("endsolid rocket\n");
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static double[] ring(double x, double r, double t) {
        return new double[]{x, r * Math.cos(t), r * Math.sin(t)};
    }

    private static double[] fin(double x, double radial, double normal, double phi) {
        double c = Math.cos(phi), s = Math.sin(phi);
        return new double[]{x, radial * c - normal * s, radial * s + normal * c};
    }

    private static void quad(StringBuilder sb, double[] a, double[] b, double[] c, double[] d) {
        tri(sb, a, b, c);
        tri(sb, a, c, d);
    }

    private static void tri(StringBuilder sb, double[] a, double[] b, double[] c) {
        double ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2];
        double vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
        double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        double n = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (n < 1e-18) return;
        sb.append(String.format(Locale.ROOT, "facet normal %.6g %.6g %.6g\n outer loop\n", nx / n, ny / n, nz / n));
        for (double[] p : new double[][]{a, b, c}) sb.append(String.format(Locale.ROOT, "  vertex %.9g %.9g %.9g\n", p[0], p[1], p[2]));
        sb.append(" endloop\nendfacet\n");
    }
}
