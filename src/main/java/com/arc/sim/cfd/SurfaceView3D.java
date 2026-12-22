package com.arc.sim.cfd;

import com.arc.sim.CadModel;
import com.arc.sim.MeshRenderer;
import com.arc.sim.view.Scene3D;
import com.arc.sim.view.Shapes;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleUnaryOperator;

/**
 * The rocket coloured by surface pressure coefficient, with the air drawn round it: streamlines of the finite-volume
 * solution, turned about the axis into several planes and coloured by speed. Hover for the value under the pointer.
 */
public final class SurfaceView3D extends Scene3D {

    private MeshRenderer rocket, flow;
    private FlowField field;
    private double length = 1, radius = 0.05, cpHi = 0.6;
    private boolean streamlines = true;

    public SurfaceView3D() {
        title = "Surface pressure coefficient Cp";
        emptyText = "Run an analysis to colour the rocket by surface pressure.";
        startAngles(-28, 18);
    }

    /** Draw the streamlines (on by default) when there is a solution to take them from. */
    public void setStreamlines(boolean on) {
        streamlines = on;
        arrange();
    }

    /** The solved air round the body, or null; streamlines are traced from it. */
    public void setFlow(FlowField f) {
        field = f;
        flow = null;
        arrange();
    }

    /** Mesh in metres (see {@link Scene3D#rocketMetres}) and a Cp(x) sampler in metres. */
    public void setData(CadModel.Flat mesh, DoubleUnaryOperator cp, String source, double bodyLength) {
        // Colour scale symmetric about zero, set by the largest |Cp| behind the stagnation region (nose tip saturates).
        double m = 0.05;
        for (int k = 0; k <= 400; k++) m = Math.max(m, Math.abs(cp.applyAsDouble(bodyLength * (0.03 + 0.97 * k / 400.0))));
        cpHi = Math.min(1.0, Math.ceil(m * 1.15 * 20) / 20);
        rocket = new MeshRenderer(mesh.xyz, mesh.cls);
        rocket.classColours = new int[]{0xC4CEDE, 0xAAB0BE, 0x787C84};
        rocket.lut = DIVERGING;
        final byte[] cls = mesh.cls;
        final double hi = cpHi;
        rocket.paint = (x, y, z, t) -> cls[t] == CadModel.CLASS_AIRFRAME ? (float) ((cp.applyAsDouble(x) + hi) / (2 * hi)) : Float.NaN;
        probe = (x, y, z) -> {
            double rr = Math.hypot(y, z);
            return x < 0 || x > length * 1.001 || rr > radius * 1.02 ? null : String.format(Locale.ROOT, "%.0f mm from the nose: Cp %+.3f", x * 1000, cp.applyAsDouble(x));
        };
        ready(mesh.xyz, source, bodyLength, "   Fins shown neutral");
    }

    /**
     * Wall triangles of a 3D finite-volume run (metres, 9 floats per triangle, wound outward) with one Cp per
     * triangle. Fins are coloured too.
     */
    public void setTriangles(float[] xyz, float[] cp, String source, double bodyLength) {
        double m = 0.05;
        for (int i = 0; i < cp.length; i++) {
            double xm = (xyz[i * 9] + xyz[i * 9 + 3] + xyz[i * 9 + 6]) / 3;
            if (xm > 0.03 * bodyLength) m = Math.max(m, Math.abs(cp[i]));
        }
        cpHi = Math.min(1.0, Math.ceil(m * 1.05 * 20) / 20);
        rocket = new MeshRenderer(xyz, new byte[cp.length]);
        rocket.lut = DIVERGING;
        final double hi = cpHi;
        rocket.paint = (x, y, z, t) -> (float) ((cp[t] + hi) / (2 * hi));
        probe = null;
        ready(xyz, source, bodyLength, "");
    }

    private void ready(float[] xyz, String source, double bodyLength, String foot) {
        rocket.twoSided = true;
        length = bodyLength;
        double r = 0, big = 0;
        for (int k = 0; k < xyz.length; k += 3) {
            double q = Math.hypot(xyz[k + 1], xyz[k + 2]);
            big = Math.max(big, q);
            if (xyz[k] < 0.5 * bodyLength) r = Math.max(r, q);
        }
        radius = Math.max(r, 1e-3);
        fit(0.5 * bodyLength, 0.61 * bodyLength, big * 1.35);
        title = "Surface pressure coefficient Cp" + (source == null || source.isEmpty() ? "" : "  (" + source + ")");
        footer = "Drag: orbit   Right-drag: pan   Wheel: zoom   Double-click: reset" + foot;
        barLut = DIVERGING;
        barLo = -cpHi;
        barHi = cpHi;
        barLabel = "Cp";
        arrange();
    }

    private void arrange() {
        layers.clear();
        if (rocket != null) {
            layers.add(rocket);
            if (streamlines && field != null) {
                if (flow == null) flow = trace(field, length, radius);
                layers.add(flow);
                int i = footer.indexOf("   Streamlines");
                footer = (i < 0 ? footer : footer.substring(0, i)) + "   Streamlines (the body's own flow, without fins): blue slow, red fast";
            }
        }
        repaint();
    }

    /** Velocity at (x, r) between cell centres is not needed at this scale: the cell's own value, stepped finely. */
    static List<double[][]> meridianLines(FlowField f, double length, double radius, double[] startR) {
        List<double[][]> out = new ArrayList<>();
        double h = length / 400;
        for (double r0 : startR) {
            List<double[]> p = new ArrayList<>();
            double x = -0.12 * length, r = r0;
            for (int i = 0; i < 2400 && x < 1.22 * length; i++) {
                int c = f.locate(x, Math.max(r, 1e-6));
                if (c < 0) break;
                double u = f.u[c], v = f.v[c], s = Math.hypot(u, v);
                if (s < 0.02 * f.uInf) break;
                if (i % 5 == 0) p.add(new double[]{x, r, s / f.uInf});
                // Midpoint step.
                double xm = x + 0.5 * h * u / s, rm = r + 0.5 * h * v / s;
                int cm = f.locate(xm, Math.max(rm, 1e-6));
                if (cm >= 0) {
                    double um = f.u[cm], vm = f.v[cm], sm = Math.hypot(um, vm);
                    if (sm > 0.02 * f.uInf) {
                        u = um;
                        v = vm;
                        s = sm;
                    }
                }
                x += h * u / s;
                r = Math.max(1e-6, r + h * v / s);
            }
            if (p.size() > 3) out.add(p.toArray(new double[0][]));
        }
        return out;
    }

    private static MeshRenderer trace(FlowField f, double length, double radius) {
        Shapes sh = new Shapes();
        double[] start = {0.12 * radius, 0.4 * radius, 0.8 * radius, 1.25 * radius};
        List<double[][]> lines = meridianLines(f, length, radius, start);
        int planes = 8;
        double w = 0.0011 * length;
        for (int k = 0; k < planes; k++) {
            double a = 2 * Math.PI * (k + 0.5) / planes, c = Math.cos(a), s = Math.sin(a);
            for (double[][] l : lines) {
                double[][] p = new double[l.length][];
                float[] v = new float[l.length];
                for (int i = 0; i < l.length; i++) {
                    p[i] = new double[]{l[i][0], l[i][1] * c, l[i][1] * s};
                    v[i] = (float) Math.max(0, Math.min(0.999, l[i][2] / 1.25));
                }
                sh.tube(p, v, w, 0);
            }
        }
        return sh.layer(new int[]{0x9098A8}, TURBO);
    }
}
