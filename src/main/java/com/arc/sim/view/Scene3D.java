package com.arc.sim.view;

import com.arc.sim.CadModel;
import com.arc.sim.MeshExporter;
import com.arc.sim.MeshRenderer;
import com.arc.sim.MeshSource;
import com.arc.sim.RocketGeometryExtractor;
import com.arc.sim.cfd.Colormap;
import com.arc.sim.cfd.PlotPanel;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleFunction;

/**
 * A 3D view drawn with the depth-buffered {@link MeshRenderer}: layers of triangles, a colour bar, labels pinned to
 * points, and a readout of the value under the pointer. Drag orbits, right-drag (or Shift-drag) pans, the wheel zooms at
 * the pointer, double-click resets. Model axes: x along the rocket from the nose, y up, z toward the viewer.
 */
public class Scene3D extends JPanel {

    /** The value and wording for the point under the pointer, or null. Coordinates are on the undeformed model. */
    public interface Probe {
        String at(double x, double y, double z);
    }

    public record Label(double x, double y, double z, String text, Color colour) {
    }

    protected final List<MeshRenderer> layers = new ArrayList<>();
    protected final List<Label> labels = new ArrayList<>();
    protected String title = "", emptyText = "", footer = "", barLabel = "";
    protected Probe probe;
    /** Colour bar: range and colours; no bar when null. */
    protected int[] barLut;
    protected double barLo, barHi;
    /** Half-extents of the scene the fit is made to, and its middle along x. */
    protected double fitX = 1, fitR = 0.1, midX;

    private double yaw, pitch, zoom = 1, panX, panY;
    private double yaw0 = Math.toRadians(-24), pitch0 = Math.toRadians(14);
    private int lastX, lastY, hoverX = -1, hoverY = -1;
    private boolean panning, interacting;
    private BufferedImage frame;
    private final MeshRenderer.Buffers buffers = new MeshRenderer.Buffers();
    private MeshRenderer.View shown;
    private double shownScale = 1;
    private final Timer settle = new Timer(170, e -> {
        interacting = false;
        repaint();
    });

    public Scene3D() {
        setBackground(PlotPanel.BG);
        setPreferredSize(new Dimension(900, 420));
        settle.setRepeats(false);
        yaw = yaw0;
        pitch = pitch0;
        MouseAdapter ma = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                lastX = e.getX();
                lastY = e.getY();
                panning = SwingUtilities.isRightMouseButton(e) || SwingUtilities.isMiddleMouseButton(e) || e.isShiftDown();
                interacting = true;
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                interacting = false;
                repaint();
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (panning) {
                    panX += e.getX() - lastX;
                    panY += e.getY() - lastY;
                } else {
                    yaw += (e.getX() - lastX) * 0.01;
                    pitch = Math.max(-1.55, Math.min(1.55, pitch + (e.getY() - lastY) * 0.01));
                }
                lastX = e.getX();
                lastY = e.getY();
                hoverX = -1;
                repaint();
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                if (probe == null) return;
                hoverX = e.getX();
                hoverY = e.getY();
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hoverX = -1;
                repaint();
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                double z1 = Math.max(0.3, Math.min(40, zoom * Math.pow(1.12, -e.getPreciseWheelRotation()))), f = z1 / zoom;
                double mx = e.getX() - getWidth() / 2.0, my = e.getY() - getHeight() / 2.0;
                panX = mx - (mx - panX) * f;
                panY = my - (my - panY) * f;
                zoom = z1;
                interacting = true;
                settle.restart();
                repaint();
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    resetView();
                    repaint();
                }
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
        addMouseWheelListener(ma);
    }

    public final void startAngles(double yawDeg, double pitchDeg) {
        yaw0 = Math.toRadians(yawDeg);
        pitch0 = Math.toRadians(pitchDeg);
        resetView();
    }

    public final void resetView() {
        yaw = yaw0;
        pitch = pitch0;
        zoom = 1;
        panX = panY = 0;
    }

    /** True while the pointer or an animation moves the picture: one sample per pixel instead of four. */
    public final void setMoving(boolean on) {
        interacting = on;
    }

    /** Fits the view to a box of half-length {@code halfX} about {@code mid} and radius {@code r}. */
    protected final void fit(double mid, double halfX, double r) {
        midX = mid;
        fitX = Math.max(1e-9, halfX);
        fitR = Math.max(1e-9, r);
    }

    public BufferedImage render(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        boolean was = interacting;
        interacting = false;
        paintScene(g, w, h);
        interacting = was;
        g.dispose();
        return img;
    }

    @Override
    protected void paintComponent(Graphics g0) {
        paintScene((Graphics2D) g0, getWidth(), getHeight());
    }

    private void paintScene(Graphics2D g, int w, int h) {
        if (w < 8 || h < 8) return;
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Font plain = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
        if (layers.isEmpty()) {
            g.setColor(PlotPanel.BG);
            g.fillRect(0, 0, w, h);
            g.setColor(PlotPanel.AXIS);
            g.setFont(plain);
            g.drawString(emptyText, (w - g.getFontMetrics().stringWidth(emptyText)) / 2, h / 2);
        } else {
            // Draw at the screen's own pixels (2 per point on a Retina display or a browser asking for them).
            double ds = Math.max(1, Math.min(3, g.getTransform().getScaleX()));
            int fw = (int) Math.round(w * ds), fh = (int) Math.round(h * ds);
            if (frame == null || frame.getWidth() != fw || frame.getHeight() != fh) frame = new BufferedImage(fw, fh, BufferedImage.TYPE_INT_RGB);
            MeshRenderer.View v = new MeshRenderer.View();
            double cy = Math.cos(yaw), sy = Math.sin(yaw), cp = Math.cos(pitch), sp = Math.sin(pitch);
            v.rot = new double[]{cy, 0, sy, sy * sp, cp, -cy * sp, -sy * cp, sp, cy * cp};
            v.xCentre = midX;
            v.scale = zoom * Math.min((w - 150) / (2 * fitX), (h - 76) / (2 * fitR));
            v.cx = (w - (barLut != null ? 60 : 0)) / 2.0 + panX;
            v.cy = h / 2.0 + 2 + panY;
            MeshRenderer.View dv = new MeshRenderer.View();
            dv.rot = v.rot;
            dv.xCentre = v.xCentre;
            dv.scale = v.scale * ds;
            dv.cx = v.cx * ds;
            dv.cy = v.cy * ds;
            int ss = interacting ? 1 : (long) fw * fh > 2_500_000L ? 1 : 2;
            MeshRenderer.render(frame, dv, PlotPanel.BG.getRGB() & 0xFFFFFF, ss, buffers, layers);
            shown = v;
            shownScale = ds;
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(frame, 0, 0, w, h, null);
            g.setFont(plain);
            FontMetrics fm = g.getFontMetrics();
            List<int[]> used = new ArrayList<>();
            for (Label l : labels) {
                double[] q = v.project(l.x, l.y, l.z);
                int tw = fm.stringWidth(l.text), tx = (int) q[0] + 9, ty = (int) q[1] - 7;
                for (int tries = 0; tries < 12; tries++) {
                    boolean hit = false;
                    for (int[] u : used) hit |= tx < u[0] + u[2] && tx + tw > u[0] && Math.abs(ty - u[1]) < 13;
                    if (!hit) break;
                    ty -= 13;
                }
                used.add(new int[]{tx, ty, tw});
                g.setColor(new Color(20, 21, 27, 170));
                g.fillRect(tx - 3, ty - 11, tw + 6, 14);
                g.setColor(l.colour);
                g.drawLine((int) q[0], (int) q[1], tx - 3, ty - 3);
                g.drawString(l.text, tx, ty);
            }
        }
        Color shade = new Color(PlotPanel.BG.getRed(), PlotPanel.BG.getGreen(), PlotPanel.BG.getBlue(), 190);
        g.setColor(shade);
        g.fillRect(0, 0, w, 24);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        g.setColor(PlotPanel.TEXT);
        g.drawString(title, 12, 17);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        g.setColor(shade);
        g.fillRect(0, h - 19, w, 19);
        g.setColor(PlotPanel.AXIS);
        g.drawString(footer.isEmpty() ? "Drag: orbit   Right-drag: pan   Wheel: zoom   Double-click: reset" : footer, 12, h - 6);
        if (!layers.isEmpty() && barLut != null) bar(g, w, h);
        if (!layers.isEmpty() && hoverX >= 0 && probe != null) readout(g, w, plain);
    }

    private void bar(Graphics2D g, int w, int h) {
        int bx = w - 30, by = 48, bh = Math.max(40, h - 92);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
        for (int k = 0; k < bh; k++) {
            g.setColor(new Color(barLut[Math.min(barLut.length - 1, (int) ((1 - (k + 0.5) / bh) * barLut.length))]));
            g.fillRect(bx, by + k, 15, 2);
        }
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        g.setColor(PlotPanel.TEXT);
        FontMetrics fm = g.getFontMetrics();
        for (double t : PlotPanel.ticks(barLo, barHi, 6)) {
            int ty = (int) (by + bh - (t - barLo) / (barHi - barLo) * bh);
            String lab = PlotPanel.fmt(t);
            g.drawLine(bx - 3, ty, bx, ty);
            g.drawString(lab, bx - 6 - fm.stringWidth(lab), ty + 4);
        }
        g.drawString(barLabel, w - 14 - fm.stringWidth(barLabel), by - 9);
    }

    private void readout(Graphics2D g, int w, Font f) {
        double d = buffers.depthAt((int) (hoverX * shownScale), (int) (hoverY * shownScale));
        if (Double.isNaN(d) || shown == null) return;
        double[] p = shown.unproject(hoverX, hoverY, d);
        String t = probe.at(p[0], p[1], p[2]);
        if (t == null) return;
        g.setFont(f);
        int tw = g.getFontMetrics().stringWidth(t), x = Math.max(4, Math.min(w - tw - 14, hoverX + 14)), y = Math.max(38, hoverY - 12);
        g.setColor(new Color(12, 13, 17, 220));
        g.fillRoundRect(x - 5, y - 13, tw + 10, 18, 6, 6);
        g.setColor(PlotPanel.TEXT);
        g.drawString(t, x, y);
    }

    // ----------------------------------------------------------------------------------------------- helpers

    public static int[] table(DoubleFunction<Color> map) {
        int[] t = new int[512];
        for (int i = 0; i < t.length; i++) t[i] = map.apply((i + 0.5) / t.length).getRGB() & 0xFFFFFF;
        return t;
    }

    public static final int[] TURBO = table(Colormap::turbo), DIVERGING = table(Colormap::diverging);

    /** The rocket in metres: the CAD model where it matches this file, the generated shape otherwise. */
    public static CadModel.Flat rocketMetres(RocketGeometryExtractor.Geometry geo) {
        CadModel.Flat f = null;
        try {
            CadModel m = MeshSource.useCad() ? CadModel.match(geo) : null;
            if (m != null) f = m.build(geo, false);
        } catch (Exception | LinkageError e) {
            f = null;
        }
        if (f == null) f = MeshExporter.generatedFlat(geo);
        float[] x = f.xyz.clone();
        for (int i = 0; i < x.length; i++) x[i] /= 1000f;       // both are in millimetres
        return new CadModel.Flat(x, f.cls);
    }

    /** Splits edges longer than {@code dx} along x at their middles (each edge the same way for both its faces). */
    public static CadModel.Flat split(CadModel.Flat f, double dx) {
        float[] out = new float[f.xyz.length * 2];
        byte[] cls = new byte[f.cls.length * 2];
        int n = 0;
        java.util.ArrayDeque<float[]> todo = new java.util.ArrayDeque<>();
        for (int t = 0; t < f.cls.length; t++) {
            todo.push(Arrays.copyOfRange(f.xyz, t * 9, t * 9 + 9));
            while (!todo.isEmpty()) {
                float[] a = todo.pop();
                int e = -1;
                float best = (float) dx;
                for (int k = 0; k < 3; k++) {
                    float d = Math.abs(a[k * 3] - a[(k + 1) % 3 * 3]);
                    if (d > best) {
                        best = d;
                        e = k;
                    }
                }
                if (e < 0) {
                    if (n == cls.length) {
                        out = Arrays.copyOf(out, out.length * 2);
                        cls = Arrays.copyOf(cls, n * 2);
                    }
                    System.arraycopy(a, 0, out, n * 9, 9);
                    cls[n++] = f.cls[t];
                    continue;
                }
                int i = e * 3, j = (e + 1) % 3 * 3, k = (e + 2) % 3 * 3;
                float mx = (a[i] + a[j]) / 2, my = (a[i + 1] + a[j + 1]) / 2, mz = (a[i + 2] + a[j + 2]) / 2;
                todo.push(new float[]{a[i], a[i + 1], a[i + 2], mx, my, mz, a[k], a[k + 1], a[k + 2]});
                todo.push(new float[]{mx, my, mz, a[j], a[j + 1], a[j + 2], a[k], a[k + 1], a[k + 2]});
            }
        }
        return new CadModel.Flat(Arrays.copyOf(out, n * 9), Arrays.copyOf(cls, n));
    }
}
