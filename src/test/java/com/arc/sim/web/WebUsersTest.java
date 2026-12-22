package com.arc.sim.web;

import com.arc.sim.AppConfig;
import com.arc.sim.CpuLimit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Hosting: every visitor signs in with a user ID and gets their own folder, jobs and log; the host can kick or block
 * them and reorder their jobs; the multi-hour runs (Live Launch) stay off shared links and Full Factorial Sweep is off the website.
 */
class WebUsersTest {

    private static String base, key;
    private static final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).build();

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
        Users.unblockAll();
        for (String id : List.of("alice", "bob", "carol", "dave", "erin", "p1", "p2", "p3", "busy")) deleteUserFolder(id);
    }

    static void deleteUserFolder(String id) throws Exception {
        File d = new File(AppConfig.appDir(), "OpenRocket/Web Users/" + id);
        if (!d.exists()) return;
        try (var walk = java.nio.file.Files.walk(d.toPath())) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    /** A program on another computer acting as {@code user}. */
    private static HttpResponse<String> as(String user, String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("X-Forwarded-For", "10.4.0.4")
                .header("X-ArcSim-Key", key).header("X-ArcSim-User", user);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Signs in through the page like a browser and returns the session cookie. */
    private static String signIn(String user, String ip) throws Exception {
        HttpResponse<String> r = login(user, ip);
        assertEquals(303, r.statusCode(), r.body());
        String c = r.headers().allValues("Set-Cookie").stream().filter(s -> s.startsWith("arcsim_session=")).findFirst().orElseThrow();
        return c.substring(0, c.indexOf(';'));
    }

    private static HttpResponse<String> login(String user, String ip) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + "login")).header("X-Forwarded-For", ip)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("user=" + user + "&key=" + key)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> browser(String cookie, String ip, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("X-Forwarded-For", ip).header("Cookie", cookie + "; arcsim_key=" + key)
                .header("X-ArcSim-Tab", "Rocket Builder").GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void eachUserHasTheirOwnFolder() throws Exception {
        assertEquals(200, as("alice", "POST", "api/files/upload?name=mine.csv&folder=OpenRocket/Uploads", "a\n1\n").statusCode());
        assertTrue(new File(AppConfig.appDir(), "OpenRocket/Web Users/alice/Uploads/mine.csv").isFile());
        assertEquals(200, as("alice", "GET", "api/files/download?path=OpenRocket/Web%20Users/alice/Uploads/mine.csv", null).statusCode());
        assertEquals(403, as("bob", "GET", "api/files/download?path=OpenRocket/Web%20Users/alice/Uploads/mine.csv", null).statusCode(),
                "bob can't read alice's files");
        assertEquals(403, as("bob", "GET", "api/files?dir=OpenRocket/Web%20Users", null).statusCode());
        assertFalse(as("bob", "GET", "api/files?dir=.", null).body().contains("mine.csv"));
        assertTrue(as("bob", "GET", "api/info", null).body().contains("Web Users/bob"), "info names bob's folder");
    }

    @Test
    void hostSeesUsersAndCanKickThem() throws Exception {
        String carol = signIn("carol", "10.5.0.5");
        assertEquals(200, browser(carol, "10.5.0.5", "api/info").statusCode());
        Map<String, Object> row = Users.list().stream().filter(u -> "carol".equals(u.get("id"))).findFirst().orElseThrow();
        assertEquals(true, row.get("connected"));
        assertEquals("Rocket Builder", row.get("tab"));

        CountDownLatch never = new CountDownLatch(1);
        Map<String, Object> job = Jobs.start("carol's run", "design", "carol", l -> {
            never.await();
            return null;
        });
        int id = ((Number) job.get("id")).intValue();
        Users.kick("carol");
        HttpResponse<String> after = browser(carol, "10.5.0.5", "api/info");
        assertEquals(401, after.statusCode());
        assertTrue(after.body().contains("signed you out"), after.body());
        assertTrue(Users.list().stream().noneMatch(u -> "carol".equals(u.get("id"))));
        waitFor(() -> {
            Map<String, Object> j = Jobs.job(id);
            return j == null || "stopped".equals(j.get("state"));
        });
        assertEquals(303, login("carol", "10.5.0.5").statusCode(), "a kick is not a ban");
    }

    @Test
    void blockedUsersStayOut() throws Exception {
        signIn("dave", "10.6.0.6");
        Users.block("dave");
        assertEquals(403, login("dave", "10.6.0.6").statusCode());
        assertEquals(403, login("erin", "10.6.0.6").statusCode(), "the address is blocked too");
        Users.unblockAll();
        assertEquals(303, login("dave", "10.6.0.6").statusCode());
    }

    @Test
    void higherPriorityRunsFirstWithinTheCoreBudget() throws Exception {
        int cores = CpuLimit.webCores();
        CpuLimit.setWebCores(1);
        CountDownLatch gate = new CountDownLatch(1);
        List<String> order = new CopyOnWriteArrayList<>();
        try {
            Map<String, Object> a = Jobs.start("first", "", "p1", l -> {
                gate.await(20, TimeUnit.SECONDS);
                return null;
            });
            Map<String, Object> b = Jobs.start("second", "", "p2", l -> order.add("second"));
            Map<String, Object> c = Jobs.start("third", "", "p3", l -> order.add("third"));
            waitFor(() -> "running".equals(Jobs.job(((Number) a.get("id")).intValue()).get("state")));
            assertEquals("queued", Jobs.job(((Number) b.get("id")).intValue()).get("state"), "one core, one job");
            Jobs.moveToTop(((Number) c.get("id")).intValue());
            gate.countDown();
            waitFor(() -> order.size() == 2);
            assertEquals(List.of("third", "second"), order);
        } finally {
            gate.countDown();
            CpuLimit.setWebCores(cores);
        }
    }

    @Test
    void threeJobsPerUserAtMost() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        try {
            for (int i = 0; i < Jobs.PER_USER; i++) Jobs.start("busy " + i, "", "busy", l -> gate.await(20, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> Jobs.start("one more", "", "busy", l -> null));
        } finally {
            gate.countDown();
        }
    }

    @Test
    void multiHourRunsStayOffSharedLinks() throws Exception {
        assertEquals(403, as("bob", "POST", "api/jobs/sweep", "{}").statusCode(), "Full Factorial Sweep");
        assertEquals(403, as("bob", "POST", "api/jobs/preview", "{}").statusCode(), "Full Factorial Sweep size preview");
        assertEquals(403, as("bob", "GET", "api/gridconfig", null).statusCode());
        assertEquals(403, as("bob", "GET", "api/view/bob-launch.png?kind=launch", null).statusCode(), "Live Launch");
        assertNotNull(WebServer.heavyWork("CFD finite volume (rocket)"));
        assertNotNull(WebServer.heavyWork("Live launch: ARC V2"));
        assertNull(WebServer.heavyWork("CFD fast analysis"));
        // Full Factorial Sweep is off the website for the host too: it stays in the Arc-Sim app.
        HttpResponse<String> local = http.send(HttpRequest.newBuilder(URI.create(base + "api/gridconfig")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, local.statusCode(), local.body());
        HttpResponse<String> sweep = http.send(HttpRequest.newBuilder(URI.create(base + "api/jobs/sweep"))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, sweep.statusCode(), sweep.body());
        assertTrue(sweep.body().contains("Arc-Sim app"), sweep.body());
    }

    @Test
    void stopHostingSignsEveryoneOut() throws Exception {
        String c = signIn("bob", "10.7.0.7");
        assertEquals(200, browser(c, "10.7.0.7", "api/info").statusCode());
        WebServer.stopHosting();
        assertEquals(401, browser(c, "10.7.0.7", "api/info").statusCode());
    }

    private static void waitFor(java.util.function.BooleanSupplier ok) throws InterruptedException {
        long end = System.currentTimeMillis() + 15_000;
        while (!ok.getAsBoolean()) {
            if (System.currentTimeMillis() > end) fail("timed out");
            Thread.sleep(50);
        }
    }
}
