package com.arc.sim.web;

import com.arc.sim.lib.Designs;
import com.arc.sim.lib.Json;
import com.arc.sim.lib.Library;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Inspect Rocket in the browser lists the parachute and shock cord the rocket options put on, not the file's. */
class WebInspectOptionsTest {

    private static String base;
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    @BeforeAll
    static void start() throws Exception {
        WebServer.stop();
        base = WebServer.start(0, false);
    }

    @AfterAll
    static void stop() {
        WebServer.stop();
    }

    private static Map<String, Object> inspect(Map<String, Object> options) throws Exception {
        String path = Designs.extract(Designs.byId("MOD3C")).getAbsolutePath();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "api/inspect"))
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(Json.map("path", path, "options", options))))
                .header("Content-Type", "application/json").build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), r.body());
        return Json.obj(Json.parse(r.body()));
    }

    private static String heldLabel(Map<String, Object> r) {
        for (Object o : Json.arr(r.get("parachutes"))) {
            Map<String, Object> p = Json.obj(o);
            if (p.get("id").equals(r.get("parachute"))) return (String) p.get("label");
        }
        return null;
    }

    @Test
    void asSavedThenWithTheOptions() throws Exception {
        Map<String, Object> plain = inspect(Map.of());
        assertTrue(heldLabel(plain).contains("Parachute 15 in"), heldLabel(plain));

        Map<String, Object> opt = inspect(Map.of("parachute", "estes-nylon-18", "cordLengthM", 1.4));
        String label = Library.get().parachute("estes-nylon-18").label();
        assertTrue(heldLabel(opt).contains(label) && heldLabel(opt).contains("0.457"), "the held parachute is the 18 in: " + heldLabel(opt));
        assertEquals(plain.get("parachute"), opt.get("parachute"), "same component, so the pick carries over to the job");
        String rec = (String) opt.get("recovery");
        assertTrue(rec.contains(label) && rec.contains("457 mm") && rec.contains("1.40 m"), rec);
        assertFalse(((List<?>) opt.get("applied")).isEmpty());
    }

    @Test
    void badOptionStillInspects() throws Exception {
        Map<String, Object> r = inspect(Map.of("parachute", "no-such-chute"));
        assertNotNull(r.get("optionsError"));
        assertFalse(Json.arr(r.get("parachutes")).isEmpty());
    }
}
