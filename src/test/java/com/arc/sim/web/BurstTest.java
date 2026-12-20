package com.arc.sim.web;

import com.arc.sim.lib.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;

/** The extra computer on demand: the host's start command when jobs wait, the stop command once it sits idle. */
class BurstTest {

    @TempDir
    Path tmp;

    @AfterEach
    void cleanUp() {
        Workers.forget("burst-t");
        Burst.reset();
    }

    private static void waitFor(File f) throws InterruptedException {
        long end = System.currentTimeMillis() + 10_000;
        while (!f.isFile() && System.currentTimeMillis() < end) Thread.sleep(20);
        assertTrue(f.isFile(), f + " was never written");
    }

    @Test
    void startsWhenJobsWaitAndStopsWhenIdle() throws Exception {
        Burst.reset();
        File started = tmp.resolve("started").toFile(), stopped = tmp.resolve("stopped").toFile();
        Burst.Settings s = new Burst.Settings();
        s.start = "echo up > '" + started + "'";
        s.stop = "echo down > '" + stopped + "'";
        s.waitSec = 0;
        s.idleMinutes = 0;
        s.bootMinutes = 10;
        int before = Jobs.atOnce();
        Jobs.setAtOnce(1);
        CountDownLatch hold = new CountDownLatch(1);
        try {
            long now = System.currentTimeMillis();
            Burst.tick(s, now);
            assertEquals("off", Burst.status().get("state"), "nothing waiting, nothing started");
            Jobs.start("busy", "launchday", null, l -> {
                hold.await();
                return null;
            });
            Jobs.start("waiting", "launchday", null, l -> null);
            Burst.tick(s, now + 1000);
            assertEquals("starting", Burst.status().get("state"));
            waitFor(started);
            Workers.poll(Json.map("id", "burst-t", "name", "burst-t", "takes", "all", "burst", true, "waitMs", 0));
            Burst.tick(s, now + 60_000);
            assertEquals("on", Burst.status().get("state"));
            Burst.tick(s, now + 120_000);
            waitFor(stopped);
            Workers.forget("burst-t");
            Burst.tick(s, now + 130_000);
            assertEquals("off", Burst.status().get("state"));
            assertTrue(Burst.hoursThisMonth(now + 130_000) > 0.03, "boot and run time are counted");
        } finally {
            hold.countDown();
            Jobs.setAtOnce(before);
        }
    }

    @Test
    void noStartWithoutACommandOrPastTheCap() throws Exception {
        Burst.reset();
        Burst.Settings s = new Burst.Settings();
        s.start = "";
        s.waitSec = 0;
        int before = Jobs.atOnce();
        Jobs.setAtOnce(1);
        CountDownLatch hold = new CountDownLatch(1);
        try {
            Jobs.start("busy2", "launchday", null, l -> {
                hold.await();
                return null;
            });
            Jobs.start("waiting2", "launchday", null, l -> null);
            Burst.tick(s, System.currentTimeMillis());
            assertEquals("off", Burst.status().get("state"));
            s.start = "true";
            Burst.addHours(0.001);
            s.hourCap = 0.0005;
            Burst.tick(s, System.currentTimeMillis());
            assertEquals("off", Burst.status().get("state"));
            assertTrue(String.valueOf(Burst.status().get("last")).startsWith("Cap reached"), String.valueOf(Burst.status().get("last")));
        } finally {
            hold.countDown();
            Jobs.setAtOnce(before);
        }
    }
}
