package com.arc.sim.cfd;

/**
 * A detached snapshot of a 3D finite-volume solution: the mesh layout (meridian grid plus vertex angles) and the
 * cell fields in single precision. It holds about a tenth of the solver's memory, so the solver and its face arrays
 * can be released once a run ends.
 */
public final class Field3D implements java.io.Serializable {

    public final AxiMesh meridian;
    public final int ni, nj, nk;
    public final double[] theta;
    public final byte[] kind;
    public final float[] u, v, w, p, nut;
    public final boolean halfModel;
    public final double thetaMax, alpha, uInf, nu;
    public final int finCount;
    public final double[] finAngles;
    public final int[] finLayers;

    Field3D(Fv3Solver s) {
        Mesh3D m = s.m;
        meridian = m.meridian;
        ni = m.ni;
        nj = m.nj;
        nk = m.nk;
        theta = m.theta;
        kind = m.kind;
        u = toFloat(s.u);
        v = toFloat(s.v);
        w = toFloat(s.w);
        p = toFloat(s.p);
        nut = toFloat(s.nut);
        halfModel = m.halfModel;
        thetaMax = m.thetaMax;
        alpha = s.alpha;
        uInf = s.s.velocity;
        nu = s.s.nu;
        finCount = m.fins == null ? 0 : m.fins.count;
        finAngles = m.finAngles;
        finLayers = m.finLayers;
    }

    private static float[] toFloat(double[] a) {
        float[] f = new float[a.length];
        for (int k = 0; k < a.length; k++) f[k] = (float) a[k];
        return f;
    }

    public int id(int i, int j, int k) {
        return (i * nk + k) * nj + j;
    }

    public double vertexTheta(int i, int j, int k) {
        return theta[(i * (nk + 1) + k) * (nj + 1) + j];
    }

    /** Mid-angle of cell layer k near the body. */
    public double layerAngle(int k) {
        int i = ni / 2, j = Math.min(nj - 1, meridian.jb + 2);
        return 0.5 * (vertexTheta(i, j, k) + vertexTheta(i, j, k + 1));
    }

    /** Layer whose mid-angle is closest to {@code angle} (rad). */
    public int layerAt(double angle) {
        int best = 0;
        double bd = Double.MAX_VALUE;
        for (int k = 0; k < nk; k++) {
            double d = Math.abs(layerAngle(k) - angle);
            if (d < bd) {
                bd = d;
                best = k;
            }
        }
        return best;
    }

    /**
     * Meridian-plane field of layer k on the meridian grid: axial velocity, velocity along the layer's radial
     * direction, swirl, pressure and eddy viscosity, with the layer's own solid mask so fins show up as solid.
     */
    public FlowField slice(int k) {
        AxiMesh mm = meridian;
        int n2 = mm.nc;
        double[] su = new double[n2], sv = new double[n2], sw = new double[n2], sp = new double[n2], sn = new double[n2];
        boolean[] solid = new boolean[n2];
        for (int i = 0; i < ni; i++) {
            for (int j = 0; j < nj; j++) {
                int c = id(i, j, k), c2 = mm.id(i, j);
                solid[c2] = kind[c] != Mesh3D.FLUID;
                double th = 0.5 * (vertexTheta(i, j, k) + vertexTheta(i, j, k + 1));
                double ct = Math.cos(th), st = Math.sin(th);
                su[c2] = u[c];
                sv[c2] = v[c] * ct + w[c] * st;
                sw[c2] = -v[c] * st + w[c] * ct;
                sp[c2] = p[c];
                sn[c2] = nut[c];
            }
        }
        return new FlowField(mm, su, sv, sw, sp, sn, solid, uInf, nu);
    }

    /** Value of a quantity in cell c. */
    public double value(FlowField.Quantity q, int c) {
        switch (q) {
            case SPEED: return Math.sqrt(u[c] * u[c] + v[c] * v[c] + w[c] * w[c]) / uInf;
            case AXIAL: return u[c] / uInf;
            case CP: return p[c] / (0.5 * uInf * uInf);
            default: return nut[c] / nu;
        }
    }

    /**
     * Copies of the domain that make up the full rocket, as {rotation angle, mirror flag}: the mirror reflects
     * theta to -theta (z to -z) before the rotation.
     */
    public double[][] copies() {
        if (halfModel) return new double[][]{{0, 0}, {0, 1}};
        int n = Math.max(1, finCount == 0 ? 4 : finCount);
        double[][] c = new double[2 * n][];
        for (int m = 0; m < n; m++) {
            c[2 * m] = new double[]{2 * Math.PI * m / n, 0};
            c[2 * m + 1] = new double[]{2 * Math.PI * m / n, 1};
        }
        return c;
    }
}
