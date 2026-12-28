package com.arc.sim.fin;

import com.arc.sim.cfd.CfdPanel;
import com.arc.sim.cfd.Colormap;
import com.arc.sim.cfd.PlotPanel;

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
 * "Fin Lab" tab: the simulation side of the WYVERN fin study. One fin section rotating
 * about its hinge in laminar or turbulent flow, solved with {@link AerofoilSolver}; static polars and commanded
 * motions (sine, servo step, doublet) with panel-method and Theodorsen references.
 */
public final class FinLabPanel extends JPanel {

    private final CfdPanel.Host host;

    private static final String[] SECTIONS = {"2.4 mm flat plate", "6% double wedge", "NACA 0006", "NACA 0012"};

    // Inputs
    private final JComboBox<String> section = new JComboBox<>(SECTIONS);
    private final JCheckBox allSections = new JCheckBox("All four sections (one job each, run together)");
    private final JSpinner chord = spinner(40, 5, 500, 1);
    private final JSpinner hinge = spinner(45, 5, 95, 1);
    private final JSpinner velocity = spinner(11, 1, 60, 0.5);
    private final JSpinner temperature = spinner(20, -20, 45, 1);
    private final JComboBox<String> mode = new JComboBox<>(new String[]{"2D section (minutes)",
            "3D fin on a wall (tens of minutes to hours)"});
    private final JComboBox<String> flow = new JComboBox<>(new String[]{"Laminar (no turbulence model)",
            "Turbulent (Spalart-Allmaras)", "Transitional (SA-BCM)"});
    private final JSpinner tu = spinner(1.5, 0.02, 10, 0.1);
    private static final String[] DENSITY_2D = {"Coarse (160 × 72)", "Medium (240 × 100)", "Fine (360 × 140)",
            "Very fine (480 × 180)"};
    private final JComboBox<String> density = new JComboBox<>(DENSITY_2D);
    private final JComboBox<String> base = new JComboBox<>(new String[]{"Reflection plane (slip)",
            "No-slip wall (wall boundary layer)"});
    private final JLabel costLabel = new JLabel(" ");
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
    private final PlotPanel spanPlot = new PlotPanel().title("Spanwise loading (3D)")
            .labels("Height from the wall z / H", "Normal force per span / (q c_mac)").emptyText("Run a 3D static sweep.");
    private final PlotPanel cpzPlot = new PlotPanel().title("Spanwise centre of pressure (3D)")
            .labels("Deflection δ (deg)", "z_cp / H").emptyText("Run a 3D static sweep.");
    private final JTextArea summary = new JTextArea();
    private final FinField3DView field3d = new FinField3DView();
    private final FinScene3D scene3d = new FinScene3D();
    private final JComboBox<String> plane3d = new JComboBox<>(new String[]{"3D scene: fin and both planes", "Chordwise plane at mid-height",
            "Crossflow plane at 80% of the root chord", "Fin upper surface Cp (planform view)"});
    private final java.awt.CardLayout fieldCards = new java.awt.CardLayout();
    private final JPanel fieldCardPanel = new JPanel(fieldCards);

    // 3D results
    private final Map<String, FinStudy3D.StaticResult> statics3 = new LinkedHashMap<>();
    private FinStudy3D.DynamicResult dynamic3;

    // Results
    private final Map<String, AerofoilStudy.StaticResult> statics = new LinkedHashMap<>();
    private AerofoilStudy.DynamicResult dynamic;
    private List<float[]> frames = new ArrayList<>();
    private OMesh2D frameMesh;

    /** One run's flow-field frames, kept so the viewer can go back to it after later runs. */
    private record FieldRun(String name, OMesh2D mesh2d, FinMesh3D mesh3d, List<float[]> frames) {
        @Override
        public String toString() {
            return name;
        }
    }

    /** At most this many runs stay in the picker: a fine 3D run's frames can be hundreds of megabytes. */
    private static final int KEEP_RUNS = 8;
    private final javax.swing.DefaultComboBoxModel<FieldRun> runModel = new javax.swing.DefaultComboBoxModel<>();
    private final JComboBox<FieldRun> runPicker = new JComboBox<>(runModel);
    private final JCheckBox grid = new JCheckBox("Mesh lines");
    private final JButton resetView = new JButton("Reset View");
    private boolean pickingRun;

    public FinLabPanel(CfdPanel.Host host) {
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
        bind("fin.tu", tu);
        density.setSelectedIndex(1);
        mode.addActionListener(e -> modeChanged());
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
        plane3d.addActionListener(e -> showFrame());
        density.addActionListener(e -> updateLabels());
        flow.addActionListener(e -> updateLabels());
        height.addChangeListener(e -> updateLabels());
        rootChord.addChangeListener(e -> updateLabels());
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

        Form md = new Form("Simulation");
        md.row("Model", mode);
        md.hint("2D: one section turning about its hinge, minutes per run. 3D: the right-triangular fin on a wall, "
                + "turning about a hinge axis normal to the wall; it resolves the tip and leading-edge vortices the 2D "
                + "section cannot have.");
        p.add(md.panel);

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
        cond.row("Flow model", flow);
        cond.row("Freestream turbulence (%)", tu);
        cond.row("Mesh", density);
        cond.row("3D base", base);
        reLabel.setFont(reLabel.getFont().deriveFont(11f));
        cond.row("", reLabel);
        costLabel.setFont(costLabel.getFont().deriveFont(11f));
        cond.row("", costLabel);
        cond.hint("Laminar solves the Navier-Stokes equations with no model. Turbulent adds Spalart-Allmaras, fully "
                + "turbulent from the leading edge. Transitional adds the Bas-Cakmakcioglu (SA-BCM) model, which keeps the "
                + "boundary layer laminar until a correlation on the turbulence intensity says it trips (the proposal's "
                + "tunnel measures 1.2 to 1.8%). Incompressible; the mesh turns with the fin (rotating-frame terms).");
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

        Form f3 = new Form("3D fin planform");
        f3.row("Fin height H (mm)", height);
        f3.row("Root chord (mm)", rootChord);
        f3.hint("Right-triangular fin, leading edge swept to the tip, trailing edge normal to the wall. The 3D model "
                + "solves it directly, hinged at the hinge percentage of the root chord. In 2D runs the same planform turns "
                + "the section slope into a quick 3D estimate (Helmbold).");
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
            statics3.clear();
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
        top.add(new JLabel("Run"));
        runPicker.setPrototypeDisplayValue(new FieldRun("3D NACA 0012, H 40 mm, sine", null, null, List.of()));
        runPicker.setToolTipText("Every run this session keeps its frames; pick one to view it, 2D or 3D, while another plays or runs.");
        runPicker.addActionListener(e -> {
            if (!pickingRun && runPicker.getSelectedItem() instanceof FieldRun r) view(r);
        });
        top.add(runPicker);
        top.add(new JLabel("  Show"));
        top.add(fieldQuantity);
        grid.addActionListener(e -> {
            fieldView.showGrid = grid.isSelected();
            fieldView.repaint();
        });
        top.add(grid);
        resetView.addActionListener(e -> fieldView.resetView());
        top.add(resetView);
        top.add(new JLabel("   3D plane"));
        top.add(plane3d);
        grid.setEnabled(false);
        resetView.setEnabled(false);
        plane3d.setEnabled(false);
        field.add(top, BorderLayout.NORTH);
        fieldCardPanel.add(fieldView, "2d");
        fieldCardPanel.add(field3d, "3d");
        fieldCardPanel.add(scene3d, "scene");
        field.add(fieldCardPanel, BorderLayout.CENTER);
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

        JPanel span = new JPanel(new GridLayout(2, 1, 4, 4));
        span.add(spanPlot);
        span.add(cpzPlot);
        t.addTab("Spanwise (3D)", span);

        JScrollPane s = new JScrollPane(summary);
        t.addTab("Summary", s);
        return t;
    }

    private boolean is3D() {
        return mode.getSelectedIndex() == 1;
    }

    private void modeChanged() {
        int keep = density.getSelectedIndex();
        javax.swing.DefaultComboBoxModel<String> model = new javax.swing.DefaultComboBoxModel<>();
        if (is3D()) {
            String[] names = {"Coarse", "Medium", "Fine"};
            for (int lev = 0; lev < 3; lev++) {
                long cells = FinMesh3D.Spec.preset(lev, false).cells();
                model.addElement(String.format(Locale.ROOT, "%s (%.0fk cells)", names[lev], cells / 1000.0));
            }
        } else for (String n : DENSITY_2D) model.addElement(n);
        density.setModel(model);
        density.setSelectedIndex(Math.min(Math.max(keep, 0), model.getSize() - 1));
        base.setEnabled(is3D());
        chord.setEnabled(!is3D());
        if (is3D()) {
            settle.setValue(12.0);
            cycles.setValue(2);
        } else {
            settle.setValue(30.0);
            cycles.setValue(3);
        }
        updateLabels();
        // Follow the 2D / 3D choice in the viewer too, with the latest run of that kind.
        if (runPicker.getSelectedItem() instanceof FieldRun cur && (cur.mesh3d() != null) != is3D())
            for (int i = 0; i < runModel.getSize(); i++)
                if ((runModel.getElementAt(i).mesh3d() != null) == is3D()) {
                    runPicker.setSelectedIndex(i);
                    break;
                }
    }

    private void updateLabels() {
        try {
            tu.setEnabled(flow.getSelectedIndex() == 2);
            if (is3D()) {
                FinStudy3D.Config c = config3D(section.getSelectedIndex());
                reLabel.setText(String.format(Locale.ROOT, "Re = %.0f on the root chord, q = %.1f Pa, c_r/V = %.2f ms",
                        c.reynolds(), 0.5 * c.rho * c.velocity * c.velocity, c.convective() * 1000));
                long cells = c.spec().cells();
                // Measured: about 1.8e-5 core-seconds per cell and pseudo-time step; a sweep is ~390 steps.
                double steps = 0;
                int nAng = (int) Math.floor(c.sweepMaxDeg / c.sweepStepDeg + 1e-9) + 1;
                steps = c.settleChords / 0.25 + (nAng - 1) * (6 + c.settleChords / 0.25 * 2 / 3) + nAng * c.averageChords / 0.25;
                double minutes = cells * steps * 1.8e-5 / Math.max(1, com.arc.sim.CpuLimit.cores()) / 60;
                double heapMb = Runtime.getRuntime().maxMemory() / 1e6;
                costLabel.setText(String.format(Locale.ROOT, "<html>%,d cells, about %.0f MB (Java heap %.0f MB);<br>"
                                + "static sweep roughly %.0f min on %d cores, longer if the flow sheds</html>",
                        cells, c.memoryMb(), heapMb, minutes, com.arc.sim.CpuLimit.cores()));
                FinStudy3D.Config cc = c;
                kLabel.setText(String.format(Locale.ROOT, "Reduced frequency k = π f c_mac / V = %.3f",
                        Math.PI * cc.frequency * cc.rootChordMm / 1000 * 2 / 3 / cc.velocity));
            } else {
                AerofoilStudy.Config c = config(section.getSelectedIndex());
                reLabel.setText(String.format(Locale.ROOT, "Re = %.0f on the chord, q = %.1f Pa, c/V = %.2f ms",
                        c.reynolds(), 0.5 * c.rho * c.velocity * c.velocity, c.convective() * 1000));
                int[] g = c.grid();
                costLabel.setText(String.format(Locale.ROOT, "%,d cells, far field %.0f chords", g[0] * g[1], c.farRadiusFor()));
                kLabel.setText(String.format(Locale.ROOT, "Reduced frequency k = π f c / V = %.3f", c.reducedFrequency()));
            }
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
        c.turbulent = flow.getSelectedIndex() >= 1;
        c.transition = flow.getSelectedIndex() == 2;
        c.tu = num(tu);
        c.density = Math.max(0, density.getSelectedIndex());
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

    private FinStudy3D.Config config3D(int sec) {
        AerofoilStudy.Config c2 = config(sec);
        FinStudy3D.Config c = new FinStudy3D.Config();
        c.kind = c2.kind;
        c.thickness = c2.thickness;
        c.plateThicknessMm = c2.plateThicknessMm;
        c.rootChordMm = num(rootChord);
        c.heightMm = num(height);
        c.hinge = c2.hinge;
        c.velocity = c2.velocity;
        c.nu = c2.nu;
        c.rho = c2.rho;
        c.turbulent = c2.turbulent;
        c.transition = c2.transition;
        c.tu = c2.tu;
        c.baseNoSlip = base.getSelectedIndex() == 1;
        c.density = Math.min(2, Math.max(0, density.getSelectedIndex()));
        c.sweepMaxDeg = c2.sweepMaxDeg;
        c.sweepStepDeg = c2.sweepStepDeg;
        c.settleChords = c2.settleChords;
        c.motion = c2.motion;
        c.meanDeg = c2.meanDeg;
        c.amplitudeDeg = c2.amplitudeDeg;
        c.frequency = c2.frequency;
        c.cycles = c2.cycles;
        c.slewDegS = c2.slewDegS;
        c.holdS = c2.holdS;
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
        if (is3D()) {
            runStatic3D();
            return;
        }
        List<Integer> secs = new ArrayList<>();
        if (allSections.isSelected()) for (int k = 0; k < SECTIONS.length; k++) secs.add(k);
        else secs.add(section.getSelectedIndex());
        for (int k : secs) {
            AerofoilStudy.Config cfg = config(k);
            String name = "Fin 2D sweep: " + cfg.section().name + (cfg.turbulent ? cfg.transition ? " (SA-BCM)" : " (SA)" : " (laminar)");
            host.run(name, pl -> {
                long t0 = System.currentTimeMillis();
                host.log(String.format(Locale.ROOT, "Active fin static sweep: %s, 0 to %.1f deg in %.2f deg steps.%n",
                        cfg.describe(), cfg.sweepMaxDeg, cfg.sweepStepDeg));
                AerofoilStudy.StaticResult r = AerofoilStudy.staticSweep(cfg, listener(pl, t0));
                if (r == null) throw new InterruptedException("cancelled");
                host.log(String.format(Locale.ROOT, "  %s: CNδ = %.3f /rad (panel method %.3f), Chδ = %.4f /rad, "
                                + "3D fin H = %.0f mm: %.3f /rad. %.1f min.%n", cfg.section().name, r.cnDelta, r.panelCnDelta,
                        r.chDelta, cfg.heightMm, r.cnDelta3D, r.wallMs / 60000.0));
                host.findings().add(() -> com.arc.sim.Interpret.fin(r));
                SwingUtilities.invokeLater(() -> {
                    statics.put(key(cfg), r);
                    refreshStatic();
                    showFrames(key(cfg) + ", static sweep", r.solver.m, r.snapshots);
                });
            });
        }
    }

    private static String key(AerofoilStudy.Config c) {
        return "2D " + c.section().name + (c.turbulent ? c.transition ? ", SA-BCM" : ", SA" : ", laminar")
                + String.format(Locale.ROOT, ", %.0f m/s", c.velocity);
    }

    private void runDynamic() {
        if (is3D()) {
            runDynamic3D();
            return;
        }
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
            host.findings().add(() -> com.arc.sim.Interpret.finMotion("2D " + cfg.motion.name().toLowerCase(Locale.ROOT) + ", " + cfg.section().name, cfg.motion == AerofoilStudy.Motion.SINE,
                    r.cnAmplitude, r.refAmplitude, r.cnPhaseDeg, r.riseTime, r.overshoot));
            SwingUtilities.invokeLater(() -> {
                dynamic = r;
                dynamic3 = null;
                refreshDynamic();
                showFrames(key(cfg) + ", " + cfg.motion.name().toLowerCase(Locale.ROOT), r.solver.m, r.snapshots);
            });
        });
    }

    private static String key3(FinStudy3D.Config c) {
        return String.format(Locale.ROOT, "3D %s, H %.0f mm, %s, %.0f m/s", c.planform().sectionName(), c.heightMm,
                c.flowName(), c.velocity);
    }

    private boolean memoryOk(FinStudy3D.Config c) {
        double need = c.memoryMb(), have = Runtime.getRuntime().maxMemory() / 1e6;
        if (need < 0.85 * have) return true;
        error(String.format(Locale.ROOT, "This mesh needs about %.0f MB and Java has %.0f MB. Pick a coarser mesh, or "
                + "start ARC-SIM with more memory (for example java -Xmx8g -jar ArcSim.jar).", need, have));
        return false;
    }

    private void runStatic3D() {
        List<Integer> secs = new ArrayList<>();
        if (allSections.isSelected()) for (int k = 0; k < SECTIONS.length; k++) secs.add(k);
        else secs.add(section.getSelectedIndex());
        FinStudy3D.Config probe = config3D(secs.get(0));
        if (!memoryOk(probe)) return;
        if (secs.size() > 1 && probe.memoryMb() * secs.size() > 0.85 * Runtime.getRuntime().maxMemory() / 1e6) {
            error("Four 3D sweeps at once will not fit in memory with this mesh. Run them one at a time or use a coarser mesh.");
            return;
        }
        for (int k : secs) {
            FinStudy3D.Config cfg = config3D(k);
            host.run("Fin 3D sweep: " + cfg.planform().sectionName() + " (" + cfg.flowName() + ")", pl -> {
                long t0 = System.currentTimeMillis();
                host.log(String.format(Locale.ROOT, "Fin Lab 3D static sweep: %s, 0 to %.1f deg in %.2f deg steps, %,d cells.%n",
                        cfg.describe(), cfg.sweepMaxDeg, cfg.sweepStepDeg, cfg.spec().cells()));
                FinStudy3D.StaticResult r = FinStudy3D.staticSweep(cfg, listener(pl, t0));
                if (r == null) throw new InterruptedException("cancelled");
                host.log(String.format(Locale.ROOT, "  %s: CNδ = %.3f /rad (vortex lattice %.3f, %+.1f%%), Chδ = %.4f /rad "
                                + "(VLM %.4f). %.1f min.%n", cfg.planform().sectionName(), r.cnDelta, r.vlm.cnAlpha,
                        100 * (r.cnDelta / r.vlm.cnAlpha - 1), r.chDelta, r.vlm.chAlpha, r.wallMs / 60000.0));
                host.findings().add(() -> com.arc.sim.Interpret.fin(r));
                SwingUtilities.invokeLater(() -> {
                    statics3.put(key3(cfg), r);
                    refreshStatic();
                    showFrames3D(key3(cfg) + ", static sweep", r.solver.m, r.snapshots);
                });
            });
        }
    }

    private void runDynamic3D() {
        FinStudy3D.Config cfg = config3D(section.getSelectedIndex());
        if (!memoryOk(cfg)) return;
        host.run("Fin 3D " + cfg.motion.name().toLowerCase(Locale.ROOT) + ": " + cfg.planform().sectionName(), pl -> {
            long t0 = System.currentTimeMillis();
            host.log(String.format(Locale.ROOT, "Fin Lab 3D %s motion: %s, mean %.1f deg, amplitude %.1f deg.%n",
                    cfg.motion.name().toLowerCase(Locale.ROOT), cfg.describe(), cfg.meanDeg, cfg.amplitudeDeg));
            FinStudy3D.DynamicResult r = FinStudy3D.dynamic(cfg, listener(pl, t0));
            if (r == null) throw new InterruptedException("cancelled");
            if (cfg.motion == AerofoilStudy.Motion.SINE)
                host.log(String.format(Locale.ROOT, "  |CN/δ| = %.3f /rad, phase %+.1f deg; VLM + Wagner %.3f, %+.1f deg. %.1f min.%n",
                        r.cnAmplitude, r.cnPhaseDeg, r.refAmplitude, r.refPhaseDeg, r.wallMs / 60000.0));
            else
                host.log(String.format(Locale.ROOT, "  CN rise time (10-90%%) %.2f ms, overshoot %.1f%%. %.1f min.%n",
                        r.riseTime * 1000, r.overshoot * 100, r.wallMs / 60000.0));
            host.findings().add(() -> com.arc.sim.Interpret.finMotion("3D " + cfg.motion.name().toLowerCase(Locale.ROOT) + ", " + cfg.planform().sectionName(), cfg.motion == AerofoilStudy.Motion.SINE,
                    r.cnAmplitude, r.refAmplitude, r.cnPhaseDeg, r.riseTime, r.overshoot));
            SwingUtilities.invokeLater(() -> {
                dynamic3 = r;
                dynamic = null;
                refreshDynamic();
                showFrames3D(key3(cfg) + ", " + cfg.motion.name().toLowerCase(Locale.ROOT), r.solver.m, r.snapshots);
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
        spanPlot.clear();
        cpzPlot.clear();
        for (Map.Entry<String, FinStudy3D.StaticResult> e : statics3.entrySet()) {
            FinStudy3D.StaticResult r = e.getValue();
            int n = r.points.size();
            double[] d = new double[n], cn = new double[n], ch = new double[n], cd = new double[n], vl = new double[n],
                    vh = new double[n], zc = new double[n];
            for (int i = 0; i < n; i++) {
                FinStudy3D.StaticPoint p = r.points.get(i);
                d[i] = p.deltaDeg;
                cn[i] = p.cn;
                ch[i] = p.ch;
                cd[i] = p.cd;
                vl[i] = r.vlm.cnAlpha * Math.toRadians(p.deltaDeg);
                vh[i] = r.vlm.chAlpha * Math.toRadians(p.deltaDeg);
                zc[i] = p.zcp / (r.cfg.heightMm / 1000);
            }
            Color col = PlotPanel.PALETTE[k % PlotPanel.PALETTE.length];
            cnPlot.add(e.getKey(), d, cn, PlotPanel.Kind.LINE).colour = col;
            PlotPanel.Series ps = cnPlot.add(e.getKey() + " vortex lattice", d, vl, PlotPanel.Kind.LINE);
            ps.colour = col;
            ps.dashed = true;
            ps.width = 1.2f;
            chPlot.add(e.getKey(), d, ch, PlotPanel.Kind.LINE).colour = col;
            PlotPanel.Series hs = chPlot.add(e.getKey() + " vortex lattice", d, vh, PlotPanel.Kind.LINE);
            hs.colour = col;
            hs.dashed = true;
            hs.width = 1.2f;
            cdPlot.add(e.getKey(), d, cd, PlotPanel.Kind.LINE).colour = col;
            {
                // z_cp is undefined at zero load: plot the other angles only.
                int nz = 0;
                for (double dd : d) if (Math.abs(dd) > 1e-6) nz++;
                double[] dz = new double[nz], zz = new double[nz];
                int w = 0;
                for (int i = 0; i < n; i++) if (Math.abs(d[i]) > 1e-6) { dz[w] = d[i]; zz[w++] = zc[i]; }
                cpzPlot.add(e.getKey(), dz, zz, PlotPanel.Kind.LINE).colour = col;
            }
            // Loading at the angle nearest 5 deg, normalised so the VLM curve and the CFD curve compare in shape.
            FinStudy3D.StaticPoint best = null;
            for (FinStudy3D.StaticPoint p : r.points)
                if (p.stripZ != null && (best == null || Math.abs(p.deltaDeg - 5) < Math.abs(best.deltaDeg - 5))) best = p;
            if (best != null) {
                double q = 0.5 * r.cfg.velocity * r.cfg.velocity, mac = r.cfg.planform().mac(), H = r.cfg.heightMm / 1000;
                int m = best.stripZ.length;
                double[] zz = new double[m], ll = new double[m];
                for (int i = 0; i < m; i++) {
                    zz[i] = best.stripZ[i] / H;
                    ll[i] = best.stripLoad[i] / (q * mac);
                }
                PlotPanel.Series sp = spanPlot.add(e.getKey() + String.format(Locale.ROOT, ", δ = %.1f°", best.deltaDeg), zz, ll,
                        PlotPanel.Kind.LINE);
                sp.colour = col;
                int vm = r.vlm.zStrip.length;
                double[] vz = new double[vm], vlod = new double[vm];
                double scale = best.cn * r.cfg.planform().area() / (r.cfg.planform().zTip() * mac);
                for (int i = 0; i < vm; i++) {
                    vz[i] = r.vlm.zStrip[i] / H;
                    vlod[i] = r.vlm.loading[i] * scale;
                }
                PlotPanel.Series vs = spanPlot.add(e.getKey() + " vortex lattice (same total)", vz, vlod, PlotPanel.Kind.LINE);
                vs.colour = col;
                vs.dashed = true;
                vs.width = 1.2f;
            }
            k++;
        }
        updateSummary();
    }

    private void refreshDynamic() {
        timePlot.clear();
        chTimePlot.clear();
        loopPlot.clear();
        double[] t, d, dr, cn, ch, refCn, refCh;
        double tEnd, freq;
        boolean sine;
        String refName;
        double[][] staticPolar = null;
        if (dynamic != null) {
            AerofoilStudy.DynamicResult r = dynamic;
            int n = r.samples.size();
            t = new double[n]; d = new double[n]; dr = new double[n]; cn = new double[n]; ch = new double[n];
            for (int i = 0; i < n; i++) {
                AerofoilSolver.Sample q = r.samples.get(i);
                t[i] = q.time * 1000; d[i] = Math.toDegrees(q.delta); dr[i] = q.delta; cn[i] = q.cn; ch[i] = q.ch;
            }
            refCn = r.refCn;
            refCh = r.refCh;
            sine = r.cfg.motion == AerofoilStudy.Motion.SINE;
            freq = r.cfg.frequency;
            refName = "Theodorsen / Wagner";
            AerofoilStudy.StaticResult st = statics.get(key(r.cfg));
            if (st != null) {
                int m = st.points.size();
                staticPolar = new double[2][m];
                for (int i = 0; i < m; i++) {
                    staticPolar[0][i] = st.points.get(i).deltaDeg;
                    staticPolar[1][i] = st.points.get(i).cn;
                }
            }
        } else if (dynamic3 != null) {
            FinStudy3D.DynamicResult r = dynamic3;
            int n = r.samples.size();
            t = new double[n]; d = new double[n]; dr = new double[n]; cn = new double[n]; ch = new double[n];
            for (int i = 0; i < n; i++) {
                FinSolver3D.Sample q = r.samples.get(i);
                t[i] = q.time * 1000; d[i] = Math.toDegrees(q.delta); dr[i] = q.delta; cn[i] = q.cn; ch[i] = q.ch;
            }
            refCn = r.refCn;
            refCh = r.refCh;
            sine = r.cfg.motion == AerofoilStudy.Motion.SINE;
            freq = r.cfg.frequency;
            refName = "vortex lattice + Wagner";
            FinStudy3D.StaticResult st = statics3.get(key3(r.cfg));
            if (st != null) {
                int m = st.points.size();
                staticPolar = new double[2][m];
                for (int i = 0; i < m; i++) {
                    staticPolar[0][i] = st.points.get(i).deltaDeg;
                    staticPolar[1][i] = st.points.get(i).cn;
                }
            }
        } else return;
        int n = t.length;
        tEnd = t[n - 1] / 1000;
        timePlot.add("CN (CFD)", t, cn, PlotPanel.Kind.LINE);
        timePlot.add("CN (" + refName + ")", t, refCn, PlotPanel.Kind.LINE).dashed = true;
        timePlot.add("δ (rad)", t, dr, PlotPanel.Kind.LINE).width = 1.2f;
        chTimePlot.add("Ch (CFD)", t, ch, PlotPanel.Kind.LINE);
        chTimePlot.add("Ch (" + refName + ")", t, refCh, PlotPanel.Kind.LINE).dashed = true;
        int i0 = 0;
        if (sine) {
            double t1 = tEnd - 1 / freq;
            while (i0 < n - 1 && t[i0] / 1000 < t1) i0++;
        }
        loopPlot.add("CFD", java.util.Arrays.copyOfRange(d, i0, n), java.util.Arrays.copyOfRange(cn, i0, n), PlotPanel.Kind.LINE);
        loopPlot.add(refName, java.util.Arrays.copyOfRange(d, i0, n), java.util.Arrays.copyOfRange(refCn, i0, n),
                PlotPanel.Kind.LINE).dashed = true;
        if (staticPolar != null) loopPlot.add("Static polar", staticPolar[0], staticPolar[1], PlotPanel.Kind.LINE).width = 1f;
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
        for (Map.Entry<String, FinStudy3D.StaticResult> e : statics3.entrySet()) {
            FinStudy3D.StaticResult r = e.getValue();
            FinStudy3D.Config c = r.cfg;
            FinPlanform f = c.planform();
            double q = 0.5 * c.rho * c.velocity * c.velocity, S = f.area(), mac = f.mac();
            sb.append("STATIC  ").append(e.getKey()).append('\n');
            sb.append(String.format(Locale.ROOT, "  %s%n", c.describe()));
            sb.append(String.format(Locale.ROOT, "  %,d cells; planform %.0f mm² (tip cut at %.1f mm chord), MAC %.1f mm%n",
                    c.spec().cells(), S * 1e6, f.tipChord * 1000, mac * 1000));
            sb.append(String.format(Locale.ROOT, "  CNδ (±%.0f° fit)   %.3f /rad   (R² %.4f)%n", c.fitRangeDeg, r.cnDelta, r.fitR2));
            sb.append(String.format(Locale.ROOT, "  vortex lattice    %.3f /rad   (CFD %+.1f%%)%n", r.vlm.cnAlpha,
                    100 * (r.cnDelta / r.vlm.cnAlpha - 1)));
            sb.append(String.format(Locale.ROOT, "  Chδ about hinge   %.4f /rad   (VLM %.4f; on q S MAC, nose-up positive)%n",
                    r.chDelta, r.vlm.chAlpha));
            sb.append(String.format(Locale.ROOT, "  VLM centre of pressure: %.1f mm behind the hinge, z/H = %.3f%n",
                    r.vlm.xCp * 1000, r.vlm.zCp / (c.heightMm / 1000)));
            sb.append("   δ (deg)    CN     CN/VLM    CD       Ch    z_cp/H   N        N·mm\n");
            for (FinStudy3D.StaticPoint p : r.points) {
                if (p.deltaDeg < 0) continue;
                double lin = r.vlm.cnAlpha * Math.toRadians(p.deltaDeg);
                sb.append(String.format(Locale.ROOT, "  %6.2f  %7.4f  %7s  %7.4f  %7.4f  %6.3f  %6.3f  %7.2f%s%n", p.deltaDeg,
                        p.cn, Math.abs(lin) > 1e-9 ? String.format(Locale.ROOT, "%.3f", p.cn / lin) : "-", p.cd, p.ch,
                        p.zcp / (c.heightMm / 1000), p.cn * q * S, p.ch * q * S * mac * 1000,
                        p.unsteady ? "  shedding" : ""));
            }
            sb.append(String.format(Locale.ROOT, "  wall time %.1f min%n%n", r.wallMs / 60000.0));
        }
        FinStudy3D.DynamicResult d3 = dynamic3;
        if (d3 != null) {
            FinStudy3D.Config c = d3.cfg;
            sb.append("ACTIVE 3D  ").append(c.motion.name().toLowerCase(Locale.ROOT)).append(", ").append(c.describe()).append('\n');
            if (c.motion == AerofoilStudy.Motion.SINE) {
                sb.append(String.format(Locale.ROOT, "  %.1f ± %.1f deg at %.2f Hz%n", c.meanDeg, c.amplitudeDeg, c.frequency));
                sb.append(String.format(Locale.ROOT, "  |CN/δ| CFD %.3f /rad at %+.1f deg; VLM + Wagner %.3f /rad at %+.1f deg%n",
                        d3.cnAmplitude, d3.cnPhaseDeg, d3.refAmplitude, d3.refPhaseDeg));
            } else {
                sb.append(String.format(Locale.ROOT, "  CN rise time 10-90%% %.2f ms, overshoot %.1f%%%n", d3.riseTime * 1000,
                        d3.overshoot * 100));
            }
            double peak = 0;
            for (FinSolver3D.Sample q0 : d3.samples) peak = Math.max(peak, Math.abs(q0.ch));
            FinPlanform f = c.planform();
            double q = 0.5 * c.rho * c.velocity * c.velocity;
            sb.append(String.format(Locale.ROOT, "  peak |Ch| %.4f = %.2f N·mm at the hinge%n", peak,
                    peak * q * f.area() * f.mac() * 1000));
            sb.append(String.format(Locale.ROOT, "  wall time %.1f min%n", d3.wallMs / 60000.0));
        }
        if (sb.length() > 0) summary.setText(sb.toString());
        summary.setCaretPosition(0);
    }

    // ------------------------------------------------------------------------------------------------ field

    private FinMesh3D frameMesh3D;

    private void showFrames3D(String name, FinMesh3D mesh, List<float[]> f) {
        addRun(new FieldRun(name, null, mesh, f));
    }

    private void showFrames(String name, OMesh2D mesh, List<float[]> f) {
        addRun(new FieldRun(name, mesh, null, f));
    }

    /** Adds a finished run to the picker and shows it; the oldest run drops off past {@link #KEEP_RUNS}. */
    private void addRun(FieldRun r) {
        pickingRun = true;
        try {
            for (int i = runModel.getSize() - 1; i >= 0; i--)
                if (runModel.getElementAt(i).name().equals(r.name())) runModel.removeElementAt(i);
            runModel.insertElementAt(r, 0);
            while (runModel.getSize() > KEEP_RUNS) runModel.removeElementAt(runModel.getSize() - 1);
            runModel.setSelectedItem(r);
        } finally {
            pickingRun = false;
        }
        view(r);
    }

    /** Puts one run's frames in the viewer, switching between the 2D section view and the 3D fin view as needed. */
    private void view(FieldRun r) {
        boolean three = r.mesh3d() != null;
        boolean wasPlaying = playTimer.isRunning();
        playTimer.stop();
        frameMesh = three ? null : r.mesh2d();
        frameMesh3D = three ? r.mesh3d() : null;
        frames = r.frames();
        if (three) field3d.mesh = r.mesh3d();
        else fieldView.mesh = r.mesh2d();
        fieldCards.show(fieldCardPanel, three ? plane3d.getSelectedIndex() == 0 ? "scene" : "3d" : "2d");
        grid.setEnabled(!three);
        resetView.setEnabled(!three);
        plane3d.setEnabled(three);
        frameSlider.setMaximum(Math.max(0, frames.size() - 1));
        // A switch while playing keeps playing the new run from its start; otherwise show the last frame.
        frameSlider.setValue(wasPlaying ? 0 : frames.size() - 1);
        showFrame();
        if (wasPlaying && frames.size() > 1) playTimer.start();
        else play.setText("Play");
    }

    private void showFrame() {
        if (!frames.isEmpty() && frameMesh3D != null) {
            int k = Math.max(0, Math.min(frames.size() - 1, frameSlider.getValue()));
            float[] fr = frames.get(k);
            field3d.frame = fr;
            boolean whole = plane3d.getSelectedIndex() == 0;
            fieldCards.show(fieldCardPanel, whole ? "scene" : "3d");
            if (whole) scene3d.set(frameMesh3D, fr, fieldQuantity.getSelectedIndex());
            field3d.plane = Math.max(0, plane3d.getSelectedIndex() - 1);
            field3d.quantity = fieldQuantity.getSelectedIndex();
            frameLabel.setText(String.format(Locale.ROOT, "frame %d/%d   t = %.2f ms   δ = %+.2f°   CN = %+.4f   Ch = %+.4f",
                    k + 1, frames.size(), fr[0] * 1000, Math.toDegrees(fr[1]), fr[2], fr[3]));
            field3d.repaint();
            return;
        }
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
        if (!statics3.isEmpty() && (is3D() || statics.isEmpty())) {
            StringBuilder sb = new StringBuilder();
            for (FinStudy3D.StaticResult r : statics3.values()) sb.append(FinStudy3D.staticCsv(r)).append('\n');
            save("finlab_3d_static_polar.csv", sb.toString());
            return;
        }
        if (statics.isEmpty()) {
            error("Run a static sweep first.");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (AerofoilStudy.StaticResult r : statics.values()) sb.append(AerofoilStudy.staticCsv(r)).append('\n');
        save("finlab_2d_static_polar.csv", sb.toString());
    }

    private void exportDynamic() {
        if (dynamic3 != null) {
            save("finlab_3d_" + dynamic3.cfg.motion.name().toLowerCase(Locale.ROOT) + ".csv", FinStudy3D.dynamicCsv(dynamic3));
            return;
        }
        if (dynamic == null) {
            error("Run an active motion first.");
            return;
        }
        save("finlab_" + dynamic.cfg.motion.name().toLowerCase(Locale.ROOT) + ".csv", AerofoilStudy.dynamicCsv(dynamic));
    }

    private void save(String name, String text) {
        File dir = new File(new File(AppConfig.appDir(), "OpenRocket"), "FinLab");
        dir.mkdirs();
        File out = com.arc.sim.Dialogs.chooseSave(this, new File(dir, name));
        if (out == null) return;
        try {
            Files.writeString(out.toPath(), text, StandardCharsets.UTF_8);
            host.log("Wrote " + out.getPath() + "\n");
            if (com.arc.sim.Dialogs.sink(this) != null) com.arc.sim.Dialogs.open(this, out);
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
        com.arc.sim.Dialogs.message(this, msg, "Fin Lab", JOptionPane.WARNING_MESSAGE);
    }
}
