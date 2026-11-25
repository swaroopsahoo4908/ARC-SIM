package com.arc.sim;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CpuLimitTest {

    @AfterEach
    void reset() {
        CpuLimit.set(false, CpuLimit.TOTAL, CpuLimit.allMask(), false, false);
    }

    @Test
    void offMeansEveryEngineGetsWhatItAsksFor() {
        CpuLimit.set(false, CpuLimit.TOTAL, CpuLimit.allMask(), false, false);
        assertEquals(12, CpuLimit.threads(12));
        assertEquals(CpuLimit.TOTAL, CpuLimit.cores());
    }

    @Test
    void limitCapsThreadsAndParallelLoops() {
        CpuLimit.set(true, 1, 1L, false, false);
        assertEquals(1, CpuLimit.threads(16));
        Set<String> workers = ConcurrentHashMap.newKeySet();
        double[] out = new double[20000];
        CpuLimit.parallelFor(0, out.length, i -> {
            workers.add(Thread.currentThread().getName());
            out[i] = Math.sqrt(i);
        });
        assertEquals(1, workers.size(), "one core, one worker thread");
        assertEquals(Math.sqrt(19999), out[19999], 1e-12);
        // A loop inside a loop stays on the limited pool.
        Set<String> inner = ConcurrentHashMap.newKeySet();
        CpuLimit.parallelFor(0, 4, i -> CpuLimit.parallelFor(0, 100, k -> inner.add(Thread.currentThread().getName())));
        assertEquals(1, inner.size());
    }

    @Test
    void coreListReadsLikeTaskset() {
        assertEquals("0, 2-4, 6", CpuLimit.coreList(0b1011101L));
        assertEquals("0-3", CpuLimit.coreList(0xFL));
        assertTrue(CpuLimit.coreList(0).isEmpty());
    }
}
