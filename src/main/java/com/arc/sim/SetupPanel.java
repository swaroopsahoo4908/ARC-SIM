package com.arc.sim;

import com.arc.sim.cfd.CfdPanel;
import com.arc.sim.cfd.PlotPanel;
import com.arc.sim.lib.DefaultRocket;
import com.arc.sim.lib.Designs;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The "Setup Finder" tab: {@link SetupSearch}'s two questions, which motor, chute and nose weight, and what time to fly. */
public final class SetupPanel extends JPanel {

    private static final String KEY = "setup.";

    private final CfdPanel.Host host;
    private final JTextField orkField = new JTextField(14);
    private final JTextField motors = new JTextField("F15, F20W, F42T", 14);
    private final JTextField chutes = new JTextField("15, 18, 20, 24", 14);
    private final JTextField egg = new JTextField("", 6);
    private final JComboBox<String> time = new JComboBox<>();
    private final JSpinner targetFt = new JSpinner(new SpinnerNumberModel(800.0, 100.0, 2000.0, 5.0));
    private final JSpinner tMin = new JSpinner(new SpinnerNumberModel(37.0, 1.0, 200.0, 0.5));
    private final JSpinner tMax = new JSpinner(new SpinnerNumberModel(40.0, 1.0, 200.0, 0.5));
    private final JSpinner perHour = new JSpinner(new SpinnerNumberModel(100, 12, 208, 4));
    private final JButton find = new JButton("Find Best Setup");
    private final JButton hours = new JButton("Best Hour to Fly");
    private final JTextArea summary = new JTextArea();
    private final PlotPanel byWeight = new PlotPanel().title("ARC score against nose weight (each motor's best chute)").labels("Nose weight (g)", "Mean ARC score").yRange(0.0, null)
            .emptyText("Press Find Best Setup.");
    private final PlotPanel inWindow = new PlotPanel().title("Days inside the time window").labels("", "% of days").yRange(0.0, 100.0).emptyText("Press Find Best Setup.");
    private final PlotPanel byHour = new PlotPanel().title("ARC score by launch time").labels("Hour (EDT, 24 h)", "Mean ARC score").yRange(0.0, null).emptyText("Press Best Hour to Fly.");
    private final PlotPanel windByHour = new PlotPanel().title("Median wind by launch time").labels("Hour (EDT, 24 h)", "Wind (mph)").yRange(0.0, null).emptyText("Press Best Hour to Fly.");

    public SetupPanel(CfdPanel.Host host) {
        super(new BorderLayout());
        this.host = host;
        for (int h = LateMarch.FIRST_HOUR; h <= LateMarch.LAST_HOUR; h++) time.addItem(LateMarch.clock(h));
        time.setSelectedItem(LateMarch.clock(LateMarch.HOUR));
        bind("orkFile", orkField);
        bind("motors", motors);
        bind("chutes", chutes);
        bind("egg", egg);
        String saved = AppConfig.get().getField(KEY + "time", null);
        if (saved != null) time.setSelectedItem(saved);
        time.addActionListener(e -> AppConfig.get().setField(KEY + "time", String.valueOf(time.getSelectedItem())));
        if (orkField.getText().isBlank()) useDefault();

        JPanel plots = new JPanel(new GridLayout(2, 2, 6, 6));
        plots.add(byWeight);
        plots.add(inWindow);
        plots.add(byHour);
        plots.add(windByHour);
        summary.setEditable(false);
        summary.setLineWrap(true);
        summary.setWrapStyleWord(true);
        summary.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        summary.setText("Find Best Setup tries every motor and chute you list, finds the nose weight that suits each, and flies the best over every "
                + "late-March day on file at that launch time. The rocket itself stays as it is, fins included.\n\n"
                + "Best Hour to Fly takes the rocket as it is and flies it at each hour from 7 am to 6 pm.");
        JPanel right = new JPanel(new BorderLayout(0, 6));
        right.add(plots, BorderLayout.CENTER);
        JScrollPane sp = new JScrollPane(summary);
        sp.setPreferredSize(new Dimension(400, 230));
        right.add(sp, BorderLayout.SOUTH);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(controls()), right);
        split.setDividerLocation(340);
        add(split, BorderLayout.CENTER);
        find.addActionListener(e -> startFind());
        hours.addActionListener(e -> startHours());
    }

    private void useDefault() {
        try {
            orkField.setText(Designs.extract(DefaultRocket.design()).getPath());
        } catch (Exception ex) {
            error("Could not write the default rocket: " + ex.getMessage());
        }
    }

    private JComponent controls() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(new EmptyBorder(8, 8, 8, 8));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 2, 2, 2);
        c.fill = GridBagConstraints.HORIZONTAL;
        int[] row = {0};
        JButton browse = new JButton("Browse...");
        browse.addActionListener(e -> Dialogs.chooseInto(this, orkField,
                orkField.getText().isBlank() ? AppConfig.appDir() : new File(orkField.getText()).getParentFile(), false, "ork", "OpenRocket files (*.ork)"));
        JButton template = new JButton(DefaultRocket.ID);
        template.setToolTipText("Use the default rocket");
        template.addActionListener(e -> useDefault());
        JPanel file = new JPanel(new BorderLayout(4, 0));
        file.add(orkField, BorderLayout.CENTER);
        JPanel fb = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        fb.add(browse);
        fb.add(template);
        file.add(fb, BorderLayout.SOUTH);
        header(p, c, row, "Rocket");
        line(p, c, row, "File", file);
        egg.setToolTipText("Mass of each egg with its padding. Blank keeps the file's.");
        line(p, c, row, "Each egg (g)", egg);
        header(p, c, row, "What you can fly");
        motors.setToolTipText("Motor names with commas between, like F20W, F42T. Add the maker if two share a name: Estes F15.");
        line(p, c, row, "Motors", motors);
        chutes.setToolTipText("Parachute diameters in inches, with commas between");
        line(p, c, row, "Chutes (in)", chutes);
        header(p, c, row, "Target");
        line(p, c, row, "Height (ft)", targetFt);
        line(p, c, row, "Time from (s)", tMin);
        line(p, c, row, "Time to (s)", tMax);
        header(p, c, row, "Late March at SPAAR");
        line(p, c, row, "Launch time", time);
        button(p, c, row, find);
        header(p, c, row, "All launch times");
        perHour.setToolTipText("Fewer days run faster; the full set is about 190 to 208 an hour.");
        line(p, c, row, "Days per hour", perHour);
        button(p, c, row, hours);
        c.gridy = row[0]++;
        c.weighty = 1;
        p.add(new JLabel(" "), c);
        return p;
    }

    private static void button(JPanel p, GridBagConstraints c, int[] row, JButton b) {
        c.insets = new Insets(8, 2, 2, 2);
        full(p, c, row, b);
        c.insets = new Insets(2, 2, 2, 2);
    }

    private static void header(JPanel p, GridBagConstraints c, int[] row, String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD));
        l.setBorder(BorderFactory.createEmptyBorder(8, 0, 2, 0));
        full(p, c, row, l);
    }

    private static void full(JPanel p, GridBagConstraints c, int[] row, JComponent comp) {
        c.gridx = 0;
        c.gridy = row[0]++;
        c.gridwidth = 2;
        c.weightx = 1;
        p.add(comp, c);
        c.gridwidth = 1;
    }

    private static void line(JPanel p, GridBagConstraints c, int[] row, String label, JComponent comp) {
        c.gridx = 0;
        c.gridy = row[0];
        c.weightx = 0;
        p.add(new JLabel(label), c);
        c.gridx = 1;
        c.weightx = 1;
        p.add(comp, c);
        row[0]++;
    }

    private File rocket() {
        File ork = new File(orkField.getText().trim());
        if (ork.isFile()) return ork;
        error("Pick an .ork file first (or press " + DefaultRocket.ID + ").");
        return null;
    }

    private ArcScore.Targets targets() {
        double a = num(tMin), b = num(tMax);
        return new ArcScore.Targets(num(targetFt), Math.min(a, b), Math.max(a, b));
    }

    /** NaN when blank; null (and a message) when it isn't a sensible egg. */
    private Double eggG() {
        String t = egg.getText().trim();
        if (t.isEmpty()) return Double.NaN;
        try {
            double g = Double.parseDouble(t);
            if (g >= 30 && g <= 150) return g;
        } catch (NumberFormatException ignored) {
            // told below
        }
        error("An egg with its padding is somewhere between 30 and 150 g.");
        return null;
    }

    private void startFind() {
        File ork = rocket();
        Double eggs = ork == null ? null : eggG();
        if (eggs == null) return;
        SetupSearch.Options o = new SetupSearch.Options();
        for (String m : motors.getText().split(",")) if (!m.isBlank()) o.motors.add(m.trim());
        List<Double> sizes = new ArrayList<>();
        try {
            for (String s : chutes.getText().split(",")) if (!s.isBlank()) sizes.add(Double.parseDouble(s.trim()));
        } catch (NumberFormatException e) {
            error("Write the chute sizes in inches with commas between, like 15, 18, 20.");
            return;
        }
        if (o.motors.isEmpty() || sizes.isEmpty() || sizes.stream().anyMatch(x -> x < 4 || x > 60)) {
            error("Give at least one motor and one chute between 4 and 60 inches.");
            return;
        }
        o.chutesIn = sizes.stream().distinct().mapToDouble(Double::doubleValue).toArray();
        o.eggG = eggs;
        o.targets = targets();
        o.hour = LateMarch.FIRST_HOUR + time.getSelectedIndex();
        File out = OutputNaming.namedSubfolder(ork, OutputNaming.OPENROCKET_SOLVES_FOLDER);
        find.setEnabled(false);
        host.run("Setup Finder: " + ork.getName(), listener -> {
            try {
                SetupSearch.Result r = SetupSearch.run(ork, o, out, listener);
                if (r == null) return;
                host.log(r.text() + "\n");
                host.findings().add(() -> Interpret.setup(ork, r));
                SwingUtilities.invokeLater(() -> show(r));
            } finally {
                SwingUtilities.invokeLater(() -> find.setEnabled(true));
            }
        });
    }

    private void startHours() {
        File ork = rocket();
        Double eggs = ork == null ? null : eggG();
        if (eggs == null) return;
        ArcScore.Targets t = targets();
        int days = ((Number) perHour.getValue()).intValue();
        hours.setEnabled(false);
        host.run("Best hour: " + ork.getName(), listener -> {
            try {
                SimRunner r = new SimRunner(ork);
                if (!Double.isNaN(eggs)) LaunchDay.setEggMass(r.getDocument().getRocket(), eggs / 1000);
                List<SetupSearch.Hour> h = SetupSearch.hours(r, t, days, listener);
                if (h == null) return;
                String text = SetupSearch.text(h, ork.getName() + " on the " + r.motorLabel(),
                        1000 * RocketComponents.noseBallast(r.getDocument().getRocket()).getComponentMass());
                host.log(text + "\n");
                host.findings().add(() -> Interpret.hours(ork.getName(), h));
                SwingUtilities.invokeLater(() -> show(h, text));
            } finally {
                SwingUtilities.invokeLater(() -> hours.setEnabled(true));
            }
        });
    }

    private void show(SetupSearch.Result r) {
        byWeight.clear();
        inWindow.clear();
        String[] names = new String[r.best.size()];
        double[] x = new double[names.length], y = new double[names.length];
        for (int i = 0; i < names.length; i++) {
            SetupSearch.Setup s = r.best.get(i);
            names[i] = String.format(Locale.ROOT, "%s-%.0f", s.motor, s.delayS);
            byWeight.add(String.format(Locale.ROOT, "%s, %.0f in", names[i], s.chuteIn), s.curveG, s.curveScore, PlotPanel.Kind.LINE);
            x[i] = i;
            y[i] = Math.round(100 * s.check.inWindow);
        }
        inWindow.bars(names);
        inWindow.add("Days inside", x, y, PlotPanel.Kind.BAR);
        text(r.text());
        byWeight.repaint();
        inWindow.repaint();
    }

    private void show(List<SetupSearch.Hour> h, String text) {
        byHour.clear();
        windByHour.clear();
        double[] x = h.stream().mapToDouble(q -> q.hour).toArray();
        byHour.add("As it is", x, h.stream().mapToDouble(q -> q.score).toArray(), PlotPanel.Kind.LINE);
        byHour.add("Nose weight set for the hour", x, h.stream().mapToDouble(q -> q.bestScore).toArray(), PlotPanel.Kind.LINE);
        windByHour.add("At the pad", x, h.stream().mapToDouble(q -> q.windMs / 0.44704).toArray(), PlotPanel.Kind.LINE);
        windByHour.add("At 800 ft (forecast model)", x, h.stream().mapToDouble(q -> q.windAt240Ms / 0.44704).toArray(), PlotPanel.Kind.LINE);
        text(text);
        byHour.repaint();
        windByHour.repaint();
    }

    private void text(String t) {
        summary.setText(t);
        summary.setCaretPosition(0);
    }

    private void bind(String k, JTextField f) {
        String saved = AppConfig.get().getField(KEY + k, null);
        if (saved != null) f.setText(saved);
        f.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            void save() { AppConfig.get().setField(KEY + k, f.getText()); }
            public void insertUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { save(); }
        });
    }

    private static double num(JSpinner s) {
        return ((Number) s.getValue()).doubleValue();
    }

    private void error(String msg) {
        Dialogs.message(this, msg, "Setup Finder", JOptionPane.WARNING_MESSAGE);
    }
}
