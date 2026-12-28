package com.arc.sim;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** The on-demand start agent: valid plist, and its script opens Arc-Sim when it's closed and pokes it when it's running. */
class RemoteStartTest {

    @Test
    void agentOpensOrPokes() throws Exception {
        Assumptions.assumeTrue(new File("/bin/bash").canExecute());
        String home = System.getProperty("user.home");
        File tmp = Files.createTempDirectory("rs").toFile();
        System.setProperty("user.home", tmp.getPath());
        File app = new File(tmp, "My Rocket's Folder/ArcSim.app");
        app.mkdirs();
        try {
            Hosting.setRemoteStart(true, app);
            File plist = new File(tmp, "Library/LaunchAgents/org.arcsim.start.plist");
            assertTrue(Hosting.remoteStartOn());
            Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(plist);
            NodeList arr = ((Element) d.getElementsByTagName("array").item(0)).getElementsByTagName("string");
            List<String> argv = new ArrayList<>();
            for (int i = 0; i < arr.getLength(); i++) argv.add(arr.item(i).getTextContent());
            assertEquals("/bin/sh", argv.get(0));
            assertEquals(app.getAbsolutePath(), argv.get(5));
            // Stand-in for /usr/bin/open that records what it was asked.
            File opened = new File(tmp, "opened.txt");
            File fakeOpen = new File(tmp, "open");
            Files.writeString(fakeOpen.toPath(), "#!/bin/sh\necho \"$@\" > '" + opened + "'\n");
            fakeOpen.setExecutable(true);
            argv.set(2, argv.get(2).replace("/usr/bin/open", fakeOpen.getPath()));
            File quit = new File(argv.get(4));
            quit.getParentFile().mkdirs();
            Files.writeString(quit.toPath(), "x");

            // Closed: it opens ArcSim.app in the background and clears "quit on purpose".
            assertEquals(0, new ProcessBuilder(argv).start().waitFor());
            assertTrue(opened.isFile(), "opened the app");
            assertEquals("-g -a " + app.getAbsolutePath() + " --args --background", Files.readString(opened.toPath()).trim());
            assertFalse(quit.exists());

            // Running, from ArcSim.app or as plain Java: it leaves the request for the app to start hosting instead.
            for (String name : new String[]{"/x y/ArcSim.app/Contents/MacOS/ArcSim --background", "java -Xmx4g -jar /x/ArcSim.jar"}) {
                opened.delete();
                new File(argv.get(6)).delete();
                Process fake = new ProcessBuilder("/bin/bash", "-c", "exec -a '" + name + "' sleep 30").start();
                try {
                    Thread.sleep(300);
                    assertEquals(0, new ProcessBuilder(argv).start().waitFor());
                    assertFalse(opened.exists(), "didn't open a second copy");
                    assertTrue(new File(argv.get(6)).isFile(), "asked the running app to start hosting");
                } finally {
                    fake.destroy();
                    fake.waitFor(5, TimeUnit.SECONDS);
                }
            }
            assertFalse(Hosting.outdated(plist));
            Files.writeString(plist.toPath(), Files.readString(plist.toPath()).replace("ArcSim\\.app/Contents/MacOS/ArcSim|", ""));
            assertTrue(Hosting.outdated(plist), "one from before the app had its own launcher");
            String log = Files.readString(new File(argv.get(7)).toPath());
            assertTrue(log.contains("opened Arc-Sim") && log.contains("asked it to start hosting"), log);
            Hosting.setRemoteStart(false, app);
            assertFalse(plist.exists());
        } finally {
            System.setProperty("user.home", home);
        }
    }
}
