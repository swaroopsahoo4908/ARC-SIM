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
    static void stop() {
        WebServer.stop();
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
    void remoteWithKeyGetsInAndACookie() throws Exception {
        HttpResponse<String> r = get("?key=" + key, "X-Forwarded-For", "10.0.0.9");
        assertEquals(200, r.statusCode());
        String cookie = r.headers().firstValue("Set-Cookie").orElse("");
        assertTrue(cookie.startsWith("arcsim_key=" + key) && cookie.contains("HttpOnly"), cookie);
        assertEquals(200, get("api/info", "X-Forwarded-For", "10.0.0.9", "Cookie", "arcsim_key=" + key).statusCode());
    }

    @Test
    void remoteCannotChangeSettings() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "api/config"))
                .header("X-Forwarded-For", "10.0.0.9").header("X-ArcSim-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString("{\"meshUsesCad\":false}")).build();
        assertEquals(403, http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());
    }
}
