package com.arc.sim.atmo;

import com.arc.sim.LaunchSite;
import com.arc.sim.SimRunner;
import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AtmosphereStudyTest {

    @Test
    void airFormulas() {
        // Saturation pressure: 2339 Pa at 20 C, 4246 Pa at 30 C (steam tables), Magnus-Tetens within about 0.5%.
        assertEquals(2339, AtmosphereStudy.saturationPa(20), 15);
        assertEquals(4246, AtmosphereStudy.saturationPa(30), 25);
        // Humid air is thinner: about 1.5% at 30 C and 100% RH.
        double dry = 101325 / (287.05 * 303.15), wet = AtmosphereStudy.moistDensity(101325, 303.15, 1.0);
        assertTrue(wet < dry);
        assertEquals(0.016, 1 - wet / dry, 0.004);
        // Density altitude of the standard sea-level density is 0, of the standard density at 1000 m is 1000 m.
        assertEquals(0, AtmosphereStudy.densityAltitude(101325 / (287.05 * 288.15)), 0.01);
        double[] isa = AtmosphereStudy.isa(1000);
        assertEquals(1000, AtmosphereStudy.densityAltitude(isa[1] / (287.05 * isa[0])), 0.5);
        // Standard atmosphere at 1000 m: 281.65 K, 89875 Pa.
        assertEquals(281.65, isa[0], 0.01);
        assertEquals(89875, isa[1], 5);
        assertEquals(89875, AtmosphereStudy.stationPressure(101325, 1000), 5);
    }

    @Test
    void hotHumidThinAirFliesHigher() throws Exception {
        SimRunner runner = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        AtmosphereStudy.Options o = new AtmosphereStudy.Options();
        o.tempC = 32;
        o.pressureMbar = 1005;
        o.humidityPct = 90;
        o.windMs = 4;
        o.forecast = false;
        o.seeds = 3;
        AtmosphereStudy.Result r = AtmosphereStudy.run(runner, LaunchSite.MDRA_SOD_FARM, o, null);
        assertEquals(4, r.steps.size());
        for (AtmosphereStudy.Step s : r.steps) System.out.printf("%s: %.1f m, %.1f s (%s)%n", s.name, s.apogeeM, s.timeS, s.detail);
        System.out.printf("density %.4f, dry %.4f, density altitude %.0f m%n", r.moistDensity, r.dryDensity, r.densityAltitudeM);
        assertTrue(r.steps.get(1).apogeeM > r.steps.get(0).apogeeM, "hot, low pressure air is thinner");
        assertTrue(r.steps.get(2).apogeeM > r.steps.get(1).apogeeM, "humid air is thinner still");
        assertTrue(r.steps.get(3).apogeeM < r.steps.get(2).apogeeM, "wind costs apogee");
        assertTrue(r.densityAltitudeM > 500, "hot humid day: density altitude well above the field");
    }
}
