package com.arc.sim;

import com.arc.sim.fin.WindTunnel;
import com.arc.sim.lib.DefaultRocket;
import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The Ask tab: which task a phrase means, the values read out of it, and running a short list. */
class AskTest {

    private static List<String> kinds(String prompt) {
        return AskParser.parse(prompt).tasks.stream().map(t -> t.kind).toList();
    }

    private static AskParser.Task one(String prompt) {
        AskParser.Plan p = AskParser.parse(prompt);
        assertEquals(1, p.tasks.size(), prompt + ": " + p.tasks.stream().map(AskParser.Task::text).toList() + p.notes);
        return p.tasks.get(0);
    }

    @Test
    void understandsPhrasesItWasNotGiven() {
        String[][] q = {{"setup", "best motor and ballast combo pls"}, {"setup", "what motor should we use for comps"}, {"hours", "whats the best time to launch at spaar"},
                {"days", "chances of qualifying"}, {"fly", "how high does mod3c go w/ the F42T"}, {"fly", "run it at 12mph"}, {"fly", "how far will it drift in 15mph"},
                {"ballast", "balast for 12 mph"}, {"ballast", "how many nickles for 800ft at 10mph"}, {"card", "nickel table for every wind"}, {"motors", "what motors fit"},
                {"design", "solve fin height for 825 feet"}, {"safety", "is this thing safe"}, {"parts", "get me the stls"}, {"tunnel", "wind tunnel naca0012 40mm"},
                {"fins", "run all the fins"}, {"sweep", "do a full sweep"}};
        for (String[] x : q) assertEquals(List.of(x[0]), kinds(x[1]), x[1]);
    }

    @Test
    void leavesOutWhatItCannotDo() {
        for (String s : new String[]{"write me a poem about space", "who is the best f1 driver", "delete all my files", "what time is it", "asdf qwer zxcv", "launch the website", "fly it tomorrow", "fly mod9e", "fly it on a Z99"}) {
            AskParser.Plan p = AskParser.parse(s);
            assertTrue(p.tasks.isEmpty(), s + ": " + p.tasks.stream().map(AskParser.Task::text).toList());
            assertFalse(p.notes.isEmpty(), s);
        }
        assertTrue(AskParser.parse("what can you do?").help);
        AskParser.Plan half = AskParser.parse("write a poem and then fly it at 10 mph");
        assertEquals("fly", half.tasks.get(0).kind);
        assertEquals(1, half.notes.size());
    }

    @Test
    void readsTheValues() {
        AskParser.Slots s = one("fly mod 3b with the F42T-4, an 18 in chute, 13 nickels and 59 g eggs at 10 mph and 9 am").s;
        assertEquals("MOD3B", s.rocket);
        assertEquals(List.of("F42T"), s.motors);
        assertEquals(4, s.delayS);
        assertEquals(List.of(18.0), s.chutesIn);
        assertEquals(65, s.noseG);
        assertEquals(59, s.eggG);
        assertEquals(10, s.windsMs.get(0) / 0.44704, 1e-9);
        assertEquals(9, s.hour);
        assertEquals(DefaultRocket.ID, one("fly the mod3c").s.rocket);
        assertEquals(List.of("F42T", "F20W"), one("best setup, 42T or 20W").s.motors);
        AskParser.Slots t = one("target 780 ft, 36 to 39 seconds, how many nickels for 5 m/s").s;
        assertEquals(780, t.targetFt);
        assertEquals(36, t.timeMinS);
        assertEquals(39, t.timeMaxS);
        assertEquals(5, t.windsMs.get(0), 1e-9);
        AskParser.Slots w = one("test a 40 mm flat plate in the tunnel at 70% fan").s;
        assertEquals(List.of(WindTunnel.Section.FLAT_PLATE), w.sections);
        assertEquals(List.of(40.0), w.finMm);
        assertEquals(70, w.fanPct);
    }

    @Test
    void makesAListOfTasks() {
        assertEquals(List.of("fly", "fly", "fly"), kinds("fly it at 5, 10 and 15 mph"));
        assertEquals(5, kinds("fly it in 0 to 20 mph").size());
        assertEquals(List.of("fly", "fly"), kinds("compare 42T and 20W at 10 mph"), "named motors in a wind are flights");
        assertEquals(1, kinds("how high does it go and how long does it fly at 10 mph").size(), "one flight answers both");
        assertEquals(List.of("tunnel", "tunnel"), kinds("sweep the 30 mm wedge at 70% fan, then do it at 55%"));
        AskParser.Plan p = AskParser.parse("find the best setup with the 20W at 9 am, then fly it at 15 mph and export the parts");
        assertEquals(List.of("setup", "fly", "parts"), p.tasks.stream().map(x -> x.kind).toList());
        assertFalse(p.tasks.get(0).fromEarlier);
        assertTrue(p.tasks.get(1).fromEarlier && p.tasks.get(2).fromEarlier, "the later steps use the rocket the first one saves");
        assertTrue(p.tasks.get(1).s.motors.isEmpty(), "which has its motor already");
        assertEquals(9, p.tasks.get(1).s.hour);
        assertEquals(AskParser.MAX_TASKS, AskParser.parse("fly it with the F42T, F20W and F15 at 0 to 20 mph").tasks.size());
    }

    @Test
    void runsAShortList(@TempDir File dir) throws Exception {
        File ork = new File(dir, "rocket.ork");
        Files.copy(Designs.extract(DefaultRocket.design()).toPath(), ork.toPath());
        List<String> said = new ArrayList<>();
        new AskRunner(ork, false, said::add).run(AskParser.parse("fly it in calm air with 13 nickels, then run the safety check, then run a quick sweep").tasks, ProgressListener.NONE);
        assertEquals(3, said.size());
        assertTrue(said.get(0).startsWith("1 of 3: Fly the rocket, 65 g ballast (13 nickels)"), said.get(0));
        double ft = Double.parseDouble(said.get(0).replaceAll("(?s).*at liftoff: (\\d+) ft.*", "$1"));
        assertEquals(820, ft, 60, said.get(0));
        assertTrue(said.get(1).contains("other checks passed"), said.get(1));
        assertTrue(said.get(2).contains("not in the browser"), "the long sweep stays in the app: " + said.get(2));
        said.clear();
        new AskRunner(ork, true, said::add).run(AskParser.parse("fly it on the F99").tasks, ProgressListener.NONE);
        assertTrue(said.get(0).contains("That didn't work"), said.get(0));
        assertEquals(675, AskRunner.quickGrid(ArcScore.Targets.arc2027()).totalCombos());
    }
}
