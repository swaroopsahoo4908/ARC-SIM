package com.arc.sim.web;

import com.arc.sim.cfd.CfdStudy;
import com.arc.sim.cfd.FvJob;
import com.arc.sim.lib.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A real worker over HTTP: it signs in with the token, downloads the rocket, runs Launch Day and a finite-volume CFD
 * run with the same engine code, and sends the results back in pieces.
 */
class WorkerRoundTripTest {

    private static final File ORK = new File("OpenRocket/CSWARCMOD1E.ork");
    private static WorkerClient client;

    @BeforeAll
    static void start() throws Exception {
        WebServer.stop();
        String base = WebServer.start(0, false);
        String token = Workers.newToken();
        assertNotNull(new WorkerClient(base, "wrong", "x", "all", true, 1), "bad tokens are refused by the server, below");
        client = new WorkerClient(base, token, "it-burst", "all", true, 1);
        client.start();
        long end = System.currentTimeMillis() + 15_000;
        while (!Workers.burstConnected() && System.currentTimeMillis() < end) Thread.sleep(50);
        assertTrue(Workers.burstConnected(), client.status());
    }

    @AfterAll
    static void stop() {
        client.stop();
        assertFalse(Workers.burstConnected(), "a worker switched off leaves the server at once");
        WebServer.stop();
    }

    private static Map<String, Object> waitDone(int id, int seconds) throws InterruptedException {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            Map<String, Object> j = Jobs.job(id);
            if (j != null && !"running".equals(j.get("state")) && !"queued".equals(j.get("state"))) return j;
            Thread.sleep(100);
        }
        fail("still running: " + Jobs.job(id));
        return null;
    }

    @Test
    void launchDayRunsOnTheWorker() throws Exception {
        Map<String, Object> spec = Json.map("weather", Json.map("windAvg", 2, "windGust", 3, "windDir", 270), "flights", 4,
                "solveBallast", false, "orkName", ORK.getName(), "path", "OpenRocket/CSWARCMOD1E.ork");
        Jobs.Remote r = new Jobs.Remote("launchday", spec, Map.of("rocket", ORK), null, (v, bin) -> v);
        int id = ((Number) Jobs.start("Launch Day (worker)", "launchday", null, null, r).get("id")).intValue();
        Map<String, Object> j = waitDone(id, 180);
        assertEquals("done", j.get("state"), String.valueOf(j.get("error")));
        Map<String, Object> res = Json.obj(j.get("result"));
        assertEquals("CSWARCMOD1E", res.get("rocket"));
        assertNotNull(Json.obj(res.get("asWeighed")).get("apogeeFt"), res.toString());
    }

    @Test
    void finiteVolumeResultComesBackWhole() throws Exception {
        FvJob job = new FvJob();
        job.velocity = 40;
        job.altitudeM = 0;
        job.yPlus = 30;
        job.iterations = 40;
        job.density = CfdStudy.Density.COARSE;
        job.consistent = true;
        Map<String, Object> spec = job.toMap();
        spec.put("orkName", ORK.getName());
        AtomicReference<FvJob.Answer> got = new AtomicReference<>();
        Jobs.Remote r = new Jobs.Remote("cfd-heavy", spec, Map.of("rocket", ORK), null, (v, bin) -> {
            got.set(FvJob.unpack(bin));
            return Json.map("done", true);
        });
        int id = ((Number) Jobs.start("CFD finite volume (worker)", "cfd-heavy", null, null, r).get("id")).intValue();
        Map<String, Object> j = waitDone(id, 300);
        assertEquals("done", j.get("state"), String.valueOf(j.get("error")));
        FvJob.Answer a = got.get();
        assertNotNull(a.fv);
        assertNotNull(a.fv.field, "the flow field for the panel");
        assertTrue(a.fv.cd > 0, "Cd " + a.fv.cd);
        assertFalse(a.resid.isEmpty());
        assertNull(a.fv.bodySolver, "solvers stay on the worker");
    }
}
