package com.arc.sim.fin;

import com.arc.sim.AppConfig;
import com.arc.sim.Dialogs;
import com.arc.sim.cfd.CfdPanel;
import com.arc.sim.cfd.PlotPanel;
import com.arc.sim.fin.WindTunnel.Section;
import com.arc.sim.fin.WindTunnel.Sweep;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The "Wind Tunnel" tab: {@link WindTunnel} with its own view, one fin at a time, all 20 fins, or a real balance log beside it. */
public final class WindTunnelPanel extends JPanel {

    private static final String KEY = "tunnel.";

    private final CfdPanel.Host host;
    private final JComboBox<Section> section = new JComboBox<>(Section.values());
    private final JSpinner height = new JSpinner(new SpinnerNumberModel(30.0, WindTunnel.MIN_HEIGHT, WindTunnel.MAX_HEIGHT, 5.0));
    private final JSpinner fan = new JSpinner(new SpinnerNumberModel(100, 40, 100, 5));
    private final JSpinner rig = new JSpinner(new SpinnerNumberModel(1, 1, 9999, 1));
    private final JCheckBox perfect = new JCheckBox("Perfect bench (no noise or play)");
    private final JSlider angle = new JSlider(-150, 150, 0);
    private final JLabel angleLabel = new JLabel("0.0 deg", JLabel.RIGHT);
    private final JTextField logFile = new JTextField(10);
    private final TunnelView view = new TunnelView();
    private final PlotPanel cn = new PlotPanel().title("Normal force").labels("Fin angle (deg)", "CN").emptyText("Press Run Sweep.");
    private final PlotPanel cp = new PlotPanel().title("Centre of pressure").labels("Fin angle (deg)", "mm behind the hinge").yRange(0.0, 20.0).emptyText("Press Run Sweep.");
    private final PlotPanel byHeight = new PlotPanel().title("Control authority by height (dashes: predicted)").labels("Fin height (mm)", "CN per rad").xRange(18.0, 52.0).emptyText("Press Test All 20 Fins.");
    private final PlotPanel bySpeed = new PlotPanel().title("Control authority by speed").labels("Reynolds number", "CN per rad").emptyText("Press Speed Test.");
    private final JTabbedPane results = new JTabbedPane();
    private final JTextArea text = new JTextArea();
    private final List<Sweep> shown = new ArrayList<>();
    private WindTunnel.Campaign campaign;
    private Sweep playing;
    private int at;
    private final Timer play = new Timer(110, e -> step());

    public WindTunnelPanel(CfdPanel.Host host) {
        super(new BorderLayout());
        this.host = host;
        AppConfig cfg = AppConfig.get();
        section.setSelectedItem(Section.DOUBLE_WEDGE);
        for (Section s : Section.values()) if (s.name().equals(cfg.getField(KEY + "section", ""))) section.setSelectedItem(s);
        bind("height", height);
        bind("fan", fan);
        bind("rig", rig);
        section.addActionListener(e -> {
            cfg.setField(KEY + "section", ((Section) section.getSelectedItem()).name());
            byHand();
        });
        height.addChangeListener(e -> byHand());
        fan.addChangeListener(e -> byHand());
        angle.addChangeListener(e -> byHand());

        text.setEditable(false);
        text.setLineWrap(false);
        text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        text.setText("The WYVERN bench tunnel, simulated: 100 x 100 mm test section, one 60 mm root fin on\n"
                + "the floor, servo cradle on two load cells. Everything it reads is simulated with the\n"
                + "bench's own faults (backlash, cell creep and hysteresis, turbulence), so one sweep\n"
                + "lands a percent or two off the prediction, as a real one would.\n\n"
                + "Drag the angle slider to turn the fin by hand, or run a sweep. To compare with the\n"
                + "real tunnel, load the CSV the balance sent over USB.");
        JPanel one = new JPanel(new GridLayout(1, 2, 6, 6)), all = new JPanel(new GridLayout(1, 2, 6, 6));
        one.add(cn);
        one.add(cp);
        all.add(byHeight);
        all.add(bySpeed);
        results.addTab("Sweep", one);
        results.addTab("All Fins and Speeds", all);
        results.addTab("Results", new JScrollPane(text));
        results.setSelectedIndex(2);
        JSplitPane right = new JSplitPane(JSplitPane.VERTICAL_SPLIT, view, results);
        right.setResizeWeight(0.5);
        right.setDividerLocation(320);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(controls()), right);
        split.setDividerLocation(335);
        add(split, BorderLayout.CENTER);
        byHand();
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) view.run(true);
        });
    }

    private JComponent controls() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(new EmptyBorder(8, 8, 8, 8));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 2, 2, 2);
        c.fill = GridBagConstraints.HORIZONTAL;
        int[] row = {0};
        header(p, c, row, "Fin");
        line(p, c, row, "Section", section);
        height.setToolTipText("The study's fins are 20 to 40 mm on a 60 mm root");
        line(p, c, row, "Height (mm)", height);
        header(p, c, row, "Tunnel");
        fan.setToolTipText("100% is about 11.8 m/s");
        line(p, c, row, "Fan (%)", fan);
        rig.setToolTipText("Each number is another build of the bench, with its own backlash, cells and prints");
        line(p, c, row, "Bench number", rig);
        full(p, c, row, perfect);
        full(p, c, row, angle);
        line(p, c, row, "By hand", angleLabel);
        header(p, c, row, "Run");
        JButton sweep = new JButton("Run Sweep"), speeds = new JButton("Speed Test"), all = new JButton("Test All 20 Fins");
        sweep.setFont(sweep.getFont().deriveFont(Font.BOLD));
        sweep.setToolTipText("-15 to +15 degrees and back in half-degree steps");
        speeds.setToolTipText("The same fin at 55, 70, 85 and 100% fan");
        all.setToolTipText("4 sections, 5 heights, 2 prints of each, swept both ways");
        full(p, c, row, sweep);
        full(p, c, row, speeds);
        full(p, c, row, all);
        header(p, c, row, "Real data");
        JButton browse = new JButton("Browse..."), load = new JButton("Add Log");
        JPanel f = new JPanel(new BorderLayout(4, 0));
        f.add(logFile, BorderLayout.CENTER);
        f.add(browse, BorderLayout.EAST);
        logFile.setToolTipText("CSV from the balance (wt_balance_daq): the lines that start with R");
        line(p, c, row, "Balance log", f);
        full(p, c, row, load);
        JButton save = new JButton("Save CSV..."), clear = new JButton("Clear");
        JPanel b = new JPanel(new GridLayout(1, 2, 4, 0));
        b.add(save);
        b.add(clear);
        c.insets = new Insets(12, 2, 2, 2);
        full(p, c, row, b);
        c.gridy = row[0]++;
        c.weighty = 1;
        p.add(new JLabel(" "), c);

        sweep.addActionListener(e -> startSweep(sweep));
        speeds.addActionListener(e -> startSpeeds(speeds));
        all.addActionListener(e -> startCampaign(all));
        browse.addActionListener(e -> Dialogs.chooseInto(this, logFile, AppConfig.appDir(), false, "csv", "Balance logs (*.csv)"));
        load.addActionListener(e -> addLog());
        save.addActionListener(e -> save());
        clear.addActionListener(e -> {
            shown.clear();
            campaign = null;
            byHeight.clear();
            bySpeed.clear();
            replot();
            text.setText("");
            stop();
            byHand();
        });
        return p;
    }

    private static void header(JPanel p, GridBagConstraints c, int[] row, String t) {
        JLabel l = new JLabel(t);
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

    private static double num(JSpinner s) {
        return ((Number) s.getValue()).doubleValue();
    }

    private Section picked() {
        return (Section) section.getSelectedItem();
    }

    /** The fin turned with the slider, in still-perfect readings. */
    private void byHand() {
        stop();
        double deg = angle.getValue() / 10.0, v = WindTunnel.speed(num(fan)), q = 0.5 * 1.204 * v * v;
        angleLabel.setText(String.format(Locale.ROOT, "%.1f deg", deg));
        WindTunnel.Fin f = WindTunnel.fin(picked(), num(height));
        double[] c = WindTunnel.cn(f, deg, 1.204 * v * 0.040 / 1.81e-5, 1);
        double mN = c[0] * q * f.areaM2() * 1000 * WindTunnel.floorFactor(f.heightMm(), v);
        double x = Math.abs(deg) < 0.05 ? Double.NaN : c[1], g = mN / 9.80665, d = Double.isNaN(x) ? 0 : x / WindTunnel.CELL_PITCH_MM;
        view.fin(picked(), num(height));
        view.state(picked().label + ", " + Math.round(num(height)) + " mm, by hand", deg, v, q, q / (998.0 * 9.80665 * 0.1) * 1000, mN, x, g * (0.5 - d), g * (0.5 + d));
        view.run(isShowing());
    }

    // ------------------------------------------------------------------------------------------------ runs

    private void startSweep(JButton b) {
        Section s = picked();
        double h = num(height), f = num(fan);
        long seed = ((Number) rig.getValue()).longValue();
        boolean ideal = perfect.isSelected();
        start(b, "Wind tunnel: " + s.label + ", " + Math.round(h) + " mm", l -> {
            WindTunnel.Rig r = new WindTunnel.Rig(seed, ideal);
            List<Sweep> out = new ArrayList<>();
            for (boolean up : new boolean[]{true, false}) {
                Sweep x = WindTunnel.sweep(r, s, h, 1, f, up, l);
                if (x == null) return;
                out.add(x);
            }
            host.findings().add(() -> com.arc.sim.Interpret.tunnel(out));
            SwingUtilities.invokeLater(() -> show(out));
        });
    }

    private void startSpeeds(JButton b) {
        Section s = picked();
        double h = num(height);
        long seed = ((Number) rig.getValue()).longValue();
        boolean ideal = perfect.isSelected();
        start(b, "Wind tunnel speeds: " + s.label + ", " + Math.round(h) + " mm", l -> {
            WindTunnel.Rig r = new WindTunnel.Rig(seed, ideal);
            List<Sweep> out = new ArrayList<>();
            for (int fanPct : WindTunnel.FANS) {
                Sweep x = WindTunnel.sweep(r, s, h, 1, fanPct, true, l);
                if (x == null) return;
                out.add(x);
            }
            host.findings().add(() -> com.arc.sim.Interpret.tunnel(out));
            SwingUtilities.invokeLater(() -> showSpeeds(out));
        });
    }

    private void startCampaign(JButton b) {
        long seed = ((Number) rig.getValue()).longValue();
        start(b, "Wind tunnel: all 20 fins", l -> {
            WindTunnel.Campaign c = WindTunnel.campaign(seed, l);
            if (c == null) return;
            host.findings().add(() -> com.arc.sim.Interpret.campaign(c));
            SwingUtilities.invokeLater(() -> show(c));
        });
    }

    private void start(JButton b, String name, CfdPanel.Task task) {
        b.setEnabled(false);
        boolean[] started = {false};
        host.run(name, l -> {
            started[0] = true;
            try {
                task.run(l);
            } finally {
                SwingUtilities.invokeLater(() -> b.setEnabled(true));
            }
        });
        // A run the page isn't allowed to start never gets to the finally above.
        new Timer(5000, e -> {
            ((Timer) e.getSource()).stop();
            if (!started[0]) b.setEnabled(true);
        }).start();
    }

    private void addLog() {
        try {
            Sweep s = WindTunnel.readLog(new File(logFile.getText().trim()));
            keep(s);
            host.findings().add(() -> com.arc.sim.Interpret.tunnel(List.of(s)));
            replot();
            results.setSelectedIndex(0);
            say(s.text() + (s.section == null ? " Its fin isn't named in the file (like DW-H25-P2), so there is no prediction to compare with." : ""));
            if (s.section != null) play(s);
        } catch (Exception ex) {
            error(ex instanceof java.nio.file.NoSuchFileException || logFile.getText().isBlank() ? "Pick the balance's CSV first." : ex.getMessage());
        }
    }

    // ------------------------------------------------------------------------------------------------ results

    void show(List<Sweep> two) {
        for (Sweep s : two) keep(s);
        replot();
        results.setSelectedIndex(0);
        StringBuilder b = new StringBuilder();
        for (Sweep s : two) b.append(s.text()).append('\n');
        say(b.toString());
        play(two.get(0));
    }

    private void keep(Sweep s) {
        shown.add(s);
        while (shown.size() > 6) shown.remove(0);
    }

    private void showSpeeds(List<Sweep> l) {
        bySpeed.clear();
        double[] x = l.stream().mapToDouble(s -> s.re).toArray();
        bySpeed.add("Tunnel", x, l.stream().mapToDouble(s -> s.cnd).toArray(), PlotPanel.Kind.SCATTER);
        bySpeed.add("Predicted", x, l.stream().mapToDouble(s -> s.cndModel).toArray(), PlotPanel.Kind.LINE).dashed = true;
        double mid = l.stream().mapToDouble(s -> s.cndModel).average().orElse(1);
        bySpeed.yRange(0.85 * mid, 1.15 * mid);
        bySpeed.title("Control authority by speed: " + l.get(0).section.label + ", " + Math.round(l.get(0).heightMm) + " mm");
        bySpeed.repaint();
        results.setSelectedIndex(1);
        StringBuilder b = new StringBuilder();
        for (Sweep s : l) b.append(String.format(Locale.ROOT, "%.0f%% fan: ", s.fanPct)).append(s.text()).append('\n');
        double first = l.get(0).cnd, last = l.get(l.size() - 1).cnd;
        b.append(String.format(Locale.ROOT, "From the slowest to the fastest, the control authority changes by %+.1f%%.%n", 100 * (last / first - 1)));
        say(b.toString());
        play(l.get(l.size() - 1));
    }

    void show(WindTunnel.Campaign c) {
        campaign = c;
        byHeight.clear();
        for (Section s : Section.values()) {
            List<WindTunnel.Row> r = c.rows.stream().filter(q -> q.section == s).sorted((a, b) -> Double.compare(a.heightMm, b.heightMm)).toList();
            double[] x = r.stream().mapToDouble(q -> q.heightMm).toArray();
            PlotPanel.Series m = byHeight.add(s.label, x, r.stream().mapToDouble(q -> q.cnd).toArray(), PlotPanel.Kind.SCATTER);
            PlotPanel.Series p = byHeight.add(null, x, r.stream().mapToDouble(q -> q.model).toArray(), PlotPanel.Kind.LINE);
            p.colour = m.colour = PlotPanel.PALETTE[s.ordinal()];
            p.dashed = true;
        }
        byHeight.repaint();
        results.setSelectedIndex(1);
        say(c.text());
    }

    private void replot() {
        cn.clear();
        cp.clear();
        int i = 0;
        for (Sweep s : shown) {
            double[] x = s.points.stream().mapToDouble(p -> p.meas).toArray();
            String name = (s.section == null ? s.label : s.id() + (s.fromLog ? " log" : "")) + (s.up ? " up" : " down");
            java.awt.Color c = PlotPanel.PALETTE[i++ % PlotPanel.PALETTE.length];
            cn.add(name, x, s.points.stream().mapToDouble(p -> p.cn).toArray(), PlotPanel.Kind.SCATTER).colour = c;
            cp.add(name, x, s.points.stream().mapToDouble(p -> Math.abs(p.cmd) < 2 ? Double.NaN : p.xCpMm).toArray(), PlotPanel.Kind.SCATTER).colour = c;
            boolean again = false;
            for (Sweep o : shown.subList(i, shown.size())) again |= o.section == s.section && o.heightMm == s.heightMm;
            if (s.section != null && !again) {
                PlotPanel.Series m = cn.add(s.id() + " predicted", x, s.points.stream().mapToDouble(p -> p.model).toArray(), PlotPanel.Kind.LINE);
                m.colour = com.arc.sim.Theme.CANVAS_TEXT;
                m.width = 1.2f;
                m.dashed = true;
            }
        }
        cn.repaint();
        cp.repaint();
    }

    private void say(String t) {
        text.setText(t);
        text.setCaretPosition(0);
        host.log(t + "\n");
    }

    // ------------------------------------------------------------------------------------------------ playback

    private void play(Sweep s) {
        stop();
        if (s.section == null) return;
        playing = s;
        at = 0;
        view.fin(s.section, s.heightMm);
        view.run(true);
        play.start();
    }

    private void stop() {
        play.stop();
        playing = null;
    }

    private void step() {
        if (playing == null || at >= playing.points.size()) {
            play.stop();
            // In the window the air keeps moving; in a browser every new picture costs data, so it stops with the sweep.
            view.run(isShowing());
            return;
        }
        WindTunnel.Point p = playing.points.get(playing.up ? at : playing.points.size() - 1 - at);
        at++;
        view.state(playing.label, p.meas, playing.v, playing.q, Double.isNaN(playing.manoMm) ? playing.q / (998.0 * 9.80665 * 0.1) * 1000 : playing.manoMm, p.nMn, p.xCpMm, p.foreG, p.aftG);
    }

    // ------------------------------------------------------------------------------------------------ files

    private void save() {
        if (shown.isEmpty() && campaign == null) {
            error("Run something first.");
            return;
        }
        boolean one = results.getSelectedIndex() != 1 || campaign == null;
        if (one && shown.isEmpty()) one = false;
        Sweep s = one ? shown.get(shown.size() - 1) : null;
        String name = one ? "SIM_" + s.id().replaceAll("[^A-Za-z0-9._-]", "_") + "-P" + s.print + (s.up ? "_s" : "_r") + ".csv" : "SIM_all_fins.csv";
        if (one && s.fromLog) name = "copy_of_" + s.label.replaceAll("[^A-Za-z0-9._-]", "_");
        File dir = new File(new File(AppConfig.appDir(), "OpenRocket"), "Wind Tunnel");
        dir.mkdirs();
        File out = Dialogs.chooseSave(this, new File(dir, name));
        if (out == null) return;
        try {
            Files.writeString(out.toPath(), one ? WindTunnel.csv(s) : WindTunnel.csv(campaign), StandardCharsets.UTF_8);
            host.log("Wrote " + out.getPath() + "\n");
            if (Dialogs.sink(this) != null) Dialogs.open(this, out);
        } catch (Exception ex) {
            error("Could not write the file: " + ex.getMessage());
        }
    }

    private static void bind(String key, JSpinner s) {
        String saved = AppConfig.get().getField(KEY + key, null);
        if (saved != null) {
            try {
                Object now = s.getValue();
                double v = Double.parseDouble(saved);
                Comparable<?> lo = ((SpinnerNumberModel) s.getModel()).getMinimum(), hi = ((SpinnerNumberModel) s.getModel()).getMaximum();
                if (v >= ((Number) lo).doubleValue() && v <= ((Number) hi).doubleValue()) s.setValue(now instanceof Integer ? (Object) (int) v : (Object) v);
            } catch (RuntimeException ignored) {
                // keep the default
            }
        }
        s.addChangeListener(e -> AppConfig.get().setField(KEY + key, String.valueOf(s.getValue())));
    }

    private void error(String msg) {
        Dialogs.message(this, msg, "Wind Tunnel", JOptionPane.WARNING_MESSAGE);
    }
}
