package com.arc.sim.lib;

import com.arc.sim.CadModel;
import com.arc.sim.RocketBuilderModel;
import com.arc.sim.RocketGeometryExtractor;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Every tab starts on MOD3C-CAD, and the switch from the V2 default leaves other choices alone. */
class DefaultRocketTest {

    @Test
    void emptyAndV2FieldsMoveOnceOtherPicksStay() {
        Map<String, String> f = new HashMap<>();
        f.put("cfd.orkFile", "/Users/x/OpenRocket/ARC_V2_template_aero.ork");
        f.put("loads.orkFile", "C:\\arc\\OpenRocket\\ARC_V2_template.ork");
        f.put("engine1.orkFile", "/x/CSWARCMOD1E.ork");
        f.put("engine3.orkFile", "/x/Designs/CSWARCMOD3C.ork");
        f.put("engine2.orkFile", "/x/CSWARCMOD3C_v2_solved.ork");
        f.put("engine4.orkFile", "/x/CSWARCMOD1E_tuned.ork");
        assertTrue(DefaultRocket.update(f, "/new.ork"));
        for (String k : new String[]{"cfd", "loads", "engine1", "engine3", "atmo", "stability"}) assertEquals("/new.ork", f.get(k + ".orkFile"), k);
        assertEquals("/x/CSWARCMOD3C_v2_solved.ork", f.get("engine2.orkFile"));
        assertEquals("/x/CSWARCMOD1E_tuned.ork", f.get("engine4.orkFile"));

        // Going back to V2 by hand sticks; a cleared field gets the default again.
        f.put("cfd.orkFile", "/Users/x/OpenRocket/ARC_V2_template.ork");
        f.put("atmo.orkFile", " ");
        assertTrue(DefaultRocket.update(f, "/new.ork"));
        assertEquals("/Users/x/OpenRocket/ARC_V2_template.ork", f.get("cfd.orkFile"));
        assertEquals("/new.ork", f.get("atmo.orkFile"));
        assertFalse(DefaultRocket.update(f, "/new.ork"), "nothing left to change");
    }

    @Test
    void newRocketIsMod3cWithItsCadParts() throws Exception {
        RocketBuilderModel m = RocketBuilderModel.newFromDefault();
        RocketGeometryExtractor.Geometry g = RocketGeometryExtractor.extract(m.getDocument().getRocket());
        assertSame(CadModel.mod3c(), CadModel.match(g));
        assertEquals(0.050, g.fins.get(0).height, 1e-9);
        assertEquals(DefaultRocket.ID, Designs.defaultFirst().get(0).id);
        assertEquals(Designs.all().size(), Designs.defaultFirst().size());
        assertTrue(DefaultRocket.file().isFile());

        for (info.openrocket.core.rocketcomponent.RocketComponent c : m.getDocument().getRocket()) {
            if (c instanceof info.openrocket.core.rocketcomponent.Parachute p) assertEquals(18 * 0.0254, p.getDiameter(), 1e-9);
        }

        // Flown as it comes: the F20W-4 with nickels in the nose, stable off the rail.
        com.arc.sim.SimRunner r = new com.arc.sim.SimRunner(DefaultRocket.tempCopy());
        var sim = r.getDocument().getSimulation(0);
        sim.simulate();
        var b = sim.getSimulatedData().getBranch(0);
        var cfg = r.getDocument().getRocket().getSelectedConfiguration().getFlightConfigurationID();
        assertEquals(cfg, sim.getFlightConfigurationId(), "the first simulation flies the file's default motor");
        assertTrue(sim.getName().startsWith("F20W-4"), sim.getName());
        assertEquals("AeroTech F20W/L-4", r.motorLabel());
        assertEquals(0.065, com.arc.sim.RocketComponents.findNoseBallast(r.getDocument().getRocket()).getComponentMass(), 1e-9);
        double rail = b.getFirstEvent(info.openrocket.core.simulation.FlightEvent.Type.LAUNCHROD).getTime();
        var t = b.get(info.openrocket.core.simulation.FlightDataType.TYPE_TIME);
        int i = 0;
        while (t.get(i) <= rail) i++;
        assertTrue(b.get(info.openrocket.core.simulation.FlightDataType.TYPE_STABILITY).get(i) >= 1.0, "1 cal or more off the rail");
    }
}
