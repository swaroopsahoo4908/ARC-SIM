package com.arc.sim.fin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static com.arc.sim.fin.WindTunnel.Section.*;
import static org.junit.jupiter.api.Assertions.*;

/** The simulated bench tunnel against the fin study's own predictions, and what its balance gives back. */
class WindTunnelTest {

    /** CN per radian over +-10 degrees from the study's cfd_predictions.py (result_sim.csv), 20 to 40 mm. */
    private static final double[][] STUDY = {
            {1.8307894, 2.1388031, 2.4183099, 2.6722939, 2.9034838}, {2.0278010, 2.3301040, 2.6033025, 2.8508970, 3.0757968},
            {1.7829987, 2.0867003, 2.3611934, 2.6097026, 2.8352970}, {1.6695942, 1.9799996, 2.2619947, 2.5184877, 2.7520960}};

    @Test
    void matchesTheStudysPredictions() {
        for (WindTunnel.Section s : WindTunnel.Section.values()) {
            for (int i = 0; i < 5; i++) {
                WindTunnel.Fin f = WindTunnel.fin(s, WindTunnel.HEIGHTS[i]);
                double xy = 0, xx = 0;
                for (int k = -20; k <= 20; k++) {
                    double x = Math.toRadians(k / 2.0);
                    xy += x * WindTunnel.cnModel(f, k / 2.0);
                    xx += x * x;
                }
                assertEquals(1, xy / xx / STUDY[s.ordinal()][i], 0.01, s + " " + WindTunnel.HEIGHTS[i]);
            }
        }
    }

    @Test
    void latticeAgreesWithTheOneInFinLab() {
        // Fin Lab's cuts the pointed tip off, which costs it a few percent.
        for (int h : WindTunnel.HEIGHTS) {
            double here = WindTunnel.lattice(h, 8, 24)[0];
            double lab = VortexLattice.solve(new FinPlanform(FinSection.Kind.NACA00, 0.06, 0.060, h / 1000.0, 0.45), 8, 24).cnAlpha;
            assertEquals(1, here / lab, 0.06, h + " mm");
        }
    }

    @Test
    void aPerfectBenchReturnsWhatTheAirDoes() {
        WindTunnel.Sweep s = WindTunnel.sweep(new WindTunnel.Rig(1, true), DOUBLE_WEDGE, 30, 1, 100, true, null);
        assertEquals(61, s.points.size());
        assertEquals(s.cndModel, s.cnd, 1e-6);
        assertEquals(0, s.cn0, 1e-9);
        // The split between the cells gives the centre of pressure back, vortex lift moving it aft.
        assertEquals(WindTunnel.fin(DOUBLE_WEDGE, 30).xCpMm(), s.xCpMm, 1);
        assertTrue(s.points.get(60).xCpMm > s.points.get(36).xCpMm);
        // A round nose loses some of its lift near zero at this Reynolds number; a sharp one doesn't.
        WindTunnel.Sweep n = WindTunnel.sweep(new WindTunnel.Rig(1, true), NACA0012, 30, 1, 55, true, null);
        assertTrue(n.cnd < 0.995 * n.cndModel);
        assertEquals(11.8, s.v, 0.1);
    }

    @Test
    void aRealBenchLandsNearIt() {
        double sum = 0;
        for (int seed = 1; seed <= 30; seed++) {
            WindTunnel.Rig rig = new WindTunnel.Rig(seed, false);
            WindTunnel.Sweep up = WindTunnel.sweep(rig, FLAT_PLATE, 25, 1, 100, true, null), down = WindTunnel.sweep(rig, FLAT_PLATE, 25, 1, 100, false, null);
            double err = 0.5 * (up.cnd + down.cnd) / up.cndModel - 1;
            assertTrue(Math.abs(err) < 0.08, "bench " + seed + ": " + err);
            sum += err;
            assertNotEquals(up.cnd, down.cnd);
        }
        assertEquals(0, sum / 30, 0.02, "no bias over many benches");
        WindTunnel.Sweep a = WindTunnel.sweep(new WindTunnel.Rig(7, false), NACA0006, 30, 1, 100, true, null), b = WindTunnel.sweep(new WindTunnel.Rig(7, false), NACA0006, 30, 1, 100, true, null);
        assertEquals(a.cnd, b.cnd, "the same bench number repeats");
    }

    @Test
    void theCampaignRanksTheFins() {
        WindTunnel.Campaign c = WindTunnel.campaign(3, null);
        assertEquals(20, c.rows.size());
        assertEquals(80, c.sweeps.size());
        assertEquals(16, c.checkPct.size());
        assertTrue(c.rank > 0.97 && c.meanErrorPct < 4, c.text());
        assertEquals(DOUBLE_WEDGE, c.rows.get(0).section);
        assertEquals(40, c.rows.get(0).heightMm);
    }

    @Test
    void logsGoOutAndComeBack(@TempDir File dir) throws Exception {
        WindTunnel.Sweep s = WindTunnel.sweep(new WindTunnel.Rig(4, false), DOUBLE_WEDGE, 25, 2, 100, false, null);
        File f = new File(dir, "a.csv");
        Files.writeString(f.toPath(), WindTunnel.csv(s));
        WindTunnel.Sweep r = WindTunnel.readLog(f);
        assertEquals(DOUBLE_WEDGE, r.section);
        assertEquals(25, r.heightMm);
        assertEquals(2, r.print);
        assertFalse(r.up);
        assertEquals(s.cnd, r.cnd, 1e-3);
        assertFalse(r.note.isEmpty(), "a simulated file says so");
        // As the firmware prints it, data lines and all, with the fin named only by the file.
        StringBuilder b = new StringBuilder("# wt_balance_daq 3.1 (Metro M4)  bme688 1  as5600 1\nD,100,0.0,0.1,84000,-84000,0.0,0.0,21.0,101000.0,40.0\n");
        for (int k = -30; k <= 30; k++) b.append(String.format(java.util.Locale.ROOT, "R,%.1f,nan,1,2,%.3f,9.0,72.00,11.00,%.5f%n", k / 2.0, k * 1.0, 0.03 * k / 2.0));
        File g = new File(dir, "FP-H30-P1.csv");
        Files.writeString(g.toPath(), b);
        WindTunnel.Sweep m = WindTunnel.readLog(g);
        assertEquals(FLAT_PLATE, m.section);
        assertEquals(0.03 * 180 / Math.PI, m.cnd, 1e-3);
        assertTrue(m.up && m.note.isEmpty());
        File bad = new File(dir, "bad.csv");
        Files.writeString(bad.toPath(), "hello\n");
        assertThrows(IOException.class, () -> WindTunnel.readLog(bad));
    }
}
