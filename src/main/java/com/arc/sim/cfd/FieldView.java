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
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Colour map of a finite-volume solution in the meridian plane, mirrored about the axis so the rocket reads as a
 * full side view, with optional streamlines. Wheel zooms about the pointer, drag pans, double-click resets, and the
 * value under the pointer shows in the corner.
 */
public final class FieldView extends JPanel {

    private FlowField field;
    private FlowField lower;            // optional different field for the lower half (3D slices)
    private String upperLabel = "", lowerLabel = "";
    private float[] lowerVertexValues;
    private List<double[][]> lowerLines;
    private BodyProfile body;
    private FlowField.Quantity quantity = FlowField.Quantity.SPEED;
    private boolean streamlines = true, mesh = false, contours = true;
    private float[] vertexValues;
    private FlowField.Quantity vertexQuantity;
    private double cx, cy, scale = -1; // world centre and pixels per metre
    private int dragX, dragY;
    private String probe = "";
    private List<double[][]> lines;
    private BufferedImage cache;
    private String cacheKey = "";

    public FieldView() {
        setBackground(PlotPanel.BG);
        setPreferredSize(new Dimension(900, 420));
        MouseAdapter ma = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                dragX = e.getX();
                dragY = e.getY();
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                cx -= (e.getX() - dragX) / scale;
                cy += (e.getY() - dragY) / scale;
                dragX = e.getX();
                dragY = e.getY();
                repaint();
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                double f = Math.pow(1.15, -e.getPreciseWheelRotation());
                double wx = toWorldX(e.getX()), wy = toWorldY(e.getY());
                scale *= f;
                cx = wx - (e.getX() - getWidth() / 2.0) / scale;
                cy = wy + (e.getY() - getHeight() / 2.0) / scale;
                repaint();
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    scale = -1;
                    repaint();
                }
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                if (field == null) return;
                double wx = toWorldX(e.getX()), wy = toWorldY(e.getY());
                FlowField f = wy < 0 && lower != null ? lower : field;
                int c = f.locate(wx, Math.abs(wy));
                probe = c < 0 ? "" : String.format(Locale.ROOT, "x %.3f m  r %.4f m   |U| %.2f m/s   Cp %.3f   νₜ/ν %.1f",
                        wx, Math.abs(wy), f.speed(c), f.value(FlowField.Quantity.CP, c),
                        f.value(FlowField.Quantity.NUT, c));
                repaint();
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
        addMouseWheelListener(ma);
    }

    public void setField(FlowField f, BodyProfile b) {
        setFields(f, null, "", "", b);
    }

    /**
     * Upper half from one field and lower half from another (two meridian planes of a 3D run, for example the fin
     * plane above and the plane between fins below), each with a caption.
     */
    public void setFields(FlowField upper, FlowField lowerHalf, String upperCaption, String lowerCaption, BodyProfile b) {
        field = upper;
        lower = lowerHalf;
        upperLabel = upperCaption == null ? "" : upperCaption;
        lowerLabel = lowerCaption == null ? "" : lowerCaption;
        body = b;
        vertexValues = null;
        lowerVertexValues = null;
        lines = upper == null ? null : traceStreamlines(upper, b);
        lowerLines = lowerHalf == null ? null : traceStreamlines(lowerHalf, b);
        scale = -1;
        cacheKey = "";
        repaint();
    }

    public void setQuantity(FlowField.Quantity q) {
        quantity = q;
        repaint();
    }

    public void setStreamlines(boolean on) {
        streamlines = on;
        repaint();
    }

    public void setContours(boolean on) {
        contours = on;
        repaint();
    }

    /** Frames the view on part of the rocket: 0 whole rocket, 1 nose, 2 base and near wake. */
    public void zoomPreset(int which) {
        if (field == null) return;
        double L = body.length, R = body.maxRadius;
        int w = Math.max(getWidth(), 200), h = Math.max(getHeight(), 200);
        switch (which) {
            case 1: cx = 0.06 * L; cy = 0; scale = Math.min(w / (0.2 * L), h / (5 * R)); break;
            case 2: cx = L + 0.08 * L; cy = 0; scale = Math.min(w / (0.35 * L), h / (5 * R)); break;
            default: scale = -1;
        }
        repaint();
    }

    public void setMeshVisible(boolean on) {
        mesh = on;
        repaint();
    }

    public FlowField field() {
        return field;
    }

    private double toWorldX(int px) {
        return cx + (px - getWidth() / 2.0) / scale;
    }

    private double toWorldY(int py) {
        return cy - (py - getHeight() / 2.0) / scale;
    }

    public BufferedImage render(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        double sc = scale, ccx = cx, ccy = cy;
        scale = -1;
        paintField(g, w, h);
        scale = sc;
        cx = ccx;
        cy = ccy;
        g.dispose();
        return img;
    }

    @Override
    protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        paintField((Graphics2D) g0, getWidth(), getHeight());
    }

    private void paintField(Graphics2D g, int w, int h) {
        g.setColor(PlotPanel.BG);
        g.fillRect(0, 0, w, h);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        if (field == null) {
            g.setColor(PlotPanel.AXIS);
            String t = "Run the finite-volume solver to see the flow field.";
            g.drawString(t, (w - g.getFontMetrics().stringWidth(t)) / 2, h / 2);
            return;
        }
        AxiMesh m = field.mesh;
        double L = body.length;
        if (scale <= 0) {
            scale = Math.min((w - 120) / (1.6 * L), h / (10 * body.maxRadius));
            cx = 0.55 * L;
            cy = 0;
        }
        // Colour range
        double lo, hi;
        boolean diverging = quantity == FlowField.Quantity.CP;
        switch (quantity) {
            case SPEED: lo = 0; hi = 1.15; break;
            case AXIAL: lo = -0.4; hi = 1.15; break;
            case CP: lo = -0.6; hi = 0.6; break;
            default: {
                lo = 0;
                hi = 1;
                for (int c = 0; c < m.nc; c++) if (!field.solid[c]) hi = Math.max(hi, field.value(quantity, c));
                if (lower != null) for (int c = 0; c < m.nc; c++) if (!lower.solid[c]) hi = Math.max(hi, lower.value(quantity, c));
            }
        }
        String key = quantity + ":" + scale + ":" + cx + ":" + cy + ":" + w + ":" + h + ":" + mesh + ":" + contours;
        if (cache == null || !key.equals(cacheKey) || cache.getWidth() != w || cache.getHeight() != h) {
            cache = rasterise(w, h, lo, hi, diverging);
            cacheKey = key;
        }
        g.drawImage(cache, 0, 0, null);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        // Body outline
        Path2D outline = new Path2D.Double();
        double[] bx = body.xs(), br = body.rs();
        outline.moveTo(sxp(bx[0], w), syp(br[0], h));
        for (int k = 0; k < bx.length; k++) outline.lineTo(sxp(bx[k], w), syp(br[k], h));
        for (int k = bx.length - 1; k >= 0; k--) outline.lineTo(sxp(bx[k], w), syp(-br[k], h));
        outline.closePath();
        if (body.hollow) {
            // A canopy shell: its cells are drawn by the raster; trace only the outer surface, top and bottom.
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(1.2f));
            for (int side = -1; side <= 1; side += 2) {
                Path2D p = new Path2D.Double();
                p.moveTo(sxp(bx[0], w), syp(side * br[0], h));
                for (int k = 1; k < bx.length; k++) p.lineTo(sxp(bx[k], w), syp(side * br[k], h));
                g.draw(p);
            }
        } else {
            g.setColor(new Color(0x2a, 0x2a, 0x33));
            g.fill(outline);
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(1.2f));
            g.draw(outline);
        }
        if (streamlines && lines != null) {
            g.setColor(new Color(255, 255, 255, 150));
            g.setStroke(new BasicStroke(1f));
            for (double[][] ln : lines) {
                for (int side = lower != null ? 1 : -1; side <= 1; side += 2) {
                    Path2D p = new Path2D.Double();
                    p.moveTo(sxp(ln[0][0], w), syp(side * ln[0][1], h));
                    for (int k = 1; k < ln.length; k++) p.lineTo(sxp(ln[k][0], w), syp(side * ln[k][1], h));
                    g.draw(p);
                }
            }
            if (lowerLines != null) {
                for (double[][] ln : lowerLines) {
                    Path2D p = new Path2D.Double();
                    p.moveTo(sxp(ln[0][0], w), syp(-ln[0][1], h));
                    for (int k = 1; k < ln.length; k++) p.lineTo(sxp(ln[k][0], w), syp(-ln[k][1], h));
                    g.draw(p);
                }
            }
        }
        if (!upperLabel.isEmpty() || !lowerLabel.isEmpty()) {
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
            String[] labs = {"Top half: " + upperLabel, "Bottom half: " + lowerLabel};
            for (int k = 0; k < 2; k++) {
                int ty = 36 + 15 * k, tw = g.getFontMetrics().stringWidth(labs[k]);
                g.setColor(new Color(0, 0, 0, 140));
                g.fillRect(8, ty - 11, tw + 8, 14);
                g.setColor(PlotPanel.TEXT);
                g.drawString(labs[k], 12, ty);
            }
        }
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
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        g.drawString(quantity.label, 12, 18);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        g.setColor(PlotPanel.AXIS);
        g.drawString(probe.isEmpty() ? "Wheel: zoom   Drag: pan   Double-click: reset" : probe, 12, h - 10);
        // Scale bar
        double bar = niceLength(120 / scale);
        int barPx = (int) (bar * scale);
        g.setColor(PlotPanel.TEXT);
        g.drawLine(12, h - 30, 12 + barPx, h - 30);
        g.drawString(PlotPanel.fmt(bar) + " m", 16 + barPx, h - 26);
    }

    /**
     * Per-pixel rendering: each pixel is located in the mesh and coloured by bilinear interpolation of vertex values
     * (vertex = mean of the fluid cells around it), so the field reads smoothly instead of as cell blocks. Contour
     * lines are drawn where the value crosses one of about a dozen evenly spaced levels.
     */
    private BufferedImage rasterise(int w, int h, double lo, double hi, boolean diverging) {
        AxiMesh m = field.mesh;
        ensureVertexValues();
        BufferedImage img = new BufferedImage(Math.max(1, w), Math.max(1, h), BufferedImage.TYPE_INT_RGB);
        float[] val = new float[w * h];
        int[] rgb = new int[w * h];
        int bg = PlotPanel.BG.getRGB(), solidRgb = new Color(0x55, 0x58, 0x66).getRGB();
        int[] lut = new int[512];
        for (int k = 0; k < lut.length; k++) {
            double t = k / (lut.length - 1.0);
            lut[k] = (diverging ? Colormap.diverging(t) : Colormap.turbo(t)).getRGB();
        }
        int nv = m.nj + 1;
        float[] upperValues = vertexValues;
        if (lower != null && (lowerVertexValues == null || vertexQuantity != quantity)) lowerVertexValues = vertexValuesOf(lower);
        for (int py = 0; py < h; py++) {
            double wy = cy - (py - h / 2.0) / scale;
            double r = Math.abs(wy);
            FlowField field = wy < 0 && lower != null ? lower : this.field;
            float[] vertexValues = wy < 0 && lower != null ? lowerVertexValues : upperValues;
            for (int px = 0; px < w; px++) {
                double x = cx + (px - w / 2.0) / scale;
                int idx = py * w + px;
                val[idx] = Float.NaN;
                rgb[idx] = bg;
                if (x < m.xv[0] || x > m.xv[m.ni]) continue;
                int lo2 = 0, hi2 = m.ni;
                while (hi2 - lo2 > 1) {
                    int mid = (lo2 + hi2) >>> 1;
                    if (m.xv[mid] <= x) lo2 = mid; else hi2 = mid;
                }
                int i = lo2;
                double t = (x - m.xv[i]) / Math.max(m.xv[i + 1] - m.xv[i], 1e-30);
                double rTop = m.rv[i][m.nj] + t * (m.rv[i + 1][m.nj] - m.rv[i][m.nj]);
                if (r > rTop) continue;
                int jl = 0, jh = m.nj;
                while (jh - jl > 1) {
                    int mid = (jl + jh) >>> 1;
                    double rm = m.rv[i][mid] + t * (m.rv[i + 1][mid] - m.rv[i][mid]);
                    if (rm <= r) jl = mid; else jh = mid;
                }
                int j = jl;
                int c = m.id(i, j);
                if (field.solid[c]) {
                    rgb[idx] = solidRgb;
                    continue;
                }
                double r0 = m.rv[i][j] + t * (m.rv[i + 1][j] - m.rv[i][j]);
                double r1 = m.rv[i][j + 1] + t * (m.rv[i + 1][j + 1] - m.rv[i][j + 1]);
                double sv = r1 > r0 ? Math.max(0, Math.min(1, (r - r0) / (r1 - r0))) : 0;
                float v00 = vertexValues[i * nv + j], v10 = vertexValues[(i + 1) * nv + j];
                float v01 = vertexValues[i * nv + j + 1], v11 = vertexValues[(i + 1) * nv + j + 1];
                double cellV = field.value(quantity, c);
                double v = Float.isNaN(v00) || Float.isNaN(v10) || Float.isNaN(v01) || Float.isNaN(v11) ? cellV
                        : (1 - t) * (1 - sv) * v00 + t * (1 - sv) * v10 + t * sv * v11 + (1 - t) * sv * v01;
                val[idx] = (float) v;
                double tt = (v - lo) / (hi - lo);
                rgb[idx] = lut[(int) Math.round(Math.max(0, Math.min(1, tt)) * (lut.length - 1))];
                if (mesh) {
                    double dxPix = Math.min(t, 1 - t) * (m.xv[i + 1] - m.xv[i]) * scale;
                    double drPix = Math.min(r - r0, r1 - r) * scale;
                    if (dxPix < 0.6 || drPix < 0.6) rgb[idx] = blend(rgb[idx], 0x000000, 0.35);
                }
            }
        }
        if (contours) {
            double step = niceStep((hi - lo) / 12);
            for (int py = 0; py < h - 1; py++) {
                for (int px = 0; px < w - 1; px++) {
                    int idx = py * w + px;
                    float a = val[idx], b = val[idx + 1], c = val[idx + w];
                    if (Float.isNaN(a)) continue;
                    double la = Math.floor(a / step);
                    boolean edge = (!Float.isNaN(b) && Math.floor(b / step) != la) || (!Float.isNaN(c) && Math.floor(c / step) != la);
                    if (edge) rgb[idx] = blend(rgb[idx], 0x101018, 0.55);
                }
            }
        }
        img.setRGB(0, 0, w, h, rgb, 0, w);
        return img;
    }

    private void ensureVertexValues() {
        if (vertexValues != null && vertexQuantity == quantity) return;
        vertexValues = vertexValuesOf(field);
        lowerVertexValues = lower == null ? null : vertexValuesOf(lower);
        vertexQuantity = quantity;
    }

    private float[] vertexValuesOf(FlowField field) {
        return vertexValues(field, quantity);
    }

    /** Value of q at each mesh vertex: the mean of the fluid cells around it (NaN where all are solid). */
    static float[] vertexValues(FlowField field, FlowField.Quantity quantity) {
        AxiMesh m = field.mesh;
        int nv = m.nj + 1;
        float[] vertexValues = new float[(m.ni + 1) * nv];
        for (int i = 0; i <= m.ni; i++) {
            for (int j = 0; j <= m.nj; j++) {
                double sum = 0;
                int n = 0;
                for (int di = -1; di <= 0; di++) {
                    for (int dj = -1; dj <= 0; dj++) {
                        int ci = i + di, cj = j + dj;
                        if (ci < 0 || cj < 0 || ci >= m.ni || cj >= m.nj) continue;
                        int c = m.id(ci, cj);
                        if (field.solid[c]) continue;
                        sum += field.value(quantity, c);
                        n++;
                    }
                }
                vertexValues[i * nv + j] = n == 0 ? Float.NaN : (float) (sum / n);
            }
        }
        return vertexValues;
    }

    private static int blend(int a, int b, double t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }

    static double niceStep(double v) {
        double p = Math.pow(10, Math.floor(Math.log10(v)));
        for (double m : new double[]{1, 2, 2.5, 5}) if (m * p >= v) return m * p;
        return 10 * p;
    }

    private double sxp(double x, int w) {
        return w / 2.0 + (x - cx) * scale;
    }

    private double syp(double r, int h) {
        return h / 2.0 - (r - cy) * scale;
    }

    private static double niceLength(double v) {
        double p = Math.pow(10, Math.floor(Math.log10(v)));
        for (double m : new double[]{1, 2, 5}) if (m * p >= v * 0.7) return m * p;
        return 10 * p;
    }

    /** Streamlines seeded upstream at a spread of radii and inside the base recirculation, traced with RK2. */
    static List<double[][]> traceStreamlines(FlowField f, BodyProfile b) {
        List<double[][]> out = new ArrayList<>();
        double L = b.length, R = b.maxRadius;
        List<double[]> seeds = new ArrayList<>();
        for (double rr : new double[]{0.15, 0.4, 0.7, 1.0, 1.3, 1.7, 2.2, 3.0, 4.0, 5.5}) seeds.add(new double[]{-0.25 * L, rr * R});
        for (double rr : new double[]{0.2, 0.5, 0.8}) seeds.add(new double[]{L + 0.4 * R, rr * b.baseRadius});
        for (double[] sd : seeds) {
            List<double[]> pts = new ArrayList<>();
            double x = sd[0], r = sd[1];
            pts.add(new double[]{x, r});
            for (int step = 0; step < 4000; step++) {
                int c = f.locate(x, r);
                if (c < 0) break;
                double h = 0.5 * Math.sqrt(Math.abs(f.mesh.area[c])) + 2e-4 * L;
                double[] k1 = vel(f, c);
                double xm = x + 0.5 * h * k1[0], rm = Math.abs(r + 0.5 * h * k1[1]);
                int cm = f.locate(xm, rm);
                if (cm < 0) break;
                double[] k2 = vel(f, cm);
                x += h * k2[0];
                r = Math.abs(r + h * k2[1]);
                pts.add(new double[]{x, r});
                if (x > L + 2.5 * L) break;
            }
            if (pts.size() > 3) out.add(pts.toArray(new double[0][]));
        }
        return out;
    }

    private static double[] vel(FlowField f, int c) {
        double s = Math.hypot(f.u[c], f.v[c]);
        if (s < 1e-9) return new double[]{0, 0};
        return new double[]{f.u[c] / s, f.v[c] / s};
    }
}
