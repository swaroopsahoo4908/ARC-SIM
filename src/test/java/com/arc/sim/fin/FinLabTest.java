package com.arc.sim.fin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FinLabTest {

    @Test
    void panelMethodSlopesSitNearThinAerofoilTheory() {
        // Thickness raises the inviscid slope a little above 2 pi; a 12% section by about 10%.
        double plate = new PanelMethod2D(new FinSection(FinSection.Kind.FLAT_PLATE, 0.06, 0.45), 200).liftSlope();
        double n12 = new PanelMethod2D(new FinSection(FinSection.Kind.NACA00, 0.12, 0.45), 200).liftSlope();
        assertEquals(2 * Math.PI, plate, 0.15 * 2 * Math.PI);
        assertEquals(6.94, n12, 0.1);
    }

    @Test
    void oGridHasNoFoldedCells() {
        for (FinSection s : FinSection.wyvernSet(40, 0.45)) {
            OMesh2D m = new OMesh2D(s, 0.04, 160, 72, 4e-5, 25);
            assertTrue(m.minAreaRatio() > 0, s.name);
            assertTrue(m.maxNonOrthogonality() < 85, s.name);
        }
    }

    @Test
    void theodorsenReferenceMatchesTheExactSolution() {
        // Pitch about the quarter chord. Exact |CL/alpha| and phase from C(k) with Bessel functions:
        // k = 0.2: 4.759 at +4.3 deg; k = 0.5: 4.581 at +33.1 deg. Jones' fit of C(k) is within about 2%.
        double[][] cases = {{0.2, 4.759, 4.3}, {0.5, 4.581, 33.1}};
        for (double[] c : cases) {
            AerofoilStudy.Config cfg = new AerofoilStudy.Config();
            cfg.hinge = 0.25;
            cfg.motion = AerofoilStudy.Motion.SINE;
            cfg.frequency = c[0] * cfg.velocity / (Math.PI * cfg.chord());
            cfg.amplitudeDeg = 1;
            cfg.cycles = 6;
            AerofoilStudy.DynamicResult r = new AerofoilStudy.DynamicResult();
            r.cfg = cfg;
            java.util.function.DoubleUnaryOperator law = AerofoilStudy.law(cfg, 0);
            double dt = 1 / cfg.frequency / 400;
            for (int k = 1; k <= 6 * 400; k++) {
                AerofoilSolver.Sample s = new AerofoilSolver.Sample();
                s.time = k * dt;
                s.delta = law.applyAsDouble(s.time);
                s.deltaRate = (law.applyAsDouble(s.time + 1e-7) - law.applyAsDouble(s.time - 1e-7)) / 2e-7;
                r.samples.add(s);
            }
            AerofoilStudy.reference(r);
            AerofoilStudy.harmonic(r);
            assertEquals(c[1], r.refAmplitude, 0.025 * c[1], "k = " + c[0]);
            assertEquals(c[2], r.refPhaseDeg, 1.5, "k = " + c[0]);
        }
    }

    @Test
    void servoMoveReachesItsTargetAtTheSlewRate() {
        double a = Math.toRadians(10), slew = Math.toRadians(600);
        double T = a / slew;
        assertEquals(0, AerofoilStudy.slewed(0, 0, a, slew), 1e-12);
        assertEquals(a / 2, AerofoilStudy.slewed(T / 2, 0, a, slew), 1e-9);
        assertEquals(a, AerofoilStudy.slewed(T, 0, a, slew), 1e-12);
        // Monotonic
        double prev = -1;
        for (int k = 0; k <= 100; k++) {
            double v = AerofoilStudy.slewed(T * k / 100, 0, a, slew);
            assertTrue(v >= prev - 1e-15);
            prev = v;
        }
    }

    @Test
    void solverStaysFiniteAndSymmetricAtZeroDeflection() {
        AerofoilStudy.Config cfg = new AerofoilStudy.Config();
        cfg.density = 0;
        OMesh2D m = AerofoilStudy.mesh(cfg);
        AerofoilSolver s = new AerofoilSolver(m, AerofoilStudy.settings(cfg, false), 0);
        AerofoilSolver.Sample q = null;
        for (int k = 0; k < 30; k++) q = s.step(0.25 * cfg.convective(), t -> 0);
        assertTrue(Double.isFinite(q.cd) && q.cd > 0.01 && q.cd < 0.3, "CD " + q.cd);
        assertEquals(0, q.cn, 0.01);
    }

    @Test
    void vortexLatticeReproducesTheTextbookSweptWing() {
        // Bertin and Smith, Aerodynamics for Engineers, example 7.2: AR 5, untapered, 45 deg sweep, one chordwise and
        // four spanwise panels per side: CL_alpha = 0.0601 per degree.
        VortexLattice.Result r = VortexLattice.solve(z -> z, z -> z + 1, 2.5, 2.5, 1, 1, 4, 1e5);
        assertEquals(0.0601, r.cnAlpha * Math.PI / 180, 0.0003);
    }

    @Test
    void vortexLatticeDeltaWingIsConvergedAndBelowSlenderTheory() {
        // Delta of aspect ratio 1 (root 60, half-span 15): an independent numpy implementation gives 1.29 /rad at
        // 24 x 100 panels; slender-wing theory (pi AR / 2 = 1.571) is the upper bound.
        VortexLattice.Result r = VortexLattice.solve(z -> 60 * z / 15, z -> 60, 15, 450, 40, 12, 40, 1e5);
        assertEquals(1.293, r.cnAlpha, 0.01);
        assertTrue(r.cnAlpha < Math.PI / 2);
    }

    @Test
    void finMeshIsValidForAllSections() {
        for (FinSection.Kind kind : FinSection.Kind.values()) {
            double t = kind == FinSection.Kind.FLAT_PLATE ? 0.0024 : 0.06;
            FinPlanform f = new FinPlanform(kind, t, 0.06, 0.03, 0.45);
            FinMesh3D m = new FinMesh3D(f, FinMesh3D.Spec.preset(0, false));
            for (int c = 0; c < m.nc; c++) assertTrue(m.vol[c] > 0, kind + " cell " + c);
            // Both faces of the planform are wall faces: wetted area at least twice the planform.
            assertTrue(m.wettedArea() > 2 * f.area() * 0.99, kind.toString());
            // Outside the chord, neighbouring layers line up (same x at the same i).
            int i = m.ni - 3;
            assertEquals(m.vx[m.vid(i, 0, m.kTip)], m.vx[m.vid(i, 0, m.kTip - 1)], 1e-9);
        }
    }

    @Test
    void solver3DIsStableAndSymmetricAtZeroDeflection() {
        FinPlanform f = new FinPlanform(FinSection.Kind.DOUBLE_WEDGE, 0.06, 0.06, 0.03, 0.45);
        FinMesh3D m = new FinMesh3D(f, FinMesh3D.Spec.preset(0, false));
        FinSolver3D.Settings st = new FinSolver3D.Settings();
        st.outerIterations = 4;
        st.continuityTol = 1e-4;
        FinSolver3D s = new FinSolver3D(m, st, 0);
        FinSolver3D.Sample q = null;
        for (int k = 0; k < 12; k++) q = s.step(0.25 * 0.06 / 11, t -> 0);
        assertTrue(Double.isFinite(q.ca) && q.ca > 0.005 && q.ca < 0.1, "CA " + q.ca);
        assertEquals(0, q.cn, 1e-3);
        assertTrue(q.continuity < 1e-2, "continuity " + q.continuity);
    }

    @Test
    void transitionModelLowersZeroLiftDrag() {
        // SA-BCM keeps the leading part of the boundary layer laminar, so the drag of a 12% section at 1e6 must drop
        // well below the fully turbulent value.
        double[] cd = new double[2];
        for (int m = 0; m < 2; m++) {
            AerofoilStudy.Config cfg = new AerofoilStudy.Config();
            cfg.kind = FinSection.Kind.NACA00;
            cfg.thickness = 0.12;
            cfg.hinge = 0.25;
            cfg.density = 0;
            cfg.turbulent = true;
            cfg.transition = m == 1;
            cfg.tu = 0.1;
            cfg.nu = cfg.velocity * cfg.chord() / 1e6;
            OMesh2D mesh = AerofoilStudy.mesh(cfg);
            AerofoilSolver.Settings st = AerofoilStudy.settings(cfg, false);
            AerofoilSolver s = new AerofoilSolver(mesh, st, 0);
            AerofoilSolver.Sample q = null;
            for (int k = 0; k < 120; k++) q = s.step(0.25 * cfg.convective(), t -> 0);
            cd[m] = q.cd;
        }
        assertTrue(cd[1] < 0.85 * cd[0], "SA " + cd[0] + ", SA-BCM " + cd[1]);
    }
}
