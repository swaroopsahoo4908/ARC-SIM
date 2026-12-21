package com.arc.sim.cfd;

/**
 * Linear solvers for the structured 5-point systems the finite-volume solver assembles:
 * aP phi_P = aE phi_E + aW phi_W + aN phi_N + aS phi_S + b.
 */
final class LinearSolvers {

    private LinearSolvers() {
    }

    /**
     * Line Gauss-Seidel: a tridiagonal (Thomas) solve along each wall-normal line (fixed i), sweeping i forward and
     * back. Wall-normal coupling is the stiff direction on a high-aspect-ratio boundary-layer mesh, so this converges
     * far faster there than point Gauss-Seidel.
     */
    static void lineGaussSeidel(int ni, int nj, double[] aP, double[] aE, double[] aW, double[] aN, double[] aS,
                                double[] b, double[] phi, int sweeps) {
        double[] P = new double[nj], Q = new double[nj];
        for (int s = 0; s < sweeps; s++) {
            boolean fwd = (s % 2) == 0;
            for (int ii = 0; ii < ni; ii++) {
                int i = fwd ? ii : ni - 1 - ii;
                int base = i * nj;
                for (int j = 0; j < nj; j++) {
                    int c = base + j;
                    double rhs = b[c];
                    if (i + 1 < ni) rhs += aE[c] * phi[c + nj];
                    if (i > 0) rhs += aW[c] * phi[c - nj];
                    double a = aP[c];
                    double bN = j + 1 < nj ? aN[c] : 0;
                    double cS = j > 0 ? aS[c] : 0;
                    double denom = a - cS * (j > 0 ? P[j - 1] : 0);
                    if (Math.abs(denom) < 1e-300) denom = 1e-300;
                    P[j] = bN / denom;
                    Q[j] = (rhs + cS * (j > 0 ? Q[j - 1] : 0)) / denom;
                }
                phi[base + nj - 1] = Q[nj - 1];
                for (int j = nj - 2; j >= 0; j--) phi[base + j] = P[j] * phi[base + j + 1] + Q[j];
            }
        }
    }

    /**
     * Preconditioned conjugate gradient with an incomplete-Cholesky (DIC, as in OpenFOAM's PCG + DIC) preconditioner
     * for the symmetric pressure-correction system. Returns the iteration count.
     */
    static int pcgDic(int ni, int nj, double[] aP, double[] aE, double[] aW, double[] aN, double[] aS, double[] b,
                      double[] x, double relTol, int maxIter) {
        int n = ni * nj;
        double[] rD = new double[n];
        // DIC: rD = 1 / (aP - sum (a_lower^2 * rD_lower))
        for (int i = 0; i < ni; i++) {
            for (int j = 0; j < nj; j++) {
                int c = i * nj + j;
                double d = aP[c];
                if (i > 0) d -= aW[c] * aW[c] * rD[c - nj];
                if (j > 0) d -= aS[c] * aS[c] * rD[c - 1];
                rD[c] = d > 1e-300 ? 1.0 / d : 1.0 / Math.max(aP[c], 1e-300);
            }
        }
        double[] r = new double[n], z = new double[n], p = new double[n], q = new double[n];
        residual(ni, nj, aP, aE, aW, aN, aS, b, x, r);
        double r0 = norm1(r), bnorm = Math.max(norm1(b), 1e-300);
        if (r0 / bnorm < 1e-14) return 0;
        precondition(ni, nj, aE, aW, aN, aS, rD, r, z);
        System.arraycopy(z, 0, p, 0, n);
        double rz = dot(r, z);
        int it;
        for (it = 1; it <= maxIter; it++) {
            double pq = matVecDot(ni, nj, aP, aE, aW, aN, aS, p, q);
            if (Math.abs(pq) < 1e-300) break;
            double alpha = rz / pq;
            // x and r updated and |r| summed in one pass, in the same order as separate loops would.
            double rn = 0;
            for (int c = 0; c < n; c++) {
                x[c] += alpha * p[c];
                r[c] -= alpha * q[c];
                rn += Math.abs(r[c]);
            }
            if (rn <= relTol * r0) break;
            precondition(ni, nj, aE, aW, aN, aS, rD, r, z);
            double rzNew = dot(r, z);
            double beta = rzNew / rz;
            rz = rzNew;
            for (int c = 0; c < n; c++) p[c] = z[c] + beta * p[c];
        }
        return it;
    }

    private static void precondition(int ni, int nj, double[] aE, double[] aW, double[] aN, double[] aS,
                                     double[] rD, double[] r, double[] z) {
        // Same arithmetic, cell for cell, as walking c = i*nj + j with i = c / nj, j = c % nj, minus the division.
        // Forward: (D + L) y = r  with D = 1/rD, L entries -aW, -aS
        for (int i = 0; i < ni; i++) {
            int base = i * nj;
            for (int j = 0; j < nj; j++) {
                int c = base + j;
                double v = r[c];
                if (i > 0) v += aW[c] * z[c - nj];
                if (j > 0) v += aS[c] * z[c - 1];
                z[c] = v * rD[c];
            }
        }
        // Backward: (I + D^-1 U) z = y
        for (int i = ni - 1; i >= 0; i--) {
            int base = i * nj;
            for (int j = nj - 1; j >= 0; j--) {
                int c = base + j;
                double v = 0;
                if (i + 1 < ni) v += aE[c] * z[c + nj];
                if (j + 1 < nj) v += aN[c] * z[c + 1];
                z[c] += v * rD[c];
            }
        }
    }

    /** y = A x, returning x . y summed in index order (what dot(x, y) after matVec gives). */
    static double matVecDot(int ni, int nj, double[] aP, double[] aE, double[] aW, double[] aN, double[] aS,
                            double[] x, double[] y) {
        double s = 0;
        for (int i = 0; i < ni; i++) {
            for (int j = 0; j < nj; j++) {
                int c = i * nj + j;
                double v = aP[c] * x[c];
                if (i + 1 < ni) v -= aE[c] * x[c + nj];
                if (i > 0) v -= aW[c] * x[c - nj];
                if (j + 1 < nj) v -= aN[c] * x[c + 1];
                if (j > 0) v -= aS[c] * x[c - 1];
                y[c] = v;
                s += x[c] * v;
            }
        }
        return s;
    }

    static void matVec(int ni, int nj, double[] aP, double[] aE, double[] aW, double[] aN, double[] aS,
                       double[] x, double[] y) {
        for (int i = 0; i < ni; i++) {
            for (int j = 0; j < nj; j++) {
                int c = i * nj + j;
                double v = aP[c] * x[c];
                if (i + 1 < ni) v -= aE[c] * x[c + nj];
                if (i > 0) v -= aW[c] * x[c - nj];
                if (j + 1 < nj) v -= aN[c] * x[c + 1];
                if (j > 0) v -= aS[c] * x[c - 1];
                y[c] = v;
            }
        }
    }

    static void residual(int ni, int nj, double[] aP, double[] aE, double[] aW, double[] aN, double[] aS,
                         double[] b, double[] x, double[] r) {
        matVec(ni, nj, aP, aE, aW, aN, aS, x, r);
        for (int c = 0; c < r.length; c++) r[c] = b[c] - r[c];
    }

    static double norm1(double[] v) {
        double s = 0;
        for (double d : v) s += Math.abs(d);
        return s;
    }

    static double dot(double[] a, double[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }
}
