package com.arc.sim.fin;

/**
 * Vortex-lattice reference for the fin on its wall (Katz and Plotkin, Low-Speed Aerodynamics, 2nd ed., 2001, ch. 12):
 * horseshoe vortices on the camber plane (zero thickness), bound legs at the panel quarter chord, control points at
 * three quarters, trailing legs streamwise to a far wake, and the wall modelled by the mirror image of every
 * horseshoe. Linear, inviscid and attached: it gives the lift-curve slope, hinge-moment slope and centres of pressure
 * the 3D CFD should approach at small deflection.
 */
public final class VortexLattice {

    public static final class Result {
        /** Per radian, on the fin's own planform area. */
        public double cnAlpha;
        /** Hinge moment slope per radian on q S MAC, nose-up positive. */
        public double chAlpha;
        /** Centre of pressure: x from the hinge (m, positive aft) and height from the wall (m). */
        public double xCp, zCp;
        /** Spanwise load: strip centre heights (m) and sectional normal-force coefficient c_n c / (CN c_mac). */
        public double[] zStrip, loading;
    }

    private VortexLattice() {
    }

    public static Result solve(FinPlanform f, int nc, int ns) {
        double te = f.xTe();
        return solve(f::xLe, z -> te, f.zTip(), f.area(), f.mac(), nc, ns, 200 * f.rootChord);
    }

    /**
     * General planform on a wall: leading and trailing edges as functions of height over [0, span], wall image
     * included. Area and reference length are for the coefficients.
     */
    public static Result solve(java.util.function.DoubleUnaryOperator leF, java.util.function.DoubleUnaryOperator teF,
                               double zt, double area, double refLength, int nc, int ns, double far) {
        int n = nc * ns;
        double[][] A = new double[n][], B = new double[n][], C = new double[n][];
        double[] dz = new double[n], xb = new double[n], zb = new double[n];
        for (int s = 0; s < ns; s++) {
            double z0 = zt * s / ns, z1 = zt * (s + 1) / ns, zm = 0.5 * (z0 + z1);
            double le0 = leF.applyAsDouble(z0), le1 = leF.applyAsDouble(z1), lem = leF.applyAsDouble(zm);
            double c0 = teF.applyAsDouble(z0) - le0, c1 = teF.applyAsDouble(z1) - le1, cm = teF.applyAsDouble(zm) - lem;
            for (int k = 0; k < nc; k++) {
                int p = s * nc + k;
                double q = (k + 0.25) / nc, r = (k + 0.75) / nc;
                A[p] = new double[]{le0 + q * c0, 0, z0};
                B[p] = new double[]{le1 + q * c1, 0, z1};
                C[p] = new double[]{lem + r * cm, 0, zm};
                dz[p] = z1 - z0;
                xb[p] = lem + q * cm;
                zb[p] = zm;
            }
        }
        double[][] M = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double[] a = A[j], b = B[j];
                double v = horseshoe(C[i], a, b, far);
                // Image across the wall: bound leg from mirror(b) to mirror(a).
                double[] ai = {b[0], b[1], -b[2]}, bi = {a[0], a[1], -a[2]};
                v += horseshoe(C[i], ai, bi, far);
                M[i][j] = v;
            }
        }
        // Tangency for unit freestream at alpha = 1 rad (linear): v_induced = -sin(alpha) U ~ -1.
        double[] rhs = new double[n];
        java.util.Arrays.fill(rhs, -1);
        double[] g = gauss(M, rhs);
        double fy = 0, mz = 0, mzz = 0;
        double[] strip = new double[ns];
        for (int p = 0; p < n; p++) {
            double l = g[p] * dz[p];          // rho U Gamma dz per rho U^2 (U = 1): normal force
            fy += l;
            mz += xb[p] * l;
            mzz += zb[p] * l;
            strip[p / nc] += l;
        }
        double S = area;
        Result r = new Result();
        r.cnAlpha = Math.abs(fy) / (0.5 * S);
        r.xCp = mz / fy;
        r.zCp = mzz / fy;
        // Ch nose-up positive: force ahead of the hinge (x < 0) with positive CN turns the nose up.
        r.chAlpha = -r.xCp * r.cnAlpha / refLength;
        r.zStrip = new double[ns];
        r.loading = new double[ns];
        for (int s = 0; s < ns; s++) {
            r.zStrip[s] = zt * (s + 0.5) / ns;
            double stripWidth = zt / ns;
            r.loading[s] = strip[s] / stripWidth / (fy / zt);
        }
        return r;
    }

    /** y-velocity induced at P by a unit horseshoe: trailing leg from far to a, bound a to b, trailing b to far. */
    private static double horseshoe(double[] P, double[] a, double[] b, double far) {
        double[] af = {a[0] + far, a[1], a[2]}, bf = {b[0] + far, b[1], b[2]};
        return segment(P, af, a) + segment(P, a, b) + segment(P, b, bf);
    }

    /** y component of the velocity induced at P by a unit vortex segment from p1 to p2 (Biot-Savart). */
    private static double segment(double[] P, double[] p1, double[] p2) {
        double r1x = P[0] - p1[0], r1y = P[1] - p1[1], r1z = P[2] - p1[2];
        double r2x = P[0] - p2[0], r2y = P[1] - p2[1], r2z = P[2] - p2[2];
        double cx = r1y * r2z - r1z * r2y, cy = r1z * r2x - r1x * r2z, cz = r1x * r2y - r1y * r2x;
        double c2 = cx * cx + cy * cy + cz * cz;
        double r1 = Math.sqrt(r1x * r1x + r1y * r1y + r1z * r1z), r2 = Math.sqrt(r2x * r2x + r2y * r2y + r2z * r2z);
        if (c2 < 1e-20 || r1 < 1e-12 || r2 < 1e-12) return 0;
        double r0x = p2[0] - p1[0], r0y = p2[1] - p1[1], r0z = p2[2] - p1[2];
        double k = (r0x * (r1x / r1 - r2x / r2) + r0y * (r1y / r1 - r2y / r2) + r0z * (r1z / r1 - r2z / r2))
                / (4 * Math.PI * c2);
        return k * cy;
    }

    private static double[] gauss(double[][] A, double[] b) {
        int n = b.length;
        double[][] M = new double[n][];
        for (int i = 0; i < n; i++) M[i] = A[i].clone();
        double[] x = b.clone();
        for (int c = 0; c < n; c++) {
            int piv = c;
            for (int i = c + 1; i < n; i++) if (Math.abs(M[i][c]) > Math.abs(M[piv][c])) piv = i;
            double[] t = M[c]; M[c] = M[piv]; M[piv] = t;
            double tb = x[c]; x[c] = x[piv]; x[piv] = tb;
            for (int i = c + 1; i < n; i++) {
                double f = M[i][c] / M[c][c];
                if (f == 0) continue;
                for (int j = c; j < n; j++) M[i][j] -= f * M[c][j];
                x[i] -= f * x[c];
            }
        }
        for (int i = n - 1; i >= 0; i--) {
            double s = x[i];
            for (int j = i + 1; j < n; j++) s -= M[i][j] * x[j];
            x[i] = s / M[i][i];
        }
        return x;
    }
}
