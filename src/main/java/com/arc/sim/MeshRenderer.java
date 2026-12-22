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

    /**
     * View: roll about the rocket axis, tilt about the screen vertical, scale (px per unit), centre and pan. With
     * {@link #rot} set (3 x 3, row-major, model to view: x right, y up, z to the viewer) it is used instead of the angles.
     */
    public static final class View {
        public double roll, tilt, scale, cx, cy, xCentre;
        public double[] rot;

        double[] matrix() {
            if (rot != null) return rot;
            double cr = Math.cos(roll), sr = Math.sin(roll), ct = Math.cos(tilt), st = Math.sin(tilt);
            return new double[]{ct, st * sr, st * cr, 0, cr, -sr, -st, ct * sr, ct * cr};
        }

        /** Screen x, y (output pixels) and depth of a model point. */
        public double[] project(double x, double y, double z) {
            double[] m = matrix();
            x -= xCentre;
            return new double[]{cx + (m[0] * x + m[1] * y + m[2] * z) * scale, cy - (m[3] * x + m[4] * y + m[5] * z) * scale,
                    m[6] * x + m[7] * y + m[8] * z};
        }

        /** The model point at a screen position and depth. */
        public double[] unproject(double px, double py, double depth) {
            double[] m = matrix();
            double a = (px - cx) / scale, b = (cy - py) / scale;
            return new double[]{m[0] * a + m[3] * b + m[6] * depth + xCentre, m[1] * a + m[4] * b + m[7] * depth,
                    m[2] * a + m[5] * b + m[8] * depth};
        }
    }

    /**
     * A quantity painted on the surface, evaluated at every pixel from the point's own place on the undeformed model, so
     * a long flat triangle still shows how it varies. Returns 0 to 1 along {@link #lut}, or NaN for the class colour.
     */
    public interface Paint {
        float at(float x, float y, float z, int triangle);
    }

    /** What to paint, its colours (0 to 1 over the array), and whether both sides of a face show (thin sheets). */
    public Paint paint;
    public int[] lut;
    public boolean twoSided;
    /** Under 1 the layer is see-through: mixed over what is already there, leaving the depth alone. Add such layers last. */
    public float alpha = 1;
    /** Show the colours as they are, without light and shade (cutting planes). */
    public boolean unlit;
    /** Where the corners are drawn (same layout as the mesh) if not where they were built, for a bent or turned model. */
    public float[] moved;

    /** Depth and colour of the last picture, at {@link #ss} times the output size, shared by the layers drawn into it. */
    public static final class Buffers {
        int[] colour;
        float[] depth;
        int w, h, ss;

        /** Depth under an output pixel, NaN where nothing was drawn. */
        public double depthAt(int px, int py) {
            int x = px * ss, y = py * ss;
            if (depth == null || x < 0 || y < 0 || x >= w || y >= h) return Double.NaN;
            float d = depth[y * w + x];
            return d == Float.NEGATIVE_INFINITY ? Double.NaN : d;
        }
    }

    /** Colour per triangle class (0xRRGGBB), background colour. */
    public int[] classColours = {0xC4CEDE, 0xD66040, 0x787C84};

    private static final float EDGE_EPS = 1e-5f;
    private final Buffers own = new Buffers();

    /**
     * Renders into {@code out} (TYPE_INT_RGB, the panel's size) with supersampling factor ss (1 while dragging,
     * 2 at rest).
     */
    public void render(BufferedImage out, View v, int background, int ss) {
        render(out, v, background, ss, own, java.util.List.of(this));
    }

    /** Several meshes in one picture, sharing the depth buffer, so arrows and tubes go behind and in front of the rocket. */
    public static void render(BufferedImage out, View v, int background, int ss, Buffers buf, java.util.List<MeshRenderer> layers) {
        int W = out.getWidth(), H = out.getHeight();
        int w = W * ss, h = H * ss;
        int size = w * h;
        if (buf.colour == null || buf.colour.length < size) {
            buf.colour = new int[size];
            buf.depth = new float[size];
        }
        buf.w = w;
        buf.h = h;
        buf.ss = ss;
        Arrays.fill(buf.colour, 0, size, background);
        Arrays.fill(buf.depth, 0, size, Float.NEGATIVE_INFINITY);
        for (MeshRenderer m : layers) m.raster(buf.colour, buf.depth, w, h, v, ss);
        resolve(out, buf.colour, w, ss);
    }

    private void raster(final int[] col, final float[] zb, final int w, final int h, View v, int ss) {
        // Transform every corner once: screen x, y (supersampled pixels), depth, and the view-space normal.
        final double[] M = v.matrix();
        double sc = v.scale * ss, ox = v.cx * ss, oy = v.cy * ss;
        final float[] sx = new float[n * 3], sy = new float[n * 3], sz = new float[n * 3];
        final float[] nx = new float[n * 3], ny = new float[n * 3], nz = new float[n * 3];
        final boolean[] keep = new boolean[n];
        final float[] pos = moved != null ? moved : xyz;
        final Paint pt = lut == null ? null : paint;
        final int[] table = lut;
        final boolean both = twoSided;
        final float al = alpha;
        final boolean plain = unlit;
        CpuLimit.parallelFor(0, 64, part -> {
            int t0 = (int) ((long) n * part / 64), t1 = (int) ((long) n * (part + 1) / 64);
            for (int t = t0; t < t1; t++) {
                for (int c = 0; c < 3; c++) {
                    int o = t * 9 + c * 3, k = t * 3 + c;
                    double x = pos[o] - v.xCentre, y = pos[o + 1], z = pos[o + 2];
                    sx[k] = (float) (ox + (M[0] * x + M[1] * y + M[2] * z) * sc);
                    sy[k] = (float) (oy - (M[3] * x + M[4] * y + M[5] * z) * sc);
                    sz[k] = (float) (M[6] * x + M[7] * y + M[8] * z);
                    double a = nrm[o], b = nrm[o + 1], d = nrm[o + 2];
                    nx[k] = (float) (M[0] * a + M[1] * b + M[2] * d);
                    ny[k] = (float) (M[3] * a + M[4] * b + M[5] * d);
                    nz[k] = (float) (M[6] * a + M[7] * b + M[8] * d);
                }
                // Back-face cull on screen winding (screen y points down, so front faces wind clockwise here).
                int k = t * 3;
                double area = (sx[k + 1] - sx[k]) * (sy[k + 2] - sy[k]) - (sy[k + 1] - sy[k]) * (sx[k + 2] - sx[k]);
                keep[t] = both ? area != 0 : area < 0;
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
                int k = t * 3, kb = k + 1, kc = k + 2;
                if (both && (sx[kb] - sx[k]) * (sy[kc] - sy[k]) - (sy[kb] - sy[k]) * (sx[kc] - sx[k]) > 0) {
                    kb = k + 2;     // seen from behind: walk it the other way round
                    kc = k + 1;
                }
                float ax = sx[k], ay = sy[k], bx = sx[kb], by = sy[kb], cx = sx[kc], cy = sy[kc];
                float minY = Math.min(ay, Math.min(by, cy)), maxY = Math.max(ay, Math.max(by, cy));
                int ys = Math.max(y0, (int) Math.ceil(minY - 0.5f)), ye = Math.min(y1 - 1, (int) Math.floor(maxY - 0.5f));
                if (ys > ye) continue;
                float minX = Math.min(ax, Math.min(bx, cx)), maxX = Math.max(ax, Math.max(bx, cx));
                int xs = Math.max(0, (int) Math.ceil(minX - 0.5f)), xe = Math.min(w - 1, (int) Math.floor(maxX - 0.5f));
                if (xs > xe) continue;
                float area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
                if (area > -1e-12f) continue;
                float inv = 1f / area;
                float za = sz[k], zb1 = sz[kb], zc = sz[kc];
                int oa = k * 3, ob = kb * 3, oc = kc * 3;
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
                        if (al >= 1) zb[idx] = z;
                        float Nx = w0 * nx[k] + w1 * nx[kb] + w2 * nx[kc];
                        float Ny = w0 * ny[k] + w1 * ny[kb] + w2 * ny[kc];
                        float Nz = w0 * nz[k] + w1 * nz[kb] + w2 * nz[kc];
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
                        if (plain) {
                            s = 1;
                            sp = 0;
                        }
                        float cr = br, cg = bg, cb = bb;
                        if (pt != null) {
                            float q = pt.at(w0 * xyz[oa] + w1 * xyz[ob] + w2 * xyz[oc], w0 * xyz[oa + 1] + w1 * xyz[ob + 1] + w2 * xyz[oc + 1],
                                    w0 * xyz[oa + 2] + w1 * xyz[ob + 2] + w2 * xyz[oc + 2], t);
                            if (q == q) {
                                int c = table[Math.max(0, Math.min(table.length - 1, (int) (q * table.length)))];
                                cr = (c >> 16) & 255;
                                cg = (c >> 8) & 255;
                                cb = c & 255;
                            }
                        }
                        int r = (int) Math.min(255, cr * s + sp), g = (int) Math.min(255, cg * s + sp),
                                b = (int) Math.min(255, cb * s + sp);
                        if (al < 1) {
                            int o = col[idx];
                            r = (int) (al * r + (1 - al) * ((o >> 16) & 255));
                            g = (int) (al * g + (1 - al) * ((o >> 8) & 255));
                            b = (int) (al * b + (1 - al) * (o & 255));
                        }
                        col[idx] = (r << 16) | (g << 8) | b;
                    }
                }
            }
        });

    }

    /** Box-filter down to the output size. */
    private static void resolve(BufferedImage out, int[] col, int w, int ss) {
        int W = out.getWidth(), H = out.getHeight();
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
