package com.arc.sim.cfd;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

class CheckpointTest {

    @TempDir
    File tmp;

    @Test
    void aResumedRunCarriesOnWhereItStopped() throws Exception {
        CfdStudy study = new CfdStudy(com.arc.sim.CadTemplate.extractBundled());
        Atmosphere atm = Atmosphere.at(0);
        double v = 60, nu = atm.kinematicViscosity;
        AxiMesh mesh = study.bodyMesh(v, nu, CfdStudy.Density.COARSE, 1.0);
        FvSolver.Settings s = study.fvSettings(v, nu, 120, true, study.body.refArea, study.body.length);
        FvSolver straight = new FvSolver(mesh, s);
        straight.solve(null);

        File ck = new File(tmp, "ck.bin.gz");
        FvSolver.Settings s1 = study.fvSettings(v, nu, 60, true, study.body.refArea, study.body.length);
        FvSolver first = new FvSolver(mesh, s1);
        first.checkpointFile = ck;
        first.checkpointEveryMs = -1; // every iteration
        first.solve(null);
        assertTrue(ck.isFile());

        FvSolver second = new FvSolver(mesh, s);
        assertTrue(second.resume(ck));
        assertEquals(59, second.history.size(), "the checkpoint before the last iteration");
        second.solve(null);
        assertEquals(120, second.history.size());
        double a = straight.history.get(119).cd, b = second.history.get(119).cd;
        System.out.printf("Cd at 120: straight %.8f, resumed %.8f%n", a, b);
        assertEquals(a, b, Math.abs(a) * 1e-3);
    }
}
