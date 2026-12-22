package com.arc.sim;

import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import static org.junit.jupiter.api.Assertions.*;

/** Weather-Driven Design's solver must land on the same design, by the same path, whether it flies on one thread or several. */
class DesignFlightsTest {

    @TempDir
    File tmp;

    @Test
    void copyFliesIdentically() throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3C"));
        SimRunner a = new SimRunner(ork);
        RocketComponents.findFinSet(a.getDocument().getRocket()).setHeight(0.061);
        SimRunner b = a.copy();
        EnvironmentPoint env = new EnvironmentPoint(5.1, 1.1, 0.2, 200, 12, 1002, LaunchSite.MDRA_SOD_FARM);
        for (long seed = 3; seed < 6; seed++) {
            SimRunner.FlightResult x = a.run(env, seed), y = b.run(env, seed);
            assertEquals(x.apogeeM, y.apogeeM);
            assertEquals(x.flightTimeS, y.flightTimeS);
        }
    }

    @Test
    void parallelRunsComeBackInOrderAndIdentical() throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3C"));
        SimRunner runner = new SimRunner(ork);
        EnvironmentPoint[] envs = new EnvironmentPoint[9];
        for (int i = 0; i < envs.length; i++) {
            envs[i] = new EnvironmentPoint(1 + i * 0.7, 0.5, 0.1, 40 * i, 5 + i, 1000 + i, LaunchSite.MDRA_SOD_FARM);
        }
        double[] one = new double[envs.length], three = new double[envs.length];
        int[] order = {0};
        ParallelRuns.threadsOverride = 1;
        ParallelRuns.run(runner, envs.length, (r, i) -> r.run(envs[i], 100 + i), (i, r) -> one[i] = r.apogeeM);
        ParallelRuns.threadsOverride = 3;
        try {
            ParallelRuns.run(runner, envs.length, (r, i) -> r.run(envs[i], 100 + i), (i, r) -> {
                assertEquals(order[0]++, i);
                three[i] = r.apogeeM;
            });
        } finally {
            ParallelRuns.threadsOverride = 0;
        }
        assertArrayEquals(one, three);
        assertEquals(SimRunner.DEFAULT_SEED, runner.seed());
    }

    @Test
    void solverPathIsTheSameOnFourThreads() throws Exception {
        String one = solve(1), four = solve(4);
        assertEquals(one, four);
        System.out.println("Solver matched on 1 and 4 threads: " + one);
    }

    private String solve(int threads) throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3C"));
        SimRunner runner = new SimRunner(ork);
        EnvironmentPoint env = new EnvironmentPoint(4.0, 0.8, 0.15, 270, 10, 1005, LaunchSite.MDRA_SOD_FARM);
        SimRunner.FlightResult start = runner.run(env);
        DesignSolver.Bounds bounds = DesignSolver.Bounds.defaults();
        bounds.maxOuterIters = 7;
        ParallelRuns.threadsOverride = threads;
        PrintStream out = System.out;
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(log, true));
            File dir = new File(tmp, "t" + threads);
            dir.mkdirs();
            DesignSolver.Result r = DesignSolver.run(runner, ork, start.apogeeM + 6, start.flightTimeS + 0.6, start.flightTimeS + 2.6,
                    LaunchSite.MDRA_SOD_FARM, 4.0, 0.8, 15, 270, 10, 1005, null, bounds, dir, ProgressListener.NONE);
            return r.ballastKg + " " + r.finHeightM + " " + r.holeRadiusM + " " + r.flightResult.apogeeM + " "
                    + r.flightResult.flightTimeS + " " + r.arcScore + "\n" + log.toString().lines()
                    .filter(l -> !l.startsWith("Saved solved design") && !l.startsWith("Solver flies")).map(l -> l.replaceAll("ETA [^\\]]*\\]", "").replaceAll("elapsed [0-9.]+ s", "")).reduce("", (x, y) -> x + y + "\n");
        } finally {
            System.setOut(out);
            ParallelRuns.threadsOverride = 0;
        }
    }
}
