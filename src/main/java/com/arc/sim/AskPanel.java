package com.arc.sim;

import com.arc.sim.cfd.CfdPanel;
import com.arc.sim.lib.DefaultRocket;
import com.arc.sim.lib.Designs;

import javax.swing.JButton;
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

/** The "Ask" tab: type what you want in plain words and it runs the tasks. {@link AskParser} reads it, {@link AskRunner} runs it. */
public final class AskPanel extends JPanel {

    /** Client property of a text field that holds plain words, so browser mode never takes it for a file path. */
    public static final String PROSE = "arcsim.prose";

    private static final String[] EXAMPLES = {
            "Best setup with F20W and F42T, then make the wind card",
            "Fly it at 5, 10 and 15 mph",
            "How many nickels for 800 ft at 10 mph?",
            "Best time of day to launch",
            "Is it safe at 15 mph?",
            "Test a 40 mm NACA 0012 fin in the wind tunnel",
            "Solve the fins for 850 ft, then export the parts",
            "What can you do?"};

    private static final String HELP = """
            Type what you want run. One task or several: "find the best setup, then make the wind card, and export the parts".

            Flights      fly it at 10 mph; how high with the F42T and a 20 in chute; how does it do in late March
            Weight       how many nickels for 800 ft at 15 mph; make the windy-day card
            Choices      best setup with F20W and F42T; compare every motor; best time of day to fly
            Design       solve the fins for 850 ft; weather-driven design for 10 mph
            Checks       is it safe; is it ARC legal
            Files        export the parts to print; run the quick sweep (in the app)
            Wind tunnel  test a 40 mm NACA 0012 at 70% fan; test all 20 fins; speed test of the flat plate

            It understands winds (mph, m/s, knots), motors (F42T-4), heights (ft, m), times (37 to 40 s), chutes (18 in), nickels or grams of ballast, egg mass, a launch time (9 am), "today" for the weather now, and MOD names. Whatever you leave out comes from the rocket's file and a typical late-March day at SPAAR.

            It is a very small model that runs on this computer. It only starts tasks in this app; it can't chat.""";

    private final CfdPanel.Host host;
    private final boolean longRuns;
    private final JTextField prompt = new JTextField();
    private final JTextField orkField = new JTextField(30);
    private final JButton run = new JButton("Run");
    private final JTextArea out = new JTextArea();

    /** @param longRuns allow the Full Factorial Sweep, which browser mode leaves out */
    public AskPanel(CfdPanel.Host host, boolean longRuns) {
        super(new BorderLayout(0, 8));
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
            void save() { AppConfig.get().setField("ask.orkFile", orkField.getText()); }
            public void insertUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { save(); }
        });

        JPanel top = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 2, 4, 4);
        c.fill = GridBagConstraints.BOTH;
        c.gridy = 0;
        top.add(new JLabel("What should I run?"), c);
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
        if (text.isEmpty() || !run.isEnabled()) return;
        AskParser.Plan plan = AskParser.parse(text);
        StringBuilder b = new StringBuilder("> " + text + "\n\n");
        List<AskParser.Task> tasks = plan.tasks;
        for (int i = 0; i < tasks.size(); i++) b.append(i + 1).append(". ").append(tasks.get(i).text()).append('\n');
        for (String n : plan.notes) b.append(n).append('\n');
        if (tasks.isEmpty()) {
            out.setText(plan.help ? HELP : b + "\n" + HELP);
            out.setCaretPosition(0);
            return;
        }
        out.setText(b.append('\n').toString());
        File ork = orkField.getText().isBlank() ? null : new File(orkField.getText().trim());
        run.setEnabled(false);
        boolean[] started = {false};
        host.run("Ask: " + (text.length() > 60 ? text.substring(0, 57) + "..." : text), l -> {
            started[0] = true;
            try {
                new AskRunner(ork, longRuns, s -> {
                    host.log(s + "\n");
                    SwingUtilities.invokeLater(() -> say(s));
                }).run(tasks, l);
            } finally {
                SwingUtilities.invokeLater(() -> run.setEnabled(true));
            }
        });
        // If the job never started (too many running in the browser), let the button come back.
        javax.swing.Timer t = new javax.swing.Timer(4000, e -> {
            if (!started[0]) run.setEnabled(true);
        });
        t.setRepeats(false);
        t.start();
    }

    private void say(String s) {
        out.append(s + "\n\n");
        out.setCaretPosition(out.getDocument().getLength());
    }
}
