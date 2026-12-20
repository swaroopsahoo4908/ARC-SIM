package com.arc.sim;

import com.arc.sim.lib.Designs;
import com.arc.sim.lib.Json;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The model the browser's quick solver flies: complete, and consistent with the OpenRocket flight it came from. */
class QuickModelTest {

    @Test
    void modelHasWhatQuickJsNeeds() throws Exception {
        SimRunner runner = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        Map<String, Object> m = QuickModel.build(runner, new EnvironmentPoint(3, 0, 0, 270, 15, 1013.25, LaunchSite.MDRA_SOD_FARM));
        for (String k : List.of("refArea", "thrust", "mass", "burnoutMassKg", "cdBoost", "cdCoast", "chuteCdA", "rodLengthM", "cnTable", "cg",
                "inertia", "damping", "reference")) assertNotNull(m.get(k), k);
        assertTrue(Json.num(m, "refArea", 0) > 0.003 && Json.num(m, "refArea", 0) < 0.004, "66 mm body");
        assertFalse(((List<?>) m.get("cdBoost")).isEmpty());
        assertFalse(((List<?>) m.get("cdCoast")).isEmpty());
        assertEquals(46, ((List<?>) m.get("cnTable")).size(), "0 to 90 degrees every 2");
        double launch = Json.num(m, "launchMassKg", 0), burnout = Json.num(m, "burnoutMassKg", 0);
        assertTrue(launch > burnout && launch - burnout < 0.06, "the propellant burns off: " + launch + " -> " + burnout);
        assertTrue(Json.num(m, "chuteCdA", 0) > 0.05, "a 20 in parachute");
        Map<String, Object> ref = Json.obj(m.get("reference"));
        assertEquals(runner.run(new EnvironmentPoint(3, 0, 0, 270, 15, 1013.25, LaunchSite.MDRA_SOD_FARM), 2718).apogeeM, Json.num(ref, "apogeeM", 0), 1.0);
    }
}
