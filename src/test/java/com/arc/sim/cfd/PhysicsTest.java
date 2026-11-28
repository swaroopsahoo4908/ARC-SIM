package com.arc.sim.cfd;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.LaunchSite;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Checks of the Live Launch physics against closed-form solutions and standard tables, independent of OpenRocket and
 * of the CFD: the atmosphere, the 3-DOF integrator (powered ascent, drag with a terminal velocity, ballistic flight,
 * wind drift, canopy opening with a growing drag area), its step-size convergence, and the tracers' turbulent
 * diffusion.
 */
class PhysicsTest {

    static final double G = 9.80665;

    /** A vehicle with constant air, no wind unless given, starting at rest on a vertical rail of the given length. */
    static CfdTrajectory.Vehicle vehicle(double thrust, double burn, double mass, double rho, double wind,
                                         double railLength, double deploy, double maxTime, double g, double[] initial) {
        return new CfdTrajectory.Vehicle() {
            public double start() { return 0; }
            public double thrust(double t) { return t < burn ? thrust : 0; }
            public double mass(double t) { return mass; }
            public double attitude(double t) { return Double.NaN; }
            public double side(double t) { return 0; }
            public double density(double z) { return rho; }
            public double wind(double z) { return wind; }
            public double railLength() { return railLength; }
            public double railEx() { return 0; }
            public double railEz() { return 1; }
            public double deployTime() { return deploy; }
            public double maxTime() { return maxTime; }
            public double gravity() { return g; }
            public double[] initial() { return initial; }
        };
    }

    @Test
    void standardAtmosphere() {
        // ICAO / US 1976 standard atmosphere tables.
        Atmosphere sl = new Atmosphere(0, 0);
        assertEquals(288.15, sl.temperature, 1e-9);
        assertEquals(101325, sl.pressure, 0.5);
        assertEquals(1.2250, sl.density, 2e-4);
        assertEquals(1.7894e-5, sl.viscosity, 2e-9, "Sutherland at 288.15 K");
        assertEquals(1.4607e-5, sl.kinematicViscosity, 3e-9);
        assertEquals(340.29, sl.speedOfSound, 0.02);
        Atmosphere km = new Atmosphere(1000, 0);
        assertEquals(281.65, km.temperature, 1e-9);
        assertEquals(89874.6, km.pressure, 2);
        assertEquals(1.1117, km.density, 2e-4);
        // From a measured state: ideal gas and Sutherland at that temperature and pressure.
        Atmosphere st = new Atmosphere(300, 95000, true);
        assertEquals(95000 / (287.05 * 300), st.density, 1e-12);
        assertEquals(1.8462e-5, st.viscosity, 3e-9);
        // The Sutherland form in LaunchStudy.nu is the same law written with its 273.15 K reference.
        LaunchTrajectory.State s = new LaunchTrajectory.State();
        s.temperature = 300;
        s.density = st.density;
        assertEquals(st.kinematicViscosity, LaunchStudy.nu(s), 1e-12);
    }

    @Test
    void poweredVerticalAscentAndCoast() {
        // Constant thrust and mass, no drag: z = (T/m - g) t^2 / 2 on the burn, then a ballistic coast.
        double T = 20, m = 1, burn = 2;
        CfdTrajectory r = CfdTrajectory.fly("powered", vehicle(T, burn, m, 1.2, 0, 1.0, Double.POSITIVE_INFINITY,
                30, G, null), (t, v) -> 0, 0.0005);
        double a = T / m - G, vb = a * burn, zb = 0.5 * a * burn * burn;
        // The thrust cut-off is a step, which RK4 resolves to first order in dt: bound (T/m) dt v_b / g = 2 cm here.
        assertEquals(zb + vb * vb / (2 * G), r.apogee, 5e-3, "apogee");
        CfdTrajectory coarse = CfdTrajectory.fly("powered", vehicle(T, burn, m, 1.2, 0, 1.0, Double.POSITIVE_INFINITY,
                30, G, null), (t, v) -> 0, 0.005);
        assertTrue(Math.abs(coarse.apogee - (zb + vb * vb / (2 * G))) > 3 * Math.abs(r.apogee - (zb + vb * vb / (2 * G))),
                "error falls with the step");
        assertEquals(burn + vb / G, r.apogeeTime, 1e-3, "time to apogee");
        // Rail exit: s = a t^2 / 2 = 1 m gives v = sqrt(2 a s).
        assertEquals(Math.sqrt(2 * a * 1.0), r.railExitSpeed, 0.06);
        double tGround = burn + vb / G + Math.sqrt(2 * (zb + vb * vb / (2 * G)) / G);
        assertEquals(tGround, r.flightTime, 1e-3, "touchdown, interpolated inside the step");
    }

    @Test
    void dragFallReachesTerminalVelocity() {
        // m dv/dt = m g - rho CdA v^2 / 2 from rest: v = vt tanh(g t / vt), fall = (vt^2/g) ln cosh(g t / vt).
        double m = 1, cdA = 0.1, rho = 1.2, z0 = 2000;
        double vt = Math.sqrt(2 * m * G / (rho * cdA));
        CfdTrajectory r = CfdTrajectory.fly("fall", vehicle(0, 0, m, rho, 0, 0, Double.POSITIVE_INFINITY, 400, G,
                new double[]{z0, 0, 0}), (t, v) -> cdA, 0.005);
        for (double t : new double[]{1, 3, 10}) {
            double[] p = r.at(t);
            assertEquals(vt * Math.tanh(G * p[0] / vt), -p[5], 1e-3, "v at " + t);
            assertEquals(z0 - vt * vt / G * Math.log(Math.cosh(G * p[0] / vt)), p[1], 2e-3, "z at " + t);
        }
        assertEquals(vt, r.descentRate, 1e-3, "descent rate is the terminal velocity");
    }

    @Test
    void ballisticFlightAndWindDrift() {
        // No drag: range 2 vx vz / g, apogee vz^2 / 2g, flight time 2 vz / g.
        double vx = 10, vz = 30;
        CfdTrajectory r = CfdTrajectory.fly("ballistic", vehicle(0, 0, 1, 1.2, 0, 0, Double.POSITIVE_INFINITY, 30, G,
                new double[]{1e-9, vx, vz}), (t, v) -> 0, 0.005);
        assertEquals(vz * vz / (2 * G), r.apogee, 1e-6);
        assertEquals(2 * vz / G, r.flightTime, 1e-6);
        assertEquals(2 * vx * vz / G, r.landingDownrange, 1e-5);
        // Under drag in a steady wind the vehicle drifts at the wind speed.
        CfdTrajectory w = CfdTrajectory.fly("drift", vehicle(0, 0, 0.5, 1.2, 4.0, 0, Double.POSITIVE_INFINITY, 200, G,
                new double[]{1000, 0, 0}), (t, v) -> 0.12, 0.005);
        double[] a = w.at(60), b = w.at(70);
        assertEquals(4.0, (b[2] - a[2]) / (b[0] - a[0]), 1e-6, "drift speed equals the wind");
    }

    @Test
    void canopyOpeningMatchesPflanz() {
        // No gravity, horizontal, drag area CdS0 (t / tf)^j through the fill:
        // 1/v = 1/vs + rho CdS0 tf tau^(j+1) / (2 m (j+1)), F = rho v^2 CdS0 tau^j / 2 (Pflanz's finite-mass case).
        double vs = 20, m = 0.4, rho = 1.2, cdS = 0.13, tf = 0.2, j = 6;
        CfdTrajectory.Drag d = (t, v) -> cdS * (t >= tf ? 1 : Math.pow(Math.max(0, t) / tf, j));
        CfdTrajectory r = CfdTrajectory.fly("opening", vehicle(0, 0, m, rho, 0, 0, 0, 1.0, 0,
                new double[]{1000, vs, 0}), d, 0.0005);
        double k = rho * cdS * tf / (2 * m * (j + 1));
        double peak = 0;
        for (int i = 0; i <= 20000; i++) {
            double tau = i / 20000.0;
            double v = 1 / (1 / vs + k * Math.pow(tau, j + 1));
            peak = Math.max(peak, 0.5 * rho * v * v * cdS * Math.pow(tau, j));
        }
        double v1 = 1 / (1 / vs + k);
        assertEquals(v1, r.at(tf)[3], 1e-4, "airspeed at the end of the fill");
        // After the fill the drag area is constant: 1/v = 1/v1 + rho CdS0 (t - tf) / (2 m).
        assertEquals(1 / (1 / v1 + rho * cdS * (0.8 - tf) / (2 * m)), r.at(0.8)[3], 1e-4);
        assertEquals(peak, r.peakOpeningForce, 2e-3 * peak, "peak opening load");
        // Pflanz's force-reduction factor X1 = F_max / (q_s CdS0) < 1 for a finite mass.
        double x1 = peak / (0.5 * rho * vs * vs * cdS);
        assertTrue(x1 > 0.3 && x1 < 1, "X1 " + x1);
    }

    @Test
    void stepSizeIsConverged() {
        File ork = new File("OpenRocket/CSWARCMOD1E.ork");
        assumeTrue(ork.isFile(), "CSWARCMOD1E.ork not in the checkout");
        LaunchTrajectory tr;
        try {
            tr = LaunchTrajectory.simulate(ork, new EnvironmentPoint(3.0, 0.5, 0.1, 0, 15, 1013, LaunchSite.MDRA_SOD_FARM));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        CfdTrajectory.Vehicle v = CfdTrajectory.of(tr);
        CfdTrajectory a = CfdTrajectory.fly("5 ms", v, CfdTrajectory.openRocket(tr), 0.005);
        CfdTrajectory b = CfdTrajectory.fly("1 ms", v, CfdTrajectory.openRocket(tr), 0.001);
        assertEquals(b.apogee, a.apogee, 0.02, "apogee changes by under 2 cm from 5 ms to 1 ms");
        assertEquals(b.flightTime, a.flightTime, 0.02);
        assertEquals(b.descentRate, a.descentRate, 0.005);
    }

    @Test
    void tracerDiffusionKeepsADyeWellMixed() {
        // Zero mean flow and a diffusivity that varies fourfold in x, periodic over [0, 1): an evenly spread dye must
        // stay even. Without the grad K drift the particles would gather where K is low.
        double nu0 = 1e-3;
        FlightView.Sampler f = (x, r) -> {
            double xx = x - Math.floor(x);
            return new double[]{0, 0, nu0 * (1.25 + 0.75 * Math.sin(2 * Math.PI * xx))};
        };
        int n = 20000, bins = 10, steps = 400;
        double dt = 0.02;
        Random rnd = new Random(11);
        double[][] pts = new double[n][2];
        for (int i = 0; i < n; i++) {
            pts[i][0] = rnd.nextDouble();
            pts[i][1] = 5 + rnd.nextDouble();
        }
        for (int s = 0; s < steps; s++)
            for (double[] p : pts) {
                FlightView.tracerStep(p, f, dt, 1e-3, rnd);
                p[0] -= Math.floor(p[0]);
            }
        int[] count = new int[bins];
        for (double[] p : pts) count[Math.min(bins - 1, (int) (p[0] * bins))]++;
        double expect = n / (double) bins, worst = 0;
        for (int c : count) worst = Math.max(worst, Math.abs(c - expect) / expect);
        // Sampling noise alone is about 1/sqrt(2000) = 2.2% per bin.
        assertTrue(worst < 0.08, "largest bin deviation " + worst);
    }

    @Test
    void discreteMomentumIsConserved() {
        // A box of cells around the canopy: the momentum flux and face forces on its surface, plus the residual summed
        // over its cells, must give back the wall force exactly at any iteration, converged or not.
        double rp = 0.16;
        AxiMesh m = LaunchStudy.canopyMesh(rp, 0.6 * rp, 0, true, 10, 1.5e-5, CfdStudy.Density.COARSE, 1.0);
        FvSolver.Settings st = new FvSolver.Settings();
        st.velocity = 10;
        st.nu = 1.5e-5;
        st.maxIterations = 400;
        st.refArea = Math.PI * rp * rp;
        st.refLength = 2 * rp;
        st.relaxU = 0.5;
        st.relaxP = 0.2;
        st.firstOrderIterations = 200;
        FvSolver sol = new FvSolver(m, st);
        sol.solve(null);
        int i1 = 0, i2 = 0, J = 0;
        for (int i = 0; i <= m.ni; i++) {
            if (m.xv[i] <= -4 * rp) i1 = i;
            if (m.xv[i] <= 0.096 + 8 * rp) i2 = i;
        }
        for (int j = 0; j <= m.nj; j++) if (m.rv[m.ni / 2][j] <= 6 * rp) J = j;
        double[] cv = sol.controlVolumeDrag(i1, i2, J);
        assertTrue(Math.abs(cv[1]) > 0.5, "the box holds the canopy: wall force " + cv[1]);
        assertEquals(cv[1], cv[0] + cv[2], 1e-9 * Math.abs(cv[1]), "wall force = box drag + residual inside");
        // The total residual is what the convergence test reads.
        double total = 0;
        for (double r : sol.xMomentumResidual()) total += r;
        assertEquals(Math.abs(total) * 2 * Math.PI / (0.5 * 100 * st.refArea), sol.momentumImbalanceCd(), 1e-12);
    }

    @Test
    void finLeadingEdgeIsResolved() {
        // The first columns at the fin's rounded leading edge must be a small fraction of its radius (t/2), or the
        // stagnation pressure lands on one face and the section carries a spurious pressure drag.
        FinSpec f = new FinSpec();
        f.rootChord = 0.13;
        f.tipChord = 0.055;
        f.span = 0.06;
        f.sweep = 0.055;
        f.thickness = 0.003;
        f.count = 4;
        AxiMesh m = CfdStudy.finSectionMeshFor(f, 48.6, 1.475e-5, CfdStudy.Density.COARSE, 1.0);
        double radius = 0.5 * f.thickness, first = Double.MAX_VALUE;
        for (int i = 0; i < m.ni; i++)
            if (m.xv[i] >= -1e-12 && m.xv[i] < radius) first = Math.min(first, m.xv[i + 1] - m.xv[i]);
        assertTrue(first < 0.01 * radius, "first leading-edge column " + first * 1e6 + " um for a " + radius * 1e3 + " mm radius");
    }
}
