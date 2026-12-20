package com.arc.sim.web;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The host away from the hosting Mac: <address>/admin with the admin password gives the Hosting tab and every
 * engine, through the same public link visitors use. Visitors get neither.
 */
class WebAdminTest {

    private static String base;
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    /** How a request through ngrok or the Cloudflare tunnel looks: from loopback, with a forwarding header. */
    private static final String FROM = "203.0.113.9";

    @BeforeAll
    static void start() throws Exception {
        WebServer.stop();
        WebServer.setPassword("site password 1");
        Access.setAdminPassword("admin password 12");
        base = WebServer.start(0, false, true);
    }

    @AfterAll
    static void stop() {
        WebServer.stop();
        WebServer.setPassword(null);
        Access.setAdminPassword(null);
        Users.kick("admin");
        Users.kick("visitor1");
    }

    private static HttpResponse<String> req(String method, String path, String form, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("X-Forwarded-For", FROM)
                .method(method, form == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(form));
        if (form != null) b.header("Content-Type", "application/x-www-form-urlencoded");
        if (cookie != null) b.header("Cookie", cookie);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String cookie(HttpResponse<String> r) {
        String c = r.headers().allValues("Set-Cookie").stream().filter(s -> s.startsWith("arcsim_session=")).findFirst().orElseThrow();
        return c.substring(0, c.indexOf(';'));
    }

    @Test
    void adminSignsInFromAnywhereAndGetsTheHostingTab() throws Exception {
        assertTrue(req("GET", "admin", null, null).body().contains("Admin password"), "the admin sign-in page");
        assertEquals(401, req("POST", "admin", "password=wrong+password", null).statusCode());
        HttpResponse<String> in = req("POST", "admin", "password=admin+password+12", null);
        assertEquals(303, in.statusCode(), in.body());
        String c = cookie(in);
        String info = req("GET", "api/info", null, c).body();
        assertTrue(info.contains("\"admin\":true"), info);
        assertTrue(info.contains("\"host\":true"), "treated like the Mac's own browser: " + info);
        HttpResponse<String> h = req("GET", "api/hosting", null, c);
        assertEquals(200, h.statusCode(), h.body());
        assertTrue(h.body().contains("\"address2\""), h.body());
    }

    @Test
    void visitorsGetNoHostingTab() throws Exception {
        HttpResponse<String> in = req("POST", "login", "user=visitor1&password=site+password+1", null);
        assertEquals(303, in.statusCode(), in.body());
        String c = cookie(in);
        String info = req("GET", "api/info", null, c).body();
        assertTrue(info.contains("\"host\":false"), info);
        assertEquals(403, req("GET", "api/hosting", null, c).statusCode());
        assertEquals(400, req("POST", "login", "user=admin&password=site+password+1", null).statusCode(), "the ID admin is reserved");
        assertEquals(401, req("POST", "admin", "password=site+password+1", null).statusCode(), "the site password isn't the admin password");
    }
}
