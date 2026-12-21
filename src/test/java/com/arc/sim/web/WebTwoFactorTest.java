package com.arc.sim.web;

import com.arc.sim.AppConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Two-factor /admin: after the password, a 6-digit code goes to the ntfy topic (here a stand-in ntfy server). */
class WebTwoFactorTest {

    private static String base;
    private static HttpServer ntfy;
    private static final List<String[]> pushed = new CopyOnWriteArrayList<>();
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private static final String FROM = "203.0.113.77";
    private static String serverBefore;

    @BeforeAll
    static void start() throws Exception {
        ntfy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ntfy.createContext("/", ex -> {
            pushed.add(new String[]{ex.getRequestURI().getPath(), ex.getRequestHeaders().getFirst("Title"),
                    new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)});
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        ntfy.start();
        serverBefore = AppConfig.get().getField("alerts.ntfyServer", "");
        AppConfig.get().setField("alerts.ntfyServer", "http://127.0.0.1:" + ntfy.getAddress().getPort());
        Alerts.newTopic();
        Alerts.setTwoFactor(true);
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
        Alerts.clearTopic();
        AppConfig.get().setField("alerts.ntfyServer", serverBefore.isEmpty() ? null : serverBefore);
        ntfy.stop(0);
    }

    private static HttpResponse<String> post(String form, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "admin")).header("X-Forwarded-For", FROM)
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form));
        if (cookie != null) b.header("Cookie", cookie);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String cookie(HttpResponse<String> r, String name) {
        String c = r.headers().allValues("Set-Cookie").stream().filter(s -> s.startsWith(name + "=")).findFirst().orElseThrow();
        return c.substring(0, c.indexOf(';'));
    }

    @Test
    void passwordThenPhoneCode() throws Exception {
        assertTrue(Alerts.topic().matches("arcsim-[a-z2-9]{24}"));
        HttpResponse<String> step1 = post("password=admin+password+12", null);
        assertEquals(200, step1.statusCode(), step1.body());
        assertTrue(step1.body().contains("name=\"code\""), "asks for the code");
        assertTrue(step1.headers().allValues("Set-Cookie").stream().noneMatch(s -> s.startsWith("arcsim_session=")), "not signed in yet");
        String pending = cookie(step1, "arcsim_2fa");
        String[] push = pushed.get(pushed.size() - 1);
        assertEquals("/" + Alerts.topic(), push[0]);
        Matcher m = Pattern.compile("Code (\\d{6})").matcher(push[2]);
        assertTrue(m.find(), push[2]);
        String code = m.group(1);
        String wrong = code.equals("000000") ? "111111" : "000000";
        assertEquals(401, post("code=" + wrong, pending).statusCode());
        assertEquals(401, post("code=" + code, null).statusCode(), "the code alone, without the step-1 cookie, does nothing");
        HttpResponse<String> in = post("code=" + code, pending);
        assertEquals(303, in.statusCode(), in.body());
        assertNotNull(cookie(in, "arcsim_session"));
        assertEquals(401, post("code=" + code, pending).statusCode(), "a code works once");
    }
}
