package com.arc.sim.cfd;

import com.arc.sim.Resolution;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

class CfdCacheTest {

    @TempDir
    File tmp;

    @Test
    void sameRunComesBackAndANearbySpeedStartsWarm() throws Exception {
        System.setProperty("arcsim.cfdCache", tmp.getAbsolutePath());
        try {
            CfdStudy study = new CfdStudy(com.arc.sim.CadTemplate.extractBundled());
            FvJob job = new FvJob();
            job.velocity = 60;
            job.density = CfdStudy.Density.COARSE;
            job.yPlus = 1.0;
            job.iterations = 400;
            job.secondOrder = true;
            StringBuilder log1 = new StringBuilder(), log2 = new StringBuilder(), log3 = new StringBuilder();
            FvJob.Answer a = Resolution.with(true, () -> job.run(study, log1::append, null));
            long t0 = System.nanoTime();
            FvJob.Answer b = Resolution.with(true, () -> job.run(study, log2::append, null));
            double secs = (System.nanoTime() - t0) / 1e9;
            assertTrue(log2.toString().contains("without solving again"), log2.toString());
            assertTrue(secs < 5, "reused in " + secs + " s");
            assertEquals(a.fv.cd, b.fv.cd);
            assertEquals(a.fv.cdBody, b.fv.cdBody);
            job.velocity = 55;
            Resolution.with(true, () -> job.run(study, log3::append, null));
            assertTrue(log3.toString().contains("Warm start: the stored body flow at 60.0 m/s"), log3.toString());
        } finally {
            System.clearProperty("arcsim.cfdCache");
        }
    }
}
