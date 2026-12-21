package com.arc.sim;

import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Flight logs and calibration: a log flown with known drag and parachute factors (written as an altimeter would,
 * with noise, a pad offset and an idle stretch before launch) is read and fitted back to those factors.
 */
class FlightCalTest {

    @Test
    void readsCommonLogShapes() {
        // Jolly Logic style: units in the header, seconds.
        FlightLog a = FlightLog.parse("jl.csv", "Time (s),Altitude (ft),Temp (F)\n" + rows(0, 0.05, 30, (t) -> t < 1 ? 0 : 400 * Math.sin(Math.min(t - 1, 5) / 5 * Math.PI / 2) - Math.max(0, t - 6) * 15, 1, "%.2f,%.1f,70"));
        assertEquals("s", a.detected.timeUnit);
        assertEquals("ft", a.detected.altUnit);
        a.analyse(null, null);
        assertEquals(400 * FlightLog.FT, a.apogeeM, 1.0);
        assertEquals(5.0, a.apogeeTimeS, 0.3);
        assertEquals(15 * FlightLog.FT, a.descentRateMs, 0.3);

        // Eggtimer style: tab separated, a metadata line, milliseconds without a unit, no altitude unit.
        FlightLog b = FlightLog.parse("egg.txt", "Eggtimer Quantum flight 3\nT\tAlt\tVeloc\n"
                + rows(0, 0.1, 25, (t) -> t < 2 ? 0 : Math.min((t - 2) * 60, 300) - Math.max(0, t - 7) * 20, 1000, "%.0f\t%.1f\t0").replace(',', '.'));
        assertEquals(0, b.detected.timeCol);
        assertEquals(1, b.detected.altCol);
        assertEquals("ms", b.detected.timeUnit);
        assertEquals("auto", b.detected.altUnit);

        // Pressure only, in pascals.
        FlightLog c = FlightLog.parse("baro.csv", "millis,pressure_pa\n"
                + rows(0, 0.05, 30, (t) -> 101325 * Math.pow(1 - (t < 1 ? 0 : Math.min(t - 1, 4) * 50 - Math.max(0, t - 5) * 6) / 44330.77, 5.255877), 1000, "%.0f,%.1f"));
        assertEquals("Pa", c.detected.pressureUnit);
        c.analyse(null, null);
        assertEquals(200, c.apogeeM, 2.0);
        assertEquals(6, c.descentRateMs, 0.3);
    }

    @Test
    void fitsBackKnownDragAndParachuteFactors(@TempDir Path tmp) throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3B"));
        EnvironmentPoint env = new EnvironmentPoint(2.0, 0.5, 0.10, 270, 12, 1015, LaunchSite.MDRA_SOD_FARM);
        SimRunner truth = new SimRunner(ork);
        truth.setCalibration(new FlightCal(1.30, 0.80, null));
        truth.setNominalDeployment(true);
        SimRunner.Series s = truth.series(env, 777);
        assertNotNull(s);

        // As an altimeter writes it: 20 Hz, feet with no unit in the header, 1.5 s on the pad at 312 ft MSL, +/-1 ft noise.
        StringBuilder csv = new StringBuilder("time,altitude\n");
        Random rnd = new Random(5);
        for (double t = 0; t < 1.5; t += 0.05) csv.append(String.format(Locale.ROOT, "%.2f,%.1f%n", t, 312 + rnd.nextGaussian()));
        for (double t = 0; t <= s.t[s.t.length - 1]; t += 0.05) {
            double a = FlightLog.interp(s.t, s.alt, t);
            csv.append(String.format(Locale.ROOT, "%.2f,%.1f%n", t + 1.5, 312 + a / FlightLog.FT + rnd.nextGaussian()));
        }
        if (System.getProperty("flightlog.out") != null) Files.writeString(Path.of(System.getProperty("flightlog.out")), csv);
        FlightLog log = FlightLog.parse("flight.csv", csv.toString());

        SimRunner runner = new SimRunner(ork);
        FlightCal.Fit fit = FlightCal.fit(runner, env, log, log.detected.copy(), Double.NaN, null);
        fit.notes.forEach(System.out::println);
        System.out.printf("drag %.3f (true 1.30), chute %.3f (true 0.80); apogee log %.1f m, before %.1f, after %.1f; descent log %.2f, before %.2f, after %.2f; rms %.1f -> %.1f m%n",
                fit.cal.dragFactor, fit.cal.chuteFactor, fit.logApogeeM, fit.simApogeeBeforeM, fit.simApogeeAfterM, fit.logDescentMs,
                fit.simDescentBeforeMs, fit.simDescentAfterMs, fit.rmsBeforeM, fit.rmsAfterM);
        assertEquals("ft", fit.altUnitUsed, "unit settled against the simulation");
        assertEquals(1.30, fit.cal.dragFactor, 0.05);
        assertEquals(0.80, fit.cal.chuteFactor, 0.05);
        assertTrue(fit.rmsAfterM < fit.rmsBeforeM, "the fit tracks the log better");
        assertFalse(fit.dragAtLimit);

        // Saved beside a copy of the rocket, it is picked up by every runner that opens that copy.
        File copy = tmp.resolve("mine.ork").toFile();
        Files.copy(ork.toPath(), copy.toPath());
        fit.cal.save(copy);
        SimRunner again = new SimRunner(copy);
        assertNotNull(again.calibration());
        again.setNominalDeployment(true);
        assertEquals(fit.cal.dragFactor, again.calibration().dragFactor, 1e-9);
        assertEquals(fit.simApogeeAfterM, again.series(env, 101).apogeeM, 3.0);
        File prepared = com.arc.sim.lib.RocketOptions.fromJson(com.arc.sim.lib.Json.map("ballastG", 10.0)).prepare(copy, tmp.toFile(), null);
        assertNotNull(FlightCal.find(prepared), "rocket options carry the calibration to their copy");
    }

    private interface F {
        double at(double t);
    }

    private static String rows(double t0, double dt, double end, F f, double tScale, String fmt) {
        StringBuilder b = new StringBuilder();
        for (double t = t0; t <= end; t += dt) b.append(String.format(Locale.ROOT, fmt, t * tScale, f.at(t))).append('\n');
        return b.toString();
    }
}
