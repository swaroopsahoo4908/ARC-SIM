package com.arc.sim.cfd;

import com.arc.sim.AppConfig;
import com.arc.sim.Theme;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * "Active Control Fin" sub-tab of the CFD tab: the simulation side of the WYVERN fin study. One fin section rotating
 * about its hinge in laminar or turbulent flow, solved with {@link AerofoilSolver}; static polars and commanded
 * motions (sine, servo step, doublet) with panel-method and Theodorsen references.
 */
public final class ActiveFinPanel extends JPanel {

    private final CfdPanel.Host host;

    private static final String[] SECTIONS = {"2.4 mm flat plate", "6% double wedge", "NACA 0006", "NACA 0012"};

    // Inputs
    private final JComboBox<String> section = new JComboBox<>(SECTIONS);
    private final JCheckBox allSections = new JCheckBox("All four sections (one job each, run together)");
    private final JSpinner chord = spinner(40, 5, 500, 1);
    private final JSpinner hinge = spinner(45, 5, 95, 1);
    private final JSpinner velocity = spinner(11, 1, 60, 0.5);
    private final JSpinner temperature = spinner(20, -20, 45, 1);
    private final JComboBox<String> flow = new JComboBox<>(new String[]{"Laminar (no turbulence model)",
            "Turbulent (Spalart-Allmaras)"});
    private final JComboBox<String> density = new JComboBox<>(new String[]{"Coarse (160 × 72)", "Medium (240 × 100)",
            "Fine (360 × 140)"});
    private final JLabel reLabel = new JLabel(" ");
    private final JSpinner sweepMax = spinner(15, 1, 30, 0.5);
    private final JSpinner sweepStep = spinner(2.5, 0.25, 10, 0.25);
    private final JSpinner settle = spinner(30, 5, 200, 5);
    private final JComboBox<String> motion = new JComboBox<>(new String[]{"Sine oscillation", "Servo step", "Doublet"});
    private final JSpinner mean = spinner(0, -15, 15, 0.5);
    private final JSpinner amplitude = spinner(5, 0.25, 20, 0.25);
    private final JSpinner frequency = spinner(10, 0.1, 200, 0.5);
    private final JSpinner cycles = new JSpinner(new SpinnerNumberModel(3, 1, 20, 1));
    private final JSpinner slew = spinner(600, 10, 5000, 10);
    private final JSpinner hold = spinner(50, 1, 2000, 5);
    private final JLabel kLabel = new JLabel(" ");
    private final JSpinner height = spinner(40, 5, 200, 1);
    private final JSpinner rootChord = spinner(60, 5, 500, 1);

    // Views
    private final FinFieldView fieldView = new FinFieldView();
    private final JComboBox<String> fieldQuantity = new JComboBox<>(new String[]{"Velocity magnitude |U| / U∞",
            "Pressure coefficient Cp", "Vorticity ω c / U∞"});
    private final JSlider frameSlider = new JSlider(0, 0, 0);
    private final JButton play = new JButton("Play");
    private final JLabel frameLabel = new JLabel(" ");
    private final Timer playTimer;
    private final PlotPanel cnPlot = new PlotPanel().title("Normal force vs deflection").labels("Deflection δ (deg)", "CN")
            .emptyText("Run a static sweep.");
    private final PlotPanel chPlot = new PlotPanel().title("Hinge moment vs deflection (nose-up positive)")
            .labels("Deflection δ (deg)", "Ch").emptyText("Run a static sweep.");
    private final PlotPanel cdPlot = new PlotPanel().title("Drag vs deflection").labels("Deflection δ (deg)", "CD")
            .emptyText("Run a static sweep.");
    private final PlotPanel timePlot = new PlotPanel().title("Active response").labels("Time (ms)", "CN  /  δ (rad)")
            .emptyText("Run an active motion.");
    private final PlotPanel chTimePlot = new PlotPanel().title("Hinge moment response").labels("Time (ms)", "Ch")
            .emptyText("Run an active motion.");
    private final PlotPanel loopPlot = new PlotPanel().title("CN against δ (hysteresis loop)").labels("δ (deg)", "CN")
            .emptyText("Run an active motion.");
    private final JTextArea summary = new JTextArea();

    // Results
    private final Map<String, AerofoilStudy.StaticResult> statics = new LinkedHashMap<>();
    private AerofoilStudy.DynamicResult dynamic;
    private List<float[]> frames = new ArrayList<>();
    private OMesh2D frameMesh;

    public ActiveFinPanel(CfdPanel.Host host) {
        super(new BorderLayout());
        this.host = host;
        setBorder(new EmptyBorder(8, 8, 8, 8));
        bind("fin.chord", chord);
        bind("fin.hinge", hinge);
        bind("fin.velocity", velocity);
        bind("fin.temperature", temperature);
        bind("fin.sweepMax", sweepMax);
        bind("fin.sweepStep", sweepStep);
        bind("fin.amplitude", amplitude);
        bind("fin.frequency", frequency);
        bind("fin.slew", slew);
        bind("fin.height", height);
        density.setSelectedIndex(1);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, controls(), views());
        split.setDividerLocation(400);
        add(split, BorderLayout.CENTER);
        summary.setEditable(false);
        summary.setLineWrap(true);
        summary.setWrapStyleWord(true);
        summary.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        summary.setText("Pick a section and run a static sweep (a few minutes per section) or an active motion.\n\n"
                + "Defaults follow the WYVERN fin study: 40 mm chord (the mean chord of the 60 mm right-triangular fin), "
                + "hinge at 45% chord, 11 m/s.");
        playTimer = new Timer(80, e -> {
            if (frames.isEmpty()) return;
            int k = frameSlider.getValue() + 1;
            frameSlider.setValue(k > frameSlider.getMaximum() ? 0 : k);
        });
        play.addActionListener(e -> {
            if (playTimer.isRunning()) {
                playTimer.stop();
                play.setText("Play");
            } else {
                playTimer.start();
                play.setText("Pause");
            }
        });
        frameSlider.addChangeListener(e -> showFrame());
        fieldQuantity.addActionListener(e -> showFrame());
        javax.swing.event.ChangeListener upd = e -> updateLabels();
        chord.addChangeListener(upd);
        velocity.addChangeListener(upd);
        temperature.addChangeListener(upd);
        frequency.addChangeListener(upd);
        updateLabels();
    }

    // ------------------------------------------------------------------------------------------------ layout

    private JComponent controls() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        Form fin = new Form("Fin section");
        fin.row("Section", section);
        fin.row("", allSections);
        fin.row("Chord (mm)", chord);
        fin.row("Hinge (% chord from LE)", hinge);
        fin.hint("The fin rotates about the hinge. The flat plate is 2.4 mm thick at any chord; the others scale with it.");
        p.add(fin.panel);

        Form cond = new Form("Flow");
        cond.row("Airspeed (m/s)", velocity);
        cond.row("Air temperature (°C)", temperature);
        cond.row("Model", flow);
        cond.row("Mesh", density);
        reLabel.setFont(reLabel.getFont().deriveFont(11f));
        cond.row("", reLabel);
        cond.hint("Laminar solves the full Navier-Stokes equations with no model. Turbulent adds Spalart-Allmaras with "
                + "a fully turbulent inflow. 2D, incompressible, the mesh turns with the fin (rotating-frame terms).");
        p.add(cond.panel);

        Form st = new Form("Static sweep");
        st.row("Largest deflection (deg)", sweepMax);
        st.row("Step (deg)", sweepStep);
        st.row("Settle time per angle (c/V)", settle);
        st.hint("Holds each angle until the forces settle and averages them. The sections are symmetric, so 0 to the "
                + "largest angle is solved and mirrored. CNδ is fitted over ±10°.");
        JButton runStatic = primary(new JButton("Run Static Sweep"));
        runStatic.addActionListener(e -> runStatic());
        st.row("", runStatic);
        p.add(st.panel);

        Form dyn = new Form("Active motion");
        dyn.row("Motion", motion);
        dyn.row("Mean deflection (deg)", mean);
        dyn.row("Amplitude (deg)", amplitude);
        dyn.row("Sine frequency (Hz)", frequency);
        kLabel.setFont(kLabel.getFont().deriveFont(11f));
        dyn.row("", kLabel);
        dyn.row("Sine cycles", cycles);
        dyn.row("Servo slew rate (deg/s)", slew);
        dyn.row("Step / doublet hold (ms)", hold);
        dyn.hint("Time-accurate: the fin turns about the hinge every time step. Sine runs report the CN amplitude and phase "
                + "against Theodorsen; steps and doublets report the rise time and overshoot. A micro servo slews at "
                + "roughly 500 to 750 deg/s.");
        JButton runDyn = primary(new JButton("Run Active Motion"));
        runDyn.addActionListener(e -> runDynamic());
        dyn.row("", runDyn);
        p.add(dyn.panel);

        Form f3 = new Form("3D fin estimate");
        f3.row("Fin height H (mm)", height);
        f3.row("Root chord (mm)", rootChord);
        f3.hint("Right-triangular fin on a wall: the 2D slope goes through the Helmbold/DATCOM lifting-surface formula "
                + "with the panel-pair aspect ratio and the mid-chord sweep. A rough estimate, not a 3D solve.");
        p.add(f3.panel);

        Form ex = new Form("Export");
        JButton cs = new JButton("Static Polar CSV");
        cs.addActionListener(e -> exportStatic());
        JButton cd = new JButton("Active Motion CSV");
        cd.addActionListener(e -> exportDynamic());
        JPanel row = new JPanel(new GridLayout(1, 2, 4, 0));
        row.add(cs);
        row.add(cd);
        ex.row("", row);
        JButton clear = new JButton("Clear Polars");
        clear.addActionListener(e -> {
            statics.clear();
            refreshStatic();
        });
        ex.row("", clear);
        p.add(ex.panel);

        JScrollPane sp = new JScrollPane(p);
        sp.setBorder(null);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        sp.setMinimumSize(new Dimension(340, 100));
        return sp;
    }

    private JComponent views() {
        JTabbedPane t = new JTabbedPane();
        JPanel field = new JPanel(new BorderLayout(4, 4));
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        top.add(new JLabel("Show"));
        top.add(fieldQuantity);
        JCheckBox grid = new JCheckBox("Mesh lines");
        grid.addActionListener(e -> {
            fieldView.showGrid = grid.isSelected();
            fieldView.repaint();
        });
        top.add(grid);
        JButton reset = new JButton("Reset View");
        reset.addActionListener(e -> fieldView.resetView());
        top.add(reset);
        field.add(top, BorderLayout.NORTH);
        field.add(fieldView, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout(6, 0));
        bottom.add(play, BorderLayout.WEST);
        bottom.add(frameSlider, BorderLayout.CENTER);
        frameLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        bottom.add(frameLabel, BorderLayout.SOUTH);
        field.add(bottom, BorderLayout.SOUTH);
        t.addTab("Flow Field", field);

        JPanel pol = new JPanel(new GridLayout(3, 1, 4, 4));
        pol.add(cnPlot);
        pol.add(chPlot);
        pol.add(cdPlot);
        t.addTab("Static Polar", pol);

        JPanel act = new JPanel(new GridLayout(3, 1, 4, 4));
        act.add(timePlot);
        act.add(chTimePlot);
        act.add(loopPlot);
        t.addTab("Active Response", act);

        JScrollPane s = new JScrollPane(summary);
        t.addTab("Summary", s);
        return t;
    }

    private void updateLabels() {
        try {
            AerofoilStudy.Config c = config(section.getSelectedIndex());
            reLabel.setText(String.format(Locale.ROOT, "Re = %.0f on the chord, q = %.1f Pa, c/V = %.2f ms",
                    c.reynolds(), 0.5 * c.rho * c.velocity * c.velocity, c.convective() * 1000));
            kLabel.setText(String.format(Locale.ROOT, "Reduced frequency k = π f c / V = %.3f", c.reducedFrequency()));
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------------------------------------ config

    private AerofoilStudy.Config config(int sec) {
        AerofoilStudy.Config c = new AerofoilStudy.Config();
        switch (sec) {
            case 0 -> { c.kind = FinSection.Kind.FLAT_PLATE; c.plateThicknessMm = 2.4; }
            case 1 -> { c.kind = FinSection.Kind.DOUBLE_WEDGE; c.thickness = 0.06; }
            case 2 -> { c.kind = FinSection.Kind.NACA00; c.thickness = 0.06; }
            default -> { c.kind = FinSection.Kind.NACA00; c.thickness = 0.12; }
        }
        c.chordMm = num(chord);
        c.hinge = num(hinge) / 100;
        c.velocity = num(velocity);
        double T = num(temperature) + 273.15;
        // Sutherland viscosity and ideal-gas density at sea-level pressure.
        double mu = 1.716e-5 * Math.pow(T / 273.15, 1.5) * (273.15 + 110.4) / (T + 110.4);
        c.rho = 101325 / (287.05 * T);
        c.nu = mu / c.rho;
        c.turbulent = flow.getSelectedIndex() == 1;
        c.density = density.getSelectedIndex();
        c.sweepMaxDeg = num(sweepMax);
        c.sweepStepDeg = num(sweepStep);
        c.settleChords = num(settle);
        c.motion = AerofoilStudy.Motion.values()[motion.getSelectedIndex()];
        c.meanDeg = num(mean);
        c.amplitudeDeg = num(amplitude);
        c.frequency = num(frequency);
        c.cycles = ((Number) cycles.getValue()).intValue();
        c.slewDegS = num(slew);
        c.holdS = num(hold) / 1000;
        c.heightMm = num(height);
        c.rootChordMm = num(rootChord);
        return c;
    }

    private static AerofoilStudy.Listener listener(com.arc.sim.ProgressListener pl, long t0) {
        return (f, status) -> {
            if (Thread.currentThread().isInterrupted()) return false;
            double el = (System.currentTimeMillis() - t0) / 1000.0;
            pl.onProgress(Math.round(f * 1000), 1000, f > 0.01 ? el * (1 - f) / f : -1);
            return true;
        };
    }

    // ------------------------------------------------------------------------------------------------ runs

    private void runStatic() {
        List<Integer> secs = new ArrayList<>();
        if (allSections.isSelected()) for (int k = 0; k < SECTIONS.length; k++) secs.add(k);
        else secs.add(section.getSelectedIndex());
        for (int k : secs) {
            AerofoilStudy.Config cfg = config(k);
            String name = "Fin static sweep: " + cfg.section().name + (cfg.turbulent ? " (SA)" : " (laminar)");
            host.run(name, pl -> {
                long t0 = System.currentTimeMillis();
                host.log(String.format(Locale.ROOT, "Active fin static sweep: %s, 0 to %.1f deg in %.2f deg steps.%n",
                        cfg.describe(), cfg.sweepMaxDeg, cfg.sweepStepDeg));
                AerofoilStudy.StaticResult r = AerofoilStudy.staticSweep(cfg, listener(pl, t0));
                if (r == null) throw new InterruptedException("cancelled");
                host.log(String.format(Locale.ROOT, "  %s: CNδ = %.3f /rad (panel method %.3f), Chδ = %.4f /rad, "
                                + "3D fin H = %.0f mm: %.3f /rad. %.1f min.%n", cfg.section().name, r.cnDelta, r.panelCnDelta,
                        r.chDelta, cfg.heightMm, r.cnDelta3D, r.wallMs / 60000.0));
                SwingUtilities.invokeLater(() -> {
                    statics.put(key(cfg), r);
                    refreshStatic();
                    showFrames(r.solver.m, r.snapshots);
                });
            });
        }
    }

    private static String key(AerofoilStudy.Config c) {
        return c.section().name + (c.turbulent ? ", SA" : ", laminar") + String.format(Locale.ROOT, ", %.0f m/s", c.velocity);
    }

    private void runDynamic() {
        AerofoilStudy.Config cfg = config(section.getSelectedIndex());
        if (cfg.motion == AerofoilStudy.Motion.SINE && cfg.reducedFrequency() > 3) {
            error("That frequency gives k > 3, far beyond what a servo can drive. Lower the frequency.");
            return;
        }
        String name = "Fin " + cfg.motion.name().toLowerCase(Locale.ROOT) + ": " + cfg.section().name;
        host.run(name, pl -> {
            long t0 = System.currentTimeMillis();
            host.log(String.format(Locale.ROOT, "Active fin %s motion: %s, mean %.1f deg, amplitude %.1f deg.%n",
                    cfg.motion.name().toLowerCase(Locale.ROOT), cfg.describe(), cfg.meanDeg, cfg.amplitudeDeg));
            AerofoilStudy.DynamicResult r = AerofoilStudy.dynamic(cfg, listener(pl, t0));
            if (r == null) throw new InterruptedException("cancelled");
            if (cfg.motion == AerofoilStudy.Motion.SINE)
                host.log(String.format(Locale.ROOT, "  k = %.3f: |CN/δ| = %.3f /rad, phase %+.1f deg; Theodorsen %.3f, "
                                + "%+.1f deg. %.1f min.%n", cfg.reducedFrequency(), r.cnAmplitude, r.cnPhaseDeg,
                        r.refAmplitude, r.refPhaseDeg, r.wallMs / 60000.0));
            else
                host.log(String.format(Locale.ROOT, "  CN rise time (10-90%%) %.2f ms, overshoot %.1f%%. %.1f min.%n",
                        r.riseTime * 1000, r.overshoot * 100, r.wallMs / 60000.0));
            SwingUtilities.invokeLater(() -> {
                dynamic = r;
                refreshDynamic();
                showFrames(r.solver.m, r.snapshots);
            });
        });
    }

    // ------------------------------------------------------------------------------------------------ plots

    private void refreshStatic() {
        cnPlot.clear();
        chPlot.clear();
        cdPlot.clear();
        int k = 0;
        for (Map.Entry<String, AerofoilStudy.StaticResult> e : statics.entrySet()) {
            AerofoilStudy.StaticResult r = e.getValue();
            int n = r.points.size();
            double[] d = new double[n], cn = new double[n], ch = new double[n], cd = new double[n], pcn = new double[n],
                    pch = new double[n];
            for (int i = 0; i < n; i++) {
                AerofoilStudy.StaticPoint p = r.points.get(i);
                d[i] = p.deltaDeg;
                cn[i] = p.cn;
                ch[i] = p.ch;
                cd[i] = p.cd;
                pcn[i] = p.panelCn;
                pch[i] = p.panelCh;
            }
            Color col = PlotPanel.PALETTE[k % PlotPanel.PALETTE.length];
            cnPlot.add(e.getKey(), d, cn, PlotPanel.Kind.LINE).colour = col;
            PlotPanel.Series ps = cnPlot.add(e.getKey() + " panel method", d, pcn, PlotPanel.Kind.LINE);
            ps.colour = col;
            ps.dashed = true;
            ps.width = 1.2f;
            chPlot.add(e.getKey(), d, ch, PlotPanel.Kind.LINE).colour = col;
            PlotPanel.Series hs = chPlot.add(e.getKey() + " panel method", d, pch, PlotPanel.Kind.LINE);
            hs.colour = col;
            hs.dashed = true;
            hs.width = 1.2f;
            cdPlot.add(e.getKey(), d, cd, PlotPanel.Kind.LINE).colour = col;
            k++;
        }
        updateSummary();
    }

    private void refreshDynamic() {
        timePlot.clear();
        chTimePlot.clear();
        loopPlot.clear();
        AerofoilStudy.DynamicResult r = dynamic;
        if (r == null) return;
        int n = r.samples.size();
        double[] t = new double[n], d = new double[n], dr = new double[n], cn = new double[n], ch = new double[n];
        for (int i = 0; i < n; i++) {
            AerofoilSolver.Sample q = r.samples.get(i);
            t[i] = q.time * 1000;
            d[i] = Math.toDegrees(q.delta);
            dr[i] = q.delta;
            cn[i] = q.cn;
            ch[i] = q.ch;
        }
        timePlot.add("CN (CFD)", t, cn, PlotPanel.Kind.LINE);
        PlotPanel.Series th = timePlot.add("CN (Theodorsen / Wagner)", t, r.refCn, PlotPanel.Kind.LINE);
        th.dashed = true;
        PlotPanel.Series ds = timePlot.add("δ (rad)", t, dr, PlotPanel.Kind.LINE);
        ds.width = 1.2f;
        chTimePlot.add("Ch (CFD)", t, ch, PlotPanel.Kind.LINE);
        chTimePlot.add("Ch (Theodorsen)", t, r.refCh, PlotPanel.Kind.LINE).dashed = true;
        // Loop: last cycle for sine runs, everything for steps.
        int i0 = 0;
        if (r.cfg.motion == AerofoilStudy.Motion.SINE) {
            double t1 = r.samples.get(n - 1).time - 1 / r.cfg.frequency;
            while (i0 < n - 1 && r.samples.get(i0).time < t1) i0++;
        }
        loopPlot.add("CFD", java.util.Arrays.copyOfRange(d, i0, n), java.util.Arrays.copyOfRange(cn, i0, n),
                PlotPanel.Kind.LINE);
        loopPlot.add("Theodorsen", java.util.Arrays.copyOfRange(d, i0, n), java.util.Arrays.copyOfRange(r.refCn, i0, n),
                PlotPanel.Kind.LINE).dashed = true;
        AerofoilStudy.StaticResult st = statics.get(key(r.cfg));
        if (st != null) {
            int m = st.points.size();
            double[] sd = new double[m], sc = new double[m];
            for (int i = 0; i < m; i++) {
                sd[i] = st.points.get(i).deltaDeg;
                sc[i] = st.points.get(i).cn;
            }
            PlotPanel.Series s = loopPlot.add("Static polar", sd, sc, PlotPanel.Kind.LINE);
            s.width = 1f;
        }
        updateSummary();
    }

    private void updateSummary() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, AerofoilStudy.StaticResult> e : statics.entrySet()) {
            AerofoilStudy.StaticResult r = e.getValue();
            AerofoilStudy.Config c = r.cfg;
            double q = 0.5 * c.rho * c.velocity * c.velocity;
            sb.append("STATIC  ").append(e.getKey()).append('\n');
            sb.append(String.format(Locale.ROOT, "  %s%n", c.describe()));
            sb.append(String.format(Locale.ROOT, "  CNδ (±%.0f° fit)   %.3f /rad   (R² %.4f)%n", c.fitRangeDeg, r.cnDelta, r.fitR2));
            sb.append(String.format(Locale.ROOT, "  panel method      %.3f /rad   (CFD %+.1f%%)%n", r.panelCnDelta,
                    100 * (r.cnDelta / r.panelCnDelta - 1)));
            sb.append(String.format(Locale.ROOT, "  Chδ about hinge   %.4f /rad%n", r.chDelta));
            sb.append(String.format(Locale.ROOT, "  3D fin, H = %.0f mm, root %.0f mm: CNδ ≈ %.3f /rad on the fin area%n",
                    c.heightMm, c.rootChordMm, r.cnDelta3D));
            sb.append("   δ (deg)    CN       CD       Ch     N/m span  N·mm/m\n");
            for (AerofoilStudy.StaticPoint p : r.points) {
                if (p.deltaDeg < 0) continue;
                sb.append(String.format(Locale.ROOT, "  %6.2f  %7.4f  %7.4f  %7.4f  %7.3f  %7.2f%s%n", p.deltaDeg, p.cn,
                        p.cd, p.ch, p.cn * q * c.chord(), p.ch * q * c.chord() * c.chord() * 1000,
                        p.unsteady ? "  shedding (CN rms " +
                                String.format(Locale.ROOT, "%.3f", p.cnRms) + ")" : ""));
            }
            sb.append(String.format(Locale.ROOT, "  wall time %.1f min%n%n", r.wallMs / 60000.0));
        }
        AerofoilStudy.DynamicResult d = dynamic;
        if (d != null) {
            AerofoilStudy.Config c = d.cfg;
            sb.append("ACTIVE  ").append(c.motion.name().toLowerCase(Locale.ROOT)).append(", ").append(c.describe()).append('\n');
            if (c.motion == AerofoilStudy.Motion.SINE) {
                sb.append(String.format(Locale.ROOT, "  %.1f ± %.1f deg at %.2f Hz, k = %.3f%n", c.meanDeg, c.amplitudeDeg,
                        c.frequency, c.reducedFrequency()));
                sb.append(String.format(Locale.ROOT, "  |CN/δ| CFD %.3f /rad at %+.1f deg phase%n", d.cnAmplitude, d.cnPhaseDeg));
                sb.append(String.format(Locale.ROOT, "  |CN/δ| Theodorsen (thin plate) %.3f /rad at %+.1f deg%n",
                        d.refAmplitude, d.refPhaseDeg));
                sb.append(String.format(Locale.ROOT, "  static panel slope %.3f /rad; |Ch/δ| CFD %.4f /rad%n",
                        d.cnDeltaStatic, d.chAmplitude));
            } else {
                sb.append(String.format(Locale.ROOT, "  %.1f deg move at %.0f deg/s (%.2f ms slew)%n", c.amplitudeDeg,
                        c.slewDegS, 1000 * Math.abs(c.amplitudeDeg) / c.slewDegS));
                sb.append(String.format(Locale.ROOT, "  CN rise time 10-90%% %.2f ms, overshoot %.1f%%%n", d.riseTime * 1000,
                        d.overshoot * 100));
            }
            double peakCh = 0;
            for (AerofoilSolver.Sample s : d.samples) peakCh = Math.max(peakCh, Math.abs(s.ch));
            double q = 0.5 * c.rho * c.velocity * c.velocity;
            sb.append(String.format(Locale.ROOT, "  peak |Ch| %.4f = %.1f N·mm per metre of span (%.2f N·mm per 40 mm of span)%n",
                    peakCh, peakCh * q * c.chord() * c.chord() * 1000, peakCh * q * c.chord() * c.chord() * 1000 * 0.04));
            sb.append(String.format(Locale.ROOT, "  wall time %.1f min%n", d.wallMs / 60000.0));
        }
        if (sb.length() > 0) summary.setText(sb.toString());
        summary.setCaretPosition(0);
    }

    // ------------------------------------------------------------------------------------------------ field

    private void showFrames(OMesh2D mesh, List<float[]> f) {
        playTimer.stop();
        play.setText("Play");
        frameMesh = mesh;
        frames = f;
        fieldView.mesh = mesh;
        frameSlider.setMaximum(Math.max(0, f.size() - 1));
        frameSlider.setValue(f.size() - 1);
        showFrame();
    }

    private void showFrame() {
        if (frames.isEmpty() || frameMesh == null) return;
        int k = Math.max(0, Math.min(frames.size() - 1, frameSlider.getValue()));
        float[] fr = frames.get(k);
        fieldView.frame = fr;
        fieldView.quantity = fieldQuantity.getSelectedIndex();
        frameLabel.setText(String.format(Locale.ROOT, "frame %d/%d   t = %.2f ms   δ = %+.2f°   CN = %+.4f   Ch = %+.4f",
                k + 1, frames.size(), fr[0] * 1000, Math.toDegrees(fr[1]), fr[2], fr[3]));
        fieldView.repaint();
    }

    /** Cell-coloured view of the O-grid in tunnel axes (freestream left to right), the fin drawn at its deflection. */
    static final class FinFieldView extends JComponent {
        OMesh2D mesh;
        float[] frame;
        int quantity;
        boolean showGrid;
        private static final BasicStroke SEAM = new BasicStroke(1f);
        private double zoom = 1, panX, panY;
        private int dragX, dragY;

        FinFieldView() {
            setPreferredSize(new Dimension(700, 500));
            addMouseWheelListener(e -> {
                zoom *= Math.pow(1.15, -e.getPreciseWheelRotation());
                zoom = Math.max(0.05, Math.min(200, zoom));
                repaint();
            });
            java.awt.event.MouseAdapter ma = new java.awt.event.MouseAdapter() {
                @Override
                public void mousePressed(java.awt.event.MouseEvent e) {
                    dragX = e.getX();
                    dragY = e.getY();
                }

                @Override
                public void mouseDragged(java.awt.event.MouseEvent e) {
                    panX += e.getX() - dragX;
                    panY += e.getY() - dragY;
                    dragX = e.getX();
                    dragY = e.getY();
                    repaint();
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }

        void resetView() {
            zoom = 1;
            panX = panY = 0;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0;
            g.setColor(Theme.CANVAS);
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (mesh == null || frame == null) {
                g.setColor(Theme.CANVAS_TEXT);
                g.drawString("Run a static sweep or an active motion to see the flow around the fin.", 20, 30);
                return;
            }
            int nc = mesh.nc, ni = mesh.ni, nj = mesh.nj;
            double c = mesh.chord;
            double scale = zoom * getWidth() / (3.0 * c);
            double ox = getWidth() * 0.4 + panX, oy = getHeight() * 0.5 + panY;
            double delta = frame[1], cs = Math.cos(delta), sn = Math.sin(delta);
            int off = 4 + quantity * nc;
            double lo, hi;
            java.util.function.DoubleFunction<Color> cmap;
            String label;
            switch (quantity) {
                case 1 -> { lo = -2; hi = 1; cmap = v -> Colormap.diverging(v < 0 ? 0.5 * (v - lo) / -lo : 0.5 + 0.5 * v / hi); label = "Cp"; }
                case 2 -> { lo = -20; hi = 20; cmap = v -> Colormap.diverging((v - lo) / (hi - lo)); label = "ω c/U∞"; }
                default -> { lo = 0; hi = 1.6; cmap = v -> Colormap.turbo((v - lo) / (hi - lo)); label = "|U|/U∞"; }
            }
            double margin = 3 * c / zoom;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            for (int i = 0; i < ni; i++) {
                int ip = (i + 1) % ni;
                for (int j = 0; j < nj; j++) {
                    int id = mesh.id(i, j);
                    double cx = mesh.cx[id], cy = mesh.cy[id];
                    if (Math.abs(cx) > margin * 1.5 + Math.abs(panX) / scale || Math.abs(cy) > margin * 1.5 + Math.abs(panY) / scale)
                        continue;
                    Path2D.Double path = new Path2D.Double();
                    double[][] pts = {{mesh.vx[i][j], mesh.vy[i][j]}, {mesh.vx[ip][j], mesh.vy[ip][j]},
                            {mesh.vx[ip][j + 1], mesh.vy[ip][j + 1]}, {mesh.vx[i][j + 1], mesh.vy[i][j + 1]}};
                    for (int k = 0; k < 4; k++) {
                        double x = pts[k][0] * cs + pts[k][1] * sn, y = -pts[k][0] * sn + pts[k][1] * cs;
                        double px = ox + x * scale, py = oy - y * scale;
                        if (k == 0) path.moveTo(px, py);
                        else path.lineTo(px, py);
                    }
                    path.closePath();
                    Color col = cmap.apply(frame[off + id]);
                    g.setColor(col);
                    g.fill(path);
                    // Stroke in the fill colour so neighbouring cells leave no hairline seams between them.
                    g.setStroke(SEAM);
                    g.draw(path);
                    if (showGrid) {
                        g.setColor(new Color(0, 0, 0, 70));
                        g.setStroke(new BasicStroke(0.5f));
                        g.draw(path);
                    }
                }
            }
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // Fin outline and hinge
            Path2D.Double fin = new Path2D.Double();
            for (int i = 0; i <= ni; i++) {
                int k = i % ni;
                double x = mesh.vx[k][0] * cs + mesh.vy[k][0] * sn, y = -mesh.vx[k][0] * sn + mesh.vy[k][0] * cs;
                if (i == 0) fin.moveTo(ox + x * scale, oy - y * scale);
                else fin.lineTo(ox + x * scale, oy - y * scale);
            }
            g.setColor(new Color(0x30, 0x30, 0x34));
            g.fill(fin);
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(1f));
            g.draw(fin);
            g.fillOval((int) ox - 3, (int) oy - 3, 6, 6);
            // Colour bar
            int bw = 14, bh = Math.min(220, getHeight() - 60), bx = getWidth() - 60, by = 30;
            for (int y = 0; y < bh; y++) {
                double v = hi - (hi - lo) * y / (bh - 1.0);
                g.setColor(cmap.apply(v));
                g.fillRect(bx, by + y, bw, 1);
            }
            g.setColor(Theme.CANVAS_TEXT);
            g.setFont(getFont().deriveFont(11f));
            g.drawString(label, bx - 8, by - 8);
            g.drawString(fmt(hi), bx + bw + 3, by + 9);
            g.drawString(fmt(lo), bx + bw + 3, by + bh);
            g.drawString("flow →   (drag to pan, wheel to zoom)", 12, getHeight() - 10);
            // Chord scale bar
            int sbar = (int) Math.round(c * scale * 0.25);
            g.drawLine(12, getHeight() - 30, 12 + sbar, getHeight() - 30);
            g.drawString(String.format(Locale.ROOT, "%.0f mm", c * 250), 16 + sbar, getHeight() - 26);
        }

        private static String fmt(double v) {
            return String.format(Locale.ROOT, "%.1f", v);
        }
    }

    // ------------------------------------------------------------------------------------------------ export

    private void exportStatic() {
        if (statics.isEmpty()) {
            error("Run a static sweep first.");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (AerofoilStudy.StaticResult r : statics.values()) sb.append(AerofoilStudy.staticCsv(r)).append('\n');
        save("active_fin_static_polar.csv", sb.toString());
    }

    private void exportDynamic() {
        if (dynamic == null) {
            error("Run an active motion first.");
            return;
        }
        save("active_fin_" + dynamic.cfg.motion.name().toLowerCase(Locale.ROOT) + ".csv", AerofoilStudy.dynamicCsv(dynamic));
    }

    private void save(String name, String text) {
        File dir = new File(new File(AppConfig.appDir(), "OpenRocket"), "CFD");
        dir.mkdirs();
        JFileChooser fc = new JFileChooser(dir);
        fc.setSelectedFile(new File(dir, name));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            Files.writeString(fc.getSelectedFile().toPath(), text, StandardCharsets.UTF_8);
            host.log("Wrote " + fc.getSelectedFile().getPath() + "\n");
        } catch (Exception ex) {
            error("Could not write the file: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private final class Form {
        final JPanel panel = new JPanel(new GridBagLayout());
        int row;

        Form(String title) {
            panel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createTitledBorder(title), new EmptyBorder(2, 4, 4, 4)));
            panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        void row(String label, JComponent c) {
            GridBagConstraints g = new GridBagConstraints();
            g.insets = new Insets(2, 2, 2, 2);
            g.gridy = row++;
            g.gridx = 0;
            g.anchor = GridBagConstraints.WEST;
            if (!label.isEmpty()) panel.add(new JLabel(label), g);
            g.gridx = label.isEmpty() ? 0 : 1;
            g.gridwidth = label.isEmpty() ? 2 : 1;
            g.weightx = 1;
            g.fill = GridBagConstraints.HORIZONTAL;
            panel.add(c, g);
        }

        void hint(String text) {
            JLabel l = new JLabel("<html><body style='width:250px'>" + text + "</body></html>");
            l.setFont(l.getFont().deriveFont(11f));
            row("", l);
        }
    }

    private static JSpinner spinner(double v, double lo, double hi, double step) {
        JSpinner s = new JSpinner(new SpinnerNumberModel(v, lo, hi, step));
        s.setPreferredSize(new Dimension(90, s.getPreferredSize().height));
        ((JSpinner.DefaultEditor) s.getEditor()).getTextField().setColumns(6);
        return s;
    }

    private static double num(JSpinner s) {
        return ((Number) s.getValue()).doubleValue();
    }

    private static JButton primary(JButton b) {
        b.setFont(b.getFont().deriveFont(Font.BOLD));
        return b;
    }

    private static void bind(String key, JSpinner s) {
        String saved = AppConfig.get().getField(key, null);
        if (saved != null) {
            try {
                if (s.getValue() instanceof Integer) s.setValue((int) Double.parseDouble(saved));
                else s.setValue(Double.parseDouble(saved));
            } catch (Exception ignored) {
            }
        }
        s.addChangeListener(e -> AppConfig.get().setField(key, String.valueOf(s.getValue())));
    }

    private void error(String msg) {
        JOptionPane.showMessageDialog(this, msg, "Active Control Fin", JOptionPane.WARNING_MESSAGE);
    }
}
