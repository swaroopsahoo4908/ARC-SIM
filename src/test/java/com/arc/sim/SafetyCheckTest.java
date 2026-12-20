package com.arc.sim;

import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Safety and structure checks on the bundled ARC designs, and the flutter boundary's behaviour. */
class SafetyCheckTest {

    @Test
    void flutterBoundaryScalesTheRightWay() {
        double base = SafetyCheck.flutterSpeed(340, 101325, 0.6e9, 0.07, 0.0065, 0.13, 0.42, 0.004);
        assertTrue(base > 0);
        // V_f goes as (t/c)^1.5 and as 1/sqrt(P) and sqrt(G).
        assertEquals(Math.pow(2, 1.5), SafetyCheck.flutterSpeed(340, 101325, 0.6e9, 0.07, 0.0065, 0.13, 0.42, 0.008) / base, 1e-9);
        assertEquals(Math.sqrt(2), SafetyCheck.flutterSpeed(340, 101325 / 2.0, 0.6e9, 0.07, 0.0065, 0.13, 0.42, 0.004) / base, 1e-9);
        assertEquals(2, SafetyCheck.flutterSpeed(340, 101325, 2.4e9, 0.07, 0.0065, 0.13, 0.42, 0.004) / base, 1e-9);
        assertTrue(SafetyCheck.flutterSpeed(340, 101325, 0.6e9, 0.10, 0.0090, 0.13, 0.42, 0.004) < base, "a taller fin flutters sooner");
    }

    @Test
    void checksTheArcDesigns() throws Exception {
        EnvironmentPoint env = new EnvironmentPoint(3.0, 0.8, 0.15, 270, 15, 1013.25, LaunchSite.MDRA_SOD_FARM);
        for (String id : new String[]{"MOD1E", "MOD3B", "MOD3C"}) {
            SimRunner runner = new SimRunner(Designs.extract(Designs.byId(id)));
            SafetyCheck.Result r = SafetyCheck.run(runner, env, Double.NaN);
            System.out.println("== " + id + ": " + r.worst());
            for (SafetyCheck.Item i : r.items) System.out.println("  [" + i.level() + "] " + i.group() + " / " + i.title() + ": " + i.text());
            assertTrue(r.items.stream().anyMatch(i -> i.title().equals("Liftoff mass")));
            assertTrue(r.items.stream().anyMatch(i -> i.title().startsWith("Fin flutter")), "PLA fins get a flutter check");
            assertTrue(r.flutterMargin > 0);
            assertTrue(r.impulseNs > 0 && r.impulseNs <= 80, "an ARC motor: " + r.impulseNs);
            assertTrue(r.lengthM > 0.5);
        }
    }

    @Test
    void comparesMotorsThatFit() throws Exception {
        SimRunner runner = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        EnvironmentPoint env = new EnvironmentPoint(2.0, 0.5, 0.1, 270, 15, 1013.25, LaunchSite.MDRA_SOD_FARM);
        java.util.List<MotorCompare.Row> rows = MotorCompare.run(runner.getDocument(), null, env, ArcScore.Targets.arc2027(), 6, null);
        assertFalse(rows.isEmpty());
        double dia = MotorCompare.mountDiameterMm(runner.getDocument().getRocket(), runner.getDocument().getSimulation(0).getFlightConfigurationId());
        for (MotorCompare.Row r : rows) {
            System.out.printf("%-28s %5.1f N-s  apogee %4.0f ft  time %4.1f s  score %6.1f  delay %s (best %.1f)%n", r.label, r.impulseNs,
                    r.apogeeM / ArcScore.FT, r.timeS, r.score, r.delayUsed, r.delayBest);
            assertTrue(r.impulseNs <= 80);
        }
        for (int i = 1; i < rows.size(); i++) if (rows.get(i).ok && rows.get(i - 1).ok) assertTrue(rows.get(i - 1).score <= rows.get(i).score, "ranked by score");
        assertEquals(29, dia, 1.0, "MOD3B flies a 29 mm motor");
    }
}
