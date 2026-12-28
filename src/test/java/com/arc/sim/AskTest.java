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

    /** After a change to examples.txt or knowledge.txt: java -cp ArcSim.jar com.arc.sim.AskMeaning src/main/resources/ask/meaning.bin */
    @Test
    void meaningsWereMadeFromTodaysPhrases() {
        assertNotNull(AskMeaning.get());
        assertEquals(AskMeaning.stamp(), AskMeaning.get().made, "run AskMeaning's main again");
    }

    @Test
    void understandsPassingRemarks() throws Exception {
        List<String> wrong = new ArrayList<>();
        int n = 0;
        for (String l : Files.readAllLines(java.nio.file.Path.of("src/test/resources/ask/chatty.txt"))) {
            if (l.isBlank() || l.startsWith("#")) continue;
            String[] x = l.split("\\|", 2);
            n++;
            AskModel.Guess g = AskModel.get().guess(AskParser.mark(x[1]));
            if (!g.task().equals(x[0])) wrong.add(l + " -> " + g);
        }
        assertTrue(wrong.size() <= 0.06 * n, wrong.size() + " of " + n + ": " + wrong);
    }

    @Test
    void talksAboutHowItIsGoing() {
        AskParser.Memory m = new AskParser.Memory();
        AskParser.Plan p = AskParser.parse("so are we cooked? data on the 3c airframe gives us what?", m);
        assertEquals(List.of("standing"), p.tasks.stream().map(t -> t.kind).toList());
        assertEquals("MOD3C-CAD", p.tasks.get(0).s.rocket);
        for (String[] x : new String[][]{{"fix", "ok so how do we fix that"}, {"explain", "wdym"}, {"sure", "are you sure tho"}, {"recap", "wait what did the last one get"}, {"react", "bruh"}}) {
            p = AskParser.parse(x[1], m);
            assertTrue(p.about.contains(x[0]) && p.tasks.isEmpty(), x[1] + ": " + p.about);
        }
        // A test score on a test, not a flight on a Saturday.
        assertTrue(AskParser.parse("i got a 1480 on the sat").tasks.isEmpty());
        assertEquals("fly", AskParser.parse("whats it do on a windy day").tasks.get(0).kind);
        assertEquals(15, AskParser.parse("whats it do on a windy day").tasks.get(0).s.windsMs.get(0) / 0.44704, 0.01);
    }

    /** Stands in for Voicebox's engine: takes the same options and answers a little later. */
    public static final class FakeEngine {
        public static void main(String[] a) throws Exception {
            List<String> l = List.of(a);
            Files.writeString(java.nio.file.Path.of(l.get(l.indexOf("--data-dir") + 1), "started"), String.join(" ", l));
            Thread.sleep(300);
            com.sun.net.httpserver.HttpServer box = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", Integer.parseInt(l.get(l.indexOf("--port") + 1))), 0);
            box.createContext("/", ex -> {
                byte[] b = "{\"voices\":[{\"id\":\"x\",\"name\":\"Skye Fast\",\"engine\":\"luxtts\",\"source\":\"profile\"}]}".getBytes();
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            box.start();
        }
    }

    @Test
    void speaksWithoutTheVoiceboxApp(@TempDir File dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(CpuLimit.os() != CpuLimit.Os.WINDOWS);
        File run = new File(dir, "voicebox-server");
        Files.writeString(run.toPath(), "#!/bin/sh\nexec \"" + System.getProperty("java.home") + "/bin/java\" -cp \"" + new File("target/test-classes").getAbsolutePath() + "\" 'com.arc.sim.AskTest$FakeEngine' \"$@\"\n");
        assertTrue(run.setExecutable(true));
        int port;
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            port = free.getLocalPort();
        }
        String was = AppConfig.get().getField(Voicebox.URL_SETTING, null);
        long idle = VoiceboxEngine.idleMs;
        try {
            AppConfig.get().setField(Voicebox.URL_SETTING, "http://127.0.0.1:" + port);
            VoiceboxEngine.engineFile = run;
            VoiceboxEngine.dataFolder = dir;
            VoiceboxEngine.idleMs = 3000;
            assertFalse(Voicebox.running());
            assertEquals("Skye Fast", Voicebox.voices().get(0).name());
            assertTrue(VoiceboxEngine.isOurs());
            assertTrue(Files.readString(new File(dir, "started").toPath()).contains("--parent-pid " + ProcessHandle.current().pid()));
            for (int i = 0; i < 60 && Voicebox.running(); i++) Thread.sleep(250);
            assertFalse(Voicebox.running(), "stopped after sitting idle");
            assertEquals(1, Voicebox.voices().size(), "and started again when it's needed");
            VoiceboxEngine.stop();
            assertFalse(VoiceboxEngine.isOurs());
        } finally {
            VoiceboxEngine.stop();
            VoiceboxEngine.engineFile = VoiceboxEngine.dataFolder = null;
            VoiceboxEngine.idleMs = idle;
            AppConfig.get().setField(Voicebox.URL_SETTING, was);
        }
    }

    @Test
    void leavesOutWhatItCannotDo() {
        for (String s : new String[]{"write me a poem about space", "who is the best f1 driver", "delete all my files", "what time is it", "asdf qwer zxcv", "launch the website", "fly it at bob's farm", "fly mod9e", "fly it on a Z99"}) {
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
    void readsHowPeopleType() throws Exception {
        java.time.Clock was = AskParser.clock;
        AskParser.clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-28T02:00:00Z"), java.time.ZoneId.of("America/New_York"));
        try {
            AskParser.Slots s = one("gimme a MDRA higgs farm on 01/03 with the F15-4 on the Mod3C 18\" chute and std PLA profile").s;
            assertSame(LaunchSite.MDRA_HIGGS_FARM, s.site);
            assertEquals(java.time.LocalDate.of(2027, 1, 3), s.date);
            assertEquals(List.of("F15"), s.motors);
            assertEquals(4, s.delayS);
            assertEquals(DefaultRocket.ID, s.rocket);
            assertEquals(List.of(18.0), s.chutesIn);
            assertEquals("pla-basic-2w-15pct", s.print.id);

            int n = 0;
            List<String> wrong = new ArrayList<>();
            for (String line : new String(AskTest.class.getResourceAsStream("/ask/phrases.txt").readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] x = line.split("\\|", 3);
                n++;
                AskParser.Plan p = AskParser.parse(x[1]);
                String got = p.clear ? "clear" : p.cancel ? "cancel" : p.status ? "status" : p.verdict ? "verdict" : p.why ? "why" : p.chat && x[0].equals("chat") ? "chat" : p.help ? "help" : p.quiet ? "quiet" : p.talk ? "talk" : p.repeat ? "repeat" : p.open != null ? "tab " + p.open
                        : !p.tasks.isEmpty() ? String.join("+", p.tasks.stream().map(t -> t.kind).toList()) : p.said.isEmpty() ? "none" : "said";
                String text = p.tasks.stream().map(AskParser.Task::text).toList() + " " + p.said;
                boolean ok = x[0].startsWith("=") ? p.said.contains(AskText.knowledge().get(x[0].substring(1)).answer())
                        : got.equals(x[0]) || got.equals("said") && AskText.hasReply(x[0]);
                if (x.length > 2) for (String must : x[2].split(";;")) ok &= text.contains(must.trim());
                if (!ok) wrong.add(x[1] + " -> " + got);
            }
            assertTrue(n > 300 && wrong.size() <= 0.03 * n, wrong.size() + " of " + n + ": " + wrong);
        } finally {
            AskParser.clock = was;
        }
    }

    @Test
    void keepsUpAConversation() {
        AskParser.Memory m = new AskParser.Memory();
        AskParser.parse("fly 3c at higgs on 01/03 with the F15-4", m);
        AskParser.Task t = AskParser.parse("what about the 20", m).tasks.get(0);
        assertEquals("fly", t.kind);
        assertEquals(List.of("F20W"), t.s.motors);
        assertNull(t.s.delayS, "the F15's delay went with the F15");
        assertSame(LaunchSite.MDRA_HIGGS_FARM, t.s.site);
        t = AskParser.parse("same but in petg at 15 mph", m).tasks.get(0);
        assertEquals("petg-hf", t.s.print.filament.id);
        assertEquals(15, t.s.windsMs.get(0) / 0.44704, 1e-9);
        assertNotNull(t.s.date);
        AskParser.parse("how windy is it tomorrow at spaar", m);
        assertSame(LaunchSite.MDRA_HIGGS_FARM, AskParser.parse("fly it again", m).tasks.get(0).s.site, "a question about the weather doesn't move the flight");
        AskParser.parse("how windy is it tomorrow at spaar", m);
        assertSame(LaunchSite.SPAAR_LANCASTER, AskParser.parse("ok fly it then", m).tasks.get(0).s.site, "unless it says so");
        assertTrue(AskParser.parse("start over", m).tasks.isEmpty());
        assertNull(AskParser.parse("fly it", m).tasks.get(0).s.site);
        AskParser.Plan unsure = AskParser.parse("how sketchy does the thing look bro", new AskParser.Memory());
        assertTrue(unsure.tasks.isEmpty() || unsure.tasks.get(0).kind.equals("safety"));
        assertEquals("815 ft and 42 s scores 23: 15 ft high, and 2 s long, at 4 points a second.", AskParser.parse("we got 815 and 42 seconds").said.get(0));
    }

    @Test
    void saysNumbersAsWords() {
        assertEquals("AeroTech F 42 T, 4, on mod 3 C at 10 miles an hour: 800 feet plus or minus 9, 38.5 seconds, 65 grams.",
                Voice.aloud("AeroTech F42T/L-4 on MOD3C-CAD at 10 mph: 800 ft +/- 9, 38.5 s, 65 g (13 nickels)."));
        assertEquals(List.of("It goes 0.9 calibers past the limit.", "That's fine for a calm day."), Voice.sentences("It goes 0.9 calibers past the limit. That's fine for a calm day."));
        List<Voicebox.VoiceName> v = Voicebox.read("{\"object\":\"list\",\"data\":[{\"id\":\"abc\",\"name\":\"Skye\",\"engine\":\"qwen_voice_design\",\"source\":\"profile\",\"language\":\"en\"},"
                + "{\"id\":\"kokoro:af_heart\",\"name\":\"Heart\",\"engine\":\"kokoro\",\"source\":\"engine\",\"language\":\"en\"},{\"id\":\"kokoro:jf_x\",\"name\":\"X\",\"engine\":\"kokoro\",\"source\":\"engine\",\"language\":\"ja\"}]}");
        assertEquals(List.of("abc", "kokoro:af_heart"), v.stream().map(Voicebox.VoiceName::id).toList());
        assertTrue(v.get(0).slow() && v.get(0).own() && !v.get(1).slow());
        assertEquals("kokoro:af_heart", Voicebox.pick(v, "").id(), "a slow voice only when it is picked");
        assertEquals("abc", Voicebox.pick(v, "abc").id());
        List<Voicebox.VoiceName> more = new ArrayList<>(v);
        more.add(new Voicebox.VoiceName("fast", "Skye Fast", "luxtts", true, false));
        assertEquals("fast", Voicebox.pick(more, "").id(), "your own fast voice comes first");
        assertNull(Voicebox.pick(List.of(), ""));
    }

    @Test
    void chatOnlySaysWhatItCanStandBehind() {
        assertEquals("Dave? Bold. Bring a better name, or a better reason.", Banter.clean("*sighs* Dave? Bold. Bring a **better** name, or a better reason. And another. And one"));
        assertEquals("I'd say the one that flies straight.", Banter.clean("<think>hm</think>Skye: I\u2019d say the one that flies straight."));
        assertTrue(Banter.sound("Wing it? Bold. Bring the checklist anyway.", ""));
        assertTrue(Banter.sound("Yes, 636 feet is low.", "It goes 636 feet."));
        assertFalse(Banter.sound("Rocket fuel burns at 3,000 degrees.", "tell me something"), "a number nobody gave it");
        assertFalse(Banter.sound("The F15 is quieter.", "F15 or F20W"), "a fact about a motor");
        assertFalse(Banter.sound("Sure, I'm running it now.", ""), "something it didn't do");
        for (String serious : new String[]{"i want to die", "sometimes i think about killing myself"}) {
            AskParser.Plan p = AskParser.parse(serious);
            assertTrue(p.tasks.isEmpty() && !p.chat && p.said.get(0).contains("988"), serious);
        }
        assertFalse(AskParser.parse("the f15 is better than the f20w at everything lol").chat, "talk about motors is for the simulator");
        for (String n : new String[]{"hello", "serious", "cleared", "queued", "stopped", "nothing running", "cannot", "measure", "verdict great", "verdict okay", "verdict bad", "verdict none",
                "why none", "quip great", "quip high", "quip low", "quip windy", "quip okay", "quip safety pass", "quip safety caution",
                "standing good", "standing okay", "standing bad", "standing crash", "fix high", "fix low", "fix time", "fix leave", "explain good", "explain bad", "status start"}) assertFalse(AskText.reply(n).isEmpty(), n);
    }

    /** Against a stand-in Voicebox: what Arc-Sim loaded goes when idle, what was there before stays. */
    @Test
    void givesVoiceboxItsMemoryBack() throws Exception {
        java.util.Set<String> loaded = java.util.concurrent.ConcurrentHashMap.newKeySet();
        loaded.add("kokoro");
        com.sun.net.httpserver.HttpServer box = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        box.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath(), out = "{}";
            ex.getRequestBody().readAllBytes();
            if (path.equals("/models/status")) {
                StringBuilder b = new StringBuilder();
                for (String m : List.of("kokoro", "luxtts", "qwen3-4b")) b.append(b.length() == 0 ? "" : ",").append("{\"model_name\":\"").append(m).append("\",\"downloaded\":true,\"loaded\":").append(loaded.contains(m)).append("}");
                out = "{\"models\":[" + b + "]}";
            } else if (path.endsWith("/unload")) loaded.remove(path.split("/")[2]);
            else if (path.equals("/llm/generate")) {
                loaded.add("qwen3-4b");
                out = "{\"text\":\"Bold.\"}";
            }
            byte[] b = out.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        box.start();
        String was = AppConfig.get().getField(Voicebox.URL_SETTING, null);
        long chat = VoiceboxMemory.chatIdleMs;
        try {
            AppConfig.get().setField(Voicebox.URL_SETTING, "http://127.0.0.1:" + box.getAddress().getPort());
            VoiceboxMemory.chatIdleMs = 0;
            assertEquals("Bold.", Voicebox.chat("4B", "s", List.of(), "hi"));
            assertTrue(loaded.contains("qwen3-4b"));
            VoiceboxMemory.with("kokoro", 0, () -> "spoken");
            Thread.sleep(20);
            VoiceboxMemory.release(false);
            assertEquals(java.util.Set.of("kokoro"), loaded, "the chat model goes, the one that was there stays");
        } finally {
            VoiceboxMemory.chatIdleMs = chat;
            AppConfig.get().setField(Voicebox.URL_SETTING, was);
            box.stop(0);
        }
    }

    @Test
    void usualWeatherNeedsNoInternet() {
        Forecast.Hour h = Forecast.at(LaunchSite.MDRA_HIGGS_FARM, java.time.LocalDateTime.now().plusDays(200).withHour(14));
        assertFalse(h.forecast());
        assertNotNull(h.note());
        Forecast.Hour jan = Forecast.usual(LaunchSite.MDRA_HIGGS_FARM, java.time.LocalDateTime.of(2027, 1, 3, 14, 0), null);
        assertEquals(5.8, jan.tempC(), 1e-9);
        assertEquals(1016.5, jan.pressureMbar(), 1e-9);
        assertEquals(4.0, jan.windMs(), 1e-9);
        assertTrue(Forecast.usual(LaunchSite.parse("NAR_464"), java.time.LocalDateTime.of(2027, 1, 3, 14, 0), null).note().contains("none on file"));
    }

    @Test
    void anotherFilamentChangesTheWeight() throws Exception {
        SimRunner r = new SimRunner(Designs.extract(DefaultRocket.design()));
        double before = printed(r);
        AskRunner.print(r.getDocument().getRocket(), com.arc.sim.lib.PrintProfile.of(com.arc.sim.lib.Library.get().filament("pla-basic"), 2, 0.42, 0.15));
        assertEquals(before, printed(r), 1e-9, "its masses are for this one");
        AskRunner.print(r.getDocument().getRocket(), com.arc.sim.lib.PrintProfile.of(com.arc.sim.lib.Library.get().filament("petg-hf"), 2, 0.42, 0.15));
        assertEquals(before * 1.28 / 1.24, printed(r), 1e-6);
    }

    private static double printed(SimRunner r) {
        double kg = 0;
        for (var c : r.getDocument().getRocket()) if (c.isMassOverridden() && !c.getName().equals("Engine Mount")) kg += c.getMass();
        return kg;
    }

    @Test
    void knowsWhichResultYouMean() {
        String[][] q = {{"read", "sweep", "interpret my sweep results"}, {"read", "cfd", "what does the cfd run tell us"}, {"read", "tunnel", "how did the wind tunnel test go"},
                {"read", "setup", "what should i take away from the setup finder"}, {"read", "solver", "was the design solver run any good"}, {"read", "loads", "anything weird in the structural loads"},
                {"read", "finlab", "break down the fin lab results for me"}, {"read", "weather", "whats the verdict on the weather driven design"}, {"read", "log", "whats the takeaway from that flight log"},
                {"read", "all", "what do all my results say"}, {"read", null, "analyze the results"}, {"sure", "cfd", "can i trust that cfd number"}, {"fix", "loads", "what do we do about the loads results"}};
        for (String[] x : q) {
            AskParser.Plan p = AskParser.parse(x[2]);
            assertTrue(p.about.contains(x[0]) && p.tasks.isEmpty(), x[2] + ": " + p.about + kinds(x[2]));
            assertEquals(x[1], p.topic, x[2]);
        }
        assertEquals(List.of("sweep"), kinds("run the quick sweep"), "asking for a run is still a run");
        assertEquals(List.of("tunnel"), kinds("test a 40 mm naca 0012"));
        assertEquals(List.of("drag"), kinds("whats its drag"));
    }

    @Test
    void keepsTheLatestResultOfEachKind(@TempDir File dir) {
        File f = new File(dir, Findings.FILE);
        Findings a = new Findings(f);
        assertNull(a.latest());
        a.put(new Finding("cfd", "CFD, one.ork").say("bad", "Not settled.").point("It moved."));
        a.put(new Finding("loads", "Loads, one.ork").say("good", "It holds."));
        a.put(new Finding("cfd", "CFD, two.ork").say("good", "Settled.").point("It stopped moving."));
        a.add(() -> {
            throw new IllegalStateException("a reading that fails");
        });
        a.add(() -> null);
        Findings b = new Findings(f);
        assertEquals(List.of("Loads, one", "CFD, two"), b.all().stream().map(x -> x.what).toList(), "after a restart");
        assertEquals("Settled. It stopped moving.", b.latest("cfd").spoken());
        assertEquals("good", b.latest("cfd").mood);
        assertNull(b.latest("sweep"));

        assertSame(Findings.HOST, Findings.of(false, null));
        assertSame(Findings.HOST, Findings.of(true, "admin"));
        assertNotSame(Findings.HOST, Findings.of(true, null), "a visitor without an account never sees the host's");
        assertNotSame(Findings.of(true, "u1"), Findings.of(true, "u2"));
        assertSame(Findings.of(true, "u1"), Findings.of(true, "u1"));
    }

    @Test
    void readsRealResults(@TempDir File dir) throws Exception {
        File ork = new File(dir, "rocket.ork");
        Files.copy(Designs.extract(DefaultRocket.design()).toPath(), ork.toPath());
        var env = LateMarch.typical(14).env();
        var r = com.arc.sim.loads.AirframeAnalysis.run(new SimRunner(ork), env, new com.arc.sim.loads.AirframeAnalysis.Options());
        Finding loads = Interpret.loads(ork, r);
        assertEquals("good", loads.mood, loads.text());
        assertTrue(loads.verdict.startsWith("It holds"), loads.text());
        Finding st = Interpret.stability(ork, r);
        assertTrue(st.verdict.contains("stable"), st.text());
        assertTrue(st.text().contains("leaves the rail at"), "slow off the rail, and says so: " + st.text());

        // Twenty iterations settle nothing, and she has to say that before any number.
        var study = new com.arc.sim.cfd.CfdStudy(ork);
        var job = new com.arc.sim.cfd.FvJob();
        job.velocity = 70;
        job.altitudeM = 120;
        job.yPlus = 1;
        job.iterations = 20;
        var an = job.run(study, x -> {
        }, ProgressListener.NONE);
        Finding cfd = Interpret.cfd(ork, an.fv, an.resid, 0.35);
        assertEquals("bad", cfd.mood, cfd.text());
        assertTrue(cfd.verdict.startsWith("Don't use this one yet"), cfd.text());
        for (Finding f : List.of(loads, st, cfd)) {
            assertFalse(f.text().contains("NaN") || f.text().contains("Infinity") || f.text().contains("null"), f.text());
            assertFalse(f.next.isEmpty() || f.doubt.isEmpty(), f.text());
        }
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
        new AskRunner(ork, false, null, (x, y, mood) -> said.add(x)).run(AskParser.parse("fly it in calm air with 13 nickels, then run the safety check, then run a quick sweep").tasks, ProgressListener.NONE);
        assertEquals(3, said.size());
        assertTrue(said.get(0).startsWith("1 of 3: Fly the rocket, 65 g ballast (13 nickels)"), said.get(0));
        double ft = Double.parseDouble(said.get(0).replaceAll("(?s).*at liftoff: (\\d+) ft.*", "$1"));
        assertEquals(820, ft, 60, said.get(0));
        assertTrue(said.get(1).contains("other checks passed"), said.get(1));
        assertTrue(said.get(2).contains("not in the browser"), "the long sweep stays in the app: " + said.get(2));
        said.clear();
        new AskRunner(ork, true, null, (x, y, mood) -> said.add(x)).run(AskParser.parse("fly it on the F99").tasks, ProgressListener.NONE);
        assertTrue(said.get(0).contains("That didn't work"), said.get(0));
        assertEquals(675, AskRunner.quickGrid(ArcScore.Targets.arc2027()).totalCombos());
    }
}
