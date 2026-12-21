package com.arc.sim.web;

import com.arc.sim.CpuLimit;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class FairQueueTest {

    @Test
    void whenASlotFreesTheUserWithLessRunningGoesFirst() throws Exception {
        int before = CpuLimit.webCores();
        CpuLimit.setWebCores(Math.min(2, CpuLimit.TOTAL));
        if (CpuLimit.webCores() < 2) return; // needs two cores to run two jobs at once
        CountDownLatch firstDone = new CountDownLatch(1), all = new CountDownLatch(1);
        List<String> started = new CopyOnWriteArrayList<>();
        try {
            Jobs.start("A1", "x", "fair-a", l -> {
                started.add("A1");
                firstDone.await(20, TimeUnit.SECONDS);
                return null;
            });
            Jobs.start("A2", "x", "fair-a", l -> {
                started.add("A2");
                all.await(20, TimeUnit.SECONDS);
                return null;
            });
            for (int i = 0; i < 50 && started.size() < 2; i++) Thread.sleep(50);
            Jobs.start("A3", "x", "fair-a", l -> {
                started.add("A3");
                return null;
            });
            Jobs.start("B1", "x", "fair-b", l -> {
                started.add("B1:" + CpuLimit.threads(64));
                all.await(20, TimeUnit.SECONDS);
                return null;
            });
            Thread.sleep(200);
            assertEquals(2, started.size(), "two slots, two running");
            firstDone.countDown();
            for (int i = 0; i < 50 && started.size() < 3; i++) Thread.sleep(50);
            assertEquals("B1:1", started.get(2), "B goes before A's third job, and A and B share the two cores");
        } finally {
            firstDone.countDown();
            all.countDown();
            Thread.sleep(300);
            CpuLimit.setWebCores(before);
        }
    }
}
