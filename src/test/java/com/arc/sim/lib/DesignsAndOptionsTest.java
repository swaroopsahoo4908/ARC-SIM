package com.arc.sim.lib;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.LaunchSite;
import com.arc.sim.SimRunner;
import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.file.GeneralRocketLoader;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.RocketComponent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The bundled ARC designs load and fly, and the per-run rocket options change what they say they change. */
class DesignsAndOptionsTest {

    private static final EnvironmentPoint CALM = new EnvironmentPoint(0, 0, 0, 0, 15, 1013.25, 0, LaunchSite.MDRA_SOD_FARM);

    @Test
    void everyBundledDesignLoadsAndFlies() throws Exception {
        assertEquals(7, Designs.all().size(), "MOD1E, 2A, 2B, 3A, 3B, 3C, 3C CAD");
        for (Designs.Design d : Designs.all()) {
            File ork = Designs.extract(d);
            SimRunner.FlightResult r = new SimRunner(ork).run(CALM, 1L);
            assertTrue(r.ok, d.id + ": " + r.error);
            double ft = r.apogeeM * 3.28084;
            assertTrue(ft > 450 && ft < 1300, d.id + " apogee " + ft + " ft is outside any ARC-relevant range");
        }
    }

    @Test
    void optionsSwapMotorChuteAndPayload(@TempDir Path tmp) throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3B"));
        RocketOptions o = RocketOptions.fromJson(Map.of("motor", "F20W", "delayS", 5.0, "parachute", "fc-cfc-15",
                "payload", "arc2027-eggs-max"));
        StringBuilder log = new StringBuilder();
        File out = o.prepare(ork, tmp.toFile(), log);
        assertNotEquals(ork, out);
        assertTrue(log.toString().contains("F20W"), log.toString());

        OpenRocketDocument doc = new GeneralRocketLoader(out).load();
        var cfg = doc.getSimulation(0).getFlightConfigurationId();
        double eggs = 0;
        int chutes = 0;
        for (RocketComponent c : doc.getRocket()) {
            if (c instanceof MassComponent m && PayloadPreset.isPayload(m)) eggs += m.getComponentMass();
            if (c instanceof Parachute p) {
                chutes++;
                assertEquals(15 * 0.0254, p.getDiameter(), 1e-4);
            }
            if (c instanceof info.openrocket.core.rocketcomponent.MotorMount mm && mm.isMotorMount()) {
                var inst = mm.getMotorConfig(cfg);
                if (inst.getMotor() != null) {
                    assertEquals("F20W/L", inst.getMotor().getDesignation());
                    assertEquals(5.0, inst.getEjectionDelay(), 1e-9);
                }
            }
        }
        assertEquals(1, chutes);
        assertEquals(0.126, eggs, 1e-6, "two 63 g eggs, replacing the file's own");

        SimRunner.FlightResult r = new SimRunner(out).run(CALM, 1L);
        assertTrue(r.ok, r.error);
    }

    @Test
    void emptyOptionsLeaveFileAlone(@TempDir Path tmp) throws Exception {
        File ork = Designs.extract(Designs.byId("MOD1E"));
        assertSame(ork, new RocketOptions().prepare(ork, tmp.toFile(), null));
    }
}
