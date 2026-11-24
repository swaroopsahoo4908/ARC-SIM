package com.arc.sim.cfd;

import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.Locale;

/**
 * Cross-section of a 3D solution at one axial station, looking forward from behind the rocket: the body and fins
 * in section, the field coloured per pixel, and arrows for the in-plane (crossflow) velocity. The solved domain is
 * repeated by the rocket's symmetry to fill the full circle. Wheel zooms, double-click resets.
 */
public final class CrossSectionView extends JPanel {

    private Field3D f;
    private FlowField.Quantity quantity = FlowField.Quantity.SPEED;
    private int station = -1;
    private double viewR = -1;
    private boolean arrows = true;
    private String probe = "";
    private BufferedImage cache;
    private String cacheKey = "";

    public CrossSectionView() {
        setBackground(PlotPanel.BG);
        setPreferredSize(new Dimension(700, 500));
        MouseAdapter ma = new MouseAdapter() {
            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                if (viewR > 0) viewR *= Math.pow(1.15, e.getPreciseWheelRotation());
                repaint();
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    viewR = -1;
                    repaint();
                }
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                if (f == null || station < 0) return;
                int w = getWidth(), h = getHeight();
                double sc = scale(w, h);
                double y = (e.getX() - w / 2.0) / sc, z = (h / 2.0 - e.getY()) / sc;
                int c = locate(y, z);
                probe = c < 0 ? "" : String.format(Locale.ROOT, "y %.1f mm  z %.1f mm   |U| %.2f m/s   Cp %.3f   νₜ/ν %.1f",
                        y * 1000, z * 1000, f.value(FlowField.Quantity.SPEED, c) * f.uInf, f.value(FlowField.Quantity.CP, c),
                        f.value(FlowField.Quantity.NUT, c));
                repaint();
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
        addMouseWheelListener(ma);
    }

    public void setField(Field3D field) {
        f = field;
        viewR = -1;
        cacheKey = "";
        if (f != null && station < 0) setStationX(0.95 * f.meridian.spec.bodyLength);
        repaint();
    }

    public Field3D field() {
        return f;
    }

    public void setQuantity(FlowField.Quantity q) {
        quantity = q;
        repaint();
    }

    public void setArrows(boolean on) {
        arrows = on;
        repaint();
    }

    /** Moves the section to the cell column containing x (m from the nose tip). */
    public void setStationX(double x) {
        if (f == null) return;
        double[] xv = f.meridian.xv;
        int i = 0;
        while (i + 1 < f.ni && xv[i + 1] <= x) i++;
        station = i;
        repaint();
    }

    public double stationX() {
        if (f == null || station < 0) return Double.NaN;
        return 0.5 * (f.meridian.xv[station] + f.meridian.xv[station + 1]);
    }

    private double defaultRadius() {
        double r = 4 * maxBodyRadius();
        return r;
    }

    private double maxBodyRadius() {
        AxiMesh m = f.meridian;
        double r = 0;
        for (int i = 0; i <= m.ni; i++) r = Math.max(r, m.rv[i][m.jb]);
        return Math.min(r, 0.25 * m.spec.bodyLength);
    }

    private double scale(int w, int h) {
        if (viewR <= 0) viewR = defaultRadius();
        return Math.min(w - 90, h - 40) / (2 * viewR);
    }

    /** Domain cell for a point (y, z) of the section, or -1 outside the fluid. */
    private int locate(double y, double z) {
        int[] jk = locateJK(y, z);
        if (jk == null) return -1;
        int c = f.id(station, jk[0], jk[1]);
        return f.kind[c] == Mesh3D.FLUID ? c : -1;
    }

    /** {j, k, mirror} for a point, mapping its angle into the solved domain. */
    private int[] locateJK(double y, double z) {
        double r = Math.hypot(y, z);
        double psi = Math.atan2(z, y);
        double phi;
        boolean mirror;
        if (f.halfModel) {
            phi = Math.abs(psi);
            mirror = psi < 0;
        } else {
            double period = 2 * f.thetaMax;
            double a = psi % period;
            if (a < 0) a += period;
            mirror = a > f.thetaMax;
            phi = mirror ? period - a : a;
        }
        AxiMesh m = f.meridian;
        int i = station;
        // j from the averaged vertex radii of this column
        int lo = 0, hi = m.nj;
        double top = 0.5 * (m.rv[i][m.nj] + m.rv[i + 1][m.nj]);
        if (r > top) return null;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            double rm = 0.5 * (m.rv[i][mid] + m.rv[i + 1][mid]);
            if (rm <= r) lo = mid; else hi = mid;
        }
        int j = lo;
        int kl = 0, kh = f.nk;
        while (kh - kl > 1) {
            int mid = (kl + kh) >>> 1;
            double t = 0.5 * (f.vertexTheta(i, j, mid) + f.vertexTheta(i + 1, j, mid));
            if (t <= phi) kl = mid; else kh = mid;
        }
        return new int[]{j, kl, mirror ? 1 : 0};
    }

    public BufferedImage render(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        double vr = viewR;
        viewR = -1;
        paintView(g, w, h);
        viewR = vr;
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
        if (f == null || station < 0) {
            g.setColor(PlotPanel.AXIS);
            String t = "Run the finite-volume solver in full 3D to see cross-sections with the fins.";
            g.drawString(t, (w - g.getFontMetrics().stringWidth(t)) / 2, h / 2);
            return;
        }
        double sc = scale(w, h);
        double lo, hi;
        boolean diverging = quantity == FlowField.Quantity.CP;
        switch (quantity) {
            case SPEED: lo = 0; hi = 1.15; break;
            case AXIAL: lo = -0.4; hi = 1.15; break;
            case CP: lo = -0.6; hi = 0.6; break;
            default: {
                lo = 0;
                hi = 1;
                for (int k = 0; k < f.nk; k++) {
                    for (int j = 0; j < f.nj; j++) {
                        int c = f.id(station, j, k);
                        if (f.kind[c] == Mesh3D.FLUID) hi = Math.max(hi, f.value(quantity, c));
                    }
                }
            }
        }
        String key = quantity + ":" + station + ":" + sc + ":" + w + ":" + h;
        if (cache == null || !key.equals(cacheKey)) {
            cache = rasterise(w, h, sc, lo, hi, diverging);
            cacheKey = key;
        }
        g.drawImage(cache, 0, 0, null);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        double cx = w / 2.0, cy = h / 2.0;
        if (arrows) drawArrows(g, w, h, sc, cx, cy);
        // Colour bar
        int bx0 = w - 30, by0 = 30, bh = Math.max(40, h - 70);
        for (int k = 0; k < bh; k++) {
            double t = 1 - (double) k / bh;
            g.setColor(diverging ? Colormap.diverging(t) : Colormap.turbo(t));
            g.drawLine(bx0, by0 + k, bx0 + 14, by0 + k);
        }
        g.setColor(PlotPanel.TEXT);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        for (double t : PlotPanel.ticks(lo, hi, 6)) {
            int ty = (int) (by0 + bh - (t - lo) / (hi - lo) * bh);
            g.drawLine(bx0 - 3, ty, bx0, ty);
            String lab = PlotPanel.fmt(t);
            g.drawString(lab, bx0 - 6 - g.getFontMetrics().stringWidth(lab), ty + 4);
        }
        g.setColor(new Color(0, 0, 0, 150));
        g.fillRect(0, 0, w - 70, 40);
        g.fillRect(0, h - 44, w - 70, 44);
        g.setColor(PlotPanel.TEXT);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        g.drawString(quantity.label + String.format(Locale.ROOT, "   at x = %.1f mm from the nose tip", stationX() * 1000), 12, 18);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        g.setColor(PlotPanel.AXIS);
        String crossflow = Math.abs(f.alpha) > 1e-9 ? String.format(Locale.ROOT, "Crossflow →  (angle of attack %.1f°)   ",
                Math.toDegrees(f.alpha)) : "Zero angle of attack   ";
        g.drawString(crossflow + "Looking forward from behind the rocket", 12, 34);
        g.drawString(probe.isEmpty() ? "Wheel: zoom   Double-click: reset   Arrows: in-plane velocity" : probe, 12, h - 10);
        double bar = niceLength(100 / sc);
        int barPx = (int) (bar * sc);
        g.setColor(PlotPanel.TEXT);
        g.drawLine(12, h - 30, 12 + barPx, h - 30);
        g.drawString(PlotPanel.fmt(bar * 1000) + " mm", 16 + barPx, h - 26);
    }

    private BufferedImage rasterise(int w, int h, double sc, double lo, double hi, boolean diverging) {
        BufferedImage img = new BufferedImage(Math.max(1, w), Math.max(1, h), BufferedImage.TYPE_INT_RGB);
        int[] rgb = new int[w * h];
        int bg = PlotPanel.BG.getRGB();
        int bodyRgb = new Color(0x2a, 0x2a, 0x33).getRGB(), finRgb = new Color(0x8a, 0x8e, 0x9c).getRGB();
        int[] lut = new int[512];
        for (int k = 0; k < lut.length; k++) {
            double t = k / (lut.length - 1.0);
            lut[k] = (diverging ? Colormap.diverging(t) : Colormap.turbo(t)).getRGB();
        }
        java.util.stream.IntStream.range(0, h).parallel().forEach(py -> {
            for (int px = 0; px < w; px++) {
                double y = (px - w / 2.0) / sc, z = (h / 2.0 - py) / sc;
                int idx = py * w + px;
                rgb[idx] = bg;
                int[] jk = locateJK(y, z);
                if (jk == null) continue;
                int c = f.id(station, jk[0], jk[1]);
                byte kd = f.kind[c];
                if (kd == Mesh3D.BODY_SOLID) {
                    rgb[idx] = bodyRgb;
                } else if (kd == Mesh3D.FIN_SOLID) {
                    rgb[idx] = finRgb;
                } else {
                    double t = (f.value(quantity, c) - lo) / (hi - lo);
                    rgb[idx] = lut[(int) Math.round(Math.max(0, Math.min(1, t)) * (lut.length - 1))];
                }
            }
        });
        img.setRGB(0, 0, w, h, rgb, 0, w);
        return img;
    }

    private void drawArrows(Graphics2D g, int w, int h, double sc, double cx, double cy) {
        double step = 22;
        double vmax = 0;
        // Arrow length scale from the largest in-plane speed on screen.
        for (double py = step / 2; py < h; py += step) {
            for (double px = step / 2; px < w - 60; px += step) {
                double[] uv = inPlane((px - cx) / sc, (cy - py) / sc);
                if (uv != null) vmax = Math.max(vmax, Math.hypot(uv[0], uv[1]));
            }
        }
        if (vmax < 1e-6) return;
        g.setColor(new Color(255, 255, 255, 190));
        g.setStroke(new BasicStroke(1f));
        for (double py = step / 2; py < h; py += step) {
            for (double px = step / 2; px < w - 60; px += step) {
                double[] uv = inPlane((px - cx) / sc, (cy - py) / sc);
                if (uv == null) continue;
                double len = Math.hypot(uv[0], uv[1]) / vmax * step * 0.9;
                if (len < 1.5) continue;
                double ang = Math.atan2(uv[1], uv[0]);
                double ex = px + len * Math.cos(ang), ey = py - len * Math.sin(ang);
                Path2D a = new Path2D.Double();
                a.moveTo(px, py);
                a.lineTo(ex, ey);
                double hl = Math.min(4, 0.4 * len);
                a.moveTo(ex, ey);
                a.lineTo(ex - hl * Math.cos(ang - 0.5), ey + hl * Math.sin(ang - 0.5));
                a.moveTo(ex, ey);
                a.lineTo(ex - hl * Math.cos(ang + 0.5), ey + hl * Math.sin(ang + 0.5));
                g.draw(a);
            }
        }
        AxiMesh m = f.meridian;
        if (m.solid[m.id(station, 0)]) {
            double rb = 0.5 * (m.rv[station][m.jb] + m.rv[station + 1][m.jb]);
            g.setColor(new Color(255, 255, 255, 120));
            g.draw(new Ellipse2D.Double(cx - rb * sc, cy - rb * sc, 2 * rb * sc, 2 * rb * sc));
        }
    }

    /** In-plane velocity (vy, vz) of the cell at (y, z), mapped through the symmetry copy that contains the point. */
    private double[] inPlane(double y, double z) {
        int[] jk = locateJK(y, z);
        if (jk == null) return null;
        int c = f.id(station, jk[0], jk[1]);
        if (f.kind[c] != Mesh3D.FLUID) return null;
        double vy = f.v[c], vz = f.w[c];
        double psi = Math.atan2(z, y);
        double th = 0.5 * (f.vertexTheta(station, jk[0], jk[1]) + f.vertexTheta(station, jk[0], jk[1] + 1));
        boolean mirror = jk[2] == 1;
        if (mirror) {
            vz = -vz;
            th = -th;
        }
        double period = f.halfModel ? 2 * Math.PI : 2 * f.thetaMax;
        double rot = Math.round((psi - th) / period) * period;
        double cr = Math.cos(rot), sr = Math.sin(rot);
        return new double[]{vy * cr - vz * sr, vy * sr + vz * cr};
    }

    private static double niceLength(double v) {
        double p = Math.pow(10, Math.floor(Math.log10(v)));
        for (double m : new double[]{1, 2, 5}) if (m * p >= v * 0.7) return m * p;
        return 10 * p;
    }
}
