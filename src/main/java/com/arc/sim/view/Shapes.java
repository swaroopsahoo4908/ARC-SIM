package com.arc.sim.view;

import com.arc.sim.MeshRenderer;

import java.util.Arrays;

/** Small solids for 3D views (arrows, tubes, balls, rings), collected as triangles in model units. */
public final class Shapes {

    private float[] xyz = new float[9 * 256];
    private float[] val = new float[256];
    private byte[] cls = new byte[256];
    private int n;

    public int count() {
        return n;
    }

    private void tri(double[] a, double[] b, double[] c, int colour, float value) {
        if (n == cls.length) {
            xyz = Arrays.copyOf(xyz, xyz.length * 2);
            cls = Arrays.copyOf(cls, n * 2);
            val = Arrays.copyOf(val, n * 2);
        }
        int o = n * 9;
        for (int k = 0; k < 3; k++) {
            xyz[o + k] = (float) a[k];
            xyz[o + 3 + k] = (float) b[k];
            xyz[o + 6 + k] = (float) c[k];
        }
        cls[n] = (byte) colour;
        val[n++] = value;
    }

    private static double[] unit(double[] v) {
        double l = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        return l < 1e-30 ? new double[]{1, 0, 0} : new double[]{v[0] / l, v[1] / l, v[2] / l};
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    /** A cone frustum from a (radius ra) to b (radius rb), {@code seg} sides, open ended. */
    private void frustum(double[] a, double[] b, double ra, double rb, int seg, int colour, float value) {
        double[] d = unit(new double[]{b[0] - a[0], b[1] - a[1], b[2] - a[2]});
        double[] u = unit(cross(Math.abs(d[0]) < 0.9 ? new double[]{1, 0, 0} : new double[]{0, 1, 0}, d)), w = cross(d, u);
        for (int i = 0; i < seg; i++) {
            double t0 = 2 * Math.PI * i / seg, t1 = 2 * Math.PI * (i + 1) / seg;
            double[] p0 = at(a, u, w, ra, t0), p1 = at(a, u, w, ra, t1), q0 = at(b, u, w, rb, t0), q1 = at(b, u, w, rb, t1);
            if (ra > 0) tri(p0, p1, q1, colour, value);
            if (rb > 0) tri(p0, q1, q0, colour, value);
        }
    }

    private static double[] at(double[] c, double[] u, double[] w, double r, double t) {
        double a = r * Math.cos(t), b = r * Math.sin(t);
        return new double[]{c[0] + a * u[0] + b * w[0], c[1] + a * u[1] + b * w[1], c[2] + a * u[2] + b * w[2]};
    }

    /** Arrow from a to b, shaft radius r (thinner if the arrow is short); the head is 3 r in radius. */
    public void arrow(double[] a, double[] b, double r, int colour) {
        double[] v = {b[0] - a[0], b[1] - a[1], b[2] - a[2]};
        double l = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (l < 1e-9) return;
        r = Math.min(r, l / 9);
        double f = Math.max(0.6, 1 - 7 * r / l);
        double[] m = {a[0] + v[0] * f, a[1] + v[1] * f, a[2] + v[2] * f};
        frustum(a, m, r, r, 12, colour, Float.NaN);
        frustum(m, m = new double[]{m[0] + v[0] * 1e-6, m[1] + v[1] * 1e-6, m[2] + v[2] * 1e-6}, 3 * r, 3 * r, 12, colour, Float.NaN);
        frustum(m, b, 3 * r, 0, 12, colour, Float.NaN);
        disc(m, unit(new double[]{-v[0], -v[1], -v[2]}), 3 * r, 12, colour);
        disc(a, unit(new double[]{-v[0], -v[1], -v[2]}), r, 12, colour);
    }

    private void disc(double[] c, double[] normal, double r, int seg, int colour) {
        double[] u = unit(cross(Math.abs(normal[0]) < 0.9 ? new double[]{1, 0, 0} : new double[]{0, 1, 0}, normal)), w = cross(normal, u);
        for (int i = 0; i < seg; i++)
            tri(c, at(c, u, w, r, 2 * Math.PI * i / seg), at(c, u, w, r, 2 * Math.PI * (i + 1) / seg), colour, Float.NaN);
    }

    /** Tube through points, each stretch painted with its value (0 to 1) if given. */
    public void tube(double[][] p, float[] values, double r, int colour) {
        for (int i = 0; i + 1 < p.length; i++) frustum(p[i], p[i + 1], r, r, 6, colour, values == null ? Float.NaN : values[i]);
    }

    public void ball(double[] c, double r, int colour) {
        int a = 16, b = 8;
        for (int j = 0; j < b; j++) {
            double t0 = Math.PI * j / b, t1 = Math.PI * (j + 1) / b;
            for (int i = 0; i < a; i++) {
                double p0 = 2 * Math.PI * i / a, p1 = 2 * Math.PI * (i + 1) / a;
                double[] q00 = sph(c, r, t0, p0), q01 = sph(c, r, t0, p1), q10 = sph(c, r, t1, p0), q11 = sph(c, r, t1, p1);
                if (j > 0) tri(q00, q11, q01, colour, Float.NaN);
                if (j < b - 1) tri(q00, q10, q11, colour, Float.NaN);
            }
        }
    }

    private static double[] sph(double[] c, double r, double t, double p) {
        return new double[]{c[0] + r * Math.sin(t) * Math.cos(p), c[1] + r * Math.sin(t) * Math.sin(p), c[2] + r * Math.cos(t)};
    }

    /** A ring round the x axis at x, tube radius r on a circle of radius big, its centre moved up by y. */
    public void ring(double x, double y, double big, double r, int colour) {
        int seg = 40;
        double[][] p = new double[seg + 1][];
        for (int i = 0; i <= seg; i++) p[i] = new double[]{x, y + big * Math.cos(2 * Math.PI * i / seg), big * Math.sin(2 * Math.PI * i / seg)};
        tube(p, null, r, colour);
    }

    /** A flat quad (both sides), painted with a value. */
    public void quad(double[] a, double[] b, double[] c, double[] d, float value, int colour) {
        tri(a, b, c, colour, value);
        tri(a, c, d, colour, value);
    }

    /** The collected triangles as a layer; {@code lut} colours those with a value. */
    public MeshRenderer layer(int[] colours, int[] lut) {
        byte[] c = Arrays.copyOf(cls, n);
        float[] v = Arrays.copyOf(val, n);
        MeshRenderer m = new MeshRenderer(Arrays.copyOf(xyz, n * 9), c);
        m.classColours = colours;
        m.twoSided = true;
        if (lut != null) {
            m.lut = lut;
            m.paint = (x, y, z, t) -> v[t];
        }
        return m;
    }
}
