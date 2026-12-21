package com.arc.sim;

import com.arc.sim.cfd.FvSolver;
import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;

import static org.junit.jupiter.api.Assertions.*;

class ResolutionTest {

    @TempDir
    File tmp;

    @Test
    void offOutsideWebJobs() {
        assertFalse(Resolution.webConverge());
    }

    @Test
    void settledRuleIgnoresTurningPointsAndDrift() {
        int n = 12000, w = 300;
        // A slow swing (period 1500 iterations) around 0.333: two equal windows at a peak must not count.
        double[] swing = new double[n + 1];
        for (int it = 1; it <= n; it++) swing[it] = 0.333 + 0.0015 * Math.exp(-it / 1500.0) * Math.sin(2 * Math.PI * it / 1500.0);
        int stop = -1;
        for (int it = 1; it <= n && stop < 0; it++) if (FvSolver.settledForTest(swing, it, w, 300, 0.001)) stop = it;
        assertTrue(stop > 0, "settles once the swing has died down");
        double last = 0;
        for (int k = stop - w + 1; k <= stop; k++) last += swing[k];
        assertEquals(0.333, last / w, 0.333 * 0.001);
        // A steady drift of 0.07% per window (the cold V2 body at 8000 iterations) is not settled.
        double[] drift = new double[n + 1];
        for (int it = 1; it <= n; it++) drift[it] = 0.40 - 0.00000078 * it;
        for (int it = 1; it <= n; it++) assertFalse(FvSolver.settledForTest(drift, it, w, 300, 0.001), "drifting at " + it);
    }

    @Test
    void cfdStopsWhenProjectedWithinHalfAPercent() {
        // Cd settling geometrically to 0.33 with a slow mode (tau ~ 2000 iterations), like the V2 body's wake.
        int n = 20000, w = 300;
        double[] cd = new double[n + 1];
        for (int it = 1; it <= n; it++) cd[it] = 0.33 + 0.05 * Math.exp(-it / 2000.0) + 1e-5 * Math.sin(it * 0.7);
        int streak = 0, stop = -1;
        for (int it = 1; it <= n && stop < 0; it++) {
            streak = FvSolver.projectedStreakForTest(cd, it, w, 300, 0.005, true, streak);
            if (streak >= 2) stop = it;
        }
        assertTrue(stop > 0 && stop < n, "stopped at " + stop);
        double last = 0;
        for (int k = stop - w + 1; k <= stop; k++) last += cd[k];
        last /= w;
        assertEquals(0.33, last, 0.33 * 0.006, "within about 0.5% of the limit at " + stop);
        System.out.printf("Projected rule stopped at %d with Cd %.5f (limit 0.33000)%n", stop, last);
    }

}
