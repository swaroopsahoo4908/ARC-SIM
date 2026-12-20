package com.arc.sim.web;

import com.arc.sim.lib.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Workers: computers lending their cores. Heavy jobs go to the Mac while it is connected and never run here then;
 * results come back as files plus "@out/" paths; a worker that leaves puts its jobs back in the queue.
 */
class WorkersTest {

    @TempDir
    Path tmp;

    @AfterEach
    void cleanUp() {
        Workers.forget("mac-1");
        Workers.forget("burst-1");
    }

    private static Map<String, Object> poll(String id, String takes) throws Exception {
        return Workers.poll(Json.map("id", id, "name", id, "takes", takes, "slots", 1, "cores", 4, "waitMs", 0));
    }

    private static byte[] zip(Map<String, Object> value, String outName, String outText) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            z.putNextEntry(new ZipEntry("result.json"));
            z.write(Json.write(Json.map("value", value)).getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            if (outName != null) {
                z.putNextEntry(new ZipEntry(outName));
                z.write(outText.getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return b.toByteArray();
    }

    private static Map<String, Object> waitState(int id, String state) throws InterruptedException {
        long end = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < end) {
            Map<String, Object> j = Jobs.job(id);
            if (j != null && state.equals(j.get("state"))) return j;
            Thread.sleep(20);
        }
        fail("job " + id + " never got to " + state + ": " + Jobs.job(id));
        return null;
    }

    @Test
    void tokenIsCheckedByHash() {
        String t = Workers.newToken();
        assertTrue(Workers.checkToken(t));
        assertTrue(Workers.checkToken(" " + t + "\n"));
        assertFalse(Workers.checkToken(t + "x"));
        assertFalse(Workers.checkToken(null));
        String t2 = Workers.newToken();
        assertFalse(Workers.checkToken(t), "a new token replaces the old one");
        assertTrue(Workers.checkToken(t2));
    }

    @Test
    void heavyJobGoesToTheMacAndComesBack() throws Exception {
        File rocket = tmp.resolve("r.ork").toFile();
        Files.writeString(rocket.toPath(), "rocket bytes");
        File out = tmp.resolve("out").toFile();
        out.mkdirs();
        poll("mac-1", "heavy");
        assertTrue(Workers.heavyConnected());
        AtomicBoolean ranHere = new AtomicBoolean();
        Jobs.Remote remote = new Jobs.Remote("design", Json.map("x", 1), Map.of("rocket", rocket), out, (v, bin) -> v);
        int id = ((Number) Jobs.start("Engine 2 test", "design", null, l -> {
            ranHere.set(true);
            return null;
        }, remote).get("id")).intValue();
        Map<String, Object> got = poll("mac-1", "heavy");
        List<Object> tasks = Json.arr(got.get("tasks"));
        assertEquals(1, tasks.size(), got.toString());
        assertEquals(id, (int) Json.num(Json.obj(tasks.get(0)), "job", -1));
        assertEquals("mac-1", Jobs.job(id).get("where"));
        assertEquals("rocket bytes", Files.readString(Workers.input("mac-1", id, "rocket").toPath()));
        assertThrows(WebServer.HttpError.class, () -> Workers.input("someone-else", id, "rocket"));

        // Progress and a leaderboard ride on the next poll.
        Workers.poll(Json.map("id", "mac-1", "name", "mac-1", "takes", "heavy", "waitMs", 0, "progress",
                List.of(Json.map("job", id, "processed", 3, "total", 10, "boards", Json.map("main",
                        List.of(Json.map("rank", 1, "score", 2.5, "apogeeM", 240, "flightTimeS", 38, "detail", "best")))))));
        assertEquals(3L, ((Number) Jobs.job(id).get("processed")).longValue());

        Workers.done("mac-1", id, "done", null, new ByteArrayInputStream(zip(Json.map("savedOrk", "@out/sub/solved.ork"), "out/sub/solved.ork", "solved")));
        Map<String, Object> j = waitState(id, "done");
        assertFalse(ranHere.get(), "a heavy job never runs here while the Mac is connected");
        assertEquals("@out/sub/solved.ork", Json.obj(j.get("result")).get("savedOrk"), "the finisher here passes the value through");
        assertEquals("solved", Files.readString(new File(out, "sub/solved.ork").toPath()));
    }

    @Test
    void heavyJobRunsHereWithoutTheMac() throws Exception {
        assertFalse(Workers.heavyConnected());
        Jobs.Remote remote = new Jobs.Remote("design", Json.map(), Map.of(), null, (v, bin) -> v);
        int id = ((Number) Jobs.start("Engine 2 here", "design", null, l -> "local", remote).get("id")).intValue();
        assertEquals("local", waitState(id, "done").get("result"));
    }

    @Test
    void cancelReachesTheMac() throws Exception {
        poll("mac-1", "heavy");
        Jobs.Remote remote = new Jobs.Remote("cfd-heavy", Json.map(), Map.of(), null, (v, bin) -> v);
        // A visitor's finite-volume run: no local work at all, only the Mac may run it.
        int id = ((Number) Jobs.start("CFD finite volume", "cfd-heavy", null, null, remote).get("id")).intValue();
        assertEquals(1, Json.arr(poll("mac-1", "heavy").get("tasks")).size());
        Jobs.cancel(id);
        assertEquals(List.of(id), Json.arr(poll("mac-1", "heavy").get("cancel")));
        Workers.done("mac-1", id, "stopped", null, null);
        waitState(id, "stopped");
    }

    @Test
    void macSwitchedOffPutsItsJobsBack() throws Exception {
        poll("mac-1", "heavy");
        Jobs.Remote remote = new Jobs.Remote("design", Json.map(), Map.of(), null, (v, bin) -> v);
        int id = ((Number) Jobs.start("Engine 2 requeue", "design", null, l -> "ran here after all", remote).get("id")).intValue();
        assertEquals(1, Json.arr(poll("mac-1", "heavy").get("tasks")).size());
        Workers.done("mac-1", id, "requeue", null, null);
        assertFalse(Workers.heavyConnected(), "switching off disconnects at once");
        assertEquals("ran here after all", waitState(id, "done").get("result"), "the host's own job runs here instead");
    }

    @Test
    void visitorsHeavyJobFailsWhenTheMacLeaves() throws Exception {
        poll("mac-1", "heavy");
        Jobs.Remote remote = new Jobs.Remote("cfd-heavy", Json.map(), Map.of(), null, (v, bin) -> v);
        int id = ((Number) Jobs.start("CFD 3D finite volume", "cfd-heavy", null, null, remote).get("id")).intValue();
        assertEquals(1, Json.arr(poll("mac-1", "heavy").get("tasks")).size());
        Workers.forget("mac-1");
        Map<String, Object> j = waitState(id, "failed");
        assertTrue(String.valueOf(j.get("error")).contains("disconnected"), String.valueOf(j.get("error")));
    }

    @Test
    void lightJobsSpillToABurstWorkerOnlyWhenThisMachineIsFull() throws Exception {
        poll("burst-1", "all");
        int before = Jobs.atOnce();
        Jobs.setAtOnce(1);
        java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
        try {
            Jobs.Remote r = new Jobs.Remote("launchday", Json.map(), Map.of(), null, (v, bin) -> v);
            int a = ((Number) Jobs.start("Launch Day A", "launchday", null, l -> {
                hold.await();
                return null;
            }, r).get("id")).intValue();
            waitState(a, "running");
            assertNull(Jobs.job(a).get("where"), "the first runs here");
            int b = ((Number) Jobs.start("Launch Day B", "launchday", null, l -> "here", r).get("id")).intValue();
            assertEquals("burst-1", Jobs.job(b).get("where"), "this machine is full, so the burst worker takes it");
            assertEquals(1, Json.arr(poll("burst-1", "all").get("tasks")).size());
            Workers.done("burst-1", b, "done", null, new ByteArrayInputStream(zip(Json.map("ok", true), null, null)));
            waitState(b, "done");
        } finally {
            hold.countDown();
            Jobs.setAtOnce(before);
        }
    }

    @Test
    void outputCannotEscapeTheOutputFolder() throws Exception {
        File out = tmp.resolve("out2").toFile();
        out.mkdirs();
        poll("mac-1", "heavy");
        Jobs.Remote remote = new Jobs.Remote("weather", Json.map(), Map.of(), out, (v, bin) -> v);
        int id = ((Number) Jobs.start("Engine 3 test", "weather", null, l -> null, remote).get("id")).intValue();
        poll("mac-1", "heavy");
        Workers.done("mac-1", id, "done", null, new ByteArrayInputStream(zip(Json.map(), "out/../../evil.txt", "x")));
        Map<String, Object> j = waitState(id, "failed");
        assertTrue(String.valueOf(j.get("error")).contains("Bad path"), String.valueOf(j.get("error")));
        assertFalse(tmp.resolve("evil.txt").toFile().exists());
    }

    @Test
    void markersOnlyForFilesInTheOutputFolder() throws Exception {
        File out = tmp.resolve("o").toFile();
        assertEquals("@out/a/b.txt", WorkerClient.marker(out, new File(out, "a/b.txt")));
        assertNull(WorkerClient.marker(out, tmp.resolve("elsewhere.txt").toFile()));
    }
}
