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

    /** Weather pulls are sea-level pressure; the pad's own is what flies, and OpenRocket's air must match ours there. */
    @Test
    void padPressureFromAWeatherPull() throws Exception {
        com.arc.sim.WeatherClient.Reading w = new com.arc.sim.WeatherClient.Reading("x", 0, 0, 0, 10, 1018, "clear", java.time.Instant.now());
        double alt = com.arc.sim.LaunchSite.SPAAR_LANCASTER.altitudeM;
        double pad = w.atPad(alt).pressureMbar;
        assertEquals(1018 * Math.pow(1 - 0.0065 * alt / 288.15, 5.2559), pad, 0.01);
        assertEquals(1018, w.atPad(0).pressureMbar, 0);
        // NWS Denver, 14 Dec 2026: 832.1 mb at 1655.4 m, altimeter setting 1016.3 mb.
        assertEquals(832.121, AtmosphereStudy.stationPressure(101625.6, 1655.37) / 100, 1.0);
        com.arc.sim.SimRunner r = new com.arc.sim.SimRunner(com.arc.sim.lib.Designs.extract(com.arc.sim.lib.Designs.byId("MOD3B")));
        r.setSeed(1L);
        var b = r.simulateData(new com.arc.sim.EnvironmentPoint(0, 0, 0, 270, 10, pad, com.arc.sim.LaunchSite.SPAAR_LANCASTER)).getBranch(0);
        var z = b.get(info.openrocket.core.simulation.FlightDataType.TYPE_ALTITUDE);
        var p = b.get(info.openrocket.core.simulation.FlightDataType.TYPE_AIR_PRESSURE);
        var tk = b.get(info.openrocket.core.simulation.FlightDataType.TYPE_AIR_TEMPERATURE);
        double worst = 0;
        for (int i = 0; i < z.size(); i++) {
            if (Double.isNaN(p.get(i)) || Double.isNaN(tk.get(i))) continue;
            double mine = AtmosphereStudy.densityAt(pad * 100, 283.15, Math.max(0, z.get(i)), 1), theirs = p.get(i) / (287.05 * tk.get(i));
            worst = Math.max(worst, Math.abs(mine / theirs - 1));
        }
        System.out.printf("pad %.1f mbar; density against OpenRocket's over the flight: worst %.3f%%%n", pad, worst * 100);
        assertTrue(worst < 0.003, "density " + worst);
    }
}
