package com.arc.sim.cfd;

import com.arc.sim.AppConfig;
import com.arc.sim.OutputNaming;
import com.arc.sim.ProgressListener;

import javax.swing.BorderFactory;
import javax.swing.Box;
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
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.Locale;

/**
 * The CFD tab: a fast panel / boundary-layer / vortex-lattice solver, a finite-volume solver written in the style of
 * OpenFOAM's simpleFoam (and able to write and read OpenFOAM case files), a flow-field viewer, plots, fin design
 * sweeps and a PDF report. It reads the rocket from a .ork file and never changes the other engines.
 */
public final class CfdPanel extends JPanel {

    /** What the CFD tab needs from the main window: the shared job runner (progress bar, cancel) and the log. */
    public interface Host {
        void run(String name, Task task);

        void log(String text);

        /** Where a finished run leaves what it means, for Skye. */
        default com.arc.sim.Findings findings() {
            return com.arc.sim.Findings.loose();
        }

        /**
         * A finite-volume run. The window runs it right here; the web server may send it to a worker (the Mac) and
         * calls {@code apply} with what comes back.
         */
        default void runFv(FvJob job, CfdStudy study, Consumer<FvJob.Answer> apply) {
            run(job.name(), listener -> apply.accept(job.run(study, this::log, listener)));
        }
    }

    public interface Task {
        void run(ProgressListener listener) throws Exception;
    }

    private final Host host;
    private CfdStudy study;

    // Inputs
    private final JTextField orkField = new JTextField(12);
    private final JLabel rocketInfo = new JLabel("No rocket loaded.");
    private final JSpinner velocity = spinner(50, 5, 250, 1);
    private final JSpinner altitude = spinner(30, -100, 5000, 10);
    private final JSpinner temperature = spinner(15, -40, 50, 1);
    private final JSpinner aoa = spinner(4, 0, 20, 0.5);
    private final JSpinner machMax = spinner(0.5, 0.1, 0.8, 0.05);
    private final JSpinner roughness = spinner(150, 0, 1000, 5);
    private final JComboBox<String> transition = new JComboBox<>(new String[]{"Fully turbulent (printed surface)", "Natural transition"});
    private final JComboBox<CfdStudy.Density> density = new JComboBox<>(CfdStudy.Density.values());
    private final JSpinner yPlus = spinner(1.0, 0.3, 5, 0.1);
    private final JSpinner maxIter = new JSpinner(new SpinnerNumberModel(8000, 200, 50000, 500));
    private final JComboBox<String> scheme = new JComboBox<>(new String[]{"Second order (linearUpwind)", "First order (upwind)"});
    private final JComboBox<String> algorithm = new JComboBox<>(new String[]{"SIMPLEC (consistent)", "SIMPLE"});
    private final JCheckBox writeCase = new JCheckBox("Write the OpenFOAM case and read the controls back from it", true);
    private final JTextField caseDirField = new JTextField(8);
    private final JSpinner exportAoa = spinner(0, 0, 20, 1);
    private final JComboBox<String> fvModel = new JComboBox<>(new String[]{"Axisymmetric body + fin section (minutes)",
            "Full 3D, fins in the mesh (hours)"});
    private final JSpinner aoa3d = spinner(0, 0, 10, 0.5);
    private final JComboBox<String> roll3d = new JComboBox<>(new String[]{"A fin in the pitch plane (+)", "Pitch plane between fins (×)"});
    private final JLabel estimate3d = new JLabel(" ");
    private final JSpinner refinement = new JSpinner(new SpinnerNumberModel(3, 1, 6, 1));

    // Views
    private final FieldView fieldView = new FieldView();
    private final SurfaceView3D surface3d = new SurfaceView3D();
    private final CrossSectionView crossView = new CrossSectionView();
    private final JComboBox<FlowField.Quantity> crossQuantity = new JComboBox<>(FlowField.Quantity.values());
    private final javax.swing.JSlider crossSlider = new javax.swing.JSlider(0, 1000, 800);
    private final JLabel crossLabel = new JLabel(" ");
    private final JComboBox<FlowField.Quantity> quantity = new JComboBox<>(FlowField.Quantity.values());
    private final PlotPanel cpPlot = new PlotPanel().title("Surface pressure coefficient").labels("x from nose tip (m)", "Cp").invertY(true)
            .emptyText("Run an analysis to plot Cp along the body.");
    private final PlotPanel cfPlot = new PlotPanel().title("Skin friction coefficient").labels("x from nose tip (m)", "Cf")
            .emptyText("Run an analysis to plot Cf along the body.");
    private final PlotPanel cdMachPlot = new PlotPanel().title("Drag coefficient vs Mach (fast solver)").labels("Mach", "Cd");
    private final PlotPanel breakdownPlot = new PlotPanel().title("Drag breakdown at the analysis speed").labels("", "Cd")
            .bars(new String[]{"Body friction", "Base", "Fins", "Other", "Total"});
    private final PlotPanel cnPlot = new PlotPanel().title("Normal force and centre of pressure vs angle of attack")
            .labels("Angle of attack (deg)", "CN  /  Xcp (calibers from nose)");
    private final PlotPanel convergencePlot = new PlotPanel().title("Finite-volume residuals").labels("Iteration", "Normalised residual").logY(true)
            .emptyText("Run the finite-volume solver to see convergence.");
    private final PlotPanel cdHistoryPlot = new PlotPanel().title("Body drag coefficient history").labels("Iteration", "Cd");
    private final JTextArea summary = new JTextArea();

    // Fin sweep
    private final JSpinner[] sweepMin = new JSpinner[4], sweepMax = new JSpinner[4], sweepSteps = new JSpinner[4];
    private final JCheckBox count3 = new JCheckBox("3 fins"), count4 = new JCheckBox("4 fins", true);
    private final JSpinner targetApogee = spinner(243.84, 10, 3000, 1);
    private final JSpinner minMargin = spinner(1.0, 0, 5, 0.1), maxMargin = spinner(3.0, 0.5, 8, 0.1);
    private final JComboBox<String> rankBy = new JComboBox<>(new String[]{"Closest to target apogee", "Lowest drag", "Highest apogee"});
    private final SweepModel sweepModel = new SweepModel();
    private final JTable sweepTable = new JTable(sweepModel);
    private final PlotPanel sweepPlot = new PlotPanel().title("Fin designs: drag vs stability (colour = apogee)")
            .labels("Launch stability margin (calibers)", "Cd").colourLabel("Apogee (m)").emptyText("Run a fin sweep.");

    // Latest results
    private FastAero.Result fastResult;
    private List<double[]> dragTable;
    private CfdStudy.FvRun fvRun;
    private CfdStudy.Fv3Run fv3Run;
    private boolean flowFrom3d;
    private double orApogee = Double.NaN;
    private CfdStudy.Flight fastFlight;

    public CfdPanel(Host host) {
        super(new BorderLayout());
        this.host = host;
        setBorder(new EmptyBorder(8, 8, 8, 8));
        bind("cfd.orkFile", orkField);
        bind("cfd.caseDir", caseDirField);
        bind("cfd.velocity", velocity);
        bind("cfd.altitude", altitude);
        bind("cfd.temperature", temperature);
        bind("cfd.aoa", aoa);
        bind("cfd.machMax", machMax);
        bind("cfd.yPlus", yPlus);
        bind("cfd.maxIter", maxIter);
        bind("cfd.targetApogee", targetApogee);
        bind("cfd.aoa3d", aoa3d);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, controls(), views());
        split.setResizeWeight(0);
        split.setDividerLocation(400);
        add(split, BorderLayout.CENTER);
        summary.setEditable(false);
        summary.setLineWrap(true);
        summary.setWrapStyleWord(true);
        summary.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        summary.setText("Load a rocket, then run the fast analysis (seconds) or the finite-volume solver (minutes).");
        fvModel.addActionListener(e -> updateEstimate());
        density.addActionListener(e -> updateEstimate());
        roll3d.addActionListener(e -> updateEstimate());
        aoa3d.addChangeListener(e -> updateEstimate());
        maxIter.addChangeListener(e -> updateEstimate());
        yPlus.addChangeListener(e -> updateEstimate());
        updateEstimate();
    }

    /**
     * Cell count, memory and a rough run time for the 3D model, from about 5 microseconds of one core per cell and
     * iteration (measured on the ARC V2 sector mesh).
     */
    private void updateEstimate() {
        boolean three = fvModel.getSelectedIndex() == 1;
        aoa3d.setEnabled(three);
        roll3d.setEnabled(three && num(aoa3d) > 0);
        if (!three) {
            estimate3d.setText(" ");
            return;
        }
        if (study == null) {
            estimate3d.setText("<html><body style='width:250px'>Load a rocket to see the 3D mesh size and run time.</body></html>");
            return;
        }
        try {
            Atmosphere atm = atmosphere();
            boolean half = num(aoa3d) > 0;
            long[] e = study.estimate3d(num(velocity), atm.kinematicViscosity, (CfdStudy.Density) density.getSelectedItem(),
                    num(yPlus), half, roll3d.getSelectedIndex() == 1);
            int cores = com.arc.sim.CpuLimit.cores();
            double perIt = e[0] * 5e-6 / cores;
            double hours = perIt * ((Number) maxIter.getValue()).intValue() / 3600;
            double maxGb = Runtime.getRuntime().maxMemory() / 1e9;
            estimate3d.setText(String.format(Locale.ROOT, "<html><body style='width:250px'>%s: about %.2f million cells, %.1f GB "
                            + "(Java may use %.1f GB), roughly %.1f s per iteration on %d cores, so up to %.1f h for the iteration "
                            + "limit. Runs often stop sooner once the forces settle.%s</body></html>",
                    half ? "Half rocket" : "One-fin sector", e[0] / 1e6, e[1] / 1e9, maxGb, perIt, cores, hours,
                    e[1] > 0.9 * maxGb * 1e9 ? " <b>Not enough memory: pick a coarser mesh or start Arc-Sim with more.</b>" : ""));
        } catch (Exception ex) {
            estimate3d.setText(" ");
        }
    }

    // ------------------------------------------------------------------------------------------------ layout

    /** Column that always fits the scroll pane's width, so long rows wrap instead of hiding values off-screen. */
    private static final class WidthTrackingPanel extends JPanel implements javax.swing.Scrollable {
        @Override
        public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }

        @Override
        public int getScrollableUnitIncrement(java.awt.Rectangle r, int o, int d) { return 16; }

        @Override
        public int getScrollableBlockIncrement(java.awt.Rectangle r, int o, int d) { return 160; }

        @Override
        public boolean getScrollableTracksViewportWidth() { return true; }

        @Override
        public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private JComponent controls() {
        JPanel p = new WidthTrackingPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        Form rocket = new Form("Rocket");
        JButton browse = new JButton("Browse...");
        browse.addActionListener(e -> chooseFile(orkField, "ork", "OpenRocket files (*.ork)", false));
        JButton template = new JButton(com.arc.sim.lib.DefaultRocket.ID);
        template.setToolTipText("Use the default rocket, MOD3C with its CAD masses, 50 mm fins and an F20W-4");
        template.addActionListener(e -> {
            try {
                orkField.setText(com.arc.sim.lib.Designs.extract(com.arc.sim.lib.DefaultRocket.design()).getPath());
                loadRocket();
            } catch (Exception ex) {
                error("Could not write the default rocket: " + ex.getMessage());
            }
        });
        JPanel fileRow = new JPanel(new BorderLayout(4, 0));
        fileRow.add(orkField, BorderLayout.CENTER);
        JPanel fb = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        fb.add(browse);
        fb.add(template);
        fileRow.add(fb, BorderLayout.EAST);
        rocket.row("File", fileRow);
        JButton load = new JButton("Load Rocket");
        load.addActionListener(e -> loadRocket());
        rocket.row("", load);
        rocketInfo.setFont(rocketInfo.getFont().deriveFont(11f));
        rocket.row("", rocketInfo);
        p.add(rocket.panel);

        Form cond = new Form("Flight condition");
        cond.row("Airspeed (m/s)", velocity);
        cond.row("Altitude above sea level (m)", altitude);
        cond.row("Temperature (°C)", temperature);
        cond.row("Angle of attack for CN plot (deg)", aoa);
        cond.row("Highest Mach for the drag curve", machMax);
        p.add(cond.panel);

        Form surf = new Form("Surface");
        surf.row("Roughness, sand-grain (µm)", roughness);
        surf.row("Boundary layer", transition);
        surf.hint("Roughness defaults to the finish set in the .ork (Unfinished = 150 µm). FDM layer lines usually trip "
                + "the boundary layer, so fully turbulent is the safer default for printed rockets.");
        p.add(surf.panel);

        Form fast = new Form("Fast solver");
        fast.hint("Source panels with a boundary-layer march on the body, vortex lattice on the fins. Seconds.");
        JButton runFast = primary(new JButton("Run Fast Analysis"));
        runFast.addActionListener(e -> runFast());
        fast.row("", runFast);
        p.add(fast.panel);

        Form fv = new Form("Finite-volume solver");
        fv.hint("SIMPLE / SIMPLEC with Spalart-Allmaras on a body-fitted mesh. Axisymmetric: the body, then a planar run of "
                + "the fin section (minutes). Full 3D: the body-fitted mesh swept around the axis with every fin as solid cells "
                + "at its real section; at 0° it solves one fin's symmetric sector, at an angle of attack the half rocket "
                + "(hours, all CPU cores). The Cancel button stops either.");
        fv.row("Model", fvModel);
        fv.row("3D angle of attack (deg)", aoa3d);
        fv.row("3D fin roll (angle of attack only)", roll3d);
        estimate3d.setFont(estimate3d.getFont().deriveFont(11f));
        fv.row("", estimate3d);
        fv.row("Mesh", density);
        density.setSelectedItem(CfdStudy.Density.MEDIUM);
        fv.row("Wall y+ target", yPlus);
        fv.row("Iterations (max)", maxIter);
        javax.swing.JCheckBox fastBox = new javax.swing.JCheckBox("Fast solver: warm start, stop when settled", com.arc.sim.Resolution.fastCfd());
        fastBox.setToolTipText("<html>Starts from a coarse-mesh solve, the axisymmetric flow (3D) or the nearest stored run of this rocket,<br>"
                + "and stops once four 300-iteration windows of Cd agree to 0.1%. Usually reaches the settled answer in far<br>"
                + "fewer iterations. Off: free-stream start and the original stop, the same numbers as before.<br>"
                + "Web runs follow the Hosting tab's \"Web runs stop when converged\" instead.</html>");
        fastBox.addActionListener(e -> com.arc.sim.Resolution.setAppFastCfd(fastBox.isSelected()));
        fv.row("", fastBox);
        fv.row("Convection", scheme);
        fv.row("Pressure-velocity", algorithm);
        fv.row("", writeCase);
        JPanel caseRow = new JPanel(new BorderLayout(4, 0));
        caseRow.add(caseDirField, BorderLayout.CENTER);
        JButton caseBrowse = new JButton("...");
        caseBrowse.addActionListener(e -> chooseFile(caseDirField, null, null, true));
        caseRow.add(caseBrowse, BorderLayout.EAST);
        fv.row("Case folder (blank = OpenRocket/CFD)", caseRow);
        JButton runFv = primary(new JButton("Run Finite Volume"));
        runFv.addActionListener(e -> runFiniteVolume());
        fv.row("", runFv);
        JButton useDrag = new JButton("Use This Drag in Flights");
        useDrag.setToolTipText("<html>Saves the last finite-volume Cd (3D: at 0 deg only) against OpenRocket's own Cd at that speed,<br>"
                + "beside the rocket file. Every engine's flights then scale OpenRocket's drag by CFD / OpenRocket at their Mach<br>"
                + "(interpolated between the speeds you have run). A drag factor fitted to a flight log still wins.</html>");
        useDrag.addActionListener(e -> useDragInFlights());
        fv.row("", useDrag);
        JButton meshStudy = new JButton("Mesh Study (2D: coarse, medium, fine)");
        meshStudy.setToolTipText("<html>Solves the body and fin section on all three meshes with the fast solver, then extrapolates Cd<br>"
                + "to zero cell size and gives the fine mesh's error band (grid convergence index, Celik et al. 2008).</html>");
        meshStudy.addActionListener(e -> runMeshStudy());
        fv.row("", meshStudy);
        p.add(fv.panel);

        Form of = new Form("OpenFOAM export");
        of.hint("Writes a case you can run in OpenFOAM v1912 or later (Linux, WSL, or the opencfd Docker image).");
        of.row("3D angle of attack (deg)", exportAoa);
        of.row("3D surface refinement level", refinement);
        JButton ex2 = new JButton("Export 2D Wedge Case");
        ex2.addActionListener(e -> exportCase(false));
        JButton ex3 = new JButton("Export 3D snappyHexMesh Case");
        ex3.addActionListener(e -> exportCase(true));
        JPanel exRow = new JPanel(new GridLayout(2, 1, 0, 4));
        exRow.add(ex2);
        exRow.add(ex3);
        of.row("", exRow);
        p.add(of.panel);

        Form rep = new Form("Report");
        JButton pdf = primary(new JButton("Generate PDF Report"));
        pdf.addActionListener(e -> report());
        rep.row("", pdf);
        p.add(rep.panel);
        p.add(Box.createVerticalGlue());

        JScrollPane sp = new JScrollPane(p);
        sp.setBorder(null);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        sp.setMinimumSize(new Dimension(320, 200));
        sp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        return sp;
    }

    private JComponent views() {
        JTabbedPane tabs = new JTabbedPane();

        JPanel flow = new JPanel(new BorderLayout());
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        bar.add(new JLabel("Show"));
        bar.add(quantity);
        quantity.addActionListener(e -> fieldView.setQuantity((FlowField.Quantity) quantity.getSelectedItem()));
        JCheckBox stream = new JCheckBox("Streamlines", true);
        stream.addActionListener(e -> fieldView.setStreamlines(stream.isSelected()));
        JCheckBox meshBox = new JCheckBox("Mesh lines");
        meshBox.addActionListener(e -> fieldView.setMeshVisible(meshBox.isSelected()));
        JCheckBox contourBox = new JCheckBox("Contours", true);
        contourBox.addActionListener(e -> fieldView.setContours(contourBox.isSelected()));
        bar.add(stream);
        bar.add(contourBox);
        bar.add(meshBox);
        bar.add(new JLabel("   Zoom"));
        String[] presets = {"Whole Rocket", "Nose", "Base & Wake"};
        for (int k = 0; k < presets.length; k++) {
            final int which = k;
            JButton zb = new JButton(presets[k]);
            zb.setMargin(new Insets(1, 6, 1, 6));
            zb.addActionListener(e -> fieldView.zoomPreset(which));
            bar.add(zb);
        }
        flow.add(bar, BorderLayout.NORTH);
        flow.add(fieldView, BorderLayout.CENTER);
        tabs.addTab("Flow Field", flow);
        tabs.addTab("3D Surface", surface3d);
        tabs.addTab("Cross Section", crossSectionTab());

        JPanel surface = new JPanel(new GridLayout(2, 1, 0, 6));
        surface.add(cpPlot);
        surface.add(cfPlot);
        tabs.addTab("Surface", surface);

        JPanel aero = new JPanel(new GridLayout(2, 2, 6, 6));
        aero.add(cdMachPlot);
        aero.add(breakdownPlot);
        aero.add(cnPlot);
        JScrollPane sum = new JScrollPane(summary);
        sum.setBorder(BorderFactory.createTitledBorder("Summary"));
        aero.add(sum);
        tabs.addTab("Drag & Stability", aero);

        JPanel conv = new JPanel(new GridLayout(2, 1, 0, 6));
        conv.add(convergencePlot);
        conv.add(cdHistoryPlot);
        tabs.addTab("Convergence", conv);

        tabs.addTab("Fin Sweep", finSweepTab());
        return tabs;
    }

    private JComponent crossSectionTab() {
        JPanel p = new JPanel(new BorderLayout());
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        bar.add(new JLabel("Show"));
        bar.add(crossQuantity);
        crossQuantity.addActionListener(e -> crossView.setQuantity((FlowField.Quantity) crossQuantity.getSelectedItem()));
        JCheckBox arrows = new JCheckBox("Crossflow arrows", true);
        arrows.addActionListener(e -> crossView.setArrows(arrows.isSelected()));
        bar.add(arrows);
        bar.add(new JLabel("   Station"));
        crossSlider.setPreferredSize(new Dimension(260, crossSlider.getPreferredSize().height));
        crossSlider.addChangeListener(e -> {
            if (study == null) return;
            double x = crossSlider.getValue() / 1000.0 * 1.25 * study.body.length;
            crossView.setStationX(x);
            crossLabel.setText(String.format(Locale.ROOT, "x = %.0f mm", crossView.stationX() * 1000));
        });
        bar.add(crossSlider);
        bar.add(crossLabel);
        p.add(bar, BorderLayout.NORTH);
        p.add(crossView, BorderLayout.CENTER);
        return p;
    }

    private JComponent finSweepTab() {
        String[] names = {"Root chord (mm)", "Tip chord (mm)", "Span (mm)", "Sweep (mm)"};
        double[][] dflt = {{100, 150, 3}, {40, 80, 3}, {55, 95, 5}, {30, 70, 3}};
        JPanel grid = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 4, 2, 4);
        c.anchor = GridBagConstraints.WEST;
        String[] heads = {"", "From", "To", "Steps"};
        for (int k = 0; k < 4; k++) {
            c.gridx = k;
            c.gridy = 0;
            grid.add(new JLabel(heads[k]), c);
        }
        for (int r = 0; r < 4; r++) {
            sweepMin[r] = spinner(dflt[r][0], 0, 1000, 1);
            sweepMax[r] = spinner(dflt[r][1], 0, 1000, 1);
            sweepSteps[r] = new JSpinner(new SpinnerNumberModel((int) dflt[r][2], 1, 30, 1));
            bind("cfd.sweep" + r + ".min", sweepMin[r]);
            bind("cfd.sweep" + r + ".max", sweepMax[r]);
            bind("cfd.sweep" + r + ".steps", sweepSteps[r]);
            c.gridy = r + 1;
            c.gridx = 0;
            grid.add(new JLabel(names[r]), c);
            c.gridx = 1;
            grid.add(sweepMin[r], c);
            c.gridx = 2;
            grid.add(sweepMax[r], c);
            c.gridx = 3;
            grid.add(sweepSteps[r], c);
        }
        JPanel opts = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        opts.add(count3);
        opts.add(count4);
        opts.add(new JLabel("Target apogee (m)"));
        opts.add(targetApogee);
        opts.add(new JLabel("Margin (cal) from"));
        opts.add(minMargin);
        opts.add(new JLabel("to"));
        opts.add(maxMargin);
        opts.add(new JLabel("Rank by"));
        opts.add(rankBy);
        JButton run = primary(new JButton("Run Fin Sweep"));
        run.addActionListener(e -> runSweep());
        JButton save = new JButton("Save Selected Design as .ork...");
        save.addActionListener(e -> saveSelectedDesign());
        opts.add(run);
        opts.add(save);
        JPanel top = new JPanel(new BorderLayout());
        top.add(grid, BorderLayout.WEST);
        JLabel note = new JLabel("<html><body style='width:360px'>Each design is scored with the fast solver: drag curve, "
                + "normal force and CP, launch and burnout stability margin (fin mass scaled by volume from the loaded fin set), "
                + "and a vertical 1-DOF flight with the rocket's motor and the CFD drag curve. Designs outside the margin "
                + "band are listed but ranked last.</body></html>");
        note.setFont(note.getFont().deriveFont(11f));
        top.add(note, BorderLayout.CENTER);
        top.add(opts, BorderLayout.SOUTH);
        sweepTable.setAutoCreateRowSorter(false);
        sweepTable.setRowSorter(new TableRowSorter<>(sweepModel));
        sweepTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        sweepTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (int k = 0; k < sweepModel.getColumnCount(); k++) {
            sweepTable.getColumnModel().getColumn(k).setPreferredWidth(k <= 1 ? 44 : 78);
        }
        sweepTable.getSelectionModel().addListSelectionListener(e -> highlightSelected());
        JSplitPane lower = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(sweepTable), sweepPlot);
        lower.setResizeWeight(0.55);
        JPanel p = new JPanel(new BorderLayout(0, 6));
        p.add(top, BorderLayout.NORTH);
        p.add(lower, BorderLayout.CENTER);
        return p;
    }

    // ------------------------------------------------------------------------------------------------ actions

    private boolean ensureLoaded() {
        File f = new File(orkField.getText().trim());
        if (study != null && study.orkFile.equals(f)) return true;
        if (!f.isFile()) {
            error("Pick a rocket .ork file first (or click MOD3C-CAD).");
            return false;
        }
        return loadRocket();
    }

    private boolean loadRocket() {
        File f = new File(orkField.getText().trim());
        if (!f.isFile()) {
            error("Rocket file not found: " + f);
            return false;
        }
        try {
            study = new CfdStudy(f);
            roughness.setValue(Math.round(study.finishRoughness * 1e6 * 10) / 10.0);
            rocketInfo.setText("<html><body style='width:250px'>" + escape(study.summary()) + "</body></html>");
            host.log("CFD: loaded " + study.summary() + "\n");
            fastResult = null;
            fvRun = null;
            fv3Run = null;
            flowFrom3d = false;
            fieldView.setField(null, study.body);
            crossView.setField(null);
            updateEstimate();
            sweepModel.set(new ArrayList<>());
            return true;
        } catch (Exception ex) {
            error("Could not load the rocket: " + ex.getMessage());
            return false;
        }
    }

    private Atmosphere atmosphere() {
        double alt = num(altitude);
        double isaT = 288.15 - 0.0065 * alt;
        return new Atmosphere(alt, num(temperature) + 273.15 - isaT);
    }

    private boolean tripped() {
        return transition.getSelectedIndex() == 0;
    }

    private void runFast() {
        if (!ensureLoaded()) return;
        double v = num(velocity), ks = num(roughness) * 1e-6, mMax = num(machMax);
        Atmosphere atm = atmosphere();
        boolean trip = tripped();
        host.run("CFD fast analysis", listener -> {
            long t0 = System.currentTimeMillis();
            FastAero fa = study.fast(ks, trip, null);
            FastAero.Result r = fa.analyse(v, atm);
            List<double[]> table = CfdStudy.dragCurve(fa, atm, mMax, 24);
            CfdStudy.Flight fl = study.flight(table, 0, num(altitude), atm.temperature - (288.15 - 0.0065 * num(altitude)));
            double orAp = study.openRocketApogee(num(temperature), atm.pressure / 100);
            listener.onProgress(1, 1, 0);
            host.log(String.format(Locale.ROOT, "CFD fast: Cd %.4f at %.1f m/s (Mach %.3f, Re %.2e); CNα %.2f /rad, Xcp %.1f mm; "
                            + "apogee %.1f m with the CFD drag curve (OpenRocket: %.1f m). %.1f s.%n",
                    r.cd, v, r.mach, r.reynoldsL, r.cnAlpha, r.xcp * 1000, fl.apogee, orAp,
                    (System.currentTimeMillis() - t0) / 1000.0));
            for (String n : r.notes) host.log("  " + n + "\n");
            host.findings().add(() -> com.arc.sim.Interpret.cfd(study.orkFile, r, fl.apogee, orAp));
            SwingUtilities.invokeLater(() -> {
                fastResult = r;
                dragTable = table;
                fastFlight = fl;
                orApogee = orAp;
                refreshPlots();
            });
        });
    }

    private FvJob fvJob(boolean threeD) {
        FvJob j = new FvJob();
        j.threeD = threeD;
        j.velocity = num(velocity);
        j.altitudeM = num(altitude);
        j.temperatureOffsetK = num(temperature) + 273.15 - (288.15 - 0.0065 * num(altitude));
        j.density = (CfdStudy.Density) density.getSelectedItem();
        j.yPlus = num(yPlus);
        j.iterations = ((Number) maxIter.getValue()).intValue();
        j.secondOrder = scheme.getSelectedIndex() == 0;
        j.consistent = algorithm.getSelectedIndex() == 0;
        j.roughness = num(roughness) * 1e-6;
        if (threeD) {
            j.alphaDeg = num(aoa3d);
            j.rollBetween = roll3d.getSelectedIndex() == 1;
        }
        return j;
    }

    private void runFiniteVolume() {
        if (!ensureLoaded()) return;
        if (fvModel.getSelectedIndex() == 1) {
            runFiniteVolume3d();
            return;
        }
        FvJob job = fvJob(false);
        if (writeCase.isSelected()) {
            String t = caseDirField.getText().trim();
            job.caseDir = t.isEmpty() ? OutputNaming.uniqueDir(study.orkFile,
                    OutputNaming.namedSubfolder(study.orkFile, "CFD"), "cfd") : new File(t);
        }
        if (fastResult == null) runFast();
        CfdStudy s = study;
        double fast = fastResult == null ? Double.NaN : fastResult.cd;
        host.runFv(job, s, a -> SwingUtilities.invokeLater(() -> {
            host.findings().add(() -> com.arc.sim.Interpret.cfd(s.orkFile, a.fv, a.resid, fast));
            if (study != s) return; // another rocket was loaded meanwhile
            fvRun = a.fv;
            flowFrom3d = false;
            fieldView.setField(a.fv.field, study.body);
            refreshPlots();
            showConvergence(a.resid, "Cd (body)");
        }));
    }

    private void runMeshStudy() {
        if (!ensureLoaded()) return;
        CfdStudy st = study;
        double v = num(velocity), yp = num(yPlus);
        Atmosphere atm = atmosphere();
        int it = ((Number) maxIter.getValue()).intValue();
        boolean second = scheme.getSelectedIndex() == 0;
        host.run("CFD finite volume mesh study", listener -> {
            CfdStudy.MeshStudy ms = st.runMeshStudy2d(v, atm, yp, it, second, 0, host::log, listener);
            host.findings().add(() -> com.arc.sim.Interpret.mesh(st.orkFile, ms));
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, ms.summary(), "Mesh Study", JOptionPane.INFORMATION_MESSAGE));
        });
    }

    private void useDragInFlights() {
        if (!ensureLoaded()) return;
        double cd = Double.NaN;
        if (flowFrom3d && fv3Run != null && Math.abs(fv3Run.alphaDeg) < 1e-9) cd = fv3Run.cd;
        else if (!flowFrom3d && fvRun != null) cd = fvRun.cd;
        if (!(cd > 0)) {
            JOptionPane.showMessageDialog(this, "Run a finite-volume solve first (3D at 0 deg angle of attack).", "Use This Drag in Flights",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        try {
            double v = num(velocity);
            Atmosphere atm = atmosphere();
            double cdOr = study.openRocketCd(v, atm);
            double k = study.useDragInFlights(v, atm, cd);
            String msg = String.format(java.util.Locale.ROOT, "At %.0f m/s (Mach %.3f): CFD Cd %.4f, OpenRocket Cd %.4f, so flights use "
                    + "%.3f x OpenRocket's drag at this Mach.%nSaved in %s.", v, v / atm.speedOfSound, cd, cdOr, k,
                    com.arc.sim.FlightCal.sidecar(study.orkFile).getName());
            host.log(msg + "\n");
            JOptionPane.showMessageDialog(this, msg, "Use This Drag in Flights", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Use This Drag in Flights", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void runFiniteVolume3d() {
        FvJob job = fvJob(true);
        if (fastResult == null) runFast();
        CfdStudy s = study;
        host.runFv(job, s, a -> SwingUtilities.invokeLater(() -> {
            host.findings().add(() -> com.arc.sim.Interpret.cfd(s.orkFile, a.fv3, a.resid));
            if (study != s) return;
            fv3Run = a.fv3;
            flowFrom3d = true;
            show3dField();
            refreshPlots();
            showConvergence(a.resid, "Cd (3D, whole rocket)");
        }));
    }

    /** Flow Field gets two meridian planes of the 3D run, the Cross Section tab the whole field. */
    private void show3dField() {
        Field3D f = fv3Run.field;
        String up, low;
        if (!f.halfModel) {
            up = "fin plane (fin shown solid)";
            low = String.format(Locale.ROOT, "plane between fins (%.0f°)", Math.toDegrees(f.thetaMax));
        } else {
            boolean finsInPlane = !fv3Run.rollBetween;
            up = "pitch plane, leeward side" + (finsInPlane ? " (fin shown solid)" : "");
            low = "pitch plane, windward side" + (finsInPlane ? " (fin shown solid)" : "");
        }
        fieldView.setFields(f.slice(0), f.slice(f.nk - 1), up, low, study.body);
        crossView.setField(f);
        if (study.fins != null) {
            double x = study.fins.rootLeadingEdgeX + 0.6 * study.fins.rootChord;
            crossSlider.setValue((int) Math.round(x / (1.25 * study.body.length) * 1000));
            crossView.setStationX(x);
            crossLabel.setText(String.format(Locale.ROOT, "x = %.0f mm", crossView.stationX() * 1000));
        }
    }

    private void showConvergence(List<double[]> resid, String cdLabel) {
        convergencePlot.clear();
        double[] it = new double[resid.size()], c1 = new double[resid.size()], c2 = new double[resid.size()],
                c3 = new double[resid.size()], cdh = new double[resid.size()];
        for (int k = 0; k < resid.size(); k++) {
            double[] r = resid.get(k);
            it[k] = r[0];
            c1[k] = r[1];
            c2[k] = r[2];
            c3[k] = r[3];
            cdh[k] = r[4];
        }
        convergencePlot.add("continuity", it, c1, PlotPanel.Kind.LINE);
        convergencePlot.add("momentum", it, c2, PlotPanel.Kind.LINE);
        convergencePlot.add("nuTilda", it, c3, PlotPanel.Kind.LINE);
        cdHistoryPlot.clear();
        cdHistoryPlot.add(cdLabel, it, cdh, PlotPanel.Kind.LINE);
    }

    private void exportCase(boolean threeD) {
        if (!ensureLoaded()) return;
        File parent = OutputNaming.namedSubfolder(study.orkFile, "CFD");
        File dir = OutputNaming.uniqueDir(study.orkFile, parent, threeD ? "openfoam3d" : "openfoam2d");
        double v = num(velocity);
        Atmosphere atm = atmosphere();
        host.run(threeD ? "Export OpenFOAM 3D case" : "Export OpenFOAM 2D case", listener -> {
            if (threeD) {
                study.export3dCase(dir, v, atm, num(exportAoa), ((Number) refinement.getValue()).intValue(),
                        ((Number) maxIter.getValue()).intValue());
            } else {
                study.exportWedgeCase(dir, v, atm, (CfdStudy.Density) density.getSelectedItem(), num(yPlus),
                        ((Number) maxIter.getValue()).intValue());
            }
            host.log("Wrote OpenFOAM case " + dir.getAbsolutePath() + " (see README.txt inside).\n");
            open(dir);
        });
    }

    private void runSweep() {
        if (!ensureLoaded()) return;
        if (study.fins == null) {
            error("This rocket has no trapezoidal fin set to sweep.");
            return;
        }
        double[][] range = new double[4][3];
        for (int r = 0; r < 4; r++) {
            range[r][0] = num(sweepMin[r]) / 1000;
            range[r][1] = num(sweepMax[r]) / 1000;
            range[r][2] = ((Number) sweepSteps[r].getValue()).intValue();
        }
        List<Integer> counts = new ArrayList<>();
        if (count3.isSelected()) counts.add(3);
        if (count4.isSelected()) counts.add(4);
        if (counts.isEmpty()) counts.add(study.fins.count);
        Atmosphere atm = atmosphere();
        double ks = num(roughness) * 1e-6, mMax = num(machMax), target = num(targetApogee), vel = num(velocity);
        double mLo = num(minMargin), mHi = num(maxMargin);
        boolean trip = tripped();
        int rank = rankBy.getSelectedIndex();
        double dT = atm.temperature - (288.15 - 0.0065 * num(altitude));
        host.run("CFD fin sweep", listener -> {
            List<FinSpec> designs = new ArrayList<>();
            double trailing = study.fins.rootLeadingEdgeX + study.fins.rootChord;
            for (int n : counts) {
                for (double rc : steps(range[0])) {
                    for (double tc : steps(range[1])) {
                        if (tc > rc) continue;
                        for (double sp : steps(range[2])) {
                            for (double sw : steps(range[3])) {
                                FinSpec f = study.fins.clone();
                                f.count = n;
                                f.rootChord = rc;
                                f.tipChord = tc;
                                f.span = sp;
                                f.sweep = sw;
                                f.rootLeadingEdgeX = trailing - rc;
                                designs.add(f);
                            }
                        }
                    }
                }
            }
            host.log("CFD fin sweep: " + designs.size() + " designs.\n");
            List<CfdStudy.FinDesign> out = new ArrayList<>();
            long t0 = System.currentTimeMillis();
            for (int k = 0; k < designs.size(); k++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("cancelled");
                out.add(study.evaluate(designs.get(k), atm, vel, ks, trip, num(altitude), dT, mMax));
                double per = (System.currentTimeMillis() - t0) / 1000.0 / (k + 1);
                listener.onProgress(k + 1, designs.size(), per * (designs.size() - k - 1));
            }
            Comparator<CfdStudy.FinDesign> score;
            if (rank == 0) score = Comparator.comparingDouble(d -> Math.abs(d.apogee - target));
            else if (rank == 1) score = Comparator.comparingDouble(d -> d.cd);
            else score = Comparator.comparingDouble(d -> -d.apogee);
            Comparator<CfdStudy.FinDesign> inBand = Comparator.comparingInt(d -> d.marginLaunch >= mLo && d.marginBurnout >= mLo
                    && d.marginLaunch <= mHi ? 0 : 1);
            out.sort(inBand.thenComparing(score));
            for (int k = 0; k < out.size(); k++) out.get(k).rank = k + 1;
            CfdStudy.FinDesign best = out.isEmpty() ? null : out.get(0);
            if (best != null) {
                host.log(String.format(Locale.ROOT, "Best: %s, Cd %.4f, margin %.2f / %.2f cal, apogee %.1f m.%n",
                        best.fins, best.cd, best.marginLaunch, best.marginBurnout, best.apogee));
            }
            host.findings().add(() -> com.arc.sim.Interpret.finSweep(study.orkFile, out));
            SwingUtilities.invokeLater(() -> {
                sweepModel.set(out);
                refreshSweepPlot();
            });
        });
    }

    private static double[] steps(double[] r) {
        int n = (int) r[2];
        double[] v = new double[n];
        for (int k = 0; k < n; k++) v[k] = n == 1 ? r[0] : r[0] + (r[1] - r[0]) * k / (n - 1);
        return v;
    }

    private void saveSelectedDesign() {
        int row = sweepTable.getSelectedRow();
        if (row < 0 || study == null) {
            error("Select a design in the table first.");
            return;
        }
        CfdStudy.FinDesign d = sweepModel.rows.get(sweepTable.convertRowIndexToModel(row));
        File out = OutputNaming.uniqueFile(study.orkFile, OutputNaming.namedSubfolder(study.orkFile, "CFD"), "fins", "ork");
        try {
            out.getParentFile().mkdirs();
            study.saveWithFins(d.fins, out);
            host.log("Saved " + out.getAbsolutePath() + " with " + d.fins + ".\n");
            com.arc.sim.Dialogs.message(this, "Saved " + out.getName() + " next to the other CFD output.", "Design saved",
                    JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception ex) {
            error("Could not save: " + ex.getMessage());
        }
    }

    private void report() {
        if (study == null || (fastResult == null && fvRun == null && fv3Run == null)) {
            error("Run at least the fast analysis first.");
            return;
        }
        File out = OutputNaming.uniqueFile(study.orkFile, OutputNaming.namedSubfolder(study.orkFile, "CFD"), "cfdreport", "pdf");
        try {
            out.getParentFile().mkdirs();
            CfdReport.write(out, this);
            host.log("Wrote " + out.getAbsolutePath() + "\n");
            open(out);
        } catch (Exception ex) {
            error("Could not write the report: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------------------------------------ views

    private void refreshPlots() {
        if (study == null) return;
        double[] bx = study.body.xs(), br = study.body.rs();
        cpPlot.clear();
        cfPlot.clear();
        cpPlot.silhouette(bx, br);
        cfPlot.silhouette(bx, br);
        if (fastResult != null) {
            cpPlot.add("Panel method", fastResult.sx, fastResult.cp, PlotPanel.Kind.LINE);
            cfPlot.add("Boundary-layer march", fastResult.sx, fastResult.cf, PlotPanel.Kind.LINE);
        }
        if (fvRun != null) {
            List<double[]> side = new ArrayList<>();
            for (double[] r : fvRun.surface) if (Math.abs(r[4]) < 0.9 || r[0] < 0.5 * study.body.length) side.add(r);
            side.sort(Comparator.comparingDouble(r -> r[0]));
            double[] x = new double[side.size()], cp = new double[side.size()], cf = new double[side.size()];
            for (int k = 0; k < side.size(); k++) {
                x[k] = side.get(k)[0];
                cp[k] = side.get(k)[2];
                cf[k] = side.get(k)[3];
            }
            cpPlot.add("Finite volume", x, cp, PlotPanel.Kind.LINE).dashed = true;
            cfPlot.add("Finite volume", x, cf, PlotPanel.Kind.LINE).dashed = true;
        }
        if (fv3Run != null) {
            double[][] line = meridianLine3d();
            if (line[0].length > 1) {
                String lab = fv3Run.halfModel ? "3D, windward meridian" : "3D, between fins";
                PlotPanel.Series a = cpPlot.add(lab, line[0], line[1], PlotPanel.Kind.LINE);
                a.dashed = true;
                a.colour = PlotPanel.PALETTE[2];
                PlotPanel.Series b = cfPlot.add(lab, line[0], line[2], PlotPanel.Kind.LINE);
                b.dashed = true;
                b.colour = PlotPanel.PALETTE[2];
            }
        }
        cpPlot.xRange(0.0, study.body.length).yRange(-0.6, 1.0);
        update3d();
        cfPlot.xRange(0.0, study.body.length).yRange(0.0, 0.012);

        cdMachPlot.clear();
        if (dragTable != null) {
            int n = dragTable.size();
            double[] m = new double[n], cd = new double[n], bf = new double[n], base = new double[n], fin = new double[n];
            for (int k = 0; k < n; k++) {
                double[] r = dragTable.get(k);
                m[k] = r[0];
                cd[k] = r[1];
                bf[k] = r[2];
                base[k] = r[3];
                fin[k] = r[4] + r[5];
            }
            cdMachPlot.add("Total", m, cd, PlotPanel.Kind.LINE);
            cdMachPlot.add("Body friction", m, bf, PlotPanel.Kind.LINE).dashed = true;
            cdMachPlot.add("Base", m, base, PlotPanel.Kind.LINE).dashed = true;
            cdMachPlot.add("Fins + other", m, fin, PlotPanel.Kind.LINE).dashed = true;
            cdMachPlot.yRange(0.0, null);
        }
        breakdownPlot.clear();
        if (fastResult != null) {
            breakdownPlot.add("Fast solver", new double[]{0, 1, 2, 3, 4}, new double[]{fastResult.cdBodyFriction, fastResult.cdBase,
                    fastResult.cdFinFriction + fastResult.cdFinPressure, fastResult.cdAppendages, fastResult.cd}, PlotPanel.Kind.BAR);
        }
        if (fvRun != null) {
            PlotPanel.Series s = breakdownPlot.add("Finite volume", new double[]{0, 1, 2, 3, 4},
                    new double[]{fvRun.cdBodyViscous + (fvRun.cdBodyPressure - fvRun.cdBodyBase), fvRun.cdBodyBase, fvRun.cdFins,
                            fvRun.cdAppendages, fvRun.cd}, PlotPanel.Kind.BAR);
            s.colour = PlotPanel.PALETTE[1];
        }
        if (fv3Run != null) {
            PlotPanel.Series s3 = breakdownPlot.add("Finite volume 3D", new double[]{0, 1, 2, 3, 4},
                    new double[]{fv3Run.caBody - fv3Run.caBase, fv3Run.caBase, fv3Run.caFins, fv3Run.cdAppendages, fv3Run.cdTotal},
                    PlotPanel.Kind.BAR);
            s3.colour = PlotPanel.PALETTE[2];
        }
        cnPlot.clear();
        if (fastResult != null) {
            FastAero fa = study.fast(num(roughness) * 1e-6, tripped(), null);
            int n = 41;
            double[] a = new double[n], cn = new double[n], xcp = new double[n];
            double cal = 2 * study.body.maxRadius;
            for (int k = 0; k < n; k++) {
                a[k] = 20.0 * k / (n - 1);
                double[] v = fa.normalForce(fastResult, Math.toRadians(a[k]));
                cn[k] = v[0];
                xcp[k] = v[1] / cal;
            }
            cnPlot.add("CN", a, cn, PlotPanel.Kind.LINE);
            cnPlot.add("Xcp (cal)", a, xcp, PlotPanel.Kind.LINE);
            cnPlot.add("CG launch (cal)", new double[]{0, 20}, new double[]{study.launchCg / cal, study.launchCg / cal}, PlotPanel.Kind.LINE).dashed = true;
            cnPlot.add("CG burnout (cal)", new double[]{0, 20}, new double[]{study.burnoutCg / cal, study.burnoutCg / cal}, PlotPanel.Kind.LINE).dashed = true;
            double[] at = fa.normalForce(fastResult, Math.toRadians(num(aoa)));
            cnPlot.marker(num(aoa), at[0]);
        }
        if (fv3Run != null && fv3Run.halfModel) {
            double cal = 2 * study.body.maxRadius;
            PlotPanel.Series a = cnPlot.add("3D CN", new double[]{fv3Run.alphaDeg}, new double[]{fv3Run.cn}, PlotPanel.Kind.SCATTER);
            a.colour = PlotPanel.PALETTE[2];
            PlotPanel.Series b = cnPlot.add("3D Xcp (cal)", new double[]{fv3Run.alphaDeg}, new double[]{fv3Run.xcp / cal},
                    PlotPanel.Kind.SCATTER);
            b.colour = PlotPanel.PALETTE[3];
        }
        summary.setText(summaryText());
        summary.setCaretPosition(0);
    }

    /** Colours the 3D view by Cp(x): the finite-volume surface when available, otherwise the panel method. */
    private void update3d() {
        if (flowFrom3d && fv3Run != null) {
            surface3d.setFlow(null);
            surface3d.setTriangles(wallTriangles(fv3Run), wallCp(fv3Run), "finite volume 3D, fins included", study.body.length);
            return;
        }
        double[] xs = null, cps = null;
        String src = null;
        if (fvRun != null) {
            List<double[]> side = new ArrayList<>();
            for (double[] r : fvRun.surface) if (Math.abs(r[4]) < 0.9) side.add(r);
            side.sort(Comparator.comparingDouble(r -> r[0]));
            xs = new double[side.size()];
            cps = new double[side.size()];
            for (int k = 0; k < side.size(); k++) {
                xs[k] = side.get(k)[0];
                cps[k] = side.get(k)[2];
            }
            src = "finite volume";
        } else if (fastResult != null) {
            xs = fastResult.sx;
            cps = fastResult.cp;
            src = "panel method";
        }
        if (xs == null || xs.length < 2) return;
        final double[] fx = xs, fc = cps;
        java.util.function.DoubleUnaryOperator cp = x -> {
            if (x <= fx[0]) return fc[0];
            if (x >= fx[fx.length - 1]) return fc[fc.length - 1];
            int k = java.util.Arrays.binarySearch(fx, x);
            if (k >= 0) return fc[k];
            k = -k - 1;
            double t = (x - fx[k - 1]) / (fx[k] - fx[k - 1]);
            return fc[k - 1] + t * (fc[k] - fc[k - 1]);
        };
        com.arc.sim.CadModel.Flat mesh = com.arc.sim.view.Scene3D.rocketMetres(study.geometry);
        surface3d.setFlow(fvRun != null ? fvRun.field : null);
        surface3d.setData(mesh, cp, src, study.body.length);
    }

    /** Wall quads of a 3D run as triangles (metres), repeated by symmetry into the full rocket. */
    static float[] wallTriangles(CfdStudy.Fv3Run run) {
        double[][] copies = run.field.copies();
        List<double[]> wall = run.wall;
        float[] out = new float[wall.size() * copies.length * 18];
        int o = 0;
        int[][] tris = {{0, 1, 2}, {0, 2, 3}};
        for (double[] cp : copies) {
            double cr = Math.cos(cp[0]), sr = Math.sin(cp[0]);
            boolean mirror = cp[1] > 0;
            for (double[] r : wall) {
                for (int[] t : tris) {
                    for (int q = 0; q < 3; q++) {
                        int v = t[mirror ? 2 - q : q];
                        double x = r[v * 3], y = r[v * 3 + 1], z = r[v * 3 + 2];
                        if (mirror) z = -z;
                        out[o++] = (float) x;
                        out[o++] = (float) (y * cr - z * sr);
                        out[o++] = (float) (y * sr + z * cr);
                    }
                }
            }
        }
        return out;
    }

    static float[] wallCp(CfdStudy.Fv3Run run) {
        int copies = run.field.copies().length;
        float[] cp = new float[run.wall.size() * copies * 2];
        int o = 0;
        for (int c = 0; c < copies; c++) {
            for (double[] r : run.wall) {
                cp[o++] = (float) r[12];
                cp[o++] = (float) r[12];
            }
        }
        return cp;
    }

    /**
     * Body Cp and Cf along one meridian of a 3D run: the plane between fins (sector) or the windward pitch plane (half
     * rocket), from the wall faces whose centre lies in the last cell layer. Base faces are left out.
     */
    private double[][] meridianLine3d() {
        Field3D f = fv3Run.field;
        int i = f.ni / 2, j = f.meridian.jb;
        double lo = f.vertexTheta(i, j, f.nk - 1), L = study.body.length;
        List<double[]> pts = new ArrayList<>();
        for (double[] r : fv3Run.wall) {
            if (r[14] > 0) continue;
            double x = 0.25 * (r[0] + r[3] + r[6] + r[9]);
            double y = 0.25 * (r[1] + r[4] + r[7] + r[10]), z = 0.25 * (r[2] + r[5] + r[8] + r[11]);
            double th = Math.atan2(z, y);
            if (th < lo - 1e-9) continue;
            double ex = r[6] - r[0], ey = r[7] - r[1], ez = r[8] - r[2], gx = r[9] - r[3], gy = r[10] - r[4], gz = r[11] - r[5];
            double nx = ey * gz - ez * gy, ny = ez * gx - ex * gz, nz = ex * gy - ey * gx;
            double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nl > 0 && Math.abs(nx / nl) > 0.9 && x > 0.5 * L) continue;
            pts.add(new double[]{x, r[12], r[13]});
        }
        pts.sort(Comparator.comparingDouble(a -> a[0]));
        double[][] out = new double[3][pts.size()];
        for (int k = 0; k < pts.size(); k++) {
            out[0][k] = pts.get(k)[0];
            out[1][k] = pts.get(k)[1];
            out[2][k] = pts.get(k)[2];
        }
        return out;
    }

    String summaryText() {
        StringBuilder sb = new StringBuilder();
        if (study == null) return "";
        double cal = 2 * study.body.maxRadius;
        sb.append(study.summary()).append("\n\n");
        Atmosphere atm = atmosphere();
        sb.append(String.format(Locale.ROOT, "Condition: %.1f m/s, altitude %.0f m, %.1f °C, ρ %.4f kg/m³, ν %.3e m²/s%n",
                num(velocity), num(altitude), atm.temperature - 273.15, atm.density, atm.kinematicViscosity));
        sb.append(String.format(Locale.ROOT, "Boundary layer: %s, roughness %.0f µm%n%n", tripped() ? "fully turbulent" : "natural transition",
                num(roughness)));
        if (fastResult != null) {
            FastAero.Result r = fastResult;
            sb.append("FAST SOLVER\n");
            sb.append(String.format(Locale.ROOT, "  Mach %.3f, Re_L %.3e%n", r.mach, r.reynoldsL));
            sb.append(String.format(Locale.ROOT, "  Cd total        %.4f%n", r.cd));
            sb.append(String.format(Locale.ROOT, "    body friction %.4f   base %.4f%n", r.cdBodyFriction, r.cdBase));
            sb.append(String.format(Locale.ROOT, "    fin friction  %.4f   fin edges %.4f   rail buttons/lugs %.4f%n", r.cdFinFriction, r.cdFinPressure, r.cdAppendages));
            sb.append(String.format(Locale.ROOT, "  CNα %.2f /rad (nose %.2f, body steps %.2f, fins %.2f; fin pair lift slope %.2f)%n",
                    r.cnAlpha, r.cnAlphaNose, r.cnAlphaTransitions, r.cnAlphaFins, r.finCLaWing));
            sb.append(String.format(Locale.ROOT, "  Xcp %.1f mm = %.2f cal from the tip%n", r.xcp * 1000, r.xcp / cal));
            sb.append(String.format(Locale.ROOT, "  Stability margin: launch %.2f cal, burnout %.2f cal%n",
                    (r.xcp - study.launchCg) / cal, (r.xcp - study.burnoutCg) / cal));
            sb.append(String.format(Locale.ROOT, "  Transition at x = %s%n", Double.isNaN(r.transitionX) ? "none (laminar)" : String.format(Locale.ROOT, "%.3f m", r.transitionX)));
            if (fastFlight != null) {
                sb.append(String.format(Locale.ROOT, "  Apogee with this drag curve: %.1f m (max %.1f m/s, Mach %.3f)%n",
                        fastFlight.apogee, fastFlight.maxVelocity, fastFlight.maxMach));
            }
            if (!Double.isNaN(orApogee)) sb.append(String.format(Locale.ROOT, "  OpenRocket apogee (its own drag model): %.1f m%n", orApogee));
            for (String n : r.notes) sb.append("  Note: ").append(n).append('\n');
            sb.append('\n');
        }
        if (fvRun != null) {
            CfdStudy.FvRun f = fvRun;
            sb.append("FINITE VOLUME (SIMPLE family + Spalart-Allmaras)\n");
            sb.append(String.format(Locale.ROOT, "  Cd total        %.4f%n", f.cd));
            sb.append(String.format(Locale.ROOT, "    body          %.4f (viscous %.4f, pressure %.4f of which base %.4f)%n",
                    f.cdBody, f.cdBodyViscous, f.cdBodyPressure, f.cdBodyBase));
            sb.append(String.format(Locale.ROOT, "    fins          %.4f (section Cd %.5f per chord, both sides)%n", f.cdFins, f.finSectionCd));
            sb.append(String.format(Locale.ROOT, "    rail buttons  %.4f (from the fast solver)%n", f.cdAppendages));
            sb.append(String.format(Locale.ROOT, "  Body: %d iterations, %s; fin section: %d iterations, %s%n", f.bodyIterations,
                    f.bodyConverged ? "converged" : "not converged (forces averaged)", f.finIterations, f.finConverged ? "converged" : "not converged (averaged)"));
            sb.append(String.format(Locale.ROOT, "  Max wall y+ %.1f; run time %.0f s%n", f.maxYPlus, f.seconds));
            if (f.caseDir != null) sb.append("  OpenFOAM case: ").append(f.caseDir.getAbsolutePath()).append('\n');
            sb.append('\n');
        }
        if (fv3Run != null) {
            CfdStudy.Fv3Run f = fv3Run;
            sb.append("FINITE VOLUME 3D (fins in the mesh)\n");
            sb.append(String.format(Locale.ROOT, "  Domain: %s, %,d cells, angle of attack %.1f°%n", f.halfModel
                    ? "half rocket, " + (f.rollBetween ? "pitch plane between fins" : "a fin in the pitch plane")
                    : "one-fin sector with symmetry planes", f.cells, f.alphaDeg));
            sb.append(String.format(Locale.ROOT, "  Cd total        %.4f (fast solver %.4f)%n", f.cdTotal, f.cdFast));
            sb.append(String.format(Locale.ROOT, "    body          %.4f (base %.4f)%n", f.caBody, f.caBase));
            sb.append(String.format(Locale.ROOT, "    fins          %.4f (friction, edges and fin-body junction together)%n", f.caFins));
            sb.append(String.format(Locale.ROOT, "    rail buttons  %.4f (from the fast solver; not meshed)%n", f.cdAppendages));
            sb.append(String.format(Locale.ROOT, "    pressure %.4f, viscous %.4f (axial force)%n", f.caPressure, f.caViscous));
            if (f.halfModel) {
                sb.append(String.format(Locale.ROOT, "  CN %.4f (body %.4f, fins %.4f); fast solver %.4f%n", f.cn, f.cnBody, f.cnFins, f.cnFast));
                sb.append(String.format(Locale.ROOT, "  CNα %.2f /rad from this angle (fast solver %.2f)%n",
                        f.cn / Math.toRadians(f.alphaDeg), f.cnFast / Math.toRadians(f.alphaDeg)));
                sb.append(String.format(Locale.ROOT, "  Xcp %.1f mm = %.2f cal (fast solver %.1f mm); margin launch %.2f cal, burnout %.2f cal%n",
                        f.xcp * 1000, f.xcp / cal, f.xcpFast * 1000, (f.xcp - study.launchCg) / cal, (f.xcp - study.burnoutCg) / cal));
            }
            sb.append(String.format(Locale.ROOT, "  %d iterations, %s; max wall y+ %.1f; run time %.1f h%n", f.iterations,
                    f.converged ? "converged" : "iteration limit (forces averaged)", f.maxYPlus, f.seconds / 3600));
        }
        return sb.toString();
    }

    private void refreshSweepPlot() {
        sweepPlot.clear();
        List<CfdStudy.FinDesign> rows = sweepModel.rows;
        if (rows.isEmpty()) return;
        double[] x = new double[rows.size()], y = new double[rows.size()], c = new double[rows.size()];
        for (int k = 0; k < rows.size(); k++) {
            x[k] = rows.get(k).marginLaunch;
            y[k] = rows.get(k).cd;
            c[k] = rows.get(k).apogee;
        }
        PlotPanel.Series s = sweepPlot.add("", x, y, PlotPanel.Kind.SCATTER);
        s.colourValue = c;
        // Pareto front: designs no other design beats on both lower drag and higher launch margin.
        List<CfdStudy.FinDesign> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparingDouble((CfdStudy.FinDesign d) -> -d.marginLaunch));
        List<double[]> front = new ArrayList<>();
        double bestCd = Double.MAX_VALUE;
        for (CfdStudy.FinDesign d : sorted) {
            if (d.cd < bestCd) {
                bestCd = d.cd;
                front.add(new double[]{d.marginLaunch, d.cd});
            }
        }
        front.sort(Comparator.comparingDouble(a -> a[0]));
        double[] fxs = new double[front.size()], fys = new double[front.size()];
        for (int k = 0; k < front.size(); k++) {
            fxs[k] = front.get(k)[0];
            fys[k] = front.get(k)[1];
        }
        PlotPanel.Series pf = sweepPlot.add("Pareto front (lowest drag for its margin)", fxs, fys, PlotPanel.Kind.LINE);
        pf.colour = java.awt.Color.WHITE;
        pf.width = 1.5f;
        sweepPlot.marker(rows.get(0).marginLaunch, rows.get(0).cd);
    }

    private void highlightSelected() {
        int row = sweepTable.getSelectedRow();
        if (row < 0) return;
        CfdStudy.FinDesign d = sweepModel.rows.get(sweepTable.convertRowIndexToModel(row));
        refreshSweepPlot();
        sweepPlot.marker(d.marginLaunch, d.cd);
    }

    // ------------------------------------------------------------------------------------------------ report access

    CfdStudy study() { return study; }
    FastAero.Result fastResult() { return fastResult; }
    CfdStudy.FvRun fvRun() { return fvRun; }
    CfdStudy.Fv3Run fv3Run() { return fv3Run; }
    CrossSectionView crossView() { return crossView; }
    boolean flowFrom3d() { return flowFrom3d; }
    List<CfdStudy.FinDesign> sweepRows() { return sweepModel.rows; }
    FieldView fieldView() { return fieldView; }
    SurfaceView3D surfaceView() { return surface3d; }
    PlotPanel[] plots() { return new PlotPanel[]{cdMachPlot, breakdownPlot, cnPlot, cpPlot, cfPlot, convergencePlot, cdHistoryPlot, sweepPlot}; }

    // ------------------------------------------------------------------------------------------------ helpers

    private static final class SweepModel extends AbstractTableModel {
        final String[] cols = {"Rank", "Fins", "Root (mm)", "Tip (mm)", "Span (mm)", "Sweep (mm)", "Cd", "CNα", "Xcp (mm)",
                "Margin launch", "Margin burnout", "Fin mass (g)", "Apogee (m)", "Max Mach"};
        List<CfdStudy.FinDesign> rows = new ArrayList<>();

        void set(List<CfdStudy.FinDesign> r) {
            rows = r;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() { return rows.size(); }

        @Override
        public int getColumnCount() { return cols.length; }

        @Override
        public String getColumnName(int c) { return cols[c]; }

        @Override
        public Class<?> getColumnClass(int c) { return c <= 1 ? Integer.class : Double.class; }

        @Override
        public Object getValueAt(int r, int c) {
            CfdStudy.FinDesign d = rows.get(r);
            switch (c) {
                case 0: return d.rank;
                case 1: return d.fins.count;
                case 2: return round(d.fins.rootChord * 1000, 1);
                case 3: return round(d.fins.tipChord * 1000, 1);
                case 4: return round(d.fins.span * 1000, 1);
                case 5: return round(d.fins.sweep * 1000, 1);
                case 6: return round(d.cd, 4);
                case 7: return round(d.cnAlpha, 2);
                case 8: return round(d.xcp * 1000, 1);
                case 9: return round(d.marginLaunch, 2);
                case 10: return round(d.marginBurnout, 2);
                case 11: return round(d.finMass * 1000, 1);
                case 12: return round(d.apogee, 1);
                default: return round(d.maxMach, 3);
            }
        }

        private static double round(double v, int digits) {
            double k = Math.pow(10, digits);
            return Math.round(v * k) / k;
        }
    }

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

    private static void bind(String key, JTextField f) {
        String saved = AppConfig.get().getField(key, null);
        if (saved != null) f.setText(saved);
        f.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            void save() { AppConfig.get().setField(key, f.getText()); }
            public void insertUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { save(); }
        });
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

    private void chooseFile(JTextField target, String ext, String desc, boolean dirs) {
        File start = target.getText().isBlank() ? AppConfig.appDir() : new File(target.getText()).getParentFile();
        com.arc.sim.Dialogs.chooseInto(this, target, start, dirs, ext, desc);
    }

    private void error(String msg) {
        com.arc.sim.Dialogs.message(this, msg, "CFD", JOptionPane.WARNING_MESSAGE);
    }

    private void open(File f) {
        com.arc.sim.Dialogs.open(this, f);
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
