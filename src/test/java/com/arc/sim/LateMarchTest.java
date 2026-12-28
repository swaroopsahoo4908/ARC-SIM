package com.arc.sim;

import com.arc.sim.lib.DefaultRocket;
import info.openrocket.core.rocketcomponent.TrapezoidFinSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Launch sites and the late-March weather designs are tuned for. */
class LateMarchTest {

    @Test
    void sitesStartWithSpaarThenMdraThenEveryNarClub() {
        List<LaunchSite> all = LaunchSite.all();
        assertSame(LaunchSite.SPAAR_LANCASTER, all.get(0));
        assertSame(LaunchSite.MDRA_SOD_FARM, all.get(1));
        assertSame(LaunchSite.MDRA_HIGGS_FARM, all.get(2));
        assertEquals(260, all.size(), "SPAAR, MDRA's two fields and the club finder's other 257 clubs");
        assertSame(LaunchSite.SPAAR_LANCASTER, LaunchSite.DEFAULT);
        HashSet<String> ids = new HashSet<>();
        for (LaunchSite s : all) {
            assertTrue(ids.add(s.id), s.id);
            assertSame(s, LaunchSite.parse(s.id));
            assertTrue(s.latitudeDeg > 20 && s.latitudeDeg < 62 && s.longitudeDeg > -159 && s.longitudeDeg < -69, s.label);
            assertTrue(s.altitudeM >= 0 && s.altitudeM < 2500, s.label);
        }
        assertTrue(LaunchSite.parse("nar_464").label.startsWith("MA - Central Massachusetts Spacemodeling Society"));
        assertSame(LaunchSite.SPAAR_LANCASTER, LaunchSite.parse("NAR_503"));
        assertSame(LaunchSite.DEFAULT, LaunchSite.parseOrDefault("NAR_99999"));
        assertThrows(IllegalArgumentException.class, () -> LaunchSite.parse("NAR_99999"));
    }

    @Test
    void typicalAfternoonIsTheMedianOfTheFlyableOnes() {
        assertEquals(240, LateMarch.all().size(), "20 years of 20 to 31 March");
        List<LateMarch.Afternoon> f = LateMarch.flyable();
        assertEquals(190, f.size());
        for (LateMarch.Afternoon a : f) assertTrue(!a.wet() && a.windMs() <= 8.95 && a.turbulence() <= 0.5, a.toString());
        LateMarch.Afternoon t = LateMarch.typical();
        assertEquals(4.6, t.windMs(), 1e-9);
        assertEquals(7.7, t.gustMs(), 1e-9);
        assertEquals(10.6, t.tempC(), 1e-9);
        assertEquals(1004.8, t.pressureMbar(), 1e-9);
        assertEquals(285, t.fromDeg(), 1e-9);
        assertEquals(4.6, LateMarch.profile().surfaceSpeed(), 1e-9);
        assertTrue(LateMarch.profile().at(250)[0] > 6.1 && LateMarch.profile().at(250)[0] < 6.4);
    }

    @Test
    void solverHoldsTheFinsToAStableHeight(@TempDir File dir) throws Exception {
        File ork = DefaultRocket.tempCopy();
        SimRunner r = new SimRunner(ork);
        DesignSolver.Bounds b = DesignSolver.Bounds.defaults();
        b.lateMarch = true;
        b.maxBallastKg = 0.2;
        b.maxFinHeightM = 0.09;
        b.maxOuterIters = 6;
        // Asks for more than the F15 can give: without the floor the solver trims the fins until it tips over.
        DesignSolver.Result res = DesignSolver.run(r, ork, 243.84, 37.5, 39.5, LaunchSite.DEFAULT, 0, 0, 0, 0, 15, 1013,
                null, b, dir, ProgressListener.NONE);
        assertNotNull(res.lateMarch);
        assertEquals(190, res.lateMarch.flights + res.lateMarch.failed);
        assertTrue(res.finHeightM >= 0.047, "fins " + res.finHeightM);
        assertTrue(res.lateMarch.railMarginCal >= 0.98, "margin " + res.lateMarch.railMarginCal);
        assertTrue(res.lateMarch.apogeeP10M > 150, "no crashes: " + res.lateMarch.text());
        assertEquals(0.01, b.minFinHeightM, 1e-12, "bounds are handed back as they came");
        assertNull(r.windsAloft());
        TrapezoidFinSet fins = RocketComponents.findFinSet(r.getDocument().getRocket());
        assertEquals(res.finHeightM, fins.getHeight(), 1e-9, "the runner holds the design returned");
        assertEquals(1, dir.listFiles((d, n) -> n.endsWith(".ork")).length, "superseded solves are removed");
        assertTrue(res.savedOrkFile.isFile());
    }
}
