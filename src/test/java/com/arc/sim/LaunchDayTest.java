package com.arc.sim;

import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;

import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

/** Launch Day on a bundled ARC design: scores, ballast, checks; and the ARC score formula. */
class LaunchDayTest {

    @Test
    void arcScoreFormula() {
        ArcScore.Targets t = ArcScore.Targets.arc2027();
        assertEquals(0, t.score(800 * ArcScore.FT, 38.5), 1e-9);
        assertEquals(12 + 4 * 1.5, t.score(812 * ArcScore.FT, 41.5), 1e-9);
        assertEquals(30 + 4 * 2, t.score(770 * ArcScore.FT, 35), 1e-9);
        double[] s = ArcScore.windScales(50, 3);
        for (double x : s) assertTrue(x >= 1 - 2 * ArcScore.WIND_SD - 1e-12 && x <= 1 + 2 * ArcScore.WIND_SD + 1e-12);
        assertArrayEquals(s, ArcScore.windScales(50, 3), "same base seed, same factors");
    }

    @Test
    void findsBallastForTheTargetWithASpread() throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3B"));
        SimRunner runner = new SimRunner(ork);
        EnvironmentPoint env = new EnvironmentPoint(3.0, 1.0, 0.15, 270, 12, 1015, LaunchSite.MDRA_SOD_FARM);
        ArcScore.Targets t = ArcScore.Targets.arc2027();
        LaunchDay.Result r = LaunchDay.run(runner, env, t, Double.NaN, true, 6, null);
        assertTrue(r.modelMassKg > 0.3 && r.modelMassKg < 1.5, "launch mass " + r.modelMassKg);
        assertNotNull(r.asWeighed.spread);
        assertTrue(r.asWeighed.spread.scoreSd >= 0);
        System.out.println("as weighed: " + r.asWeighed.spread + ", rail " + r.asWeighed.railSpeedMin + " m/s, stab "
                + r.asWeighed.stabilityRailMean + ", drift " + r.asWeighed.driftMeanM + " m @ " + r.asWeighed.driftBearingDeg);
        if (r.hasBallast) {
            assertNotNull(r.withBallast);
            System.out.println("ballast " + r.ballastMatchedKg * 1000 + " -> " + r.ballastSolvedKg * 1000 + " g: " + r.withBallast.spread);
            if (r.solved) assertEquals(800, r.withBallast.spread.apogeeMeanM / ArcScore.FT, 15, "mean apogee near 800 ft");
        }
        for (LaunchDay.Check c : r.checks) System.out.println(c.level + ": " + c.text);
        assertFalse(r.checks.isEmpty());
        // Wind from the west (270) carries it east.
        if (!Double.isNaN(r.asWeighed.driftBearingDeg)) {
            double b = r.asWeighed.driftBearingDeg;
            assertTrue(b > 30 && b < 150, "drifts roughly east, got " + b);
        }
    }
}
