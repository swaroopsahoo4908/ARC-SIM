package com.arc.sim.fin;

import com.arc.sim.MeshRenderer;
import com.arc.sim.view.Scene3D;
import com.arc.sim.view.Shapes;

import java.awt.Color;
import java.util.Locale;

/**
 * A 3D fin solution as one scene: the fin on its wall coloured by surface pressure on the side the solution stores, with
 * the chordwise plane at mid-height and the crossflow plane at 80% of the root chord standing where they were cut, see-through
 * and coloured by the chosen quantity. Tunnel axes, span up; it opens on the side
 * whose pressure is stored, so the air comes from the right.
 */
final class FinScene3D extends Scene3D {

    private boolean fitted;

    FinScene3D() {
        emptyText = "Run a 3D static sweep or a 3D active motion.";
        startAngles(152, 26);
    }

    private static double[] p(double x, double y, double z, double cs, double sn) {
        return new double[]{x * cs + y * sn, z, x * sn - y * cs};       // fin axes to tunnel axes, span up, y away from the viewer
    }

    private static float unit(double v) {
        return (float) Math.max(0, Math.min(0.9999, v));
    }

    /** {@code quantity}: 0 speed, 1 Cp, 2 vorticity, for the planes. */
    void set(FinMesh3D m, float[] f, int quantity) {
        layers.clear();
        labels.clear();
        if (m == null || f == null) {
            repaint();
            return;
        }
        int ni = m.ni, nj = m.nj, nk = m.nk, nA = ni * nj, nB = nj * nk, q = Math.max(0, Math.min(2, quantity));
        double cr = m.fin.rootChord, H = m.fin.height, cs = Math.cos(f[1]), sn = Math.sin(f[1]);
        if (!fitted) {
            fitted = true;
            double x0 = m.fin.xLe(0) - 0.25 * cr, x1 = m.fin.xTe() + 0.6 * cr;
            fit((x0 + x1) / 2, (x1 - x0) / 2 * 1.12, H * 0.95);
        }
        double up = 0.42 * H;       // the picture's middle
        // The fin.
        Shapes fin = new Shapes();
        int off = 4 + 3 * nA + 2 * nB;
        for (int i = m.iLe; i < m.iTe; i++) {
            for (int k = 0; k < m.kTip; k++) {
                float cp = f[off + (i - m.iLe) * m.kTip + k];
                float v = unit(cp < 0 ? 0.5 * (cp + 2) / 2 : 0.5 + 0.5 * cp);
                fin.quad(at(m, i, m.jm + 1, k, cs, sn, up), at(m, i + 1, m.jm + 1, k, cs, sn, up), at(m, i + 1, m.jm + 1, k + 1, cs, sn, up), at(m, i, m.jm + 1, k + 1, cs, sn, up), v, 0);
                fin.quad(at(m, i, m.jm, k, cs, sn, up), at(m, i + 1, m.jm, k, cs, sn, up), at(m, i + 1, m.jm, k + 1, cs, sn, up), at(m, i, m.jm, k + 1, cs, sn, up), Float.NaN, 0);
            }
            int t = m.kTip;
            fin.quad(at(m, i, m.jm, t, cs, sn, up), at(m, i + 1, m.jm, t, cs, sn, up), at(m, i + 1, m.jm + 1, t, cs, sn, up), at(m, i, m.jm + 1, t, cs, sn, up), Float.NaN, 0);
        }
        for (int k = 0; k < m.kTip; k++) {
            for (int i : new int[]{m.iLe, m.iTe})
                fin.quad(at(m, i, m.jm, k, cs, sn, up), at(m, i, m.jm + 1, k, cs, sn, up), at(m, i, m.jm + 1, k + 1, cs, sn, up), at(m, i, m.jm, k + 1, cs, sn, up), Float.NaN, 0);
        }
        layers.add(fin.layer(new int[]{0xAEB6C6}, DIVERGING));
        // The wall it stands on.
        Shapes wall = new Shapes();
        double wx0 = m.fin.xLe(0) - 0.25 * cr, wx1 = m.fin.xTe() + 0.6 * cr, wy = 0.55 * H;
        wall.quad(new double[]{wx0, -up - 1e-4, -wy}, new double[]{wx1, -up - 1e-4, -wy}, new double[]{wx1, -up - 1e-4, wy}, new double[]{wx0, -up - 1e-4, wy}, Float.NaN, 0);
        layers.add(wall.layer(new int[]{0x3A3E4A}, null));
        // The planes.
        Shapes pl = new Shapes();
        int kA = m.kTip / 2, offA = 4 + q * nA;
        for (int i = 0; i < ni; i++) {
            for (int j = 0; j < nj; j++) {
                if (Math.abs(m.vy[m.vid(m.iLe, j, kA)]) > 0.36 * cr || Math.abs(m.vy[m.vid(m.iLe, j + 1, kA)]) > 0.36 * cr) continue;
                float val = f[offA + i * nj + j];
                double[] a = mid(m, i, j, kA, true, cs, sn, up), b = mid(m, i + 1, j, kA, true, cs, sn, up), c = mid(m, i + 1, j + 1, kA, true, cs, sn, up), d = mid(m, i, j + 1, kA, true, cs, sn, up);
                if (Float.isNaN(val) || Math.min(a[0], b[0]) < wx0 || Math.max(a[0], b[0]) > wx1) continue;
                pl.quad(a, b, c, d, unit(q == 0 ? val / 1.6 : q == 1 ? (val < 0 ? 0.5 * (val + 2) / 2 : 0.5 + 0.5 * val) : val / 30), 0);
            }
        }
        int iB = m.iLe + (int) Math.round(0.8 * (m.iTe - m.iLe)), offB = 4 + 3 * nA + (q == 0 ? nB : 0);
        Shapes cross = new Shapes();
        for (int k = 0; k < nk; k++) {
            if (m.vz[m.vid(iB, m.jm, k + 1)] > 1.4 * H) continue;
            for (int j = 0; j < nj; j++) {
                if (Math.abs(m.vy[m.vid(iB, j, 0)]) > 0.55 * H || Math.abs(m.vy[m.vid(iB, j + 1, 0)]) > 0.55 * H) continue;
                float val = f[offB + k * nj + j];
                double[] a = mid(m, iB, j, k, false, cs, sn, up), b = mid(m, iB, j + 1, k, false, cs, sn, up), c = mid(m, iB, j + 1, k + 1, false, cs, sn, up), d = mid(m, iB, j, k + 1, false, cs, sn, up);
                if (Float.isNaN(val)) continue;
                cross.quad(a, b, c, d, unit(q == 0 ? val / 1.6 : (val + 15) / 30), 0);
            }
        }
        MeshRenderer lp = pl.layer(new int[]{0x808080}, q == 1 ? DIVERGING : TURBO), lc = cross.layer(new int[]{0x808080}, q == 0 ? TURBO : DIVERGING);
        lp.alpha = 0.7f;
        lc.alpha = 0.7f;
        lp.unlit = lc.unlit = true;
        layers.add(lc);
        layers.add(lp);
        barLut = DIVERGING;
        barLo = -2;
        barHi = 2;
        barLabel = "";
        barLut = null;
        String[] planes = {"|U|/U from 0 (blue) to 1.6 (red) on both planes", "Cp from -2 to 1 on the chordwise plane; streamwise vorticity +/-15 on the crossflow plane",
                "vorticity 0 to 30 on the chordwise plane; streamwise vorticity +/-15 on the crossflow plane"};
        title = String.format(Locale.ROOT, "Fin at %+.2f deg: surface Cp (blue -2, white 0, red +1)", Math.toDegrees(f[1]));
        footer = planes[q] + "      Drag: orbit   Right-drag: pan   Wheel: zoom   Double-click: reset";
        Shapes flow = new Shapes();
        flow.arrow(new double[]{wx0 - 0.02 * cr, 0.08 * H - up, 0}, new double[]{wx0 + 0.2 * cr, 0.08 * H - up, 0}, 0.012 * cr, 0);
        layers.add(0, flow.layer(new int[]{0xE6EAF2}, null));
        labels.add(new Label(wx0, 0.08 * H - up, 0, "Flow", new Color(0xE6EAF2)));
        repaint();
    }

    private static double[] at(FinMesh3D m, int i, int j, int k, double cs, double sn, double up) {
        int v = m.vid(i, j, k);
        return p(m.vx[v], m.vy[v], m.vz[v] - up, cs, sn);
    }

    /** Half-way to the next vertex in span (chordwise plane) or in chord (crossflow plane), where the cell values sit. */
    private static double[] mid(FinMesh3D m, int i, int j, int k, boolean span, double cs, double sn, double up) {
        double[] a = at(m, i, j, k, cs, sn, up), b = span ? at(m, i, j, k + 1, cs, sn, up) : at(m, i + 1, j, k, cs, sn, up);
        return new double[]{(a[0] + b[0]) / 2, (a[1] + b[1]) / 2, (a[2] + b[2]) / 2};
    }
}
