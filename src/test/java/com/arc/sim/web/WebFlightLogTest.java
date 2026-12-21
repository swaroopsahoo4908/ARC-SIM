package com.arc.sim.web;

import com.arc.sim.AppConfig;
import com.arc.sim.EnvironmentPoint;
import com.arc.sim.FlightCal;
import com.arc.sim.FlightLog;
import com.arc.sim.LaunchSite;
import com.arc.sim.SimRunner;
import com.arc.sim.lib.Designs;
import com.arc.sim.lib.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Flight Logs in browser mode: a visitor fits a shared ARC design to their log; the calibration lands in their folder. */
class WebFlightLogTest {

    private static String base, key;
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    @BeforeAll
    static void start() throws Exception {
        WebServer.stop();
        base = WebServer.start(0, true);
        String u = WebServer.shareUrls().get(0);
        key = u.substring(u.indexOf("key=") + 4);
    }

    @AfterAll
    static void stop() throws Exception {
        WebServer.stop();
        WebUsersTest.deleteUserFolder("flyer");
    }

    private static Map<String, Object> call(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("X-Forwarded-For", "10.7.0.7")
                .header("X-ArcSim-Key", key).header("X-ArcSim-User", "flyer");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), path + ": " + r.body());
        Object o = Json.parse(r.body());
        return o instanceof Map ? Json.obj(o) : Map.of("list", o);
    }

    @Test
    void visitorCalibratesASharedDesign() throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3B"));
        EnvironmentPoint env = new EnvironmentPoint(2.0, 0.4, 0.10, 270, 15, 1013.25, LaunchSite.MDRA_SOD_FARM);
        SimRunner truth = new SimRunner(ork);
        truth.setCalibration(new FlightCal(1.2, 1.0, null));
        truth.setNominalDeployment(true);
        SimRunner.Series s = truth.series(env, 9);
        StringBuilder csv = new StringBuilder("Time (s),Altitude (ft)\n");
        for (double t = 0; t <= s.t[s.t.length - 1]; t += 0.1) csv.append(String.format(Locale.ROOT, "%.1f,%.1f%n", t, FlightLog.interp(s.t, s.alt, t) / FlightLog.FT));
        String up = (String) call("POST", "api/files/upload?name=f1.csv&folder=OpenRocket/Uploads", csv.toString()).get("path");

        Map<String, Object> parsed = call("POST", "api/flightlog/parse", Json.write(Json.map("path", up)));
        assertEquals("ft", Json.str(Json.obj(parsed.get("detected")), "altUnit", ""));
        assertNotNull(parsed.get("curve"));

        String design = (String) call("GET", "api/designs/MOD3B", null).get("path");
        Map<String, Object> job = call("POST", "api/jobs/calibrate", Json.write(Json.map("path", design, "logPath", up,
                "weather", Json.map("windAvg", 2.0, "windGust", 3.0, "windDir", 270.0, "tempC", 15.0, "pressureMbar", 1013.25))));
        int id = ((Number) job.get("id")).intValue();
        Map<String, Object> j = null;
        for (int i = 0; i < 120; i++) {
            Thread.sleep(500);
            j = call("GET", "api/jobs/job?id=" + id, null);
            if ("done".equals(j.get("state")) || "failed".equals(j.get("state"))) break;
        }
        assertEquals("done", j.get("state"), String.valueOf(j));
        Map<String, Object> r = Json.obj(j.get("result"));
        assertEquals(1.2, Json.num(r, "dragFactor", 0), 0.06);

        Map<String, Object> saved = call("POST", "api/flightlog/save", Json.write(Json.map("key", r.get("key"), "notes", "first flight")));
        assertEquals(true, saved.get("copied"), "a shared design is copied into the user's folder");
        assertTrue(((String) saved.get("saved")).startsWith("OpenRocket/Web Users/flyer/Flight Logs/"));
        assertNull(FlightCal.find(ork), "the shared design is untouched");
        Map<String, Object> cal = call("GET", "api/flightlog/calibration?path=" + URLEncoder.encode(design, StandardCharsets.UTF_8), null);
        assertNotNull(cal.get("calibration"), "the design reads as calibrated for this user");
        Object book = call("GET", "api/flightlog/notebook", null).get("list");
        assertEquals(1, Json.arr(book).size());
        assertTrue(new File(AppConfig.appDir(), "OpenRocket/Web Users/flyer/Flight Logs/notebook.json").isFile());
    }
}
