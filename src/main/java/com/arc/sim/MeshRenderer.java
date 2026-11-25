package com.arc.sim;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Depth-buffered software renderer for the CAD preview.
 *
 * <p>Java2D's per-polygon fill with antialiasing is slow for tens of thousands of triangles, and painter's-order
 * sorting gets thin parts (fin edges, the fin-body joint) wrong, which shows up as jagged, sawtooth edges. This
 * renderer instead rasterises every triangle into a z-buffer, interpolates smooth vertex normals across each
 * triangle (Phong shading, so the faceting of curved surfaces disappears while creases sharper than
 * {@link #CREASE_DEG} stay sharp), and supersamples the image (2 x 2 when idle) for clean edges at any zoom.
 * Rows are split into bands rendered in parallel through {@link CpuLimit}.
 */
public final class MeshRenderer {

    /** Edges whose faces meet at more than this angle stay sharp; flatter ones are shaded smooth. */
    public static final double CREASE_DEG = 38;

    private final int n;
    private final float[] xyz;      // 9 per triangle
    private final float[] nrm;      // 9 per triangle: unit normal at each corner
    private final byte[] cls;

    public MeshRenderer(float[] xyz, byte[] cls) {
        this.xyz = xyz;
        this.cls = cls;
        this.n = cls.length;
        this.nrm = smoothNormals(xyz, n);
    }

    public int triangles() {
        return n;
    }

    /** View: roll about the rocket axis, tilt about the screen vertical, scale (px per unit), centre and pan. */
    public static final class View {
        public double roll, tilt, scale, cx, cy, xCentre;
    }

    /** Colour per triangle class (0xRRGGBB), background colour. */
    public int[] classColours = {0xC4CEDE, 0xD66040, 0x787C84};

    private static final float EDGE_EPS = 1e-5f;
    private int[] colourBuf;
    private float[] depthBuf;

    /**
     * Renders into {@code out} (TYPE_INT_RGB, the panel's size) with supersampling factor ss (1 while dragging,
     * 2 at rest).
     */
    public void render(BufferedImage out, View v, int background, int ss) {
        int W = out.getWidth(), H = out.getHeight();
        int w = W * ss, h = H * ss;
        int size = w * h;
        if (colourBuf == null || colourBuf.length < size) {
            colourBuf = new int[size];
            depthBuf = new float[size];
        }
        final int[] col = colourBuf;
        final float[] zb = depthBuf;
        Arrays.fill(col, 0, size, background);
        Arrays.fill(zb, 0, size, Float.NEGATIVE_INFINITY);

        // Transform every corner once: screen x, y (supersampled pixels), depth, and the view-space normal.
        double cr = Math.cos(v.roll), sr = Math.sin(v.roll), ct = Math.cos(v.tilt), st = Math.sin(v.tilt);
        double sc = v.scale * ss, ox = v.cx * ss, oy = v.cy * ss;
        final float[] sx = new float[n * 3], sy = new float[n * 3], sz = new float[n * 3];
        final float[] nx = new float[n * 3], ny = new float[n * 3], nz = new float[n * 3];
        final boolean[] keep = new boolean[n];
        CpuLimit.parallelFor(0, 64, part -> {
            int t0 = (int) ((long) n * part / 64), t1 = (int) ((long) n * (part + 1) / 64);
            for (int t = t0; t < t1; t++) {
                for (int c = 0; c < 3; c++) {
                    int o = t * 9 + c * 3, k = t * 3 + c;
                    double x = xyz[o] - v.xCentre, y = xyz[o + 1], z = xyz[o + 2];
                    double y1 = y * cr - z * sr, z1 = y * sr + z * cr;
                    double X = x * ct + z1 * st, Z = -x * st + z1 * ct;
                    sx[k] = (float) (ox + X * sc);
                    sy[k] = (float) (oy - y1 * sc);
                    sz[k] = (float) Z;
                    double a = nrm[o], b = nrm[o + 1], d = nrm[o + 2];
                    double b1 = b * cr - d * sr, d1 = b * sr + d * cr;
                    nx[k] = (float) (a * ct + d1 * st);
                    ny[k] = (float) b1;
                    nz[k] = (float) (-a * st + d1 * ct);
                }
                // Back-face cull on screen winding (screen y points down, so front faces wind clockwise here).
                int k = t * 3;
                double area = (sx[k + 1] - sx[k]) * (sy[k + 2] - sy[k]) - (sy[k + 1] - sy[k]) * (sx[k + 2] - sx[k]);
                keep[t] = area < 0;
            }
        });

        int bands = Math.max(1, Math.min(32, h / 24));
        final double lx = -0.35, ly = 0.55, lz = 0.76;
        double ll = Math.sqrt(lx * lx + ly * ly + lz * lz);
        final double Lx = lx / ll, Ly = ly / ll, Lz = lz / ll;
        // Blinn half vector with the viewer along +z.
        double hx = Lx, hy = Ly, hz = Lz + 1, hl = Math.sqrt(hx * hx + hy * hy + hz * hz);
        final double Hx = hx / hl, Hy = hy / hl, Hz = hz / hl;
        // Fill light from low on the other side, so faces turned away from the key light keep their form.
        double qx = 0.45, qy = -0.35, qz = 0.55, fl = Math.sqrt(qx * qx + qy * qy + qz * qz);
        final double Fx = qx / fl, Fy = qy / fl, Fz = qz / fl;
        final int[] base = classColours;
        CpuLimit.parallelFor(0, bands, band -> {
            int y0 = (int) ((long) h * band / bands), y1 = (int) ((long) h * (band + 1) / bands);
            for (int t = 0; t < n; t++) {
                if (!keep[t]) continue;
                int k = t * 3;
                float ax = sx[k], ay = sy[k], bx = sx[k + 1], by = sy[k + 1], cx = sx[k + 2], cy = sy[k + 2];
                float minY = Math.min(ay, Math.min(by, cy)), maxY = Math.max(ay, Math.max(by, cy));
                int ys = Math.max(y0, (int) Math.ceil(minY - 0.5f)), ye = Math.min(y1 - 1, (int) Math.floor(maxY - 0.5f));
                if (ys > ye) continue;
                float minX = Math.min(ax, Math.min(bx, cx)), maxX = Math.max(ax, Math.max(bx, cx));
                int xs = Math.max(0, (int) Math.ceil(minX - 0.5f)), xe = Math.min(w - 1, (int) Math.floor(maxX - 0.5f));
                if (xs > xe) continue;
                float area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
                if (area > -1e-12f) continue;
                float inv = 1f / area;
                float za = sz[k], zb1 = sz[k + 1], zc = sz[k + 2];
                int rgb = base[Math.min(base.length - 1, cls[t])];
                float br = (rgb >> 16) & 255, bg = (rgb >> 8) & 255, bb = rgb & 255;
                // Barycentric weights at the first pixel of each row, then constant increments along x.
                float d0 = (by - cy) * inv, d1 = (cy - ay) * inv, d2 = (ay - by) * inv;
                for (int py = ys; py <= ye; py++) {
                    float fy = py + 0.5f, fx = xs + 0.5f;
                    float w0 = ((bx - fx) * (cy - fy) - (by - fy) * (cx - fx)) * inv;
                    float w1 = ((cx - fx) * (ay - fy) - (cy - fy) * (ax - fx)) * inv;
                    float w2 = 1f - w0 - w1;
                    int row = py * w;
                    for (int px = xs; px <= xe; px++, w0 += d0, w1 += d1, w2 += d2) {
                        if (w0 < -EDGE_EPS || w1 < -EDGE_EPS || w2 < -EDGE_EPS) continue;
                        float z = w0 * za + w1 * zb1 + w2 * zc;
                        int idx = row + px;
                        if (z <= zb[idx]) continue;
                        zb[idx] = z;
                        float Nx = w0 * nx[k] + w1 * nx[k + 1] + w2 * nx[k + 2];
                        float Ny = w0 * ny[k] + w1 * ny[k + 1] + w2 * ny[k + 2];
                        float Nz = w0 * nz[k] + w1 * nz[k + 1] + w2 * nz[k + 2];
                        float nl = (float) Math.sqrt(Nx * Nx + Ny * Ny + Nz * Nz);
                        if (nl > 0) {
                            Nx /= nl;
                            Ny /= nl;
                            Nz /= nl;
                        }
                        if (Nz < 0) {           // grazing interpolated normal: face it to the viewer
                            Nx = -Nx;
                            Ny = -Ny;
                            Nz = -Nz;
                        }
                        double dif = Math.max(0, Nx * Lx + Ny * Ly + Nz * Lz);
                        double nh = Math.max(0, Nx * Hx + Ny * Hy + Nz * Hz);
                        double nh2 = nh * nh, nh4 = nh2 * nh2, nh8 = nh4 * nh4, nh16 = nh8 * nh8, spec = nh16 * nh16;
                        double fill = Math.max(0, Nx * Fx + Ny * Fy + Nz * Fz);
                        double s = 0.26 + 0.62 * dif + 0.22 * fill;
                        double sp = 0.22 * spec * 255;
                        int r = (int) Math.min(255, br * s + sp), g = (int) Math.min(255, bg * s + sp),
                                b = (int) Math.min(255, bb * s + sp);
                        col[idx] = (r << 16) | (g << 8) | b;
                    }
                }
            }
        });

        // Box-filter down to the output size.
        int[] dst = ((DataBufferInt) out.getRaster().getDataBuffer()).getData();
        if (ss == 1) {
            System.arraycopy(col, 0, dst, 0, W * H);
            return;
        }
        final int f = ss, ff = ss * ss;
        CpuLimit.parallelFor(0, Math.max(1, Math.min(32, H / 16)), part -> {
            int parts = Math.max(1, Math.min(32, H / 16));
            int r0 = (int) ((long) H * part / parts), r1 = (int) ((long) H * (part + 1) / parts);
            for (int y = r0; y < r1; y++) {
                for (int x = 0; x < W; x++) {
                    int r = 0, g = 0, b = 0;
                    for (int j = 0; j < f; j++) {
                        int row = (y * f + j) * w + x * f;
                        for (int i = 0; i < f; i++) {
                            int c = col[row + i];
                            r += (c >> 16) & 255;
                            g += (c >> 8) & 255;
                            b += c & 255;
                        }
                    }
                    dst[y * W + x] = ((r / ff) << 16) | ((g / ff) << 8) | (b / ff);
                }
            }
        });
    }

    // ---------------------------------------------------------------------------------------------- normals

    /**
     * Corner normals: corners at the same position (welded to 1 µm) share the area-weighted average of the face
     * normals that lie within the crease angle of their own face.
     */
    static float[] smoothNormals(float[] xyz, int n) {
        float[] fn = new float[n * 3];
        double[] fa = new double[n];
        for (int t = 0; t < n; t++) {
            int o = t * 9;
            double ux = xyz[o + 3] - xyz[o], uy = xyz[o + 4] - xyz[o + 1], uz = xyz[o + 5] - xyz[o + 2];
            double vx = xyz[o + 6] - xyz[o], vy = xyz[o + 7] - xyz[o + 1], vz = xyz[o + 8] - xyz[o + 2];
            double ax = uy * vz - uz * vy, ay = uz * vx - ux * vz, az = ux * vy - uy * vx;
            double l = Math.sqrt(ax * ax + ay * ay + az * az);
            fa[t] = l;
            if (l > 0) {
                fn[t * 3] = (float) (ax / l);
                fn[t * 3 + 1] = (float) (ay / l);
                fn[t * 3 + 2] = (float) (az / l);
            }
        }
        Map<Long, int[]> groups = new HashMap<>(n * 2);
        int[] next = new int[n * 3];
        Arrays.fill(next, -1);
        for (int k = 0; k < n * 3; k++) {
            long key = key(xyz[k * 3], xyz[k * 3 + 1], xyz[k * 3 + 2]);
            int[] head = groups.get(key);
            if (head == null) groups.put(key, new int[]{k});
            else {
                next[k] = head[0];
                head[0] = k;
            }
        }
        float[] out = new float[n * 9];
        double cosC = Math.cos(Math.toRadians(CREASE_DEG));
        int[] members = new int[64];
        for (int[] head : groups.values()) {
            int cnt = 0;
            for (int k = head[0]; k >= 0; k = next[k]) {
                if (cnt == members.length) members = Arrays.copyOf(members, cnt * 2);
                members[cnt++] = k;
            }
            for (int a = 0; a < cnt; a++) {
                int ka = members[a], ta = ka / 3;
                double sx = 0, sy = 0, sz = 0;
                for (int b = 0; b < cnt; b++) {
                    int tb = members[b] / 3;
                    double dot = fn[ta * 3] * fn[tb * 3] + fn[ta * 3 + 1] * fn[tb * 3 + 1] + fn[ta * 3 + 2] * fn[tb * 3 + 2];
                    if (dot < cosC) continue;
                    sx += fn[tb * 3] * fa[tb];
                    sy += fn[tb * 3 + 1] * fa[tb];
                    sz += fn[tb * 3 + 2] * fa[tb];
                }
                double l = Math.sqrt(sx * sx + sy * sy + sz * sz);
                if (l < 1e-30) {
                    sx = fn[ta * 3];
                    sy = fn[ta * 3 + 1];
                    sz = fn[ta * 3 + 2];
                    l = 1;
                }
                out[ka * 3] = (float) (sx / l);
                out[ka * 3 + 1] = (float) (sy / l);
                out[ka * 3 + 2] = (float) (sz / l);
            }
        }
        return out;
    }

    private static long key(float x, float y, float z) {
        long a = Math.round(x * 1000.0) + (1L << 20), b = Math.round(y * 1000.0) + (1L << 20),
                c = Math.round(z * 1000.0) + (1L << 20);
        return (a & 0x1FFFFF) << 42 | (b & 0x1FFFFF) << 21 | (c & 0x1FFFFF);
    }
}
