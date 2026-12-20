package com.arc.sim.cfd;

/** A snapshot of a finite-volume solution: the mesh plus cell-centred fields, detached from the solver. */
public final class FlowField implements java.io.Serializable {
    public final AxiMesh mesh;
    /** Axial and radial velocity, swirl (null in axisymmetric runs), kinematic pressure, eddy viscosity. */
    public final double[] u, v, w, p, nut;
    /** Cells to leave blank: the body, and fin cells in a slice of a 3D run. */
    public final boolean[] solid;
    public final double uInf, nu;

    public FlowField(FvSolver s) {
        this(s.m, s.u.clone(), s.v.clone(), null, s.p.clone(), s.nut.clone(), s.m.solid, s.s.velocity, s.s.nu);
    }

    public FlowField(AxiMesh mesh, double[] u, double[] v, double[] w, double[] p, double[] nut, boolean[] solid,
                     double uInf, double nu) {
        this.mesh = mesh;
        this.u = u;
        this.v = v;
        this.w = w;
        this.p = p;
        this.nut = nut;
        this.solid = solid;
        this.uInf = uInf;
        this.nu = nu;
    }

    /** Speed including the swirl component when there is one. */
    public double speed(int c) {
        double s2 = u[c] * u[c] + v[c] * v[c] + (w == null ? 0 : w[c] * w[c]);
        return Math.sqrt(s2);
    }

    /** Cell containing (x, r), or -1 outside the fluid. */
    /** True where (x, r) lies inside the mesh in a solid cell (a body or a canopy shell). */
    public boolean solidAt(double x, double r) {
        return cellAt(x, Math.abs(r)) == -2;
    }

    /** Cell index at (x, r): the fluid cell, -2 for a solid cell, -1 outside the mesh. */
    public int cellAt(double x, double r) {
        AxiMesh m = mesh;
        if (x < m.xv[0] || x > m.xv[m.ni] || r < 0) return -1;
        int lo = 0, hi = m.ni;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (m.xv[mid] <= x) lo = mid; else hi = mid;
        }
        int i = lo;
        double t = (x - m.xv[i]) / Math.max(m.xv[i + 1] - m.xv[i], 1e-30);
        if (r > m.rv[i][m.nj] + t * (m.rv[i + 1][m.nj] - m.rv[i][m.nj])) return -1;
        int jl = 0, jh = m.nj;
        while (jh - jl > 1) {
            int mid = (jl + jh) >>> 1;
            double rm = m.rv[i][mid] + t * (m.rv[i + 1][mid] - m.rv[i][mid]);
            if (rm <= r) jl = mid; else jh = mid;
        }
        int c = m.id(i, jl);
        return solid[c] ? -2 : c;
    }

    public int locate(double x, double r) {
        AxiMesh m = mesh;
        if (x < m.xv[0] || x > m.xv[m.ni] || r < 0) return -1;
        int lo = 0, hi = m.ni;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (m.xv[mid] <= x) lo = mid; else hi = mid;
        }
        int i = lo;
        double t = (x - m.xv[i]) / Math.max(m.xv[i + 1] - m.xv[i], 1e-30);
        int jl = 0, jh = m.nj;
        if (r > m.rv[i][m.nj] + t * (m.rv[i + 1][m.nj] - m.rv[i][m.nj])) return -1;
        while (jh - jl > 1) {
            int mid = (jl + jh) >>> 1;
            double rm = m.rv[i][mid] + t * (m.rv[i + 1][mid] - m.rv[i][mid]);
            if (rm <= r) jl = mid; else jh = mid;
        }
        int c = m.id(i, jl);
        return solid[c] ? -1 : c;
    }

    public enum Quantity {
        SPEED("Velocity magnitude |U| / U∞"), AXIAL("Axial velocity u / U∞"), CP("Pressure coefficient Cp"),
        NUT("Eddy viscosity ratio νₜ / ν");
        public final String label;

        Quantity(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public double value(Quantity q, int c) {
        switch (q) {
            case SPEED: return speed(c) / uInf;
            case AXIAL: return u[c] / uInf;
            case CP: return p[c] / (0.5 * uInf * uInf);
            default: return nut[c] / nu;
        }
    }
}
