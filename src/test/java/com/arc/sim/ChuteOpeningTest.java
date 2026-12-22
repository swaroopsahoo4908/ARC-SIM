package com.arc.sim;

import com.arc.sim.lib.Designs;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.simulation.FlightDataBranch;
import info.openrocket.core.simulation.FlightDataType;
import info.openrocket.core.simulation.FlightEvent;
import org.junit.jupiter.api.Test;

import java.util.List;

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

    /**
     * The opening load on the flight record against an independent fine integration of the same canopy law: straight-line
     * flight with gravity from the recorded state at deployment, mass and air density, drag area CdS x^6 over t_f.
     */
    @Test
    void openingLoadMatchesAFineIntegration() throws Exception {
        for (String id : new String[]{"MOD3B", "MOD2B"}) {
            SimRunner r = new SimRunner(Designs.extract(Designs.byId(id)));
            r.setSeed(3L);
            FlightDataBranch b = r.simulateData(new EnvironmentPoint(0, 0, 0, 270, 15, 1000, LaunchSite.MDRA_SOD_FARM)).getBranch(0);
            double td = b.getFirstEvent(FlightEvent.Type.RECOVERY_DEVICE_DEPLOYMENT).getTime();
            List<Double> t = b.get(FlightDataType.TYPE_TIME), drag = b.get(FlightDataType.TYPE_DRAG_FORCE), mass = b.get(FlightDataType.TYPE_MASS),
                    v = b.get(FlightDataType.TYPE_VELOCITY_TOTAL), vz = b.get(FlightDataType.TYPE_VELOCITY_Z),
                    p = b.get(FlightDataType.TYPE_AIR_PRESSURE), tk = b.get(FlightDataType.TYPE_AIR_TEMPERATURE);
            int i0 = 0;
            while (t.get(i0) < td - 1e-9) i0++;
            double peak = 0, tPeak = 0, longest = 0;
            Parachute chute = null;
            for (var c : r.getDocument().getRocket()) if (c instanceof Parachute q) chute = q;
            assertNotNull(chute);
            double cds = chute.getCD() * chute.getArea(), tf = ChuteOpening.fillTime(chute.getDiameter(), v.get(i0));
            for (int i = i0; i < t.size() && t.get(i) < td + 2; i++) {
                if (drag.get(i) > peak) {
                    peak = drag.get(i);
                    tPeak = t.get(i) - td;
                }
                if (t.get(i) < td + tf) longest = Math.max(longest, t.get(i + 1) - t.get(i));
            }
            double rho = p.get(i0) / (287.05 * tk.get(i0)), m = mass.get(i0), w = vz.get(i0), u = Math.sqrt(Math.max(0, v.get(i0) * v.get(i0) - w * w));
            double dt = 1e-5, best = 0, bestT = 0;
            for (double x = 0; x < 2; x += dt) {
                double sp = Math.hypot(u, w), d = 0.5 * rho * sp * sp * cds * Math.max(0.05, Math.min(1, Math.pow(x / tf, 6)));
                if (d > best) {
                    best = d;
                    bestT = x;
                }
                u -= d / m * u / sp * dt;
                w -= (d / m * w / sp + 9.80) * dt;
            }
            System.out.printf("%s opening: V %.1f m/s, fill %.3f s, longest step %.1f ms; peak %.2f N at %.3f s, fine integration %.2f N at %.3f s%n",
                    id, v.get(i0), tf, longest * 1000, peak, tPeak, best, bestT);
            assertTrue(longest <= tf / 50, "steps stay short while the canopy fills: " + longest);
            assertEquals(best, peak, 0.03 * best);
            assertEquals(bestT, tPeak, 0.02);
        }
    }

    @Test
    void finiteMassClosedForm() {
        // No gravity: 1/v = 1/v0 + rho CdS tf x^7 / (14 m), so D(x) is known exactly (Pflanz; j = 6).
        double rho = 1.2, cds = 0.2, m = 0.6, v0 = 18, tf = 0.25, dt = 1e-5, v = v0;
        for (int i = 0; i * dt < tf; i++) v -= 0.5 * rho * v * v * cds * Math.pow((i + 0.5) * dt / tf, 6) / m * dt;
        assertEquals(1 / (1 / v0 + rho * cds * tf / (14 * m)), v, 1e-3);
        assertEquals(1, ChuteOpening.fraction(1));
        assertEquals(Math.pow(0.8, 6), ChuteOpening.fraction(0.8), 1e-12);
        assertEquals(0.05, ChuteOpening.fraction(0.3));
    }
}
