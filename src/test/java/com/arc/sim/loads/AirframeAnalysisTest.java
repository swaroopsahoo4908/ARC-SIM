package com.arc.sim.loads;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.LaunchSite;
import com.arc.sim.SimRunner;
import com.arc.sim.lib.Designs;
import info.openrocket.core.aerodynamics.BarrowmanCalculator;
import info.openrocket.core.aerodynamics.FlightConditions;
import info.openrocket.core.logging.WarningSet;
import info.openrocket.core.rocketcomponent.FlightConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AirframeAnalysisTest {

    @Test
    void bucklingAndHalving() {
        // 66 mm tube, 0.84 mm wall, PLA: classical 2160 * t/R * 0.616, knockdown 1 - 0.901 (1 - e^(-sqrt(R/t)/16)).
        double r = 0.033 - 0.00042, t = 0.00084;
        double classical = 2160 * t / r / Math.sqrt(3 * (1 - 0.35 * 0.35));
        double phi = Math.sqrt(r / t) / 16;
        assertEquals((1 - 0.901 * (1 - Math.exp(-phi))) * classical, AirframeAnalysis.bucklingStress(2160, 0.35, r, t), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, AirframeAnalysis.halvingCycles(0));
        assertEquals(0, AirframeAnalysis.halvingCycles(1.2));
        assertEquals(Math.log(2) * Math.sqrt(1 - 0.01) / (2 * Math.PI * 0.1), AirframeAnalysis.halvingCycles(0.1), 1e-12);
    }

    @Test
    void mod3bLoadsAndStability() throws Exception {
        SimRunner runner = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        EnvironmentPoint env = new EnvironmentPoint(4.0, 1.0, 0.1, 270, 15, 1013, LaunchSite.MDRA_SOD_FARM);
        AirframeAnalysis.Options o = new AirframeAnalysis.Options();
        AirframeAnalysis.Result r = AirframeAnalysis.run(runner, env, o);
        FlightConfiguration cfg = runner.getDocument().getRocket().getFlightConfiguration(runner.getDocument().getSimulation(0).getFlightConfigurationId());
        FlightConditions fc = new FlightConditions(cfg);
        fc.setMach(0.1);
        fc.setAOA(Math.toRadians(1));
        double cpTotal = new BarrowmanCalculator().getCP(cfg, fc, new WarningSet()).x;
        System.out.printf("CNa %.2f /rad, CP parts %.1f mm vs total %.1f mm, length %.0f mm, launch %.1f g%n", r.cnAlpha, r.cpBarrowmanM * 1000, cpTotal * 1000, r.lengthM * 1000, r.launchMassKg * 1000);
        assertEquals(cpTotal, r.cpBarrowmanM, 0.002, "component centres of pressure add up to the rocket's");
        assertTrue(r.closure < 0.02, "bending moment closes at the tail: " + r.closure);
        assertNotNull(r.weakest);
        AirframeAnalysis.Station w = r.weakest;
        System.out.printf("weakest %s at %.0f mm: M %.2f N m, N %.1f N, tension %.2f MPa (MS %.2f), comp %.2f MPa vs allowable %.2f MPa (MS %.2f) at t=%.2f%n",
                w.part, w.x * 1000, w.maxBendingNm, w.maxAxialN, w.tensionMPa, w.tensionMargin, w.compressionMPa, w.compressionAllowMPa, w.bucklingMargin, w.tWorst);
        double maxM = 0, maxN = 0;
        for (AirframeAnalysis.Station s : r.stations) { maxM = Math.max(maxM, s.maxBendingNm); maxN = Math.max(maxN, s.maxAxialN); }
        System.out.printf("max bending %.2f N m, max axial %.1f N%n", maxM, maxN);
        assertTrue(maxM > 0.01 && maxM < 50, "bending " + maxM);
        assertTrue(maxN > 1 && maxN < 300, "axial " + maxN);
        for (AirframeAnalysis.FinLoad f : r.fins) System.out.printf("fin %s x%d: %.2f N, root %.3f N m, %.2f MPa (MS %.2f) at t=%.2f%n", f.name, f.count, f.forceN, f.rootMomentNm, f.stressMPa, f.margin, f.t);
        assertFalse(r.fins.isEmpty());
        System.out.printf("rail exit %.2f s %.1f m/s alpha %.1f deg; fn %.2f Hz zeta %.3f; burnout fn %.2f zeta %.3f; min zeta %.3f at %.2f; wind turn %.1f deg, max tilt %.1f%n",
                r.railExitT, r.railExitV, r.railExitAlphaDeg, r.fnRail, r.zetaRail, r.fnBurnout, r.zetaBurnout, r.minZeta, r.tMinZeta, r.windTurnDeg, r.maxTiltDeg);
        assertTrue(r.fnRail > 0.5 && r.fnRail < 30, "rail frequency " + r.fnRail);
        assertTrue(r.zetaRail > 0 && r.zetaRail < 2, "rail damping " + r.zetaRail);
        assertNotNull(r.gustRail);
        assertEquals(Math.toDegrees(Math.atan(o.gustMs / r.railExitV)), r.gustRail[0], 0.5);
        for (String n : r.notes) System.out.println("note: " + n);
        assertTrue(r.windTurnDeg >= 0 && r.windTurnDeg < 45, "wind turn " + r.windTurnDeg);
        for (AirframeAnalysis.Station s : r.stations) {
            if (Double.isNaN(s.compressionAllowMPa)) continue;
            assertTrue(s.compressionAllowMPa <= o.tubeStrengthMPa + 1e-9);
        }
    }
}
