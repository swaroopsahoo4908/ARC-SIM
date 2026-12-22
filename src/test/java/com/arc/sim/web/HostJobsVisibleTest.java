package com.arc.sim.web;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** A web user's job list also shows the host's running jobs, read-only; other users' jobs stay hidden. */
class HostJobsVisibleTest {

    @Test
    @SuppressWarnings("unchecked")
    void hostJobsShowReadOnly() throws Exception {
        CountDownLatch hold = new CountDownLatch(1);
        try {
            int hostId = ((Number) Jobs.start("Host CFD", "x", null, l -> {
                hold.await(20, TimeUnit.SECONDS);
                return null;
            }).get("id")).intValue();
            int otherId = ((Number) Jobs.start("Bob's run", "x", "hv-bob", l -> {
                hold.await(20, TimeUnit.SECONDS);
                return null;
            }).get("id")).intValue();
            Thread.sleep(200);
            List<Object> jobs = (List<Object>) Jobs.status(-1, "hv-alice").get("jobs");
            Map<String, Object> host = null;
            for (Object o : jobs) {
                Map<String, Object> m = (Map<String, Object>) o;
                assertNotEquals(otherId, ((Number) m.get("id")).intValue(), "another user's job stays private");
                if (((Number) m.get("id")).intValue() == hostId) host = m;
            }
            assertNotNull(host, "the host's job is on Alice's list");
            assertEquals(Boolean.TRUE, host.get("host"));
            assertTrue(String.valueOf(Jobs.status(-1, "hv-alice").get("summary")).contains("host:"));
            assertFalse(Jobs.cancel(hostId, "hv-alice"), "but she can't cancel it");
            assertNull(Jobs.job(hostId, "hv-alice"));
        } finally {
            hold.countDown();
            Thread.sleep(300);
        }
    }
}
