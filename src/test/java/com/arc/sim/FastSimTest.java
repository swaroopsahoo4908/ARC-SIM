package com.arc.sim;

import com.arc.sim.lib.Designs;
import info.openrocket.core.simulation.FlightData;
import info.openrocket.core.simulation.FlightDataBranch;
import info.openrocket.core.simulation.FlightDataType;
import info.openrocket.core.simulation.FlightEvent;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** FastSim must fly every library design bit-for-bit like OpenRocket's own bookkeeping does. */
class FastSimTest {

    private static final FlightDataType[] COMPARED = {
            FlightDataType.TYPE_TIME, FlightDataType.TYPE_ALTITUDE, FlightDataType.TYPE_VELOCITY_TOTAL,
            FlightDataType.TYPE_POSITION_X, FlightDataType.TYPE_POSITION_Y, FlightDataType.TYPE_MASS,
            FlightDataType.TYPE_STABILITY, FlightDataType.TYPE_DRAG_COEFF, FlightDataType.TYPE_AOA,
            FlightDataType.TYPE_CG_LOCATION, FlightDataType.TYPE_CP_LOCATION};

    @Test
    void everyLibraryDesignFliesIdentically() throws Exception {
        int compared = 0;
        for (Designs.Design d : Designs.all()) {
            File ork = Designs.extract(d);
            SimRunner fast = new SimRunner(ork), exact = new SimRunner(ork);
            EnvironmentPoint[] envs = {
                    new EnvironmentPoint(0.0, 0.0, 0.0, 0, 15, 1013, LaunchSite.MDRA_SOD_FARM),
                    new EnvironmentPoint(4.2, 0.8, 0.15, 270, 7, 1000, LaunchSite.MDRA_SOD_FARM),
                    new EnvironmentPoint(7.9, 1.6, 0.25, 135, 28, 990, LaunchSite.SPAAR_LANCASTER)};
            long seed = 11;
            for (EnvironmentPoint env : envs) {
                for (int k = 0; k < 2; k++, seed += 7919) {
                    fast.setSeed(seed);
                    exact.setSeed(seed);
                    FlightData a = exact.simulateWith(env, null);
                    FlightData b = fast.simulateWith(env, FastSim.run());
                    same(d.id + " RUN " + env + " seed " + seed, a, b);
                    fast.setSeed(seed);
                    FlightData c = fast.simulateWith(env, FastSim.detailed());
                    same(d.id + " DETAILED " + env + " seed " + seed, a, c);
                    assertEquals(a.getOptimumDelay(), c.getOptimumDelay(), d.id + " optimum delay");
                    assertEquals(a.getWarningSet().size(), c.getWarningSet().size(), d.id + " warnings " + a.getWarningSet() + " vs " + c.getWarningSet());
                    compared++;
                }
            }
            // The design as saved is left exactly as it was: no ring radius pinned on it.
            for (info.openrocket.core.rocketcomponent.RocketComponent c : fast.getDocument().getRocket()) {
                if (c instanceof info.openrocket.core.rocketcomponent.RingComponent r) {
                    var o = exact.getDocument().getRocket();
                    for (info.openrocket.core.rocketcomponent.RocketComponent x : o) {
                        if (x.getID().equals(c.getID()) && x instanceof info.openrocket.core.rocketcomponent.RingComponent rx) {
                            assertEquals(rx.isOuterRadiusAutomatic(), r.isOuterRadiusAutomatic(), d.id + " " + c.getName());
                        }
                    }
                }
            }
        }
        assertTrue(compared > 0);
        System.out.println("FastSim matched OpenRocket on " + compared + " flights");
    }

    /** OpenRocket's own examples: two- and three-stage, parallel boosters, pods, clusters, dual deployment, air start. */
    @Test
    void openRocketExamplesFlyIdentically() throws Exception {
        String[] names = {"Two stage high power rocket", "Three stage low power rocket", "Parallel booster staging",
                "Pods--powered with recovery deployment", "Pods--airframes and winglets", "Clustered motors",
                "Dual parachute deployment", "Chute release", "Airstart timing", "Deployable payload",
                "ARC payload rocket", "Tube fin rocket", "Base drag hack (short-wide)", "3D printable nose cone and fins"};
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("orx");
        int flown = 0;
        for (String name : names) {
            File ork = dir.resolve(name.replaceAll("[^A-Za-z0-9]", "_") + ".ork").toFile();
            try (var in = info.openrocket.core.startup.OpenRocketCore.class.getClassLoader()
                    .getResourceAsStream("datafiles/examples/" + name + ".ork")) {
                assertNotNull(in, name);
                java.nio.file.Files.copy(in, ork.toPath());
            }
            SimRunner fast, exact;
            try {
                fast = new SimRunner(ork);
                exact = new SimRunner(ork);
            } catch (Exception | Error e) {
                System.out.println("Skipped " + name + " (doesn't load headless: " + e.getClass().getSimpleName() + ")");
                continue;
            }
            for (EnvironmentPoint env : new EnvironmentPoint[]{
                    new EnvironmentPoint(3.0, 0.6, 0.12, 300, 12, 1008, LaunchSite.MDRA_SOD_FARM),
                    new EnvironmentPoint(6.5, 1.3, 0.2, 90, 25, 995, LaunchSite.SPAAR_LANCASTER)}) {
                fast.setSeed(41);
                exact.setSeed(41);
                FlightData a, b, c;
                try {
                    a = exact.simulateWith(env, null);
                } catch (Exception e) {
                    assertThrows(Exception.class, () -> fast.simulateWith(env, FastSim.run()), name);
                    continue;
                }
                b = fast.simulateWith(env, FastSim.run());
                same(name + " RUN", a, b);
                fast.setSeed(41);
                c = fast.simulateWith(env, FastSim.detailed());
                same(name + " DETAILED", a, c);
                assertEquals(a.getOptimumDelay(), c.getOptimumDelay(), name + " optimum delay");
                flown++;
            }
        }
        assertTrue(flown >= 20, "flew " + flown);
        System.out.println("FastSim matched OpenRocket on " + flown + " flights of its own examples");
    }

    private static void same(String what, FlightData a, FlightData b) {
        assertEquals(a.getMaxAltitude(), b.getMaxAltitude(), what + " apogee");
        assertEquals(a.getFlightTime(), b.getFlightTime(), what + " flight time");
        assertEquals(a.getBranchCount(), b.getBranchCount(), what + " branches");
        for (int i = 0; i < a.getBranchCount(); i++) {
            FlightDataBranch x = a.getBranch(i), y = b.getBranch(i);
            assertEquals(x.getLength(), y.getLength(), what + " points");
            for (FlightDataType t : COMPARED) {
                List<Double> p = x.get(t), q = y.get(t);
                assertEquals(p, q, what + " " + t);
            }
            List<FlightEvent> ex = x.getEvents(), ey = y.getEvents();
            assertEquals(ex.size(), ey.size(), what + " events");
            for (int j = 0; j < ex.size(); j++) {
                assertEquals(ex.get(j).getType(), ey.get(j).getType(), what + " event " + j);
                assertEquals(ex.get(j).getTime(), ey.get(j).getTime(), what + " event time " + j);
            }
        }
    }
}
