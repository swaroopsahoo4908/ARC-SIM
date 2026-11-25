package com.arc.sim.cfd;

/**
 * Hess-Smith panel method for a 2D section: constant-strength sources on every panel plus one vortex strength
 * shared by all panels, with the Kutta condition that the tangential velocities on the two panels meeting at the
 * trailing edge are equal and opposite (Hess & Smith, 1967; Moran, 1984, ch. 4). Inviscid, so it gives the
 * thickness effect on the lift slope (about 2 pi (1 + 0.77 t/c)) and the pressure distribution, and nothing about
 * separation or Reynolds number.
 */
public final class PanelMethod2D {

    public static final class Result {
        /** Deflection, lift, normal and axial force, hinge moment (positive nose-up, about the hinge, per q c^2). */
        public double alphaDeg, cl, cn, ca, cmHinge;
        /** Lift from the circulation (Kutta-Joukowski), less sensitive to a sharp leading edge than the pressures. */
        public double clCirculation;
        /** Control points (chord units) and Cp, in panel order. */
        public double[] x, y, cp;
    }

    private final double[] nx, ny;   // nodes, clockwise from the trailing edge along the lower surface
    private final int n;
    private final double hinge;
    private final double[][] lu;
    private final int[] piv;
    private final double[] th, len, cx, cy;
    private final double[][] an, at;  // unit source normal / tangential influence

    public PanelMethod2D(FinSection section, int panels) {
        double[][] ccw = section.outline(panels);
        n = panels;
        hinge = section.hinge;
        nx = new double[n + 1];
        ny = new double[n + 1];
        // Reverse to clockwise, starting and ending at the trailing-edge point.
        for (int k = 0; k <= n; k++) {
            double[] pt = ccw[(n - k) % n];
            nx[k] = pt[0];
            ny[k] = pt[1];
        }
        th = new double[n];
        len = new double[n];
        cx = new double[n];
        cy = new double[n];
        for (int j = 0; j < n; j++) {
            th[j] = Math.atan2(ny[j + 1] - ny[j], nx[j + 1] - nx[j]);
            len[j] = Math.hypot(nx[j + 1] - nx[j], ny[j + 1] - ny[j]);
            cx[j] = 0.5 * (nx[j] + nx[j + 1]);
            cy[j] = 0.5 * (ny[j] + ny[j + 1]);
        }
        an = new double[n][n];
        at = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double beta, lnr;
                if (i == j) {
                    beta = Math.PI;
                    lnr = 0;
                } else {
                    double r1 = Math.hypot(cx[i] - nx[j], cy[i] - ny[j]);
                    double r2 = Math.hypot(cx[i] - nx[j + 1], cy[i] - ny[j + 1]);
                    lnr = Math.log(r2 / r1);
                    beta = Math.atan2((cy[i] - ny[j + 1]) * (cx[i] - nx[j]) - (cx[i] - nx[j + 1]) * (cy[i] - ny[j]),
                            (cx[i] - nx[j + 1]) * (cx[i] - nx[j]) + (cy[i] - ny[j + 1]) * (cy[i] - ny[j]));
                }
                double s = Math.sin(th[i] - th[j]), c = Math.cos(th[i] - th[j]);
                an[i][j] = (s * lnr + c * beta) / (2 * Math.PI);
                at[i][j] = (s * beta - c * lnr) / (2 * Math.PI);
            }
        }
        // System: n flow-tangency rows plus the Kutta row; unknowns q_1..q_n, gamma.
        double[][] a = new double[n + 1][n + 1];
        for (int i = 0; i < n; i++) {
            double sumB = 0;
            for (int j = 0; j < n; j++) {
                a[i][j] = an[i][j];
                sumB += -at[i][j];      // vortex normal influence = -(source tangential)
            }
            a[i][n] = sumB;
        }
        double kb = 0;
        for (int j = 0; j < n; j++) {
            a[n][j] = at[0][j] + at[n - 1][j];
            kb += an[0][j] + an[n - 1][j];   // vortex tangential influence = source normal
        }
        a[n][n] = kb;
        piv = new int[n + 1];
        lu = luDecompose(a, piv);
    }

    public Result solve(double alphaDeg) {
        double al = Math.toRadians(alphaDeg);
        double[] b = new double[n + 1];
        for (int i = 0; i < n; i++) b[i] = Math.sin(th[i] - al);
        b[n] = -Math.cos(th[0] - al) - Math.cos(th[n - 1] - al);
        double[] sol = luSolve(lu, piv, b);
        double gamma = sol[n];
        Result r = new Result();
        double perim = 0;
        for (double l : len) perim += l;
        r.clCirculation = 2 * gamma * perim;
        r.alphaDeg = alphaDeg;
        r.x = cx.clone();
        r.y = cy.clone();
        r.cp = new double[n];
        double m = 0;
        for (int i = 0; i < n; i++) {
            double vt = Math.cos(th[i] - al);
            for (int j = 0; j < n; j++) vt += at[i][j] * sol[j] + an[i][j] * gamma;
            r.cp[i] = 1 - vt * vt;
            // Outward normal for clockwise panels.
            double ox = -Math.sin(th[i]), oy = Math.cos(th[i]);
            double dfx = -r.cp[i] * ox * len[i], dfy = -r.cp[i] * oy * len[i];
            m += (cx[i] - hinge) * dfy - cy[i] * dfx;
        }
        // Lift from the circulation; the pressure integral converges slowly at a sharp leading edge. Inviscid, so the
        // resultant is normal to the freestream.
        r.cl = r.clCirculation;
        r.cn = r.cl * Math.cos(al);
        r.ca = -r.cl * Math.sin(al);
        r.cmHinge = -m;     // hinge moment coefficient, positive nose-up (tending to increase the deflection)
        return r;
    }

    /** Lift-curve slope per radian from +-1 deg. */
    public double liftSlope() {
        return (solve(1).cl - solve(-1).cl) / Math.toRadians(2);
    }

    private static double[][] luDecompose(double[][] a, int[] piv) {
        int n = a.length;
        double[][] m = new double[n][];
        for (int i = 0; i < n; i++) m[i] = a[i].clone();
        for (int i = 0; i < n; i++) piv[i] = i;
        for (int k = 0; k < n; k++) {
            int p = k;
            for (int i = k + 1; i < n; i++) if (Math.abs(m[i][k]) > Math.abs(m[p][k])) p = i;
            double[] t = m[k]; m[k] = m[p]; m[p] = t;
            int ti = piv[k]; piv[k] = piv[p]; piv[p] = ti;
            for (int i = k + 1; i < n; i++) {
                m[i][k] /= m[k][k];
                double f = m[i][k];
                for (int j = k + 1; j < n; j++) m[i][j] -= f * m[k][j];
            }
        }
        return m;
    }

    private static double[] luSolve(double[][] m, int[] piv, double[] b) {
        int n = b.length;
        double[] y = new double[n];
        for (int i = 0; i < n; i++) {
            double s = b[piv[i]];
            for (int j = 0; j < i; j++) s -= m[i][j] * y[j];
            y[i] = s;
        }
        for (int i = n - 1; i >= 0; i--) {
            double s = y[i];
            for (int j = i + 1; j < n; j++) s -= m[i][j] * y[j];
            y[i] = s / m[i][i];
        }
        return y;
    }
}
