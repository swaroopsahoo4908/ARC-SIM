package com.arc.sim.cfd;

import com.arc.sim.CadModel;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.function.DoubleUnaryOperator;

/**
 * Rotatable 3D view of the rocket with the body coloured by surface pressure coefficient. Software rendered
 * (painter's algorithm, flat shading, back faces culled). Drag rotates, wheel zooms, double-click resets.
 */
public final class SurfaceView3D extends JPanel {

    private float[] xyz;        // metres, x from the nose tip
    private byte[] cls;
    private DoubleUnaryOperator cpOfX;
    private float[] triCp;      // per-triangle Cp from a 3D solution (fins included), or null
    private String source = "";
    private double yaw = Math.toRadians(-28), pitch = Math.toRadians(18), zoom = 1;
    private int lastX, lastY;
    private double cpLo = -0.6, cpHi = 0.6;

    public SurfaceView3D() {
        setBackground(PlotPanel.BG);
        setPreferredSize(new Dimension(900, 420));
        MouseAdapter ma = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                lastX = e.getX();
                lastY = e.getY();
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                yaw += (e.getX() - lastX) * 0.01;
                pitch = Math.max(-1.5, Math.min(1.5, pitch + (e.getY() - lastY) * 0.01));
                lastX = e.getX();
                lastY = e.getY();
                repaint();
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                zoom *= Math.pow(1.12, -e.getPreciseWheelRotation());
                repaint();
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    yaw = Math.toRadians(-28);
                    pitch = Math.toRadians(18);
                    zoom = 1;
                    repaint();
                }
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
        addMouseWheelListener(ma);
    }

    /** Mesh in millimetres (as ARC-SIM meshes are) and a Cp(x) sampler in metres. */
    public void setData(CadModel.Flat mesh, DoubleUnaryOperator cp, String sourceLabel, double bodyLength) {
        // Colour scale symmetric about zero, set by the largest |Cp| behind the stagnation region (nose tip saturates).
        double m = 0.05;
        for (int k = 0; k <= 400; k++) {
            double x = bodyLength * (0.03 + 0.97 * k / 400.0);
            if (cp != null) m = Math.max(m, Math.abs(cp.applyAsDouble(x)));
        }
        m = Math.min(1.0, Math.ceil(m * 1.15 * 20) / 20);
        cpLo = -m;
        cpHi = m;
        setData(mesh, cp, sourceLabel);
    }

    /**
     * Wall triangles of a 3D finite-volume run (metres, 9 floats per triangle, wound outward) with one Cp per
     * triangle. Fins are coloured too.
     */
    public void setTriangles(float[] xyzMetres, float[] cp, String sourceLabel, double bodyLength) {
        xyz = xyzMetres;
        cls = new byte[cp.length];
        triCp = cp;
        cpOfX = x -> 0;
        double m = 0.05;
        for (int i = 0; i < cp.length; i++) {
            double xm = (xyz[i * 9] + xyz[i * 9 + 3] + xyz[i * 9 + 6]) / 3;
            if (xm > 0.03 * bodyLength) m = Math.max(m, Math.abs(cp[i]));
        }
        m = Math.min(1.0, Math.ceil(m * 1.05 * 20) / 20);
        cpLo = -m;
        cpHi = m;
        source = sourceLabel == null ? "" : sourceLabel;
        repaint();
    }

    public void setData(CadModel.Flat mesh, DoubleUnaryOperator cp, String sourceLabel) {
        triCp = null;
        if (mesh != null) {
            xyz = new float[mesh.xyz.length];
            for (int k = 0; k < xyz.length; k++) xyz[k] = mesh.xyz[k] / 1000f;
            cls = mesh.cls;
        }
        cpOfX = cp;
        source = sourceLabel == null ? "" : sourceLabel;
        repaint();
    }

    public BufferedImage render(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        paintView(g, w, h);
        g.dispose();
        return img;
    }

    @Override
    protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        paintView((Graphics2D) g0, getWidth(), getHeight());
    }

    private void paintView(Graphics2D g, int w, int h) {
        g.setColor(PlotPanel.BG);
        g.fillRect(0, 0, w, h);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        g.setColor(PlotPanel.TEXT);
        g.drawString("Surface pressure coefficient Cp" + (source.isEmpty() ? "" : "  (" + source + ")"), 12, 18);
        if (xyz == null || cpOfX == null) {
            g.setColor(PlotPanel.AXIS);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
            String t = "Run an analysis to colour the rocket by surface pressure.";
            g.drawString(t, (w - g.getFontMetrics().stringWidth(t)) / 2, h / 2);
            return;
        }
        int n = cls.length;
        double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxR = 0;
        for (int k = 0; k < n * 3; k++) {
            minX = Math.min(minX, xyz[k * 3]);
            maxX = Math.max(maxX, xyz[k * 3]);
            maxR = Math.max(maxR, Math.hypot(xyz[k * 3 + 1], xyz[k * 3 + 2]));
        }
        double xc = 0.5 * (minX + maxX);
        double scale = zoom * Math.min((w - 120) / (maxX - minX), (h - 60) / (6 * maxR));
        double cyw = Math.cos(yaw), syw = Math.sin(yaw), cp = Math.cos(pitch), sp = Math.sin(pitch);
        double[] px = new double[n * 3], py = new double[n * 3];
        long[] order = new long[n];
        float[] shade = new float[n];
        int vis = 0;
        double lx = -0.35, ly = 0.55, lz = 0.76;
        double ll = Math.sqrt(lx * lx + ly * ly + lz * lz);
        for (int i = 0; i < n; i++) {
            double[] sx = new double[3], sy = new double[3], sz = new double[3];
            for (int c = 0; c < 3; c++) {
                double x = xyz[i * 9 + c * 3] - xc, y = xyz[i * 9 + c * 3 + 1], z = xyz[i * 9 + c * 3 + 2];
                double x1 = x * cyw + z * syw, z1 = -x * syw + z * cyw;   // yaw about the vertical
                double y2 = y * cp - z1 * sp, z2 = y * sp + z1 * cp;       // pitch about the horizontal
                sx[c] = x1;
                sy[c] = y2;
                sz[c] = z2;
            }
            double ux = sx[1] - sx[0], uy = sy[1] - sy[0], uz = sz[1] - sz[0];
            double vx = sx[2] - sx[0], vy = sy[2] - sy[0], vz = sz[2] - sz[0];
            double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len < 1e-18) continue;
            boolean fin = triCp == null && cls[i] == CadModel.CLASS_FIN;
            if (nz <= 0 && !fin) continue;                       // fins are thin sheets: draw both sides
            double lam = Math.abs(nx * lx + ny * ly + nz * lz) / (len * ll);
            shade[i] = (float) (0.35 + 0.65 * lam);
            for (int c = 0; c < 3; c++) {
                px[i * 3 + c] = w / 2.0 + sx[c] * scale;
                py[i * 3 + c] = h / 2.0 - sy[c] * scale;
            }
            double depth = (sz[0] + sz[1] + sz[2]) / 3;
            order[vis++] = ((long) ((depth + 1000) * 1e6) << 22) | i;
        }
        Arrays.sort(order, 0, vis);
        int[] xs = new int[3], ys = new int[3];
        for (int k = 0; k < vis; k++) {
            int i = (int) (order[k] & ((1 << 22) - 1));
            Color base;
            if (triCp != null) {
                base = Colormap.diverging((triCp[i] - cpLo) / (cpHi - cpLo));
            } else if (cls[i] == CadModel.CLASS_AIRFRAME) {
                double xm = (xyz[i * 9] + xyz[i * 9 + 3] + xyz[i * 9 + 6]) / 3;
                base = Colormap.diverging((cpOfX.applyAsDouble(xm) - cpLo) / (cpHi - cpLo));
            } else if (cls[i] == CadModel.CLASS_FIN) {
                base = new Color(170, 176, 190);
            } else {
                base = new Color(120, 124, 132);
            }
            float sh = shade[i];
            g.setColor(new Color(Math.min(255, (int) (base.getRed() * sh)), Math.min(255, (int) (base.getGreen() * sh)),
                    Math.min(255, (int) (base.getBlue() * sh))));
            for (int c = 0; c < 3; c++) {
                xs[c] = (int) Math.round(px[i * 3 + c]);
                ys[c] = (int) Math.round(py[i * 3 + c]);
            }
            g.fillPolygon(xs, ys, 3);
            g.drawPolygon(xs, ys, 3);
        }
        int bx = w - 30, by = 30, bh = Math.max(40, h - 70);
        for (int k = 0; k < bh; k++) {
            g.setColor(Colormap.diverging(1 - (double) k / bh));
            g.drawLine(bx, by + k, bx + 14, by + k);
        }
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        g.setColor(PlotPanel.TEXT);
        for (double t : PlotPanel.ticks(cpLo, cpHi, 6)) {
            int ty = (int) (by + bh - (t - cpLo) / (cpHi - cpLo) * bh);
            String lab = PlotPanel.fmt(t);
            g.drawString(lab, bx - 6 - g.getFontMetrics().stringWidth(lab), ty + 4);
        }
        g.setColor(PlotPanel.AXIS);
        g.drawString("Drag: rotate   Wheel: zoom   Double-click: reset" + (triCp == null ? "   Fins shown neutral" : ""), 12, h - 10);
    }
}
