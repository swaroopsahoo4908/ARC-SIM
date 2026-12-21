package com.arc.sim.web;

import com.arc.sim.lib.Json;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScorecardRateLimitTest {

    @Test
    @SuppressWarnings("unchecked")
    void scorecardTracksBiasAndSpread() throws Exception {
        File f = Files.createTempFile("score", ".json").toFile();
        f.delete();
        Scorecard s = new Scorecard(f);
        double[][] flights = {{800, 780, 38.0, 39.1}, {800, 770, 38.5, 39.0}, {790, 775, 38.0, 38.6}};
        for (double[] x : flights) {
            Map<String, Object> e = s.add(Json.map("prediction", Json.map("rocket", "MOD3B", "apogeeFt", x[0], "apogeeSdFt", 15.0, "timeS", x[2], "timeSdS", 0.8)));
            s.actual(Json.map("id", e.get("id"), "apogeeFt", x[1], "timeS", x[3]));
        }
        s.add(Json.map("prediction", Json.map("rocket", "MOD3B", "apogeeFt", 805.0, "timeS", 38.0))); // not flown yet
        Map<String, Object> l = s.list();
        assertEquals(4, ((List<Object>) l.get("entries")).size());
        Map<String, Object> r = Json.obj(((List<Object>) l.get("rockets")).get(0));
        assertEquals(3, ((Number) r.get("flights")).intValue());
        assertEquals(-(20 + 30 + 15) / 3.0, ((Number) r.get("apogeeBiasFt")).doubleValue(), 1e-9);
        assertEquals(Math.sqrt((Math.pow(-20 + 65 / 3.0, 2) + Math.pow(-30 + 65 / 3.0, 2) + Math.pow(-15 + 65 / 3.0, 2)) / 2),
                ((Number) r.get("apogeeSpreadFt")).doubleValue(), 1e-9);
        assertEquals((1.1 + 0.5 + 0.6) / 3, ((Number) r.get("timeBiasS")).doubleValue(), 1e-9);
        assertEquals(1 / 3.0, ((Number) r.get("withinSdShare")).doubleValue(), 1e-9, "only the 15 ft miss was inside +/- 15 ft");
        // From an altimeter log.
        Map<String, Object> e = s.add(Json.map("prediction", Json.map("rocket", "V2", "apogeeFt", 800.0, "timeS", 39.0)));
        StringBuilder log = new StringBuilder("Time (s),Altitude (m)\n");
        for (int i = -30; i < 0; i++) log.append(String.format(java.util.Locale.ROOT, "%.2f,0.00%n", i * 0.1)); // on the pad
        for (int i = 0; i <= 400; i++) {
            double t = i * 0.1, h = t < 7 ? 244 * Math.sin(t / 7 * Math.PI / 2) : Math.max(0, 244 - 7.6 * (t - 7));
            log.append(String.format(java.util.Locale.ROOT, "%.2f,%.2f%n", t, h));
        }
        Map<String, Object> got = s.actual(Json.map("id", e.get("id"), "logName", "flight.csv", "logText", log.toString()));
        assertEquals(244 / 0.3048, ((Number) got.get("actualApogeeFt")).doubleValue(), 0.03 * 244 / 0.3048, String.valueOf(got));
        s.delete((String) e.get("id"));
        assertEquals(4, ((List<Object>) s.list().get("entries")).size());
        f.delete();
    }

    @Test
    void rateLimits() {
        RateLimit.reset();
        int ok = 0;
        for (int i = 0; i < 100; i++) if (RateLimit.request("198.51.100.200", false) == 0) ok++;
        assertTrue(ok >= 40 && ok <= 41, "a burst of 40 before sign-in, then wait: " + ok);
        assertTrue(RateLimit.request("198.51.100.200", false) > 0);
        assertEquals(0, RateLimit.request("198.51.100.201", false), "another address has its own bucket");
        int signed = 0;
        for (int i = 0; i < 400; i++) if (RateLimit.request("198.51.100.200", true) == 0) signed++;
        assertTrue(signed >= 300 && signed <= 302, "signed in: " + signed);
        for (int i = 0; i < RateLimit.STARTS_PER_HOUR; i++) RateLimit.jobStart("rl-user");
        assertThrows(IllegalStateException.class, () -> RateLimit.jobStart("rl-user"));
        RateLimit.jobStart("rl-other");
        RateLimit.reset();
    }
}
