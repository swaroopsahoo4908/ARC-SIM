package com.arc.sim;

import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChuteOpeningTest {

    @Test
    void numbers() {
        assertEquals(0.5, ChuteOpening.delaySd(6), 1e-12);
        assertEquals(0.6, ChuteOpening.delaySd(9), 1e-12);
        assertEquals(1.0, ChuteOpening.delaySd(20), 1e-12);
        assertEquals(8 * 0.6096 / 15, ChuteOpening.fillTime(0.6096, 15), 1e-12);
    }

    @Test
    void openingScattersTheFlightTime() throws Exception {
        SimRunner r = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        EnvironmentPoint env = new EnvironmentPoint(2.0, 0.5, 0.1, 270, 15, 1013, LaunchSite.MDRA_SOD_FARM);
        AppConfig.get().setField(ChuteOpening.SETTING, "false");
        double off, apOff;
        try {
            SimRunner.FlightResult f = r.run(env, 3);
            off = f.flightTimeS;
            apOff = f.apogeeM;
        } finally {
            AppConfig.get().setField(ChuteOpening.SETTING, "true");
        }
        double min = 1e9, max = -1e9;
        for (long s = 3; s < 11; s++) {
            SimRunner.FlightResult f = r.run(env, s);
            assertTrue(f.ok);
            min = Math.min(min, f.flightTimeS);
            max = Math.max(max, f.flightTimeS);
            if (s == 3) {
                assertEquals(apOff, f.apogeeM, 20.0, "an early or late ejection moves apogee only a little");
                assertNotEquals(off, f.flightTimeS);
            }
        }
        System.out.printf("opening off %.2f s (apogee %.1f m); on %.2f-%.2f s%n", off, apOff, min, max);
        assertTrue(max - min > 0.05, "ejection scatter varies the flight time");
        assertTrue(max - min < 6, "but not wildly");
    }
}
