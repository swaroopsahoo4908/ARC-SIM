package com.arc.sim;

import com.arc.sim.lib.DefaultRocket;
import com.arc.sim.lib.Json;
import com.arc.sim.lib.RocketOptions;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The Setup Finder, the launch hours it uses, and Launch Day's windy-day card. */
class SetupSearchTest {

    private static final ArcScore.Targets ARC = ArcScore.Targets.arc2027();

    @Test
    void everyLaunchHourHasItsOwnWeather() {
        for (int h = LateMarch.FIRST_HOUR; h <= LateMarch.LAST_HOUR; h++) {
            assertTrue(LateMarch.all(h).size() >= 237, h + ": " + LateMarch.all(h).size());
            int n = LateMarch.flyable(h).size();
            assertTrue(n >= 185 && n <= 208, h + ": " + n);
        }
        assertEquals("Late March, 2 pm, SPAAR Lancaster", LateMarch.LABEL);
        assertEquals("12 pm", LateMarch.clock(12));
        assertEquals(LateMarch.HOUR, LateMarch.hour(3), "no weather on file at 3 am");
        // Mornings are calmer at the ground, but the wind at 240 m is already up, and its gusts don't grow with it.
        LateMarch.Afternoon seven = LateMarch.typical(7), two = LateMarch.typical();
        assertTrue(seven.windMs() < 0.65 * two.windMs());
        double[] up = LateMarch.profile(7).at(240);
        assertTrue(up[0] > 3 * seven.windMs(), "7 am at 240 m: " + up[0]);
        assertTrue(LateMarch.profile(7).gustRatioAt(240) < 1);
        assertNull(LateMarch.profile().gustRatio);
        assertEquals(20, LateMarch.profile(20).surfaceDir() - LateMarch.profile().surfaceDir() + 20, 1e-9, "an hour not on file is 2 pm");
    }

    @Test
    void daysAreSpreadOverTheWinds() {
        List<LateMarch.Afternoon> days = LateMarch.flyable();
        int[] idx = SetupSearch.spread(days, 24);
        assertEquals(24, idx.length);
        assertEquals(24, java.util.Arrays.stream(idx).distinct().count());
        double last = -1;
        for (int i : idx) {
            assertTrue(days.get(i).windMs() >= last);
            last = days.get(i).windMs();
        }
        assertEquals(days.size(), SetupSearch.spread(days, 999).length);
    }

    @Test
    void scoresBetweenTheWeightsFlown() {
        SetupSearch.Grid g = new SetupSearch.Grid();
        g.g = new double[]{0, 100};
        g.apogeeM = new double[][]{{1000 * ArcScore.FT, 900 * ArcScore.FT}, {800 * ArcScore.FT, Double.NaN}};
        g.timeS = new double[][]{{42, 38}, {38, Double.NaN}};
        // Half way: day 1 is 900 ft in 40 s (100 points); day 2 has a failed flight on one side, so it counts as one.
        assertArrayEquals(new double[]{(100 + LateMarch.FAILED_SCORE) / 2, 0.5, 900 * ArcScore.FT, 40}, g.at(50, ARC), 1e-9);
        assertEquals((200 + 4 * 2 + 100) / 2.0, g.at(0, ARC)[0], 1e-9);
    }

    @Test
    void spacerCountsOnlyWithShortMotors() throws Exception {
        SimRunner r = new SimRunner(DefaultRocket.tempCopy());
        Rocket rocket = r.getDocument().getRocket();
        assertEquals(0.0054, spacer(rocket).getComponentMass(), 1e-9);
        RocketOptions.fromJson(Json.map("motor", "Estes F15", "delayS", 4)).applyTo(r.getDocument());
        assertEquals(0, spacer(rocket).getComponentMass(), 1e-9);
        RocketOptions.fromJson(Json.map("motor", "AeroTech F42T", "delayS", 4)).applyTo(r.getDocument());
        assertEquals(0.0054, spacer(rocket).getComponentMass(), 1e-9);
        assertEquals(List.of(RocketComponents.findNoseBallast(rocket)), RocketComponents.findBallastComponents(rocket), "the solvers move the nickels");
        assertEquals(List.of("AeroTech F20W", "AeroTech F42T", "Estes F15").stream().sorted().toList(),
                SetupSearch.motorsIn(new SimRunner(DefaultRocket.tempCopy()).getDocument().getRocket()).stream().sorted().toList());
    }

    private static MassComponent spacer(Rocket rocket) {
        for (RocketComponent c : rocket) if (c instanceof MassComponent m && c.getName().startsWith(RocketComponents.MOTOR_SPACER)) return m;
        throw new AssertionError("no spacer");
    }

    @Test
    void findsTheDefaultRocketsOwnSetup(@TempDir File dir) throws Exception {
        SetupSearch.Options o = new SetupSearch.Options();
        o.motors = List.of("AeroTech F20W", "Estes D12");
        o.chutesIn = new double[]{18};
        SetupSearch.Result r = SetupSearch.run(DefaultRocket.tempCopy(), o, dir, null);
        assertEquals(1, r.best.size());
        assertTrue(r.notes.get(0).startsWith("Estes D12 left out: it is 24 mm"), r.notes.toString());
        SetupSearch.Setup s = r.best.get(0);
        assertEquals(4, s.delayS, 1e-9);
        assertEquals(65, s.noseG, 10.01);
        assertEquals(0, s.noseG % 5, 1e-9);
        assertTrue(s.liftoffG <= 645 && s.check.railMarginCal >= 1 && s.check.scoreMean < 35, r.text());
        assertEquals(190, s.check.flights + s.check.failed);
        SimRunner saved = new SimRunner(r.saved);
        assertEquals(s.noseG / 1000, RocketComponents.findNoseBallast(saved.getDocument().getRocket()).getComponentMass(), 1e-9);
        assertEquals("AeroTech F20W/L-4", saved.motorLabel());
    }

    @Test
    void windCardTakesWeightOutAsTheWindRises() throws Exception {
        SimRunner r = new SimRunner(DefaultRocket.tempCopy());
        WindCard.Result c = WindCard.run(r, LateMarch.typical().env(), ARC, 0.600, 6, null);
        assertEquals(600, c.liftoffG, 1e-6);
        assertEquals(78, c.nowG, 1, "13 g over the file is taken to be in the nose");
        assertEquals(5, c.rows.size());
        assertTrue(c.rows.get(0).ballastG >= c.rows.get(2).ballastG && c.rows.get(2).ballastG > c.rows.get(4).ballastG);
        for (WindCard.Row w : c.rows) {
            assertEquals(0, Math.abs(w.changeG) % 5, 1e-6);
            assertTrue(w.p.spread.scoreMean < 45, w.mph + " mph: " + w.p.spread.scoreMean);
        }
        assertEquals("go", c.rows.get(0).level);
        assertEquals("caution", c.rows.get(4).level, "gusts over 20 mph");
        assertFalse(c.always.isEmpty());
        assertEquals(c.nowG / 1000, RocketComponents.findNoseBallast(r.getDocument().getRocket()).getComponentMass(), 1e-9, "left as it came");
    }
}
