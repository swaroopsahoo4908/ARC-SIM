package com.arc.sim;

import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WindsAloftTest {

    static final String SAMPLE = "{\"elevation\":100.0,\"hourly\":{\"time\":[\"2026-12-21T12:00\"],"
            + "\"wind_speed_10m\":[3.0],\"wind_direction_10m\":[270],\"wind_speed_80m\":[6.0],\"wind_direction_80m\":[280],"
            + "\"wind_speed_120m\":[7.0],\"wind_direction_120m\":[285],\"wind_speed_180m\":[8.0],\"wind_direction_180m\":[290],"
            + "\"wind_speed_1000hPa\":[5.0],\"wind_direction_1000hPa\":[275],\"geopotential_height_1000hPa\":[150.0],"
            + "\"wind_speed_975hPa\":[10.0],\"wind_direction_975hPa\":[300],\"geopotential_height_975hPa\":[420.0],"
            + "\"wind_speed_950hPa\":[12.0],\"wind_direction_950hPa\":[310],\"geopotential_height_950hPa\":[640.0]}}";

    @Test
    void parsesHeightsAndPressureLevelsAboveGround() {
        WindsAloft.Profile p = WindsAloft.parse(SAMPLE, "test");
        assertNotNull(p);
        // 1000 hPa sits at 50 m above ground (below the 180 m level), so it is left out.
        assertArrayEquals(new double[]{10, 80, 120, 180, 320, 540}, p.heightM, 1e-9);
        assertEquals(3.0, p.surfaceSpeed(), 1e-9);
        double[] mid = p.at(100);
        assertTrue(mid[0] > 6 && mid[0] < 7);
        assertTrue(mid[1] > 280 && mid[1] < 285);
        assertEquals(12.0, p.at(5000)[0], 1e-9);
    }

    @Test
    void windsAloftChangeTheFlightAndScaleWithTheSurfaceWind() throws Exception {
        SimRunner r = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        EnvironmentPoint env = new EnvironmentPoint(3.0, 0.5, 0.1, 270, 15, 1013, LaunchSite.MDRA_SOD_FARM);
        double power = r.run(env, 9).flightTimeS;
        r.setWindsAloft(WindsAloft.parse(SAMPLE, "test"));
        SimRunner.Details aloft = r.runDetailed(env, 9);
        assertTrue(aloft.result.ok);
        assertNotEquals(power, aloft.result.flightTimeS, "a different wind profile flies differently");
        // Calm at the surface scales the whole forecast profile down to calm.
        EnvironmentPoint calm = new EnvironmentPoint(0, 0, 0, 270, 15, 1013, LaunchSite.MDRA_SOD_FARM);
        SimRunner plain = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        assertEquals(plain.run(calm, 9).apogeeM, r.run(calm, 9).apogeeM, 1e-6);
    }
}
