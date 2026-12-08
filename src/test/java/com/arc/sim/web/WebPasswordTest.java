package com.arc.sim.web;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

/** Password sign-in for shared and public browser mode, and the Tailscale Funnel launcher (with a stand-in CLI). */
class WebPasswordTest {

    private static String base;
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeAll
    static void start() throws Exception {
        WebServer.stop();
        WebServer.setPassword("correct horse battery");
        base = WebServer.start(0, true);
    }

    @AfterAll
    static void stop() {
        WebServer.stop();
        WebServer.setPassword(null);
        System.clearProperty("arcsim.tailscale");
    }

    /** Through a tunnel: remote, with the visitor's address as Cloudflare reports it. */
    private static HttpResponse<String> remote(String method, String path, String body, String ip, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .header("X-Forwarded-For", ip).header("CF-Connecting-IP", ip)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) b.header("Content-Type", "application/x-www-form-urlencoded");
        if (cookie != null) b.header("Cookie", cookie);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void signInWithThePassword() throws Exception {
        HttpResponse<String> page = remote("GET", "", null, "10.1.0.1", null);
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("password protected"), "sign-in page");
        assertEquals(401, remote("GET", "api/info", null, "10.1.0.1", null).statusCode());

        assertEquals(401, remote("POST", "login", "password=nope", "10.1.0.1", null).statusCode());
        HttpResponse<String> ok = remote("POST", "login", "password=correct+horse+battery", "10.1.0.1", null);
        assertEquals(303, ok.statusCode());
        String cookie = ok.headers().firstValue("Set-Cookie").orElse("");
        assertTrue(cookie.startsWith("arcsim_key=") && cookie.contains("HttpOnly"), cookie);
        String c = cookie.substring(0, cookie.indexOf(';'));
        assertEquals(200, remote("GET", "api/info", null, "10.1.0.1", c).statusCode());
    }

    @Test
    void repeatedWrongPasswordsLockTheVisitorOut() throws Exception {
        for (int i = 0; i < Access.MAX_FAILURES; i++) remote("POST", "login", "password=guess" + i, "10.2.0.2", null);
        assertEquals(429, remote("POST", "login", "password=correct+horse+battery", "10.2.0.2", null).statusCode());
        assertEquals(303, remote("POST", "login", "password=correct+horse+battery", "10.3.0.3", null).statusCode(),
                "other visitors unaffected");
    }

    @Test
    void passwordRulesAndStorage() {
        assertThrows(IllegalArgumentException.class, () -> Access.setPassword("short"));
        String stored = Secrets.get("web.passwordHash");
        assertTrue(stored.startsWith("pbkdf2-sha256$"), "hashed");
        assertFalse(stored.contains("correct"), "never stored in plain text");
        assertTrue(Access.check("correct horse battery"));
        assertFalse(Access.check("Correct horse battery"));
    }

    @Test
    void funnelGivesTheFixedTsNetAddress() throws Exception {
        java.io.File fake = java.io.File.createTempFile("tailscale", ".sh");
        java.nio.file.Files.writeString(fake.toPath(), """
                #!/bin/sh
                if [ "$1" = "status" ]; then echo '{"Version":"1","Self":{"ID":"n1","DNSName":"arc-mac.tail1234.ts.net."}}'; fi
                exit 0
                """);
        assertTrue(fake.setExecutable(true));
        System.setProperty("arcsim.tailscale", fake.getAbsolutePath());
        try {
            String link = WebServer.startFunnel(WebServer.port());
            assertEquals("https://arc-mac.tail1234.ts.net/", link, "password set, so the plain address");
            assertTrue(Funnel.isRunning());
            Funnel.stop();
            assertFalse(Funnel.isRunning());
        } finally {
            fake.delete();
        }
    }
}
