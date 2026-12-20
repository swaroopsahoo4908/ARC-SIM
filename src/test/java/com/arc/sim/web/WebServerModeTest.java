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
 * Server mode (the full app on a machine of its own): every request is a visitor's, even from 127.0.0.1 where the
 * tunnel connects from; the host signs in on /admin and then gets the Hosting tab and every engine.
 */
class WebServerModeTest {

    private static String base;
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeAll
    static void start() throws Exception {
        WebServer.stop();
        WebServer.serverMode = true;
        WebServer.serverAddress = "https://arcsim.example.org";
        WebServer.setPassword("site password 1");
        Access.setAdminPassword("admin password 12");
        base = WebServer.start(0, true);
    }

    @AfterAll
    static void stop() {
        WebServer.stop();
        WebServer.serverMode = false;
        WebServer.serverAddress = null;
        WebServer.setPassword(null);
        Access.setAdminPassword(null);
        Users.kick("admin");
        Users.kick("visitor1");
    }

    /** From 127.0.0.1 with no forwarding headers: what cloudflared looks like on the server. */
    private static HttpResponse<String> req(String method, String path, String form, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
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
    void localhostIsAVisitorOnAServer() throws Exception {
        assertEquals(401, req("GET", "api/info", null, null).statusCode(), "no sign-in, no app, even from 127.0.0.1");
        assertTrue(req("GET", "", null, null).body().contains("User ID"), "the sign-in page");
    }

    @Test
    void visitorsGetNoHostingAndNoEngine1() throws Exception {
        HttpResponse<String> in = req("POST", "login", "user=visitor1&password=site+password+1", null);
        assertEquals(303, in.statusCode(), in.body());
        String c = cookie(in);
        String info = req("GET", "api/info", null, c).body();
        assertTrue(info.contains("\"server\":true"), info);
        assertTrue(info.contains("\"host\":false"), info);
        assertTrue(info.contains("\"admin\":false"), info);
        assertEquals(403, req("GET", "api/hosting", null, c).statusCode(), "Hosting is the host's");
        assertEquals(403, req("POST", "api/hosting", "{\"action\":\"kick\",\"id\":\"admin\"}", c).statusCode());
    }

    @Test
    void adminIDIsReserved() throws Exception {
        assertEquals(400, req("POST", "login", "user=admin&password=site+password+1", null).statusCode(),
                "a visitor can't take the admin's ID");
    }

    @Test
    void adminSignsInAndActsAsTheHost() throws Exception {
        assertEquals(200, req("GET", "admin", null, null).statusCode());
        assertEquals(401, req("POST", "admin", "password=nope", null).statusCode());
        HttpResponse<String> in = req("POST", "admin", "password=admin+password+12", null);
        assertEquals(303, in.statusCode(), in.body());
        assertTrue(in.headers().firstValue("Set-Cookie").orElse("").contains("SameSite=Strict"));
        String c = cookie(in);
        String info = req("GET", "api/info", null, c).body();
        assertTrue(info.contains("\"admin\":true"), info);
        assertTrue(info.contains("\"host\":true"), info);
        HttpResponse<String> h = req("GET", "api/hosting", null, c);
        assertEquals(200, h.statusCode(), h.body());
        assertTrue(h.body().contains("https://arcsim.example.org"), h.body());
        assertTrue(h.body().contains("\"passwordSet\":true"), h.body());
        assertTrue(Users.list().stream().anyMatch(u -> "admin".equals(u.get("id"))));
    }

    @Test
    void adminPasswordRules() {
        assertThrows(IllegalArgumentException.class, () -> Access.setAdminPassword("short"));
        assertTrue(Access.checkAdmin("admin password 12"));
        assertFalse(Access.checkAdmin("admin password 13"));
        assertFalse(Access.checkAdmin(null));
    }
}
