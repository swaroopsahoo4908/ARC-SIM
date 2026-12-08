package com.arc.sim.web;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Shared browser mode: other computers need the key. A request through a proxy or tunnel on this machine counts as
 * remote, which the tests use to stand in for another computer.
 */
class WebShareTest {

    private static String base;
    private static String key;
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    @BeforeAll
    static void start() throws Exception {
        WebServer.stop();
        base = WebServer.start(0, true);
        List<String> urls = WebServer.shareUrls();
        assertTrue(WebServer.isShared());
        key = urls.isEmpty() ? null : urls.get(0).substring(urls.get(0).indexOf("key=") + 4);
        assertNotNull(key, "share link");
    }

    @AfterAll
    static void stop() throws Exception {
        WebServer.stop();
        WebUsersTest.deleteUserFolder("tester");
        WebUsersTest.deleteUserFolder("alice");
    }

    private static HttpResponse<String> get(String path, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).GET();
        for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void thisComputerNeedsNoKey() throws Exception {
        assertEquals(200, get("api/info").statusCode());
    }

    @Test
    void remoteWithoutKeyIsRefused() throws Exception {
        assertEquals(403, get("api/info", "X-Forwarded-For", "10.0.0.9").statusCode());
        assertEquals(403, get("api/info?key=wrong", "X-Forwarded-For", "10.0.0.9").statusCode());
    }

    @Test
    void remoteWithKeyPicksAUserIdThenGetsASession() throws Exception {
        HttpResponse<String> r = get("?key=" + key, "X-Forwarded-For", "10.0.0.9");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("User ID"), "sign-in page asks for a user ID");
        assertFalse(r.body().contains("type=\"password\""), "the key vouches, no password asked");
        String cookie = r.headers().firstValue("Set-Cookie").orElse("");
        assertTrue(cookie.startsWith("arcsim_key=" + key) && cookie.contains("HttpOnly"), cookie);
        assertEquals(401, get("api/info", "X-Forwarded-For", "10.0.0.9", "Cookie", "arcsim_key=" + key).statusCode(),
                "the key alone is not a session");

        HttpRequest login = HttpRequest.newBuilder(URI.create(base + "login")).header("X-Forwarded-For", "10.0.0.9")
                .header("Cookie", "arcsim_key=" + key).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("user=alice")).build();
        HttpResponse<String> ok = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).followRedirects(HttpClient.Redirect.NEVER)
                .build().send(login, HttpResponse.BodyHandlers.ofString());
        assertEquals(303, ok.statusCode());
        String session = ok.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("arcsim_session=")).findFirst().orElse("");
        assertFalse(session.isEmpty(), ok.headers().toString());
        HttpResponse<String> info = get("api/info", "X-Forwarded-For", "10.0.0.9", "Cookie", session.substring(0, session.indexOf(';')));
        assertEquals(200, info.statusCode());
        assertTrue(info.body().contains("\"user\":\"alice\""), info.body());
    }

    private static HttpResponse<String> remote(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .header("X-Forwarded-For", "10.0.0.9").header("X-ArcSim-Key", key).header("X-ArcSim-User", "tester");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void remoteIsKeptInsideOpenRocketAndMotors() throws Exception {
        assertEquals(403, remote("GET", "api/files/download?path=.arc-sim-config.properties", null).statusCode());
        assertEquals(403, remote("GET", "api/files/download?path=pom.xml", null).statusCode());
        assertEquals(403, remote("GET", "api/files?dir=src", null).statusCode());
        assertEquals(200, remote("GET", "api/files?dir=.", null).statusCode(), "lists OpenRocket/ instead");
        assertEquals(403, remote("POST", "api/files/upload?name=run.command&folder=OpenRocket/Uploads", "echo hi").statusCode());
        assertEquals(403, remote("POST", "api/files/upload?name=ArcSim.jar&folder=.", "x").statusCode());
        HttpResponse<String> ok = remote("POST", "api/files/upload?name=webshare-test.csv&folder=OpenRocket/Uploads", "a,b\n1,2\n");
        assertEquals(200, ok.statusCode(), ok.body());
        java.io.File up = new java.io.File(com.arc.sim.AppConfig.appDir(), "OpenRocket/Web Users/tester/Uploads/webshare-test.csv");
        assertTrue(up.isFile(), "uploads land in the user's own folder");
        assertFalse(new java.io.File(com.arc.sim.AppConfig.appDir(), "OpenRocket/Uploads/webshare-test.csv").exists());
        assertTrue(remote("GET", "api/info", null).body().contains("(host computer)"), "host path hidden");
    }

    @Test
    void publicLinkRunsCloudflaredAndKeepsTheKey() throws Exception {
        // A stand-in cloudflared that prints a quick-tunnel address and then waits, like the real one.
        java.io.File tools = new java.io.File(com.arc.sim.AppConfig.appDir(), "tools");
        java.io.File fake = new java.io.File(tools, "cloudflared");
        boolean madeFake = Tunnel.findCloudflared() == null;
        if (madeFake) {
            tools.mkdirs();
            java.nio.file.Files.writeString(fake.toPath(), "#!/bin/sh\necho \"INF |  https://unit-test-arcsim.trycloudflare.com  |\"\nexec sleep 60\n");
            assertTrue(fake.setExecutable(true));
        }
        try {
            if (!madeFake) return; // a real cloudflared would try to reach Cloudflare; skip
            String link = WebServer.startPublic(WebServer.port(), null, null, null);
            assertEquals("https://unit-test-arcsim.trycloudflare.com/?key=" + key, link);
            assertTrue(Tunnel.isRunning());
            assertTrue(WebServer.isShared(), "LAN sharing stays on when it was on");
            WebServer.stopPublic();
            assertFalse(Tunnel.isRunning());
        } finally {
            if (madeFake) {
                fake.delete();
                tools.delete();
            }
        }
    }

    @Test
    void remoteCannotChangeSettings() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "api/config"))
                .header("X-Forwarded-For", "10.0.0.9").header("X-ArcSim-Key", key).header("X-ArcSim-User", "tester")
                .POST(HttpRequest.BodyPublishers.ofString("{\"meshUsesCad\":false}")).build();
        assertEquals(403, http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());
    }
}
