package com.arc.sim;

import com.arc.sim.cfd.CfdPanel;
import com.arc.sim.lib.DefaultRocket;
import com.arc.sim.lib.Designs;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;
import java.util.List;
import java.util.function.Consumer;

/** The "Ask" tab: type what you want in plain words and it runs the tasks. {@link AskParser} reads it, {@link AskRunner} runs it. */
public final class AskPanel extends JPanel {

    /** For the web server, which is in another package: {@code event} carries the sound and tab to the page; {@code speaks} = the host's own page. */
    public static AskPanel forPage(CfdPanel.Host host, boolean speaks, Consumer<java.util.Map<String, Object>> event) {
        return new AskPanel(host, false, title -> event.accept(com.arc.sim.lib.Json.map("type", "tab", "title", title)), !speaks ? null : new Voice.Out() {
            @Override
            public String format() {
                return "mp3";
            }

            @Override
            public void play(byte[] audio) {
                event.accept(com.arc.sim.lib.Json.map("type", "audio", "data", java.util.Base64.getEncoder().encodeToString(audio)));
            }

            @Override
            public void stop() {
                event.accept(com.arc.sim.lib.Json.map("type", "hush"));
            }
        });
    }

    /** Client property of a text field that holds plain words, so browser mode never takes it for a file path. */
    public static final String PROSE = "arcsim.prose";

    private static final String[] EXAMPLES = {
            "Best setup with F20W and F42T, then make the wind card",
            "Gimme a flight at Higgs Farm on Saturday w/ the F20W",
            "Fly it at 5, 10 and 15 mph",
            "How many nickels for 800 ft at 10 mph?",
            "Can we launch at SPAAR tomorrow?",
            "Why does it turn into the wind?",
            "Test a 40 mm NACA 0012 fin in the wind tunnel",
            "What can you do?"};

    /** Shown when asked "what can you do?". */
    private static final String HELP = """
            Say what you want, the way you'd say it to a teammate. One thing or several: "find the best setup, then make the wind card".

            Flights      gimme 3c at higgs on 01/03 with the f15-4, 18" chute, std PLA; how high at 10 mph; 42T vs 20W at 12
            Weather      how windy is it saturday at MDRA; can we launch tomorrow
            Weight       how many nickels for 800 ft at 15 mph; make the windy-day card
            Choices      best setup with F20W and F42T; compare every motor; best time of day to fly; how does it do in March
            The rocket   what does it weigh; what's its drag; will the tube snap; how much does it wobble; is it legal
            Design       solve the fins for 850 ft; weather-driven design for 10 mph
            Files, tabs  export the parts to print; open the CFD tab; run the quick sweep (in the app)
            Wind tunnel  test a 40 mm NACA 0012 at 70% fan; test all 20 fins; speed test of the flat plate
            Results      what does the CFD run tell us; is the sweep any good; can i trust that; how do we fix it; interpret all my results
            Questions    what's static margin; why does it come out lower on windy days; how does ARC scoring work; what does F42T-4 mean

            Keep going from there: "what about 15 mph", "same but in PETG", "now with the 42", "do it again". "Start over" forgets the last one.

            Places: SPAAR, MDRA (the sod farm), Higgs Farm and the NAR clubs. Days: 01/03, Saturday, tomorrow, next weekend. The forecast goes 15 days out and needs the internet; past that, or offline, it uses the usual weather for the month and says so. Whatever you leave out comes from the rocket's file and a typical late-March day at SPAAR.

            Skye can talk while something runs: "how long left", "cancel that", "is it legal". Quick lookups run right away; anything longer waits its turn. "Clear the chat" empties this window.

            The app reads your tasks with a very small model of its own, and rocket facts are written answers or come from the simulator. For everything else she chats through the language model in Voicebox, if it has one. All of it runs on this computer.""";

    /** The last bit of a conversation worth keeping on screen. */
    private static final int LONGEST = 60_000;

    private final CfdPanel.Host host;
    private final boolean longRuns;
    private final JTextField prompt = new JTextField();
    private final JTextField orkField = new JTextField(30);
    private final JButton run = new JButton("Run");
    private final JTextArea out = new JTextArea();
    private final AskParser.Memory memory = new AskParser.Memory();
    private final Consumer<String> opener;
    /** Null where nothing may speak: pages of people the link was shared with. */
    private final Voice voice;
    private final JCheckBox talk = new JCheckBox("Talk");
    private final JComboBox<Voicebox.VoiceName> voices = new JComboBox<>();
    private final JLabel voiceState = new JLabel(" ");
    private boolean filling;

    /** One prompt's tasks as a job. */
    private static final class Work {
        final String name;
        final List<AskParser.Task> tasks;
        final long since = System.currentTimeMillis();
        volatile Thread thread;
        volatile double done;
        volatile boolean started, cancelled;

        Work(String name, List<AskParser.Task> tasks) {
            this.name = name;
            this.tasks = tasks;
        }
    }

    /** The job running or waiting for its turn, and the prompts to run after it. Only touched on the event thread. */
    private Work now;
    private final java.util.ArrayDeque<Work> waiting = new java.util.ArrayDeque<>();
    /** Quick tasks and chat go beside the job, one at a time each. */
    private final java.util.concurrent.ExecutorService beside = Voice.thread("Ask beside"), chatter = Voice.thread("Ask chat");
    private final Banter banter;
    /** The conversation, {said to her, said by her}, for chat. */
    private final List<String[]> history = new java.util.ArrayList<>();
    private String lastResult = "";
    /** When the last flight came in, and the tab result she explained last. */
    private long lastAt, toldAt;
    private Finding told;
    private int results;
    /** How the last flight went; null = none in this chat. */
    private AskRunner.Outcome last;
    /** What was asked and answered by running something, newest last. */
    private final java.util.ArrayDeque<String> ran = new java.util.ArrayDeque<>();
    /** Goes up when the chat is cleared; answers from before don't come back into it. */
    private volatile int page;
    private String lastSaid = "";

    /**
     * @param longRuns allow the Full Factorial Sweep, which browser mode leaves out
     * @param opener   opens the tab with this title
     * @param sound    plays the spoken answers; null = no voice
     */
    AskPanel(CfdPanel.Host host, boolean longRuns, Consumer<String> opener, Voice.Out sound) {
        super(new BorderLayout(0, 8));
        this.opener = opener;
        // Shared pages get her written lines: the language model is this computer's to spend.
        this.banter = sound == null ? null : new Banter();
        this.voice = sound == null ? null : new Voice(sound, m -> SwingUtilities.invokeLater(() -> voiceState.setText(m.isEmpty() ? " " : m)));
        this.host = host;
        this.longRuns = longRuns;
        setBorder(new EmptyBorder(10, 10, 10, 10));
        prompt.putClientProperty(PROSE, Boolean.TRUE);
        prompt.setFont(prompt.getFont().deriveFont(16f));
        prompt.setToolTipText("Plain words, one task or several");
        String saved = AppConfig.get().getField("ask.orkFile", null);
        if (saved != null) orkField.setText(saved);
        if (orkField.getText().isBlank()) useDefault();
        orkField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            void save() {
                AppConfig.get().setField("ask.orkFile", orkField.getText());
                memory.clear();
            }
            public void insertUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { save(); }
        });

        JPanel top = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 2, 4, 4);
        c.fill = GridBagConstraints.BOTH;
        c.gridy = 0;
        top.add(new JLabel("Ask Skye"), c);
        c.weightx = 1;
        c.gridwidth = 3;
        prompt.setPreferredSize(new Dimension(300, 34));
        top.add(prompt, c);
        c.weightx = 0;
        c.gridwidth = 1;
        run.setFont(run.getFont().deriveFont(Font.BOLD));
        top.add(run, c);
        c.gridy = 1;
        top.add(new JLabel("Rocket"), c);
        c.weightx = 1;
        top.add(orkField, c);
        c.weightx = 0;
        JButton browse = new JButton("Browse..."), template = new JButton(DefaultRocket.ID);
        template.setToolTipText("Use the default rocket");
        top.add(browse, c);
        top.add(template, c);
        c.gridy = 2;
        c.gridx = 0;
        top.add(new JLabel("Try"), c);
        c.gridx = 1;
        c.gridwidth = 4;
        JPanel tries = new JPanel(new WrapLayout(java.awt.FlowLayout.LEFT, 4, 4));
        for (String e : EXAMPLES) {
            JButton b = new JButton(e);
            b.setMargin(new Insets(1, 6, 1, 6));
            b.addActionListener(x -> prompt.setText(e));
            tries.add(b);
        }
        top.add(tries, c);
        c.gridy = 3;
        c.gridx = 0;
        c.gridwidth = 1;
        JButton clear = new JButton("Clear chat");
        clear.setToolTipText("Empties this chat and forgets the conversation. A job that is running keeps going.");
        clear.addActionListener(e -> clearChat());
        if (voice == null) {
            c.gridx = 1;
            JPanel only = new JPanel(new WrapLayout(java.awt.FlowLayout.LEFT, 6, 0));
            only.add(clear);
            top.add(only, c);
        } else {
            top.add(new JLabel("Voice"), c);
            c.gridx = 1;
            c.gridwidth = 4;
            JPanel v = new JPanel(new WrapLayout(java.awt.FlowLayout.LEFT, 6, 0));
            JButton stop = new JButton("Stop talking");
            talk.setToolTipText("Answers read aloud by Voicebox's engine on the computer running Arc-Sim. The Voicebox app doesn't have to be open");
            voices.setPrototypeDisplayValue(new Voicebox.VoiceName("", "Skye (yours, slow to answer)", "", true, false));
            v.add(talk);
            v.add(voices);
            v.add(stop);
            v.add(clear);
            v.add(voiceState);
            top.add(v, c);
            talk.setSelected(Boolean.parseBoolean(AppConfig.get().getField("voice.on", "true")));
            talk.addActionListener(e -> {
                AppConfig.get().setField("voice.on", String.valueOf(talk.isSelected()));
                if (talk.isSelected()) loadVoices();
                else voice.hush();
            });
            voices.addActionListener(e -> {
                Voicebox.VoiceName n = (Voicebox.VoiceName) voices.getSelectedItem();
                if (filling || n == null) return;
                AppConfig.get().setField("voice.id", n.id());
                voice.use(n);
                voice.hush();
                voice.say("Hey, this is " + n.name() + ".", false);
            });
            stop.addActionListener(e -> voice.hush());
            if (!longRuns) {
                if (talk.isSelected()) loadVoices();
            } else {
                // Not before the tab is seen: opened at login, Arc-Sim only sits in the menu bar.
                addHierarchyListener(new java.awt.event.HierarchyListener() {
                    @Override
                    public void hierarchyChanged(java.awt.event.HierarchyEvent e) {
                        if (!isShowing()) return;
                        removeHierarchyListener(this);
                        if (talk.isSelected()) loadVoices();
                    }
                });
            }
        }
        add(top, BorderLayout.NORTH);

        out.setEditable(false);
        out.setLineWrap(true);
        out.setWrapStyleWord(true);
        out.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        add(new JScrollPane(out), BorderLayout.CENTER);

        browse.addActionListener(e -> Dialogs.chooseInto(this, orkField,
                orkField.getText().isBlank() ? AppConfig.appDir() : new File(orkField.getText()).getParentFile(), false, "ork", "OpenRocket files (*.ork)"));
        template.addActionListener(e -> useDefault());
        run.addActionListener(e -> start());
        prompt.addActionListener(e -> start());
        // It learns its phrases the first time it's used; done now, the first question doesn't wait for it.
        Thread learn = new Thread(AskModel::get, "Ask model");
        learn.setDaemon(true);
        learn.start();
    }

    private void loadVoices() {
        voiceState.setText(!Voicebox.running() && VoiceboxEngine.installed() ? "Waking up the voice, about half a minute..." : "Looking for Voicebox...");
        Thread t = new Thread(() -> {
            List<Voicebox.VoiceName> l = List.of();
            String say = " ";
            try {
                l = Voicebox.voices();
                if (l.isEmpty()) say = "Voicebox has no voices I can use.";
            } catch (Exception e) {
                say = e.getMessage() + (VoiceboxEngine.installed() ? "" : " Get it from voicebox.sh, open it once, then tick Talk again.");
            }
            List<Voicebox.VoiceName> found = l;
            String state = say;
            SwingUtilities.invokeLater(() -> {
                filling = true;
                voices.removeAllItems();
                found.forEach(voices::addItem);
                Voicebox.VoiceName v = Voicebox.pick(found, AppConfig.get().getField("voice.id", ""));
                voices.setSelectedItem(v);
                filling = false;
                voice.use(v);
                voiceState.setText(state);
            });
        }, "Voicebox voices");
        t.setDaemon(true);
        t.start();
    }

    private void speak(String text, boolean aside) {
        speak(text, aside, true);
    }

    private void speak(String text, boolean aside, boolean keep) {
        if (!aside && text != null && !text.isBlank()) lastSaid = text;
        if (voice != null && talk.isSelected()) voice.say(text, aside, keep);
    }

    private void useDefault() {
        try {
            orkField.setText(Designs.extract(DefaultRocket.design()).getPath());
        } catch (Exception ex) {
            Dialogs.message(this, "Could not write the default rocket: " + ex.getMessage(), "Ask", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void clearChat() {
        page++;
        if (voice != null) {
            voice.hush();
            Voice.forget();
        }
        memory.clear();
        history.clear();
        lastSaid = "";
        lastResult = "";
        last = null;
        lastAt = 0;
        told = null;
        ran.clear();
        prompt.setText("");
        out.setText("");
    }

    private void start() {
        String text = prompt.getText().trim();
        if (text.isEmpty()) return;
        if (voice != null) voice.hush();
        AskParser.Plan plan = AskParser.parse(text, memory);
        if (plan.clear) {
            clearChat();
            say("Skye: " + AskText.reply("cleared"));
            speak(lastLine(), true);
            return;
        }
        List<AskParser.Task> tasks = plan.tasks;
        boolean open = now != null, onlyChat = plan.chat && tasks.isEmpty() && plan.said.isEmpty();
        prompt.selectAll();
        if (plan.quiet && voice != null && talk.isSelected()) talk.doClick();
        if (plan.talk && voice != null && !talk.isSelected()) talk.doClick();
        // A shaky "did you mean" is more likely someone just talking.
        if (onlyChat && banter != null && !(plan.offered >= 0.3)) {
            say("> " + text);
            chat(text, plan);
            return;
        }

        StringBuilder b = new StringBuilder("> " + text + "\n\n");
        List<String> skye = new java.util.ArrayList<>(plan.said);
        if (plan.repeat) skye.add(lastSaid.isEmpty() ? AskText.reply("nothing yet") : lastSaid);
        if (plan.cancel) skye.add(cancel());
        if (plan.status) skye.add(status(text));
        Finding on = finding(plan);
        if (on != null) {
            if (plan.verdict) skye.add(on.verdict);
            if (plan.why) skye.add(String.join(" ", on.points.subList(0, Math.min(2, on.points.size()))));
            plan.verdict = plan.why = false;
        }
        if (plan.verdict && last == null) memory.offer("standing");
        if (plan.verdict) skye.add(AskText.reply("verdict " + (last == null ? "none" : last.score() < 20 ? "great" : last.score() < 50 ? "okay" : "bad")));
        if (plan.why) skye.add(last != null && last.missFt() < -25 ? AskText.knowledge().get("too low").answer() : last != null && last.missFt() > 25 ? AskText.knowledge().get("too high").answer() : AskText.reply("why none"));
        String shown = null;
        List<String> heard = new java.util.ArrayList<>(skye);
        for (String k : plan.about) {
            String[] a = about(k, on, plan.topic);
            if (a[0] == null) skye.add(a[1]);
            else shown = a[0];
            heard.add(a[1]);
        }
        for (String more : new String[]{plan.help ? AskText.reply("help") : null, plan.open != null ? AskText.reply("open") : null}) {
            if (more == null) continue;
            skye.add(more);
            heard.add(more);
        }
        boolean quick = !tasks.isEmpty() && tasks.stream().allMatch(AskParser.Task::quick);
        String lead = tasks.isEmpty() ? "" : (plan.notes.isEmpty() ? "" : AskText.reply("sorry") + " ") + (open && !quick ? AskText.reply("queued") : Voice.start(tasks));
        if (!skye.isEmpty()) b.append("Skye: ").append(String.join(" ", skye)).append('\n');
        if (shown != null) b.append(shown).append('\n');
        for (int i = 0; i < tasks.size(); i++) b.append(tasks.size() == 1 ? "" : (i + 1) + ". ").append(tasks.get(i).text()).append(tasks.size() == 1 ? "...\n" : "\n");
        if (open && !quick && !tasks.isEmpty()) b.append("Waiting for the one before it.\n");
        for (String n : plan.notes) b.append(n).append('\n');
        if (plan.help) b.append('\n').append(HELP).append('\n');
        say(b.toString().stripTrailing());
        if (!heard.isEmpty()) speak(String.join(" ", heard), false);
        else if (tasks.isEmpty() && !plan.notes.isEmpty()) speak(plan.notes.get(0), false);
        if (!lead.isEmpty()) speak(lead, true);
        if (!heard.isEmpty()) {
            remember(text, String.join(" ", heard));
            if (shown != null) lastResult = String.join(" ", heard);
        }
        if (plan.open != null) opener.accept(plan.open);
        if (tasks.isEmpty()) return;
        Work w = new Work("Ask: " + (text.length() > 60 ? text.substring(0, 57) + "..." : text), List.copyOf(tasks));
        if (quick) beside.execute(() -> work(w, ProgressListener.NONE, text));
        else if (open) waiting.add(w);
        else begin(w);
    }

    private void remember(String them, String her) {
        history.add(new String[]{them, her});
        if (history.size() > 8) history.remove(0);
    }

    /** Talks back, from the language model when Voicebox has one, else with a written line. */
    private void chat(String text, AskParser.Plan plan) {
        String state = (now == null ? "nothing is running." : "you are busy running: " + now.tasks.get(0).text() + ".") + (lastResult.isEmpty() ? "" : " The last result was: " + lastResult);
        List<String[]> before = List.copyOf(history);
        int mine = page;
        chatter.execute(() -> {
            String said;
            try {
                said = banter.reply(text, before, state);
            } catch (InterruptedException e) {
                return;
            }
            SwingUtilities.invokeLater(() -> {
                if (page != mine) return;
                String line = said != null ? said : Double.isNaN(plan.offered) ? AskText.reply("cannot") : plan.notes.get(0);
                if (said != null) memory.unask();
                say("Skye: " + line);
                speak(line, false, said == null);
                remember(text, line);
            });
        });
    }

    /** The tab result this is about: the one named, or the newest if it came after the last flight; null = the last flight. */
    private Finding finding(AskParser.Plan plan) {
        Findings all = host.findings();
        if (plan.topic != null) return plan.topic.equals("all") ? null : plan.topic.equals("sweep") && all.latest("sweep") == null && longRuns ? savedSweep() : all.latest(plan.topic);
        // Once she has read one out, "how do we fix that" stays with it until something newer comes in.
        Finding f = all.latest();
        if (told != null && f != null && toldAt > lastAt && f.at <= toldAt) return told;
        return f != null && f.at > lastAt && (plan.about.contains("read") || System.currentTimeMillis() - f.at < 30 * 60_000) ? f : null;
    }

    /** The newest sweep on disk, for the ones run before results were kept. */
    private Finding savedSweep() {
        File dir = new File(new File(AppConfig.appDir(), OutputNaming.OPENROCKET_ROOT_FOLDER), OutputNaming.FULL_FACTORIAL_FOLDER);
        try (var files = java.nio.file.Files.walk(dir.toPath(), 3)) {
            File f = files.map(java.nio.file.Path::toFile).filter(x -> x.getName().endsWith("_summary.csv")).max(java.util.Comparator.comparingLong(File::lastModified)).orElse(null);
            if (f == null) return null;
            Finding g = Interpret.sweep(null, f);
            g.at = f.lastModified();
            return g;
        } catch (Exception e) {
            return null;
        }
    }

    /** What she says about a result: what to show in full (null = just what she says), and what to say. */
    private String[] about(String kind, Finding f, String topic) {
        boolean asked = kind.equals("read") || topic != null && kind.equals("explain");
        if ("all".equals(topic) && asked) {
            List<Finding> l = host.findings().all();
            if (l.isEmpty()) return new String[]{null, AskText.reply("read none")};
            StringBuilder b = new StringBuilder("Everything I have, oldest first:");
            for (Finding x : l) b.append("\n\n").append(x.what).append("\n").append(x.verdict).append(x.next.isEmpty() ? "" : "\nNext: " + x.next);
            List<Finding> bad = l.stream().filter(x -> x.mood.equals("bad")).toList();
            return new String[]{b.toString(), (l.size() == 1 ? "I have one result. " : "I have " + l.size() + " results, and they're on the screen. ")
                    + (bad.isEmpty() ? "Nothing in there is on fire." : "The one to worry about is the " + bad.get(bad.size() - 1).what.replaceFirst(",.*", "") + ". " + bad.get(bad.size() - 1).verdict)};
        }
        if (f == null && topic != null && !topic.equals("all")) return new String[]{null, AskText.reply("read missing")};
        if (f == null && kind.equals("read") && last == null) return new String[]{null, AskText.reply("read none")};
        if (f != null) {
            boolean again = told == f;
            told = f;
            toldAt = System.currentTimeMillis();
            switch (kind) {
                case "read" -> {
                    return new String[]{f.text(), f.spoken()};
                }
                case "explain" -> {
                    // The second time round, shorter instead of louder.
                    return again && topic == null ? new String[]{null, "Shortest version: " + f.verdict + (f.next.isEmpty() ? "" : " So: " + f.next)} : new String[]{f.text(), f.spoken()};
                }
                case "sure" -> {
                    if (!f.doubt.isEmpty()) return new String[]{null, f.doubt};
                }
                case "fix" -> {
                    if (!f.next.isEmpty()) return new String[]{null, f.next + (f.mood.equals("bad") || f.points.isEmpty() ? "" : " " + f.points.get(0))};
                }
                case "react" -> {
                    return new String[]{null, AskText.reply(f.mood.equals("okay") ? "react" : "react " + f.mood)};
                }
                default -> {
                }
            }
        }
        return new String[]{null, about(kind.equals("read") ? "explain" : kind)};
    }

    /** What she says about the last flight. */
    private String about(String kind) {
        AskRunner.Outcome o = last;
        switch (kind) {
            case "sure" -> {
                return AskText.reply("sure");
            }
            case "recap" -> {
                return ran.isEmpty() ? AskText.reply("recap none") : ran.size() == 1 ? "Last thing: " + ran.peekLast() : "Last thing: " + ran.peekLast() + " Before that: " + ran.stream().skip(ran.size() - 2).findFirst().orElse("");
            }
            case "react" -> {
                return AskText.reply(o == null ? "react" : o.nogo() == null && o.score() < 25 ? "react good" : o.score() > 50 || o.nogo() != null ? "react bad" : "react");
            }
            case "explain" -> {
                return o == null ? (lastSaid.isEmpty() ? AskText.reply("explain none") : "That was: " + lastSaid) : explain(o);
            }
            default -> {
                return fix(o);
            }
        }
    }

    static String explain(AskRunner.Outcome o) {
        String h = Math.abs(o.missFt()) < 8 ? "The height is right" : String.format(java.util.Locale.ROOT, "It goes %.0f feet too %s", Math.abs(o.missFt()), o.missFt() > 0 ? "high" : "low");
        String t = Math.abs(o.offS()) < 0.5 ? "the usual time is inside the window" : String.format(java.util.Locale.ROOT, "it's down %.0f seconds too %s", Math.max(1, Math.abs(o.offS())), o.offS() < 0 ? "early" : "late");
        return String.format(java.util.Locale.ROOT, "Short version: %s, and %s. You pay a point a foot and four points a second, so that's a score around %.0f. %s", h.substring(0, 1).toLowerCase(java.util.Locale.ROOT) + h.substring(1), t, o.score(),
                AskText.reply(o.score() < 25 ? "explain good" : "explain bad"));
    }

    /** The one change that helps most, with an offer to run it. */
    private String fix(AskRunner.Outcome o) {
        if (o == null) {
            memory.offer("standing");
            return AskText.reply("fix none");
        }
        if (o.nogo() != null) return "First the thing that stops it flying: " + o.nogo().replaceAll("\\.$", "") + ". Nothing else matters until that's gone.";
        if (o.tooWeak()) {
            memory.offer("setup");
            return "It's out of nickels to take out, so weight won't save it. It needs a stronger motor, or grams off the airframe. Want me to search the motors?";
        }
        if (Math.abs(o.missFt()) > 15) {
            memory.offer("ballast");
            return String.format(java.util.Locale.ROOT, "Height first. It's %.0f feet %s, so %s. %s Want me to work out how many?", Math.abs(o.missFt()), o.missFt() > 0 ? "high" : "low", o.missFt() > 0 ? "add nickels" : "take nickels out",
                    AskText.reply(o.missFt() > 0 ? "fix high" : "fix low"));
        }
        if (Math.abs(o.offS()) >= 0.5) {
            memory.offer("setup");
            return String.format(java.util.Locale.ROOT, "Height's fine, so it's the chute. It's %.0f seconds %s: go one size %s. %s Want me to try the sizes?", Math.max(1, Math.abs(o.offS())), o.offS() < 0 ? "short" : "long", o.offS() < 0 ? "up" : "down",
                    AskText.reply("fix time"));
        }
        if (o.inWindow() < 0.7 && Math.abs(o.midS()) > 0.4) {
            memory.offer("setup");
            return String.format(java.util.Locale.ROOT, "Height's fine. It's the time that's shaky: only %.0f percent of the flights land inside the window, mostly on the %s side. A slightly %s chute moves it to the middle. %s Want me to try the sizes?",
                    100 * o.inWindow(), o.midS() < 0 ? "short" : "long", o.midS() < 0 ? "bigger" : "smaller", AskText.reply("fix time"));
        }
        return AskText.reply("fix leave");
    }

    private String cancel() {
        int n = waiting.size();
        waiting.clear();
        if (now == null) return AskText.reply("nothing running");
        now.cancelled = true;
        Thread t = now.thread;
        if (t != null) t.interrupt();
        return AskText.reply("stopped") + (n == 0 ? "" : " And the " + n + " waiting after it.");
    }

    /** What is running, how far it is and roughly how long is left. */
    private String status(String asked) {
        if (now == null) return AskText.reply(asked.matches("(?i).*\\b(?:how'?s? (?:is )?(?:it|things)|hows)\\b.*") ? "how are you" : "nothing running");
        if (!now.started) return "It hasn't started yet. Another job has the computer.";
        double f = now.done, s = (System.currentTimeMillis() - now.since) / 1000.0;
        String far = f < 0.03 || s < 4 ? AskText.reply("status start") : String.format(java.util.Locale.ROOT, "About %.0f percent done, %s left.", 100 * f, time(s * (1 - f) / f));
        return far + (waiting.isEmpty() ? "" : " Then " + waiting.size() + " more.");
    }

    static String time(double s) {
        return s < 20 ? "a few seconds" : s < 50 ? "under a minute" : s < 100 ? "about a minute" : "about " + Math.round(s / 60) + " minutes";
    }

    private void begin(Work w) {
        now = w;
        host.run(w.name, l -> {
            w.thread = Thread.currentThread();
            w.started = true;
            try {
                if (w.cancelled) return;
                work(w, (done, total, eta) -> {
                    if (total > 0) w.done = Math.min(1, (double) done / total);
                    l.onProgress(done, total, eta);
                }, w.name.substring(5));
            } finally {
                w.thread = null;
                SwingUtilities.invokeLater(() -> next(w));
            }
        });
        // If the job never started (too many running in the browser, or cancelled in the list while it waited), don't wait for it forever.
        javax.swing.Timer t = new javax.swing.Timer(4000, null);
        t.addActionListener(e -> {
            if (w.started || now != w) t.stop();
            else if (System.currentTimeMillis() - w.since > (waiting.isEmpty() ? 4000 : 60_000)) {
                t.stop();
                next(w);
            }
        });
        t.start();
    }

    private void next(Work w) {
        if (now != w) return;
        now = null;
        if (!waiting.isEmpty()) begin(waiting.poll());
    }

    /** Runs one prompt's tasks and shows and says each answer as it comes. */
    private void work(Work w, ProgressListener progress, String asked) {
        int mine = page;
        File ork = orkField.getText().isBlank() ? null : new File(orkField.getText().trim());
        AskRunner[] runner = new AskRunner[1];
        AskRunner r = runner[0] = new AskRunner(ork, longRuns, memory.saved, (s, spoken, mood) -> {
            host.log(s + "\n");
            SwingUtilities.invokeLater(() -> {
                // Cancelled: she has said so already.
                if (page != mine || w.cancelled) return;
                // A remark on two results out of three; on all of them it would get old.
                String quip = mood == null || w.tasks.size() > 1 || ++results % 3 == 0 ? "" : AskText.reply("quip " + mood);
                say(s + (quip.isEmpty() ? "" : "\nSkye: " + quip));
                speak(spoken + (quip.isEmpty() ? "" : " " + quip), false);
                lastResult = spoken;
                if (runner[0].outcome() != null && runner[0].outcome() != last) {
                    last = runner[0].outcome();
                    lastAt = System.currentTimeMillis();
                }
                ran.add(spoken);
                if (ran.size() > 5) ran.poll();
                remember(asked, spoken);
            });
        });
        r.findings = host.findings();
        r.run(w.tasks, progress);
        if (r.saved() != null && page == mine) memory.saved = r.saved();
    }

    private String lastLine() {
        String t = out.getText().strip();
        return t.substring(t.lastIndexOf("Skye: ") + 6);
    }

    private void say(String s) {
        out.append(s + "\n\n");
        int over = out.getDocument().getLength() - LONGEST;
        if (over > 0) out.replaceRange("", 0, out.getText().indexOf('\n', over) + 1);
        out.setCaretPosition(out.getDocument().getLength());
    }
}
