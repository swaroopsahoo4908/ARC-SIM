package com.arc.sim.cfd;

import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A small line / scatter / bar plot drawn with Java2D, themed to match the ARC-SIM window. */
public final class PlotPanel extends JPanel {

    public static final Color BG = com.arc.sim.Theme.CANVAS, GRID = com.arc.sim.Theme.CANVAS_GRID,
            AXIS = com.arc.sim.Theme.CANVAS_AXIS, TEXT = com.arc.sim.Theme.CANVAS_TEXT;
    public static final Color[] PALETTE = {new Color(0xff, 0x7a, 0x3d), new Color(0x4c, 0xb8, 0xff), new Color(0x7c, 0xdc, 0x8c),
            new Color(0xf4, 0xd0, 0x3f), new Color(0xd0, 0x7c, 0xff), new Color(0xff, 0x5c, 0x7a), new Color(0x9a, 0xe0, 0xe0)};

    public enum Kind { LINE, SCATTER, BAR }

    public static final class Series {
        public String name;
        public double[] x, y;
        public double[] colourValue;   // optional per-point value for colour-mapped scatter
        public Color colour;
        public Kind kind = Kind.LINE;
        public boolean dashed;
        public float width = 2f;
    }

    private final List<Series> series = new ArrayList<>();
    private String title = "", xLabel = "", yLabel = "", colourLabel;
    private boolean logY, invertY;
    private Double xMin, xMax, yMin, yMax;
    private String[] barLabels;
    private String emptyText = "No data yet.";
    private final List<double[]> markers = new ArrayList<>(); // x, y for highlighted points
    private double[] silhouetteX, silhouetteR;

    // Screen transform from the last on-screen paint, for hover read-outs.
    private int lLeft, lTop, lPw, lPh;
    private double lx0, lx1, ly0, ly1;
    private boolean painted;
    private int hoverX = -1, hoverY = -1;
    private String hoverText;
    private int hoverPx, hoverPy;

    public PlotPanel() {
        setBackground(BG);
        setPreferredSize(new Dimension(520, 320));
        java.awt.event.MouseAdapter ma = new java.awt.event.MouseAdapter() {
            @Override
            public void mouseMoved(java.awt.event.MouseEvent e) {
                hoverX = e.getX();
                hoverY = e.getY();
                updateHover();
                repaint();
            }

            @Override
            public void mouseExited(java.awt.event.MouseEvent e) {
                hoverText = null;
                repaint();
            }

            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                if (e.isPopupTrigger()) menu(e);
            }

            @Override
            public void mouseReleased(java.awt.event.MouseEvent e) {
                if (e.isPopupTrigger()) menu(e);
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
    }

    private void menu(java.awt.event.MouseEvent e) {
        javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
        javax.swing.JMenuItem png = new javax.swing.JMenuItem("Save Plot as PNG...");
        png.addActionListener(ev -> {
            javax.swing.JFileChooser fc = new javax.swing.JFileChooser();
            fc.setSelectedFile(new java.io.File(title.replaceAll("[^A-Za-z0-9]+", "_") + ".png"));
            if (fc.showSaveDialog(this) != javax.swing.JFileChooser.APPROVE_OPTION) return;
            try {
                javax.imageio.ImageIO.write(render(Math.max(800, getWidth() * 2), Math.max(500, getHeight() * 2)), "png", fc.getSelectedFile());
            } catch (java.io.IOException ex) {
                javax.swing.JOptionPane.showMessageDialog(this, "Could not save: " + ex.getMessage());
            }
        });
        javax.swing.JMenuItem csv = new javax.swing.JMenuItem("Copy Data as CSV");
        csv.addActionListener(ev -> {
            StringBuilder sb = new StringBuilder();
            for (Series sr : series) {
                if (sr.x == null) continue;
                sb.append("# ").append(sr.name == null ? "" : sr.name).append('\n').append(xLabel).append(',').append(yLabel).append('\n');
                for (int i = 0; i < sr.x.length; i++) sb.append(sr.x[i]).append(',').append(sr.y[i]).append('\n');
            }
            java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(sb.toString()), null);
        });
        m.add(png);
        m.add(csv);
        m.show(this, e.getX(), e.getY());
    }

    /** Nearest data point to the pointer (within 30 px) among line and scatter series. */
    private void updateHover() {
        hoverText = null;
        if (!painted || barLabels != null) return;
        double best = 30 * 30;
        for (Series sr : series) {
            if (sr.x == null || sr.kind == Kind.BAR) continue;
            for (int i = 0; i < sr.x.length; i++) {
                if (!Double.isFinite(sr.y[i]) || (logY && sr.y[i] <= 0)) continue;
                double px = lLeft + (sr.x[i] - lx0) / (lx1 - lx0) * lPw;
                double t = ((logY ? Math.log10(sr.y[i]) : sr.y[i]) - ly0) / (ly1 - ly0);
                if (invertY) t = 1 - t;
                double py = lTop + lPh - t * lPh;
                double d = (px - hoverX) * (px - hoverX) + (py - hoverY) * (py - hoverY);
                if (d < best) {
                    best = d;
                    hoverPx = (int) px;
                    hoverPy = (int) py;
                    String extra = sr.colourValue != null ? "   " + (colourLabel == null ? "" : colourLabel + " ") + fmt(sr.colourValue[i]) : "";
                    hoverText = (sr.name == null || sr.name.isEmpty() ? "" : sr.name + ":  ") + xLabel + " " + fmt(sr.x[i])
                            + ",  " + yLabel + " " + fmt(sr.y[i]) + extra;
                }
            }
        }
    }

    public PlotPanel title(String t) { title = t; return this; }
    public PlotPanel labels(String x, String y) { xLabel = x; yLabel = y; return this; }
    public PlotPanel logY(boolean b) { logY = b; return this; }
    public PlotPanel invertY(boolean b) { invertY = b; return this; }
    public PlotPanel xRange(Double a, Double b) { xMin = a; xMax = b; return this; }
    public PlotPanel yRange(Double a, Double b) { yMin = a; yMax = b; return this; }
    public PlotPanel bars(String[] labels) { barLabels = labels; return this; }
    public PlotPanel emptyText(String t) { emptyText = t; return this; }
    public PlotPanel colourLabel(String t) { colourLabel = t; return this; }

    /** Draws the body outline along the bottom of the plot for x-positioned data. */
    public PlotPanel silhouette(double[] xs, double[] rs) {
        silhouetteX = xs;
        silhouetteR = rs;
        return this;
    }

    public List<Series> series() {
        return series;
    }

    public void clear() {
        series.clear();
        markers.clear();
        repaint();
    }

    public Series add(String name, double[] x, double[] y, Kind kind) {
        Series s = new Series();
        s.name = name;
        s.x = x;
        s.y = y;
        s.kind = kind;
        s.colour = PALETTE[series.size() % PALETTE.length];
        series.add(s);
        repaint();
        return s;
    }

    public void marker(double x, double y) {
        markers.add(new double[]{x, y});
        repaint();
    }

    public BufferedImage render(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        paintPlot(g, w, h);
        g.dispose();
        return img;
    }

    @Override
    protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        paintPlot((Graphics2D) g0, getWidth(), getHeight());
    }

    private void paintPlot(Graphics2D g, int w, int h) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(BG);
        g.fillRect(0, 0, w, h);
        Font base = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
        g.setFont(base.deriveFont(Font.BOLD, 13f));
        g.setColor(TEXT);
        g.drawString(title, 12, 18);
        g.setFont(base);
        boolean hasData = false;
        for (Series s : series) if (s.x != null && s.x.length > 0) hasData = true;
        if (!hasData) {
            g.setColor(AXIS);
            FontMetrics fm = g.getFontMetrics();
            g.drawString(emptyText, (w - fm.stringWidth(emptyText)) / 2, h / 2);
            return;
        }
        int left = 64, right = colourLabel != null ? 70 : 16, top = 28, bottom = silhouetteX != null ? 76 : 44;
        int pw = Math.max(10, w - left - right), ph = Math.max(10, h - top - bottom);
        double x0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y0 = Double.MAX_VALUE, y1 = -Double.MAX_VALUE;
        double c0 = Double.MAX_VALUE, c1 = -Double.MAX_VALUE;
        for (Series s : series) {
            for (int i = 0; i < s.x.length; i++) {
                double yy = s.y[i];
                if (!Double.isFinite(yy) || !Double.isFinite(s.x[i]) || (logY && yy <= 0)) continue;
                x0 = Math.min(x0, s.x[i]);
                x1 = Math.max(x1, s.x[i]);
                y0 = Math.min(y0, yy);
                y1 = Math.max(y1, yy);
                if (s.colourValue != null && Double.isFinite(s.colourValue[i])) {
                    c0 = Math.min(c0, s.colourValue[i]);
                    c1 = Math.max(c1, s.colourValue[i]);
                }
            }
        }
        boolean bar = barLabels != null;
        if (bar) {
            x0 = -0.5;
            x1 = barLabels.length - 0.5;
            y0 = Math.min(0, y0);
        }
        if (xMin != null) x0 = xMin;
        if (xMax != null) x1 = xMax;
        if (yMin != null) y0 = yMin;
        if (yMax != null) y1 = yMax;
        if (x1 <= x0) x1 = x0 + 1;
        if (y1 <= y0) y1 = y0 + (y0 == 0 ? 1 : Math.abs(y0) * 0.1);
        boolean scatter = false;
        for (Series s : series) if (s.kind == Kind.SCATTER) scatter = true;
        if (scatter && xMin == null && xMax == null) {
            double pad = 0.04 * (x1 - x0);
            x0 -= pad;
            x1 += pad;
        }
        if (logY) {
            y0 = Math.log10(Math.max(y0, 1e-300));
            y1 = Math.log10(Math.max(y1, 1e-300));
            y0 = Math.floor(y0);
            y1 = Math.ceil(y1);
            if (y1 <= y0) y1 = y0 + 1;
        } else if (yMin == null && yMax == null) {
            double pad = 0.06 * (y1 - y0);
            y0 -= pad;
            y1 += pad;
            if (bar) y0 = Math.min(0, y0);
        }
        final double fx0 = x0, fx1 = x1, fy0 = y0, fy1 = y1;
        if (w == getWidth() && h == getHeight()) {
            lLeft = left;
            lTop = top;
            lPw = pw;
            lPh = ph;
            lx0 = x0;
            lx1 = x1;
            ly0 = y0;
            ly1 = y1;
            painted = true;
        }
        java.util.function.DoubleUnaryOperator sx = v -> left + (v - fx0) / (fx1 - fx0) * pw;
        java.util.function.DoubleUnaryOperator sy = v -> {
            double t = ((logY ? Math.log10(Math.max(v, 1e-300)) : v) - fy0) / (fy1 - fy0);
            if (invertY) t = 1 - t;
            return top + ph - t * ph;
        };
        // Grid and ticks
        g.setColor(GRID);
        for (double t : ticks(x0, x1, 6)) {
            if (bar) break;
            int px = (int) sx.applyAsDouble(t);
            g.drawLine(px, top, px, top + ph);
        }
        double[] yt = logY ? logTicks(y0, y1) : ticks(y0, y1, 6);
        for (double t : yt) {
            int py = (int) sy.applyAsDouble(logY ? Math.pow(10, t) : t);
            g.setColor(GRID);
            g.drawLine(left, py, left + pw, py);
            g.setColor(AXIS);
            String lab = logY ? "1e" + (int) t : fmt(t);
            g.drawString(lab, left - 6 - g.getFontMetrics().stringWidth(lab), py + 4);
        }
        g.setColor(AXIS);
        g.drawRect(left, top, pw, ph);
        if (bar) {
            for (int i = 0; i < barLabels.length; i++) {
                int px = (int) sx.applyAsDouble(i);
                String lab = barLabels[i];
                g.drawString(lab, px - g.getFontMetrics().stringWidth(lab) / 2, top + ph + 14);
            }
        } else {
            for (double t : ticks(x0, x1, 6)) {
                int px = (int) sx.applyAsDouble(t);
                String lab = fmt(t);
                g.drawString(lab, px - g.getFontMetrics().stringWidth(lab) / 2, top + ph + 14);
            }
        }
        g.drawString(xLabel, left + pw / 2 - g.getFontMetrics().stringWidth(xLabel) / 2, h - 6);
        Graphics2D gr = (Graphics2D) g.create();
        gr.rotate(-Math.PI / 2);
        gr.drawString(yLabel, -(top + ph / 2) - gr.getFontMetrics().stringWidth(yLabel) / 2, 14);
        gr.dispose();
        // Silhouette
        if (silhouetteX != null) {
            double rmax = 1e-9;
            for (double r : silhouetteR) rmax = Math.max(rmax, r);
            int baseY = top + ph + 34;
            Path2D path = new Path2D.Double();
            path.moveTo(sx.applyAsDouble(silhouetteX[0]), baseY);
            for (int i = 0; i < silhouetteX.length; i++) {
                path.lineTo(sx.applyAsDouble(silhouetteX[i]), baseY - silhouetteR[i] / rmax * 12);
            }
            path.lineTo(sx.applyAsDouble(silhouetteX[silhouetteX.length - 1]), baseY);
            for (int i = silhouetteX.length - 1; i >= 0; i--) {
                path.lineTo(sx.applyAsDouble(silhouetteX[i]), baseY + silhouetteR[i] / rmax * 12);
            }
            path.closePath();
            g.setColor(new Color(0x3c, 0x3c, 0x48));
            g.fill(path);
            g.setColor(AXIS);
            g.draw(path);
        }
        // Data
        Graphics2D gc = (Graphics2D) g.create();
        gc.clipRect(left, top, pw + 1, ph + 1);
        int barIndex = 0, nBarSeries = 0;
        for (Series s : series) if (s.kind == Kind.BAR) nBarSeries++;
        for (Series s : series) {
            gc.setColor(s.colour);
            if (s.kind == Kind.LINE) {
                gc.setStroke(s.dashed ? new BasicStroke(s.width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{6f, 5f}, 0f)
                        : new BasicStroke(s.width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                Path2D p = new Path2D.Double();
                boolean started = false;
                for (int i = 0; i < s.x.length; i++) {
                    if (!Double.isFinite(s.y[i]) || (logY && s.y[i] <= 0)) {
                        started = false;
                        continue;
                    }
                    double px = sx.applyAsDouble(s.x[i]), py = sy.applyAsDouble(s.y[i]);
                    if (!started) p.moveTo(px, py); else p.lineTo(px, py);
                    started = true;
                }
                gc.draw(p);
            } else if (s.kind == Kind.SCATTER) {
                for (int i = 0; i < s.x.length; i++) {
                    if (!Double.isFinite(s.y[i])) continue;
                    if (s.colourValue != null && c1 > c0) gc.setColor(Colormap.turbo((s.colourValue[i] - c0) / (c1 - c0)));
                    int px = (int) sx.applyAsDouble(s.x[i]), py = (int) sy.applyAsDouble(s.y[i]);
                    gc.fillOval(px - 3, py - 3, 7, 7);
                }
            } else {
                double bw = 0.8 / Math.max(1, nBarSeries);
                for (int i = 0; i < s.y.length; i++) {
                    double xc = i - 0.4 + bw * (barIndex + 0.5);
                    int px0 = (int) sx.applyAsDouble(xc - bw / 2), px1 = (int) sx.applyAsDouble(xc + bw / 2);
                    int py0 = (int) sy.applyAsDouble(0), py1 = (int) sy.applyAsDouble(s.y[i]);
                    gc.fillRect(px0, Math.min(py0, py1), Math.max(1, px1 - px0 - 1), Math.abs(py1 - py0));
                    String lab = String.format(Locale.ROOT, "%.3f", s.y[i]);
                    gc.setColor(TEXT);
                    gc.setFont(gc.getFont().deriveFont(10f));
                    gc.drawString(lab, (px0 + px1) / 2 - gc.getFontMetrics().stringWidth(lab) / 2, Math.min(py0, py1) - 3);
                    gc.setColor(s.colour);
                }
                barIndex++;
            }
        }
        gc.setColor(Color.WHITE);
        gc.setStroke(new BasicStroke(2f));
        for (double[] mk : markers) {
            int px = (int) sx.applyAsDouble(mk[0]), py = (int) sy.applyAsDouble(mk[1]);
            gc.drawOval(px - 7, py - 7, 14, 14);
        }
        gc.dispose();
        // Legend
        int ly = top + 6;
        for (Series s : series) {
            if (s.name == null || s.name.isEmpty()) continue;
            int tw = g.getFontMetrics().stringWidth(s.name);
            int lx = left + pw - tw - 30;
            g.setColor(new Color(0x15, 0x15, 0x19, 200));
            g.fillRect(lx - 4, ly - 2, tw + 32, 15);
            g.setColor(s.colour);
            g.fillRect(lx, ly + 4, 18, 3);
            g.setColor(TEXT);
            g.drawString(s.name, lx + 24, ly + 10);
            ly += 16;
        }
        if (hoverText != null && w == getWidth() && h == getHeight()) {
            g.setColor(new Color(255, 255, 255, 120));
            g.drawLine(hoverPx, top, hoverPx, top + ph);
            g.drawLine(left, hoverPy, left + pw, hoverPy);
            g.setColor(Color.WHITE);
            g.drawOval(hoverPx - 4, hoverPy - 4, 8, 8);
            int tw = g.getFontMetrics().stringWidth(hoverText);
            int tx = Math.min(hoverPx + 10, left + pw - tw - 8), ty = Math.max(hoverPy - 10, top + 14);
            g.setColor(new Color(0x2c, 0x2c, 0x36, 235));
            g.fillRect(tx - 4, ty - 12, tw + 8, 16);
            g.setColor(TEXT);
            g.drawString(hoverText, tx, ty);
        }
        if (colourLabel != null && c1 > c0) {
            int bx = left + pw + 14, by = top, bh = ph;
            for (int k = 0; k < bh; k++) {
                g.setColor(Colormap.turbo(1 - (double) k / bh));
                g.drawLine(bx, by + k, bx + 12, by + k);
            }
            g.setColor(AXIS);
            g.drawString(fmt(c1), bx, by - 2);
            g.drawString(fmt(c0), bx, by + bh + 12);
            Graphics2D g3 = (Graphics2D) g.create();
            g3.rotate(Math.PI / 2);
            g3.drawString(colourLabel, by + bh / 2 - g3.getFontMetrics().stringWidth(colourLabel) / 2, -(bx + 26));
            g3.dispose();
        }
    }

    public static double[] ticks(double a, double b, int n) {
        double span = b - a;
        double step = Math.pow(10, Math.floor(Math.log10(span / n)));
        for (double m : new double[]{1, 2, 2.5, 5, 10}) {
            if (span / (step * m) <= n) {
                step *= m;
                break;
            }
        }
        List<Double> t = new ArrayList<>();
        for (double v = Math.ceil(a / step) * step; v <= b + 1e-9 * span; v += step) t.add(Math.abs(v) < 1e-12 * step ? 0 : v);
        return t.stream().mapToDouble(Double::doubleValue).toArray();
    }

    static double[] logTicks(double a, double b) {
        List<Double> t = new ArrayList<>();
        int stride = Math.max(1, (int) Math.ceil((b - a) / 8));
        for (double v = Math.ceil(a); v <= b; v += stride) t.add(v);
        return t.stream().mapToDouble(Double::doubleValue).toArray();
    }

    public static String fmt(double v) {
        double a = Math.abs(v);
        if (a == 0) return "0";
        if (a >= 1e4 || a < 1e-3) return String.format(Locale.ROOT, "%.1e", v);
        if (a >= 100) return String.format(Locale.ROOT, "%.0f", v);
        if (a >= 1) return String.format(Locale.ROOT, "%.2f", v).replaceAll("\\.?0+$", "");
        return String.format(Locale.ROOT, "%.3f", v).replaceAll("0+$", "");
    }
}
