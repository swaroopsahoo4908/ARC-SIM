package com.arc.sim.cfd;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActiveFinTest {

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
}
