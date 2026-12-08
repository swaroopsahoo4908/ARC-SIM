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

/**
 * The browser page's copies of the window: the rocket preview and the CFD / Fin Lab panels drawn on the server,
 * their controls map, combo and field edits, unchanged frames, the job list with its leaderboards, and Inspect Rocket.
 */
class WebViewsTest {

    private static String base;
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    @BeforeAll
    static void start() throws Exception {
        System.setProperty("java.awt.headless", "true");
        base = WebServer.start(0);
    }

    @AfterAll
    static void stop() {
        WebServer.stop();
    }

    private static HttpResponse<byte[]> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path.substring(1))).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static Map<String, Object> call(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path.substring(1)))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json").header("Origin", base.substring(0, base.length() - 1));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), path + " -> " + r.body());
        return Json.obj(Json.parse(r.body()));
    }

    private static boolean png(byte[] b) {
        return b.length > 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
    }

    @Test
    void previewDrawsTheRocketAndSkipsUnchangedFrames() throws Exception {
        String design = Json.str(call("GET", "/api/designs/MOD3C", null), "path", "");
        Map<String, Object> r = call("POST", "/api/view/testpreview1/rocket", "{\"path\":\"" + design + "\"}");
        assertEquals("CSWARCMOD3C.ork", r.get("name"));
        HttpResponse<byte[]> first = get("/api/view/testpreview1.png?w=600&h=160");
        assertEquals(200, first.statusCode());
        assertTrue(png(first.body()));
        String hash = first.headers().firstValue("X-Frame-Hash").orElseThrow();
        assertEquals(204, get("/api/view/testpreview1.png?w=600&h=160&have=" + hash).statusCode());
        call("POST", "/api/view/testpreview1/event", "{\"type\":\"press\",\"x\":300,\"y\":80}");
        call("POST", "/api/view/testpreview1/event", "{\"type\":\"drag\",\"x\":340,\"y\":90}");
        call("POST", "/api/view/testpreview1/event", "{\"type\":\"release\",\"x\":340,\"y\":90}");
        assertEquals(200, get("/api/view/testpreview1.png?w=600&h=160").statusCode());
    }

    @Test
    void cfdPanelMapsItsControlsAndTakesEdits() throws Exception {
        HttpResponse<byte[]> img = get("/api/view/testcfd1.png?kind=cfd&w=1400&h=560");
        assertEquals(200, img.statusCode());
        assertTrue(png(img.body()));
        Map<String, Object> map = call("GET", "/api/view/testcfd1/map", null);
        List<Object> controls = Json.arr(map.get("controls"));
        Map<String, Object> combo = null, spin = null;
        for (Object o : controls) {
            Map<String, Object> c = Json.obj(o);
            List<Object> items = Json.arr(c.get("items"));
            if (combo == null && "combo".equals(c.get("kind")) && items.size() >= 4 && String.valueOf(items.get(0)).startsWith("Velocity")) combo = c;
            if (spin == null && "text".equals(c.get("kind")) && "right".equals(c.get("align"))) spin = c;
        }
        assertNotNull(combo, "the Flow Field 'Show' combo is mapped");
        assertNotNull(spin, "a spinner's number box is mapped");
        call("POST", "/api/view/testcfd1/set", "{\"path\":" + Json.write(combo.get("path")) + ",\"index\":2}");
        call("POST", "/api/view/testcfd1/set", "{\"path\":" + Json.write(spin.get("path")) + ",\"text\":\"42\"}");
        Map<String, Object> after = null;
        for (Object o : Json.arr(call("GET", "/api/view/testcfd1/map", null).get("controls"))) {
            Map<String, Object> c = Json.obj(o);
            if (c.get("path").equals(combo.get("path"))) assertEquals(2, ((Number) c.get("index")).intValue());
            if (c.get("path").equals(spin.get("path"))) after = c;
        }
        assertNotNull(after);
        assertEquals("42", after.get("value"));
    }

    @Test
    void panelMessagesGoToThePage() throws Exception {
        get("/api/view/testlaunch1.png?kind=launch&w=1400&h=560");
        // "Export CSV" before any launch: LaunchPanel's warning comes back as an event instead of a dialog.
        Views.View v = Views.get("testlaunch1");
        Views.onEdt(() -> com.arc.sim.Dialogs.message(v.comp, "Simulate a launch first.", "Live Launch",
                javax.swing.JOptionPane.WARNING_MESSAGE));
        List<Object> events = Json.arr(call("GET", "/api/view/testlaunch1/map", null).get("events"));
        assertEquals(1, events.size());
        assertEquals("warn", Json.obj(events.get(0)).get("kind"));
        assertTrue(Json.arr(call("GET", "/api/view/testlaunch1/map", null).get("events")).isEmpty(), "events are drained");
    }

    @Test
    void inspectListsTheSolverComponents() throws Exception {
        String design = Json.str(call("GET", "/api/designs/MOD3C", null), "path", "");
        Map<String, Object> r = call("POST", "/api/inspect", "{\"path\":\"" + design + "\",\"view\":\"testpreview2\"}");
        assertFalse(Json.arr(r.get("fins")).isEmpty());
        assertFalse(Json.arr(r.get("parachutes")).isEmpty());
        assertNotNull(r.get("finSet"));
        assertEquals(200, get("/api/view/testpreview2.png?w=400&h=120").statusCode());
    }

    @Test
    void jobListShowsRowsAndHonoursRunAtOnce() throws Exception {
        Map<String, Object> s = call("GET", "/api/jobs/status", null);
        assertNotNull(s.get("jobs"));
        assertNotNull(s.get("summary"));
        int before = ((Number) s.get("atOnce")).intValue();
        // Now the web core budget: capped at the cores this computer has.
        int max = ((Number) s.get("maxAtOnce")).intValue();
        assertEquals(1, ((Number) call("POST", "/api/jobs/atonce", "{\"n\":1}").get("atOnce")).intValue());
        assertEquals(max, ((Number) call("POST", "/api/jobs/atonce", "{\"n\":" + (max + 5) + "}").get("atOnce")).intValue());
        call("POST", "/api/jobs/atonce", "{\"n\":" + before + "}");
    }
}
