package com.arc.sim.web;

import com.arc.sim.lib.Json;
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

/** Starts browser mode on a free port and walks the main API paths the web page uses. */
class WebServerSmokeTest {

    private static String base;
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    @BeforeAll
    static void start() throws Exception {
        base = WebServer.start(0);
    }

    @AfterAll
    static void stop() {
        WebServer.stop();
    }

    private static HttpResponse<String> send(String method, String path, String body, String origin) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path.substring(1)))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (origin != null) b.header("Origin", origin);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, Object> call(String method, String path, String body) throws Exception {
        HttpResponse<String> r = send(method, path, body, base.substring(0, base.length() - 1));
        assertEquals(200, r.statusCode(), path + " -> " + r.body());
        return Json.obj(Json.parse(r.body()));
    }

    @Test
    void servesThePage() throws Exception {
        HttpResponse<String> r = send("GET", "/", null, null);
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("app.js"));
    }

    @Test
    void infoLibraryAndMotors() throws Exception {
        assertTrue(Json.num(call("GET", "/api/info", null), "motorCount", 0) > 1400);
        Map<String, Object> lib = call("GET", "/api/library", null);
        assertFalse(Json.arr(lib.get("parachutes")).isEmpty());
        List<Object> motors = Json.arr(call("GET", "/api/motors?q=F42T", null).get("motors"));
        assertFalse(motors.isEmpty());
        Map<String, Object> calc = call("GET", "/api/library/print-calc?filament=pla-basic&walls=2&infill=15&thicknessMm=2.66", null);
        assertEquals(0.747, Json.num(calc, "solidFraction", 0), 0.002);
    }

    @Test
    void openEditUndoAndSimulateADesign() throws Exception {
        Map<String, Object> opened = call("POST", "/api/rockets", "{\"source\":\"design\",\"id\":\"MOD3B\"}");
        String id = Json.str(opened, "id", "");
        assertFalse(id.isEmpty());
        Map<String, Object> sim = call("POST", "/api/rockets/" + id + "/simulate", "{\"options\":{\"motor\":\"F20W\",\"delayS\":4}}");
        assertTrue(Boolean.TRUE.equals(sim.get("ok")), String.valueOf(sim.get("error")));
        double ft = Json.num(sim, "apogeeFt", 0);
        assertTrue(ft > 600 && ft < 850, "MOD3B on the F20W NAR curve, calm air: " + ft + " ft");
        assertTrue(Json.num(sim, "minStabilityCal", -1) > 1.0, "ascent stability " + sim.get("minStabilityCal"));
        call("DELETE", "/api/rockets/" + id, null);
    }

    @Test
    void refusesCrossSiteWrites() throws Exception {
        HttpResponse<String> r = send("POST", "/api/library/cords", "{}", "http://evil.example");
        assertEquals(403, r.statusCode());
    }
}
