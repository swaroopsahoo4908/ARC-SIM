package com.arc.sim.web;

import com.arc.sim.AppConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Cloudflare hosting setup against a stand-in {@code cloudflared} (a shell script in tools/ that answers like
 * the real one and records its arguments), with a temporary home folder for ~/.cloudflared.
 */
class CloudflareSetupTest {

    private static File tools, fake, home, calls;
    private static String realHome;
    private static boolean madeTools;

    @BeforeAll
    static void setUp() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
        org.junit.jupiter.api.Assumptions.assumeTrue(Tunnel.findCloudflared() == null, "a real cloudflared is installed");
        tools = new File(AppConfig.appDir(), "tools");
        madeTools = tools.mkdirs();
        fake = new File(tools, "cloudflared");
        home = Files.createTempDirectory("cfhome").toFile();
        calls = new File(home, "calls.txt");
        String id = "0f1e2d3c-4b5a-6978-8a9b-0c1d2e3f4a5b";
        Files.writeString(fake.toPath(), """
                #!/bin/sh
                echo "$@" >> "%s"
                CF="%s/.cloudflared"
                case "$1 $2" in
                  "tunnel login") mkdir -p "$CF"; echo "Please open the following URL: https://dash.cloudflare.com/argotunnel?x=1"; touch "$CF/cert.pem" ;;
                  "tunnel list") if [ -f "$CF/created" ]; then echo '[{"id":"%s","name":"arcsim","deleted_at":"0001-01-01T00:00:00Z"}]'; else echo '[]'; fi ;;
                  "tunnel create") touch "$CF/created" "$CF/%s.json"; echo "Created tunnel $3 with id %s" ;;
                  "tunnel route") echo "Added CNAME" ;;
                  "tunnel --no-autoupdate") echo "INF Registered tunnel connection connIndex=0"; sleep 30 ;;
                  *) echo "unexpected: $@"; exit 1 ;;
                esac
                """.formatted(calls, home, id, id, id));
        assertTrue(fake.setExecutable(true));
        realHome = System.getProperty("user.home");
        System.setProperty("user.home", home.getPath());
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (realHome != null) System.setProperty("user.home", realHome);
        WebServer.stop();
        if (fake != null) fake.delete();
        if (madeTools && tools != null) tools.delete();
        if (home != null) {
            try (var walk = Files.walk(home.toPath())) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    void cleansHostnames() {
        assertEquals("arcsim.dpdns.org", CloudflareSetup.cleanHost(" https://ArcSim.dpdns.org/ "));
        assertEquals("sim.arcsim.qzz.io", CloudflareSetup.cleanHost("sim.arcsim.qzz.io"));
        assertNull(CloudflareSetup.cleanHost("arcsim"));
        assertNull(CloudflareSetup.cleanHost("arc sim.dpdns.org"));
        assertNull(CloudflareSetup.cleanHost(""));
    }

    @Test
    void setsUpOnceThenSkipsDoneStepsAndHosts() throws Exception {
        assertFalse(CloudflareSetup.signedIn());
        List<String> log = new ArrayList<>();
        String id = CloudflareSetup.run("arcsim", "https://arcsim.dpdns.org/", log::add);
        assertEquals("0f1e2d3c-4b5a-6978-8a9b-0c1d2e3f4a5b", id);
        assertTrue(CloudflareSetup.signedIn());
        assertTrue(CloudflareSetup.ready(id));
        String first = Files.readString(calls.toPath());
        assertTrue(first.contains("tunnel login"));
        assertTrue(first.contains("tunnel create arcsim"));
        assertTrue(first.contains("tunnel route dns --overwrite-dns arcsim arcsim.dpdns.org"), first);

        // Again: signed in and the tunnel exists, so only the lookup and the DNS route run.
        Files.writeString(calls.toPath(), "");
        assertEquals(id, CloudflareSetup.run("arcsim", "arcsim.dpdns.org", log::add));
        String second = Files.readString(calls.toPath());
        assertFalse(second.contains("login"));
        assertFalse(second.contains("create"));
        assertTrue(second.contains("tunnel list"));

        // Hosting through it: the fixed https address, Arc-Sim itself still on 127.0.0.1.
        String link = WebServer.startCloudflareFixed(0, "arcsim", "arcsim.dpdns.org");
        assertTrue(link.startsWith("https://arcsim.dpdns.org/"), link);
        assertTrue(Tunnel.isRunning());
        assertTrue(Files.readString(calls.toPath()).contains("tunnel --no-autoupdate run --url http://127.0.0.1:"));
        WebServer.stopHosting();
        assertFalse(Tunnel.isRunning());
    }

    @Test
    void refusesBadInput() {
        assertThrows(IllegalArgumentException.class, () -> CloudflareSetup.run("arcsim", "not a host", s -> { }));
        assertThrows(IllegalArgumentException.class, () -> CloudflareSetup.run("bad name!", "arcsim.dpdns.org", s -> { }));
    }
}
