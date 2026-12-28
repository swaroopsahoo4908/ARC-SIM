package com.arc.sim.fin;

import com.arc.sim.Theme;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.util.Locale;

/**
 * The wind tunnel from the side, drawn to its own proportions: honeycomb and screens, 4:1 contraction, test section with
 * the fin on its floor panel, diffuser and fan, with the two load cells under the servo cradle. The inset looks down
 * the hinge at the section. Dashes move at the air's speed along the tunnel, slowed about 40 times.
 */
final class TunnelView extends JPanel {

    /** Stations along the tunnel, mm: inlet, contraction start and end, test section end, diffuser end, fan end. */
    private static final double[] X = {0, 190, 400, 575, 875, 975};
    private static final double SETTLING = 200, SECTION = 100, FAN = 152;
    private static final Color WALL = new Color(0x8f, 0xa3, 0xb8), AIR = new Color(0x4c, 0xb8, 0xff), FIN = Theme.ACCENT, DIM = Theme.CANVAS_AXIS;
    private static final double SLOW = 40;

    private WindTunnel.Section section = WindTunnel.Section.DOUBLE_WEDGE;
    private double height = 30, deg, v, q, foreG, aftG, xCp = Double.NaN, mN, mano;
    private String title = "";
    private boolean running;
    private double clock;
    private long last;
    private final double[] when = new double[401];   // s to reach each of 400 steps along the tunnel at 1 m/s in the test section
    private final Timer timer = new Timer(50, e -> tick());

    TunnelView() {
        setBackground(Theme.CANVAS);
        setPreferredSize(new Dimension(700, 300));
        setMinimumSize(new Dimension(300, 200));
        double dx = X[5] / 400;
        for (int i = 1; i <= 400; i++) {
            double h = heightAt((i - 0.5) * dx);
            when[i] = when[i - 1] + dx / 1000 * h * h / (SECTION * SECTION);
        }
    }

    void fin(WindTunnel.Section s, double heightMm) {
        section = s;
        height = heightMm;
        repaint();
    }

    void state(String title, double deg, double v, double q, double mano, double mN, double xCp, double foreG, double aftG) {
        this.title = title;
        this.deg = deg;
        this.v = v;
        this.q = q;
        this.mano = mano;
        this.mN = mN;
        this.xCp = xCp;
        this.foreG = foreG;
        this.aftG = aftG;
        repaint();
    }

    void run(boolean on) {
        if (on == running) return;
        running = on;
        last = System.nanoTime();
        if (on) timer.start();
        else timer.stop();
        repaint();
    }

    private void tick() {
        long now = System.nanoTime();
        // Behind another tab of the window there is nothing to draw; in browser mode the panel has no window.
        if (SwingUtilities.getWindowAncestor(this) != null && !isShowing()) {
            last = now;
            return;
        }
        clock += Math.min(0.5, (now - last) / 1e9) * v / SLOW;
        last = now;
        repaint();
    }

    @Override
    public void removeNotify() {
        super.removeNotify();
        timer.stop();
        running = false;
    }

    private static double heightAt(double x) {
        if (x < X[1]) return SETTLING;
        if (x < X[2]) {
            double t = (x - X[1]) / (X[2] - X[1]);
            return SETTLING + (SECTION - SETTLING) * t * t * t * (10 - 15 * t + 6 * t * t);
        }
        if (x < X[3]) return SECTION;
        if (x < X[4]) return SECTION + (FAN - SECTION) * (x - X[3]) / (X[4] - X[3]);
        return FAN;
    }

    private double xAfter(double t) {
        int lo = 0, hi = 400;
        while (hi - lo > 1) {
            int m = (lo + hi) / 2;
            if (when[m] <= t) lo = m;
            else hi = m;
        }
        return X[5] / 400 * (lo + (t - when[lo]) / (when[hi] - when[lo]));
    }

    @Override
    protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        int w = getWidth(), h = getHeight();
        Font small = getFont().deriveFont(11f);
        double inset = Math.min(230, w * 0.27), s = Math.min((w - inset - 40) / X[5], (h - 118) / SETTLING);
        s = Math.max(0.1, s);
        double x0 = 16, yc = Math.max(34 + SETTLING * s / 2, (h - 34) / 2.0);

        // Air first, walls over it.
        g.setColor(AIR);
        g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        double all = when[400];
        for (int r = 0; r < 9; r++) {
            double f = (r + 0.5) / 9 - 0.5;
            for (int k = 0; k < 14; k++) {
                double t = (clock + all * ((k + 0.37 * (r % 3)) / 14)) % all;
                double a = xAfter(t), b = Math.min(X[5], xAfter(Math.min(all, t + (running ? 0.012 : 0.004))));
                g.setColor(new Color(AIR.getRed(), AIR.getGreen(), AIR.getBlue(), running ? 170 : 70));
                line(g, x0 + a * s, yc + f * heightAt(a) * s, x0 + b * s, yc + f * heightAt(b) * s);
            }
        }
        Path2D top = new Path2D.Double(), bottom = new Path2D.Double();
        for (int i = 0; i <= 200; i++) {
            double x = X[5] * i / 200, y = heightAt(x) / 2 * s;
            if (i == 0) {
                top.moveTo(x0 + x * s, yc - y);
                bottom.moveTo(x0 + x * s, yc + y);
            } else {
                top.lineTo(x0 + x * s, yc - y);
                bottom.lineTo(x0 + x * s, yc + y);
            }
        }
        g.setColor(WALL);
        g.setStroke(new BasicStroke(3f));
        g.draw(top);
        g.draw(bottom);
        // Honeycomb and the 40 and 80 mesh screens.
        g.setStroke(new BasicStroke(1f));
        for (double y = -SETTLING / 2 + 8; y < SETTLING / 2; y += 8) line(g, x0 + 30 * s, yc + y * s, x0 + 65 * s, yc + y * s);
        g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, new float[]{2, 2}, 0));
        for (double x : new double[]{100, 135}) line(g, x0 + x * s, yc - SETTLING / 2 * s, x0 + x * s, yc + SETTLING / 2 * s);
        // Fan.
        g.setStroke(new BasicStroke(2f));
        double fx = x0 + 925 * s, blade = FAN / 2 * s * (running ? Math.abs(Math.cos(clock * 700)) : 1);
        line(g, fx, yc - blade, fx, yc + blade);
        g.draw(new java.awt.geom.Ellipse2D.Double(fx - 9 * s, yc - 9 * s, 18 * s, 18 * s));

        // The fin on the floor panel, seen from the side.
        double hx = x0 + 480 * s, floor = yc + SECTION / 2 * s, cos = Math.cos(Math.toRadians(deg));
        double le = -WindTunnel.HINGE * WindTunnel.ROOT_MM * cos * s, te = (1 - WindTunnel.HINGE) * WindTunnel.ROOT_MM * cos * s;
        Path2D fin = new Path2D.Double();
        fin.moveTo(hx + le, floor);
        fin.lineTo(hx + te, floor - height * s);
        fin.lineTo(hx + te, floor);
        fin.closePath();
        g.setColor(FIN);
        g.fill(fin);
        // Servo cradle on its two cells, 60 mm apart.
        g.setColor(WALL);
        double cy = floor + 22 * s, half = WindTunnel.CELL_PITCH_MM / 2 * s;
        g.setStroke(new BasicStroke(2f));
        line(g, hx, floor, hx, cy);
        line(g, hx - half - 6, cy, hx + half + 6, cy);
        g.setFont(small);
        FontMetrics fm = g.getFontMetrics();
        cell(g, fm, hx - half, cy, "Fore", foreG, true);
        cell(g, fm, hx + half, cy, "Aft", aftG, false);

        g.setColor(DIM);
        double under = yc + SETTLING / 2 * s + 16;
        label(g, fm, "Honeycomb, screens", x0 + 85 * s, under);
        label(g, fm, "Fan", fx, yc + FAN / 2 * s + 16);
        g.setColor(Theme.CANVAS_TEXT);
        g.setFont(getFont().deriveFont(Font.BOLD, 13f));
        g.drawString(title, 14, 20);

        // Readings along the bottom.
        g.setFont(small);
        g.setColor(Theme.CANVAS_TEXT);
        String air = v > 0 ? String.format(Locale.ROOT, "%.1f m/s   q %.1f Pa   manometer %.1f mm", v, q, mano) : "Fan off";
        g.drawString(air, 14, h - 28);
        g.drawString(String.format(Locale.ROOT, "Fin %+.1f deg   normal force %+.1f mN%s", deg, mN,
                Double.isNaN(xCp) ? "" : String.format(Locale.ROOT, "   centre of pressure %.1f mm behind the hinge", xCp)), 14, h - 12);

        inset(g, w - inset - 8, 30, inset, Math.min(h - 62, inset * 0.95), small);
        g.dispose();
    }

    private void cell(Graphics2D g, FontMetrics fm, double x, double y, String name, double grams, boolean left) {
        double len = Math.max(-26, Math.min(26, grams * 3));
        g.setColor(new Color(0x4a, 0x55, 0x62));
        g.fill(new java.awt.geom.Rectangle2D.Double(x - 4, y + 2, 8, 28));
        g.setColor(grams >= 0 ? new Color(0x7c, 0xdc, 0x8c) : new Color(0xff, 0xd1, 0x66));
        double b = Math.abs(len);
        g.fill(new java.awt.geom.Rectangle2D.Double(x - 4, y + 30 - b, 8, b));
        String t = String.format(Locale.ROOT, "%s %+.2f g", name, grams);
        g.setColor(Theme.CANVAS_TEXT);
        g.drawString(t, (float) (left ? x - 10 - fm.stringWidth(t) : x + 10), (float) (y + 24));
    }

    /** Down the hinge axis: the section at the root at its angle, with the normal force at its centre of pressure. */
    private void inset(Graphics2D g0, double x, double y, double w, double h, Font small) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setColor(Theme.CANVAS_GRID);
        g.setStroke(new BasicStroke(1f));
        g.draw(new java.awt.geom.Rectangle2D.Double(x, y, w, h));
        g.clip(new java.awt.geom.Rectangle2D.Double(x, y, w, h));
        double c = w * 0.66, cx = x + w * 0.5 - 0.05 * c, cy = y + h * 0.52;
        g.setColor(Theme.CANVAS_GRID);
        line(g, x, cy, x + w, cy);
        double[][] o = section.section().outline(160);
        Path2D p = new Path2D.Double();
        for (int i = 0; i < o.length; i++) {
            double px = (o[i][0] - WindTunnel.HINGE) * c, py = -o[i][1] * c;
            if (i == 0) p.moveTo(px, py);
            else p.lineTo(px, py);
        }
        p.closePath();
        AffineTransform at = AffineTransform.getTranslateInstance(cx, cy);
        at.rotate(Math.toRadians(deg));
        g.setColor(FIN);
        g.fill(at.createTransformedShape(p));
        g.setColor(Theme.CANVAS);
        g.fill(new java.awt.geom.Ellipse2D.Double(cx - 3, cy - 3, 6, 6));
        if (Math.abs(mN) > 0.3) {
            double r = (Double.isNaN(xCp) ? 0 : xCp) / WindTunnel.ROOT_MM * c, len = Math.signum(mN) * Math.min(h * 0.4, 8 + Math.abs(mN) * h * 0.0055);
            double[] a = {r, 0, r, -len, r - 5, -len + Math.signum(mN) * 8, r + 5, -len + Math.signum(mN) * 8}, b = new double[8];
            at.transform(a, 0, b, 0, 4);
            g.setColor(new Color(0x7c, 0xdc, 0x8c));
            g.setStroke(new BasicStroke(2f));
            line(g, b[0], b[1], b[2], b[3]);
            line(g, b[2], b[3], b[4], b[5]);
            line(g, b[2], b[3], b[6], b[7]);
        }
        g.setFont(small);
        g.setColor(DIM);
        g.drawString("Down the hinge: " + section.label, (float) x + 8, (float) y + 16);
        g.drawString("air →", (float) x + 8, (float) (cy - 6));
        g.dispose();
    }

    private static void label(Graphics2D g, FontMetrics fm, String t, double x, double y) {
        g.drawString(t, (float) (x - fm.stringWidth(t) / 2.0), (float) y);
    }

    private static void line(Graphics2D g, double a, double b, double c, double d) {
        g.draw(new java.awt.geom.Line2D.Double(a, b, c, d));
    }
}
