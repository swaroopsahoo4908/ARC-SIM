package com.arc.sim.cfd;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.FlightCal;
import com.arc.sim.LaunchSite;
import com.arc.sim.SimRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

class CfdDragAndMeshStudyTest {

    @TempDir
    File tmp;

    @Test
    void richardsonRecoversASecondOrderLimit() {
        // Cd = 0.33 + 0.5 h^2 on meshes with h = 1/sqrt(cells).
        CfdStudy.MeshStudy ms = new CfdStudy.MeshStudy();
        long[] cells = {10000, 25000, 51000};
        for (int k = 0; k < 3; k++) {
            ms.cells[k] = cells[k];
            ms.cd[k] = 0.33 + 50.0 / cells[k];
        }
        ms.extrapolate();
        assertFalse(ms.oscillating);
        assertEquals(2.0, ms.order, 1e-6);
        assertEquals(0.33, ms.cdExtrapolated, 1e-9);
        assertTrue(ms.gciFinePct > 0 && ms.gciFinePct < 1, ms.summary());
    }

    @Test
    void cfdDragScalesTheFlightsAndAFlightLogFitStillWins() throws Exception {
        File ork = new File(tmp, "v2.ork");
        Files.copy(com.arc.sim.CadTemplate.extractBundled().toPath(), ork.toPath());
        CfdStudy study = new CfdStudy(ork);
        Atmosphere atm = Atmosphere.at(0);
        double cdOr = study.openRocketCd(60, atm);
        assertTrue(cdOr > 0.2 && cdOr < 1.5, "OpenRocket Cd " + cdOr);
        EnvironmentPoint calm = new EnvironmentPoint(0, 0, 0, 0, 15, 1013.25, LaunchSite.MDRA_SOD_FARM);
        SimRunner before = new SimRunner(ork);
        double apo0 = before.run(calm, 3).apogeeM;
        double k = study.useDragInFlights(60, atm, cdOr * 1.2);
        assertEquals(1.2, k, 1e-9);
        FlightCal cal = FlightCal.find(ork);
        assertTrue(cal.usesCfdDrag());
        SimRunner after = new SimRunner(ork);
        double apo1 = after.run(calm, 3).apogeeM;
        assertTrue(apo1 < apo0 - 2, "20% more drag flies lower: " + apo0 + " -> " + apo1);
        // A flight-log fit on top keeps the CFD points but uses its own factor.
        java.util.Map<String, Object> info = new java.util.LinkedHashMap<>();
        info.put("log", "flight.csv");
        new FlightCal(1.0, 1.0, info).save(ork);
        FlightCal both = FlightCal.find(ork);
        assertFalse(both.usesCfdDrag());
        assertEquals(1, both.cfdDrag.size());
        assertEquals(apo0, new SimRunner(ork).run(calm, 3).apogeeM, 1e-6);
    }
}
