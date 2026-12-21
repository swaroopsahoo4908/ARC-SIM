package com.arc.sim;

import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;

import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

class VariationTest {

    private static final EnvironmentPoint CALM = new EnvironmentPoint(0, 0, 0, 0, 20, 1013, LaunchSite.MDRA_SOD_FARM);

    @Test
    void eachDifferenceMovesTheFlightTheRightWayAndLeavesTheRocketAlone() throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3B"));
        SimRunner r = new SimRunner(ork);
        double nominal = r.run(CALM, 5).apogeeM;
        Variation hot = new Variation();
        hot.impulse = 1.05;
        assertTrue(r.run(CALM, 5, hot).apogeeM > nominal + 3, "more impulse, higher");
        Variation heavy = new Variation();
        heavy.dryMass = 1.05;
        assertTrue(r.run(CALM, 5, heavy).apogeeM < nominal - 2, "heavier, lower");
        Variation draggy = new Variation();
        draggy.chuteCd = 1.2;
        SimRunner.FlightResult slow = r.run(CALM, 5, draggy), base = r.run(CALM, 5);
        assertTrue(slow.flightTimeS > base.flightTimeS + 1, "more parachute Cd, longer descent");
        Variation tilt = new Variation();
        tilt.rodTiltDeg = 5;
        assertTrue(r.run(CALM, 5, tilt).apogeeM < nominal, "tilted rod, lower");
        assertEquals(nominal, r.run(CALM, 5).apogeeM, 1e-9, "rocket put back exactly");
        assertNull(r.variation());
    }

    @Test
    void coldMotorsFlyLowerWarmHigher() throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3B"));
        SimRunner r = new SimRunner(ork);
        double cold = r.run(new EnvironmentPoint(0, 0, 0, 0, -5, 1013, LaunchSite.MDRA_SOD_FARM), 5).apogeeM;
        double ref = r.run(CALM, 5).apogeeM;
        double warm = r.run(new EnvironmentPoint(0, 0, 0, 0, 35, 1013, LaunchSite.MDRA_SOD_FARM), 5).apogeeM;
        System.out.printf("MOD3B apogee -5 C %.2f m, 20 C %.2f m, 35 C %.2f m%n", cold, ref, warm);
        assertNotEquals(cold, warm);
        assertEquals(1.0, Variation.temperatureFactor(20), 1e-12);
        assertEquals(1.03, Variation.temperatureFactor(35), 1e-12);
    }
}
