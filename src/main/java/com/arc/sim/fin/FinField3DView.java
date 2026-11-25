package com.arc.sim.fin;

import com.arc.sim.Theme;
import com.arc.sim.cfd.Colormap;

import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.util.Locale;
import java.util.function.DoubleFunction;

/**
 * Slices through a 3D fin solution ({@link FinStudy3D#snapshot}): the chordwise plane at mid-height (drawn in tunnel
 * axes, freestream left to right), the crossflow plane at 80% of the root chord (looking downstream, wall at the
 * bottom; streamwise vorticity shows the leading-edge and tip vortices), and the upper-surface pressure on the fin.
 */
final class FinField3DView extends JComponent {

    FinMesh3D mesh;
    float[] frame;
    /** 0 chordwise, 1 crossflow, 2 surface Cp. */
    int plane;
    /** 0 speed, 1 Cp, 2 vorticity. */
    int quantity;
    private double zoom = 1, panX, panY;
    private int dragX, dragY;
    private static final BasicStroke SEAM = new BasicStroke(1f);

    FinField3DView() {
        setPreferredSize(new Dimension(700, 500));
        addMouseWheelListener(e -> {
            zoom = Math.max(0.2, Math.min(100, zoom * Math.pow(1.15, -e.getPreciseWheelRotation())));
            repaint();
        });
        java.awt.event.MouseAdapter ma = new java.awt.event.MouseAdapter() {
            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                dragX = e.getX();
                dragY = e.getY();
            }

            @Override
            public void mouseDragged(java.awt.event.MouseEvent e) {
                panX += e.getX() - dragX;
                panY += e.getY() - dragY;
                dragX = e.getX();
                dragY = e.getY();
                repaint();
            }

            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) {
                    zoom = 1;
                    panX = panY = 0;
                    repaint();
                }
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0;
        g.setColor(Theme.CANVAS);
        g.fillRect(0, 0, getWidth(), getHeight());
        if (mesh == null || frame == null) {
            g.setColor(Theme.CANVAS_TEXT);
            g.drawString("Run a 3D static sweep or a 3D active motion.", 20, 30);
            return;
        }
        FinMesh3D m = mesh;
        int ni = m.ni, nj = m.nj, nk = m.nk;
        int nA = ni * nj, nB = nj * nk;
        double cr = m.fin.rootChord, H = m.fin.height;
        double delta = frame[1], cs = Math.cos(delta), sn = Math.sin(delta);
        DoubleFunction<Color> cmap;
        double lo, hi;
        String label;
        int off;
        double x0, x1, y0, y1;            // view window in plane coordinates
        if (plane == 0) {
            off = 4 + Math.min(quantity, 2) * nA;
            x0 = m.fin.xLe(0) - 0.25 * cr; x1 = m.fin.xTe() + 0.6 * cr;
            y0 = -0.4 * cr; y1 = 0.4 * cr;
        } else if (plane == 1) {
            off = 4 + 3 * nA + (quantity == 0 ? nB : 0);
            x0 = -0.75 * H; x1 = 0.75 * H; y0 = 0; y1 = 1.45 * H;
        } else {
            off = 4 + 3 * nA + 2 * nB;
            x0 = m.fin.xLe(0) - 0.08 * cr; x1 = m.fin.xTe() + 0.08 * cr; y0 = -0.05 * H; y1 = 1.08 * H;
        }
        boolean speed = (plane == 0 && quantity == 0) || (plane == 1 && quantity == 0);
        boolean cp = (plane == 0 && quantity == 1) || plane == 2;
        if (speed) {
            lo = 0; hi = 1.6; label = "|U|/U∞";
            final double a = lo, b = hi;
            cmap = v -> Colormap.turbo((v - a) / (b - a));
        } else if (cp) {
            lo = -2; hi = 1; label = "Cp";
            final double a = lo, b = hi;
            cmap = v -> Colormap.diverging(v < 0 ? 0.5 * (v - a) / -a : 0.5 + 0.5 * v / b);
        } else if (plane == 0) {
            lo = 0; hi = 30; label = "|ω| c_r/U∞";
            final double b = hi;
            cmap = v -> Colormap.turbo(Math.min(1, v / b));
        } else {
            lo = -15; hi = 15; label = "ω_x c_r/U∞";
            final double a = lo, b = hi;
            cmap = v -> Colormap.diverging((v - a) / (b - a));
        }
        double sc = zoom * Math.min(getWidth() * 0.92 / (x1 - x0), (getHeight() - 60) * 0.92 / (y1 - y0));
        double ox = getWidth() / 2.0 - 0.5 * (x0 + x1) * sc + panX, oy = (getHeight() - 30) / 2.0 + 0.5 * (y0 + y1) * sc + panY;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
        g.setStroke(SEAM);
        if (plane == 0) {
            int kA = m.kTip / 2;
            for (int i = 0; i < ni; i++)
                for (int j = 0; j < nj; j++) {
                    float val = frame[off + i * nj + j];
                    int[][] vv = {{i, j}, {i + 1, j}, {i + 1, j + 1}, {i, j + 1}};
                    Path2D.Double path = new Path2D.Double();
                    for (int c = 0; c < 4; c++) {
                        int a = m.vid(vv[c][0], vv[c][1], kA), b = m.vid(vv[c][0], vv[c][1], kA + 1);
                        double x = 0.5 * (m.vx[a] + m.vx[b]), y = 0.5 * (m.vy[a] + m.vy[b]);
                        double X = x * cs + y * sn, Y = -x * sn + y * cs;       // fin axes to tunnel axes
                        double px = ox + X * sc, py = oy - Y * sc;
                        if (c == 0) path.moveTo(px, py);
                        else path.lineTo(px, py);
                    }
                    path.closePath();
                    g.setColor(Float.isNaN(val) ? new Color(0x30, 0x30, 0x34) : cmap.apply(val));
                    g.fill(path);
                    g.draw(path);
                }
        } else if (plane == 1) {
            int iB = m.iLe + (int) Math.round(0.8 * (m.iTe - m.iLe));
            for (int k = 0; k < nk; k++)
                for (int j = 0; j < nj; j++) {
                    float val = frame[off + k * nj + j];
                    int[][] vv = {{j, k}, {j + 1, k}, {j + 1, k + 1}, {j, k + 1}};
                    Path2D.Double path = new Path2D.Double();
                    for (int c = 0; c < 4; c++) {
                        int a = m.vid(iB, vv[c][0], vv[c][1]), b = m.vid(iB + 1, vv[c][0], vv[c][1]);
                        double y = 0.5 * (m.vy[a] + m.vy[b]), z = 0.5 * (m.vz[a] + m.vz[b]);
                        double px = ox + y * sc, py = oy - z * sc;
                        if (c == 0) path.moveTo(px, py);
                        else path.lineTo(px, py);
                    }
                    path.closePath();
                    g.setColor(Float.isNaN(val) ? new Color(0x30, 0x30, 0x34) : cmap.apply(val));
                    g.fill(path);
                    g.draw(path);
                }
            g.setColor(Theme.CANVAS_TEXT);
            g.drawLine(0, (int) oy, getWidth(), (int) oy);
        } else {
            int nI = m.iTe - m.iLe;
            int jv = m.jm + 1;
            for (int ii = 0; ii < nI; ii++)
                for (int k = 0; k < m.kTip; k++) {
                    float val = frame[off + ii * m.kTip + k];
                    int i = m.iLe + ii;
                    int[][] vv = {{i, k}, {i + 1, k}, {i + 1, k + 1}, {i, k + 1}};
                    Path2D.Double path = new Path2D.Double();
                    for (int c = 0; c < 4; c++) {
                        int a = m.vid(vv[c][0], jv, vv[c][1]);
                        double px = ox + m.vx[a] * sc, py = oy - m.vz[a] * sc;
                        if (c == 0) path.moveTo(px, py);
                        else path.lineTo(px, py);
                    }
                    path.closePath();
                    g.setColor(cmap.apply(val));
                    g.fill(path);
                    g.draw(path);
                }
            g.setColor(Theme.CANVAS_TEXT);
            g.drawLine(0, (int) oy, getWidth(), (int) oy);
            int hx = (int) ox;
            g.setColor(new Color(255, 255, 255, 160));
            g.drawLine(hx, (int) oy, hx, (int) (oy - m.fin.zTip() * sc));
        }
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int bw = 14, bh = Math.min(220, getHeight() - 80), bx = getWidth() - 64, by = 30;
        for (int y = 0; y < bh; y++) {
            g.setColor(cmap.apply(hi - (hi - lo) * y / (bh - 1.0)));
            g.fillRect(bx, by + y, bw, 1);
        }
        g.setColor(Theme.CANVAS_TEXT);
        g.setFont(getFont().deriveFont(11f));
        g.drawString(label, bx - 10, by - 8);
        g.drawString(String.format(Locale.ROOT, "%.1f", hi), bx + bw + 3, by + 9);
        g.drawString(String.format(Locale.ROOT, "%.1f", lo), bx + bw + 3, by + bh);
        String caption = switch (plane) {
            case 0 -> "Chordwise plane at z = " + String.format(Locale.ROOT, "%.0f", m.vz[m.vid(0, 0, m.kTip / 2)] * 1000)
                    + " mm, tunnel axes, flow →";
            case 1 -> "Crossflow plane at 80% of the root chord, looking downstream, wall at the bottom";
            default -> "Fin upper (suction-side for δ > 0) surface Cp, planform view; white line: hinge axis";
        };
        g.drawString(caption + "   (drag to pan, wheel to zoom, double-click to reset)", 12, getHeight() - 10);
    }
}
