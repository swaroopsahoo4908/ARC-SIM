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
        Users.kick("ngrokuser");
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

    /** A request as a tunnel delivers it: the public host name, the visitor's address in a forwarding header. */
    private static HttpResponse<String> via(String host, boolean cloudflare, String method, String path, String form, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("X-Forwarded-For", cloudflare ? "198.51.100.7" : "192.0.2.44")
                .method(method, form == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(form));
        b.setHeader("X-Forwarded-Host", host);
        if (cloudflare) b.header("CF-Connecting-IP", "198.51.100.7").header("CF-Ray", "8f1e2d3c4b5a6978-IAD");
        if (form != null) b.header("Content-Type", "application/x-www-form-urlencoded");
        if (cookie != null) b.header("Cookie", cookie);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void adminOnCloudflareManagesUsersOnNgrok() throws Exception {
        // A visitor signs in on the ngrok link...
        HttpResponse<String> v = via("abc123.ngrok-free.dev", false, "POST", "login", "user=ngrokuser&password=site+password+1", null);
        assertEquals(303, v.statusCode(), v.body());
        String vc = cookie(v);
        assertEquals(200, via("abc123.ngrok-free.dev", false, "GET", "api/info", null, vc).statusCode());
        // ...and the host signs in on /admin through Cloudflare.
        HttpResponse<String> a = via("arcsim.dpdns.org", true, "POST", "admin", "password=admin+password+12", null);
        assertEquals(303, a.statusCode(), a.body());
        String ac = cookie(a);
        String hosting = via("arcsim.dpdns.org", true, "GET", "api/hosting", null, ac).body();
        assertTrue(hosting.contains("\"id\":\"ngrokuser\""), "the ngrok visitor is in the admin's Users table: " + hosting);
        java.util.Map<String, Object> row = Users.list().stream().filter(u -> "ngrokuser".equals(u.get("id"))).findFirst().orElseThrow();
        assertEquals("ngrok", row.get("via"));
        java.util.Map<String, Object> me = Users.list().stream().filter(u -> "admin".equals(u.get("id"))).findFirst().orElseThrow();
        assertEquals("Cloudflare", me.get("via"));
        // Kick from the Cloudflare admin page reaches the ngrok visitor.
        HttpResponse<String> k = via("arcsim.dpdns.org", true, "POST", "api/hosting/kick", "{\"id\":\"ngrokuser\"}", ac);
        assertEquals(200, k.statusCode(), k.body());
        assertEquals(401, via("abc123.ngrok-free.dev", false, "GET", "api/info", null, vc).statusCode(), "signed out on ngrok too");
        // Block keeps them out on either link.
        HttpResponse<String> v2 = via("abc123.ngrok-free.dev", false, "POST", "login", "user=ngrokuser&password=site+password+1", null);
        assertEquals(303, v2.statusCode());
        assertEquals(200, via("arcsim.dpdns.org", true, "POST", "api/hosting/block", "{\"id\":\"ngrokuser\"}", ac).statusCode());
        assertNotEquals(303, via("arcsim.dpdns.org", true, "POST", "login", "user=ngrokuser&password=site+password+1", null).statusCode(),
                "blocked on the Cloudflare link as well");
        Users.unblockAll();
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
