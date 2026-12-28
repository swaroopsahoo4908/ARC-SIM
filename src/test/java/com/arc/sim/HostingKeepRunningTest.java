package com.arc.sim;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** "Keep Arc-Sim running": the LaunchAgent that reopens the app, and the marker that a deliberate quit leaves. */
class HostingKeepRunningTest {

    private static String run(String script, String marker, String app) throws Exception {
        Process p = new ProcessBuilder("/bin/sh", "-c", script, "arcsim-keepalive", marker, app).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes()).trim();
        p.waitFor();
        return out;
    }

    @TempDir
    Path home;

    @Test
    void agentReopensTheAppUnlessYouQuitIt() throws Exception {
        // A folder name with a quote in it, like the real one (CSWARC'27).
        File app = home.resolve("CSWARC'27/arc-sim/ArcSim.app").toFile();
        assertTrue(app.mkdirs());
        String before = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        try {
            assertFalse(Hosting.keepsRunning());
            Hosting.setKeepRunning(true, app);
            assertTrue(Hosting.keepsRunning());
            File plist = home.resolve("Library/LaunchAgents/org.arcsim.keepalive.plist").toFile();
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            Document d = f.newDocumentBuilder().parse(plist);
            NodeList strings = d.getElementsByTagName("array").item(0).getChildNodes();
            List<String> args = new ArrayList<>();
            for (int i = 0; i < strings.getLength(); i++) if (strings.item(i).getNodeName().equals("string")) args.add(strings.item(i).getTextContent());
            assertEquals("/bin/sh", args.get(0));
            assertTrue(args.get(2).contains("--background"), args.get(2));
            assertEquals(home.resolve("Library/Application Support/Arc-Sim/quit-on-purpose").toString(), args.get(4), "the marker path is an argument");
            assertEquals(app.getAbsolutePath(), args.get(5), "the app path is an argument, not pasted into the script");
            assertTrue(d.getDocumentElement().getTextContent().contains("StartInterval"));
            // The script itself, with stand-ins for pgrep (is Arc-Sim running?) and open.
            assertTrue(args.get(2).contains("/usr/bin/pgrep -f 'ArcSim\\.app/Contents/MacOS/ArcSim|java .*ArcSim\\.jar'"), args.get(2));
            Path bin = home.resolve("bin");
            bin.toFile().mkdirs();
            java.nio.file.Files.writeString(bin.resolve("open"), "#!/bin/sh\necho OPENED \"$@\"\n");
            java.nio.file.Files.writeString(bin.resolve("running"), "#!/bin/sh\nexit 0\n");
            java.nio.file.Files.writeString(bin.resolve("stopped"), "#!/bin/sh\nexit 1\n");
            for (String n : List.of("open", "running", "stopped")) bin.resolve(n).toFile().setExecutable(true);
            String withOpen = args.get(2).replace("/usr/bin/open", bin.resolve("open").toString());
            String pg = "/usr/bin/pgrep -f 'ArcSim\\.app/Contents/MacOS/ArcSim|java .*ArcSim\\.jar'";
            String whenStopped = withOpen.replace(pg, bin.resolve("stopped").toString());
            String whenRunning = withOpen.replace(pg, bin.resolve("running").toString());
            Hosting.markQuit(true);
            assertEquals("", run(whenStopped, args.get(4), args.get(5)), "quit on purpose: stays closed");
            Hosting.markQuit(false);
            assertEquals("", run(whenRunning, args.get(4), args.get(5)), "already running: nothing to do");
            String out = run(whenStopped, args.get(4), args.get(5));
            assertTrue(out.startsWith("OPENED -g -a " + app.getAbsolutePath() + " --args --background"), out);

            Hosting.markQuit(true);
            assertTrue(new File(args.get(4)).isFile(), "quitting on purpose leaves the marker");
            Hosting.markQuit(false);
            assertFalse(new File(args.get(4)).isFile(), "starting again removes it");

            Hosting.setKeepRunning(false, app);
            assertFalse(Hosting.keepsRunning());
        } finally {
            System.setProperty("user.home", before);
        }
    }
}
