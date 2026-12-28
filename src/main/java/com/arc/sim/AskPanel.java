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
            Questions    what's static margin; why does it come out lower on windy days; how does ARC scoring work; what does F42T-4 mean

            Keep going from there: "what about 15 mph", "same but in PETG", "now with the 42", "do it again". "Start over" forgets the last one.

            Places: SPAAR, MDRA (the sod farm), Higgs Farm and the NAR clubs. Days: 01/03, Saturday, tomorrow, next weekend. The forecast goes 15 days out and needs the internet; past that, or offline, it uses the usual weather for the month and says so. Whatever you leave out comes from the rocket's file and a typical late-March day at SPAAR.

            It is a very small model that runs on this computer. It knows this app and model rockets, and nothing else.""";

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
    private boolean filling, busy;
    private String lastSaid = "";

    /**
     * @param longRuns allow the Full Factorial Sweep, which browser mode leaves out
     * @param opener   opens the tab with this title
     * @param sound    plays the spoken answers; null = no voice
     */
    AskPanel(CfdPanel.Host host, boolean longRuns, Consumer<String> opener, Voice.Out sound) {
        super(new BorderLayout(0, 8));
        this.opener = opener;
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
        top.add(new JLabel("Ask me"), c);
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
        if (voice != null) {
            top.add(new JLabel("Voice"), c);
            c.gridx = 1;
            c.gridwidth = 4;
            JPanel v = new JPanel(new WrapLayout(java.awt.FlowLayout.LEFT, 6, 0));
            JButton stop = new JButton("Stop talking");
            talk.setToolTipText("Answers read aloud by the Voicebox app on the computer running Arc-Sim");
            voices.setPrototypeDisplayValue(new Voicebox.VoiceName("", "Skye (yours, slow to answer)", "", true, false));
            v.add(talk);
            v.add(voices);
            v.add(stop);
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
            if (talk.isSelected()) loadVoices();
        }
        add(top, BorderLayout.NORTH);

        out.setEditable(false);
        out.setLineWrap(true);
        out.setWrapStyleWord(true);
        out.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        out.setText(HELP);
        out.setCaretPosition(0);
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
        voiceState.setText("Looking for Voicebox...");
        Thread t = new Thread(() -> {
            List<Voicebox.VoiceName> l = List.of();
            String say = " ";
            try {
                l = Voicebox.voices();
                if (l.isEmpty()) say = "Voicebox has no voices I can use.";
            } catch (Exception e) {
                say = e.getMessage() + " Open it, then tick Talk again.";
            }
            List<Voicebox.VoiceName> found = l;
            String state = say;
            SwingUtilities.invokeLater(() -> {
                filling = true;
                voices.removeAllItems();
                found.forEach(voices::addItem);
                String want = AppConfig.get().getField("voice.id", Voicebox.DEFAULT_VOICE);
                Voicebox.VoiceName v = found.stream().filter(x -> x.id().equals(want)).findFirst()
                        .orElse(found.stream().filter(x -> x.id().equals(Voicebox.DEFAULT_VOICE)).findFirst().orElse(found.isEmpty() ? null : found.get(0)));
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
        if (!aside && text != null && !text.isBlank()) lastSaid = text;
        if (voice != null && talk.isSelected()) voice.say(text, aside);
    }

    private void useDefault() {
        try {
            orkField.setText(Designs.extract(DefaultRocket.design()).getPath());
        } catch (Exception ex) {
            Dialogs.message(this, "Could not write the default rocket: " + ex.getMessage(), "Ask", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void start() {
        String text = prompt.getText().trim();
        if (text.isEmpty()) return;
        if (voice != null) voice.hush();
        AskParser.Memory before = memory.copy();
        AskParser.Plan plan = AskParser.parse(text, memory);
        if (busy && !plan.tasks.isEmpty()) {
            // Questions, tabs and "be quiet" still work while something runs.
            memory.back(before);
            plan.tasks.clear();
            plan.notes.add("I'm still on the last one. Ask me again when it's done, or cancel it below.");
        }
        List<AskParser.Task> tasks = plan.tasks;
        if (out.getText().equals(HELP)) out.setText("");
        StringBuilder b = new StringBuilder("> " + text + "\n\n");
        for (String x : plan.said) b.append(x).append('\n');
        for (int i = 0; i < tasks.size(); i++) b.append(tasks.size() == 1 ? "" : (i + 1) + ". ").append(tasks.get(i).text()).append(tasks.size() == 1 ? "...\n" : "\n");
        for (String n : plan.notes) b.append(n).append('\n');
        if (plan.repeat) b.append(lastSaid.isEmpty() ? AskText.reply("nothing yet") : lastSaid).append('\n');
        if (plan.help) b.append(HELP).append('\n');
        if (plan.open != null) b.append("Opening ").append(plan.open).append(".\n");
        say(b.toString().stripTrailing());
        prompt.selectAll();
        if (plan.quiet && voice != null && talk.isSelected()) talk.doClick();
        if (plan.talk && voice != null && !talk.isSelected()) talk.doClick();
        if (plan.repeat) speak(lastSaid.isEmpty() ? AskText.reply("nothing yet") : lastSaid, false);
        if (!plan.said.isEmpty()) speak(String.join(" ", plan.said), false);
        else if (plan.help) speak(AskText.reply("help"), false);
        else if (plan.open != null) speak(AskText.reply("open"), true);
        else if (tasks.isEmpty() && !plan.notes.isEmpty()) speak(plan.notes.get(0), false);
        if (!tasks.isEmpty()) speak((plan.notes.isEmpty() ? "" : AskText.reply("sorry") + " ") + Voice.start(tasks), true);
        if (plan.open != null) opener.accept(plan.open);
        if (tasks.isEmpty()) return;
        File ork = orkField.getText().isBlank() ? null : new File(orkField.getText().trim());
        busy = true;
        boolean[] started = {false};
        host.run("Ask: " + (text.length() > 60 ? text.substring(0, 57) + "..." : text), l -> {
            started[0] = true;
            AskRunner r = new AskRunner(ork, longRuns, memory.saved, (s, spoken) -> {
                host.log(s + "\n");
                SwingUtilities.invokeLater(() -> {
                    say(s);
                    speak(spoken, false);
                });
            });
            try {
                r.run(tasks, l);
            } finally {
                SwingUtilities.invokeLater(() -> {
                    memory.saved = r.saved();
                    busy = false;
                });
            }
        });
        // If the job never started (too many running in the browser), let the next prompt run.
        javax.swing.Timer t = new javax.swing.Timer(4000, e -> {
            if (!started[0]) busy = false;
        });
        t.setRepeats(false);
        t.start();
    }

    private void say(String s) {
        out.append(s + "\n\n");
        int over = out.getDocument().getLength() - LONGEST;
        if (over > 0) out.replaceRange("", 0, out.getText().indexOf('\n', over) + 1);
        out.setCaretPosition(out.getDocument().getLength());
    }
}
