package com.arc.sim;

import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.TrapezoidFinSet;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.ColorUIResource;
import javax.swing.text.DefaultEditorKit;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

public class ArcSimGui extends JFrame {

    private final JTextArea log = new JTextArea();
    private final JLabel statusLabel = new JLabel(" ");
    private final JobsPanel jobs = new JobsPanel(this::appendLog);
    private final JButton cpuButton = new JButton();
    private final java.util.List<RocketOptionsPanel> optionPanels = new java.util.ArrayList<>();
    private RocketBuilderPanel builderPanel;
    private JTabbedPane mainTabs;
    private HostingPanel hostingPanel;
    private HostingTray tray;
    /** Started with --background (login item): no window, hosting starts if it can. */
    private static boolean background;

    private static String weatherApiKey() {
        return AppConfig.get().weatherApiKey;
    }

    private static File lastDir = AppConfig.appDir();

    public static final String APP_VERSION = "1.4.0";

    public ArcSimGui() {
        super("Arc-Sim -- Rocket Simulation Toolkit");
        com.arc.sim.lib.DefaultRocket.apply(); // before the tabs read their saved rocket files
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                AppConfig.get().save();
                // Living in the menu bar, the window is only something to open and close. With a Dock icon too, closing it
                // quits, except while hosting, so the site stays up.
                boolean hosting = Hosting.isOn() || Hosting.isStarting();
                if (tray != null && (menuBarOnly() || Hosting.bool(Hosting.KEEP_IN_MENU_BAR, true) && hosting)) {
                    hideWindow();
                    appendLog("Window closed; Arc-Sim is still in the menu bar" + (hosting ? " and hosting" : "") + ".\n");
                } else {
                    quit();
                }
            }
        });
        setSize(960, 780);
        setMinimumSize(new java.awt.Dimension(800, 600));
        setLocationRelativeTo(null);
        setExtendedState(getExtendedState() | JFrame.MAXIMIZED_BOTH);

        Image appIcon = loadAppIcon();
        if (appIcon != null) setIconImage(appIcon);

        setJMenuBar(buildMenuBar());

        redirectSystemStreamsToLog();

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Full Factorial Sweep", buildFullSweepTab());
        tabs.addTab("Design Solver", buildDesignTab());
        tabs.addTab("Weather-Driven Design", buildWeatherTab());
        com.arc.sim.cfd.CfdPanel.Host panelHost = new com.arc.sim.cfd.CfdPanel.Host() {
            @Override
            public void run(String name, com.arc.sim.cfd.CfdPanel.Task task) {
                runJob(name, task::run);
            }

            @Override
            public void log(String text) {
                appendLog(tagLines(text));
            }

            @Override
            public Findings findings() {
                return Findings.HOST;
            }
        };
        tabs.insertTab("Ask", null, new AskPanel(panelHost, true, this::openTab, new Voice.Speakers()), null, 0);
        tabs.setSelectedIndex(0);
        tabs.addTab("Setup Finder", new SetupPanel(panelHost));
        tabs.addTab("Geometry Exporter", buildGeometryExportTab());
        builderPanel = new RocketBuilderPanel();
        tabs.addTab("Rocket Builder", builderPanel);
        LibraryPanel libraryPanel = new LibraryPanel(f -> {
            builderPanel.openFile(f);
            tabs.setSelectedComponent(builderPanel);
        });
        libraryPanel.addChangeListener(() -> {
            for (RocketOptionsPanel op : optionPanels) op.reloadChoices();
        });
        tabs.addTab("Component Library", libraryPanel);
        tabs.addTab("Data Viewer", new DataViewerPanel());
        JTabbedPane cfdTabs = new JTabbedPane();
        cfdTabs.addTab("Rocket", new com.arc.sim.cfd.CfdPanel(panelHost));
        cfdTabs.addTab("Live Launch", new com.arc.sim.cfd.LaunchPanel(panelHost));
        tabs.addTab("CFD", cfdTabs);
        tabs.addTab("Fin Lab", new com.arc.sim.fin.FinLabPanel(panelHost));
        tabs.addTab("Wind Tunnel", new com.arc.sim.fin.WindTunnelPanel(panelHost));
        tabs.addTab("Structural Loads", new com.arc.sim.loads.AirframePanel(panelHost, com.arc.sim.loads.AirframePanel.Mode.LOADS));
        tabs.addTab("Dynamic Stability", new com.arc.sim.loads.AirframePanel(panelHost, com.arc.sim.loads.AirframePanel.Mode.STABILITY));
        tabs.addTab("Atmosphere", new com.arc.sim.atmo.AtmospherePanel(panelHost));
        hostingPanel = new HostingPanel(this::showPasswordDialog, this::applyDockIcon);
        tabs.addTab("Hosting", hostingPanel);
        mainTabs = tabs;
        tray = HostingTray.install(loadAppIcon(), () -> isVisible() && (getExtendedState() & JFrame.ICONIFIED) == 0, this::showWindow, this::hideWindow, () -> {
            showWindow();
            openTab("Ask");
        }, this::showHostingTab, this::quit, this::showPasswordDialog);
        installReopenHandler();

        log.setEditable(false);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        log.setBackground(Theme.CANVAS);
        log.setForeground(Theme.CANVAS_TEXT);
        log.setCaretColor(Theme.ACCENT);
        JScrollPane logScroll = new JScrollPane(log);
        logScroll.setBorder(BorderFactory.createTitledBorder("Log"));
        logScroll.setPreferredSize(new Dimension(900, 230));


        JPanel statusBar = new JPanel(new BorderLayout(8, 0));
        statusBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.SEPARATOR),
                new EmptyBorder(6, 8, 6, 8)));
        JPanel leftStatus = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        leftStatus.add(jobs.summaryLabel());
        leftStatus.add(jobs.concurrencyControl());
        leftStatus.add(cpuButton);
        leftStatus.add(statusLabel);
        statusBar.add(leftStatus, BorderLayout.WEST);

        JButton copyLogButton = new JButton("Copy Log");
        copyLogButton.setToolTipText("Copies the full contents of the log panel to the clipboard.");
        copyLogButton.addActionListener(e -> {
            java.awt.datatransfer.StringSelection sel = new java.awt.datatransfer.StringSelection(log.getText());
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(sel, null);
            statusLabel.setText("Log copied to clipboard.");
            javax.swing.Timer t = new javax.swing.Timer(3000, ev -> statusLabel.setText(" "));
            t.setRepeats(false);
            t.start();
        });
        JButton clearLogButton = new JButton("Clear Log");
        clearLogButton.addActionListener(e -> log.setText(""));
        JPanel rightButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        rightButtons.add(copyLogButton);
        rightButtons.add(clearLogButton);
        rightButtons.add(jobs.cancelAllButton());
        statusBar.add(rightButtons, BorderLayout.EAST);

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(logScroll, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout());
        south.add(jobs, BorderLayout.CENTER);
        south.add(statusBar, BorderLayout.SOUTH);
        bottom.add(south, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tabs, bottom);
        split.setResizeWeight(0.55);
        setContentPane(split);
        cpuButton.setMargin(new java.awt.Insets(1, 8, 1, 8));
        cpuButton.setToolTipText("Limit how many CPU cores Arc-Sim uses, and on Windows/Linux which ones.");
        cpuButton.addActionListener(e -> CpuLimitDialog.show(cpuButton, this::appendLog, this::refreshCpuButton));
        String cpuMsg = CpuLimit.loadAndApply();
        if (cpuMsg != null) appendLog(cpuMsg + "\n");
        refreshCpuButton();

        // Rows in the job list take their room from the tabs above, not from the log.
        jobs.onHeightChange(delta -> SwingUtilities.invokeLater(() -> {
            int loc = split.getDividerLocation() - delta;
            split.setDividerLocation(Math.max(200, loc));
        }));

        appendLog("ARC Rocket Simulation Toolkit ready. Pick a tab, fill in the form, and click Run.\n");
    }

    private JPanel buildFullSweepTab() {
        JTextField orkField = new JTextField();
        JTextField configField = new JTextField(new File(lastDir, "sweep_grid.properties").getPath());
        JTextField outDirField = new JTextField();
        JCheckBox forceBox = new JCheckBox("Force run even if over the safety cap");
        JTextField resumeIndexField = new JTextField("0");
        bindPersistentText("engine1.orkFile", orkField);
        bindPersistentText("engine1.configFile", configField);
        bindPersistentText("engine1.outDir", outDirField);

        AxisFields windAvgAxis = new AxisFields("windAvg", 0, 22, 45, 0.5);
        AxisFields windStdDevAxis = new AxisFields("windStdDev", 0, 6, 7, 0.5);
        AxisFields turbulenceAxis = new AxisFields("turbulencePct", 0, 60, 7, 1.0);
        AxisFields windDirAxis = new AxisFields("windDir", 0, 350, 36, 5.0);
        AxisFields tempAxis = new AxisFields("temp", -10, 40, 11, 1.0);
        AxisFields pressureAxis = new AxisFields("pressure", 970, 1030, 7, 1.0);
        AxisFields rodAngleAxis = new AxisFields("rodAngle", 0, 6, 3, 0.5);
        AxisFields[] axes = {windAvgAxis, windStdDevAxis, turbulenceAxis, windDirAxis, tempAxis, pressureAxis, rodAngleAxis};

        MultiSiteSelector siteSelector = new MultiSiteSelector();

        FormBuilder form = new FormBuilder();
        form.addFileRow("Rocket (.ork) file:", orkField, true, "OpenRocket files (*.ork)", "ork");
        RocketOptionsPanel rocketOptions = newOptionsPanel("engine1");
        form.addRow("", rocketOptions);
        form.addRow("Launch sites (swept over all checked):", siteSelector);

        JComboBox<String> presetCombo = new JComboBox<>(new String[]{
                "Quick (~675 combos/site -- fast preview)",
                "Standard (~72.8k combos/site -- default resolution)",
                "Fine (~1.6M combos/site -- finer wind, turbulence, temperature, pressure, rod angle)"
        });
        presetCombo.setSelectedIndex(1);
        form.addRow("Grid preset:", presetCombo);
        form.addRow("", hintLabel("Presets set the ranges/step-counts below -- pick one as a starting point, then " +
                "fine-tune any individual row. Always check Preview before running."));

        presetCombo.addActionListener(e -> {
            int[][] presets = {
                    // wind avg, wind std dev, turbulence, wind dir, temp, pressure, rod angle.
                    // Std dev and direction stay at one point: the wind model ignores the first and the second moves apogee under 0.05 m.
                    {5, 1, 3, 1, 5, 3, 3},
                    {45, 1, 7, 1, 11, 7, 3},
                    {90, 1, 13, 1, 21, 13, 5},
            };
            int[] counts = presets[presetCombo.getSelectedIndex()];
            windAvgAxis.min.setValue(0.0); windAvgAxis.max.setValue(22.0); windAvgAxis.count.setValue(counts[0]);
            windStdDevAxis.min.setValue(0.0); windStdDevAxis.max.setValue(6.0); windStdDevAxis.count.setValue(counts[1]);
            turbulenceAxis.min.setValue(0.0); turbulenceAxis.max.setValue(60.0); turbulenceAxis.count.setValue(counts[2]);
            windDirAxis.min.setValue(0.0); windDirAxis.max.setValue(350.0); windDirAxis.count.setValue(counts[3]);
            tempAxis.min.setValue(-10.0); tempAxis.max.setValue(40.0); tempAxis.count.setValue(counts[4]);
            pressureAxis.min.setValue(970.0); pressureAxis.max.setValue(1030.0); pressureAxis.count.setValue(counts[5]);
            rodAngleAxis.min.setValue(0.0); rodAngleAxis.max.setValue(6.0); rodAngleAxis.count.setValue(counts[6]);
            appendLog("Applied \"" + presetCombo.getSelectedItem() + "\" grid preset.\n");
        });

        FormBuilder axisForm = new FormBuilder();
        axisForm.addAxisRow("Wind avg (m/s):", windAvgAxis.min, windAvgAxis.max, windAvgAxis.count);
        axisForm.addAxisRow("Wind std dev (m/s):", windStdDevAxis.min, windStdDevAxis.max, windStdDevAxis.count);
        axisForm.addAxisRow("Turbulence intensity (%):", turbulenceAxis.min, turbulenceAxis.max, turbulenceAxis.count);
        axisForm.addAxisRow("Wind direction (deg):", windDirAxis.min, windDirAxis.max, windDirAxis.count);
        axisForm.addAxisRow("Temperature (C):", tempAxis.min, tempAxis.max, tempAxis.count);
        axisForm.addAxisRow("Pressure (mbar):", pressureAxis.min, pressureAxis.max, pressureAxis.count);
        axisForm.addAxisRow("Launch rod angle (deg):", rodAngleAxis.min, rodAngleAxis.max, rodAngleAxis.count);

        JPanel configRow = form.addFileRow("Grid config (.properties):", configField, true, "Properties files (*.properties)", "properties");
        JButton loadRangesButton = new JButton("Load ranges from file");
        JButton saveRangesButton = new JButton("Save ranges to file");
        JButton editConfigButton = new JButton("Edit sites/safety cap...");
        configRow.add(loadRangesButton);
        configRow.add(saveRangesButton);
        configRow.add(editConfigButton);
        editConfigButton.addActionListener(e -> editPropertiesFile(new File(configField.getText().trim())));

        loadRangesButton.addActionListener(e -> {
            File configFile = requireExistingFile(configField, "grid config .properties file");
            if (configFile == null) return;
            try {
                GridAxis.SweepConfig cfg = GridAxis.load(configFile);
                windAvgAxis.loadFrom(cfg.windAvg);
                windStdDevAxis.loadFrom(cfg.windStdDev);
                turbulenceAxis.loadFrom(cfg.turbulencePct);
                windDirAxis.loadFrom(cfg.windDir);
                tempAxis.loadFrom(cfg.temp);
                pressureAxis.loadFrom(cfg.pressure);
                rodAngleAxis.loadFrom(cfg.rodAngle);
                siteSelector.setSelectedSites(cfg.sites);
                appendLog("Loaded grid ranges and sites from " + configFile.getName() + ".\n");
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Could not load config: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
            }
        });

        saveRangesButton.addActionListener(e -> {
            File configFile = new File(configField.getText().trim());
            try {
                saveAxisRangesToConfig(configFile, axes, siteSelector.getSelectedSiteSpecs());
                appendLog("Saved grid ranges and sites to " + configFile.getName() + ".\n");
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Could not save config: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
            }
        });

        form.addRow("", axisForm.panel());
        form.addDirRow("Output folder (blank = \"" + OutputNaming.FULL_FACTORIAL_FOLDER + "\" next to the rocket file):", outDirField);
        form.addRow("", hintLabel("Filename is generated automatically as " +
                "&lt;rocketName&gt;_fullfactorial_&lt;timestamp&gt;.parquet -- never overwrites a previous run. " +
                "Parquet instead of xlsx because a true full-factorial run can produce far more rows than Excel's " +
                "~1,048,576-row-per-sheet limit; open it in the Data Viewer tab, or pandas/DuckDB/Excel-with-a-plugin. " +
                "A companion &lt;...&gt;_summary.csv (success rate + correlations) is written alongside it."));
        form.addRow("", forceBox);
        form.addRow("Resume from index (0 = start from scratch):", resumeIndexField);
        form.addRow("", hintLabel("If a run gets cancelled or fails partway through, this field auto-fills with the " +
                "safe resume point after it stops -- click Run again to pick up where it left off. Resuming writes a " +
                "NEW output file covering just the remainder; you'll have two files to look at together for the full grid."));
        form.addRow("", hintLabel("Check any combination of sites above (Custom uses the lat/lon/alt fields, " +
                "\"Use Current Location\" fills them in for you) -- each checked site is swept as its own axis. " +
                "The safety cap and thread count are still set inside the config file -- click " +
                "\"Edit sites/safety cap...\" to change them. The ranges and sites above always take priority " +
                "over the file's when you run or preview."));

        LeaderboardPanel leaderboardPanel = new LeaderboardPanel(
                "Most favorable conditions seen so far (live, closest to apogee/time target)", "Error score");

        JButton previewButton = new JButton("Preview combination count & time estimate");
        JButton runButton = new JButton("Run Full Factorial Sweep");
        stylePrimaryButton(runButton);
        JButton reportButton = new JButton("Generate PDF Report");
        reportButton.setEnabled(false);
        reportButton.setToolTipText("Enabled after a run completes -- summarizes the run and any conditions meeting both targets.");
        final File[] lastOutputFile = new File[1];

        previewButton.addActionListener(e -> {
            File configFile = requireExistingFile(configField, "grid config .properties file");
            if (configFile == null) return;
            if (siteSelector.getSelectedSites().isEmpty()) {
                JOptionPane.showMessageDialog(this, "Check at least one launch site.", "No sites selected", JOptionPane.WARNING_MESSAGE);
                return;
            }
            runJob("Preview grid size", listener -> {
                GridAxis.SweepConfig cfg = buildSweepConfig(configFile, axes, siteSelector.getSelectedSites());
                long total = cfg.totalCombos();
                long resumeFrom;
                try {
                    resumeFrom = Long.parseLong(resumeIndexField.getText().trim());
                } catch (NumberFormatException nfe) {
                    resumeFrom = 0;
                }
                long remaining = Math.max(0, total - Math.min(resumeFrom, total));
                System.out.printf("Grid total: %,d combinations%s%n", total,
                        resumeFrom > 0 ? String.format(" (%,d remaining after resume index %,d)", remaining, resumeFrom) : "");
                File orkForTiming = new File(orkField.getText().trim());
                if (remaining > 0 && orkForTiming.isFile()) {
                    System.out.println("Timing a few simulations on this machine to estimate the runtime...");
                    double secPerSim = FullFactorialSweep.calibrate(orkForTiming, cfg, Math.min(resumeFrom, total), total);
                    double estSec = remaining * secPerSim;
                    int usable = CpuLimit.threads(Math.min(cfg.threads, CpuLimit.TOTAL));
                    System.out.printf("Measured %.0f ms per simulation on one thread.%n", secPerSim * 1000);
                    System.out.printf("Estimated time: ~%.1f hours single-threaded, ~%.1f hours across %d threads (assumes near-linear scaling)%n",
                            estSec / 3600.0, estSec / 3600.0 / usable, usable);
                } else if (remaining > 0) {
                    System.out.println("Choose a rocket .ork file above to get a timed runtime estimate.");
                }
                if (remaining > cfg.maxCombosSafety) {
                    System.out.println("This EXCEEDS the safety cap (" + cfg.maxCombosSafety +
                            ") -- you'll need to check 'Force' or coarsen the grid to actually run it.");
                }
            });
        });

        runButton.addActionListener(e -> {
            File ork = requireFile(orkField, "rocket .ork file");
            if (ork == null) return;
            File configFile = requireExistingFile(configField, "grid config .properties file");
            if (configFile == null) return;
            if (siteSelector.getSelectedSites().isEmpty()) {
                JOptionPane.showMessageDialog(this, "Check at least one launch site.", "No sites selected", JOptionPane.WARNING_MESSAGE);
                return;
            }
            File outDir = resolveOutDir(outDirField, ork, OutputNaming.FULL_FACTORIAL_FOLDER);
            boolean force = forceBox.isSelected();
            long resumeFrom;
            try {
                resumeFrom = Long.parseLong(resumeIndexField.getText().trim());
            } catch (NumberFormatException nfe) {
                resumeFrom = 0;
            }

            leaderboardPanel.clear();
            long finalResumeFrom = resumeFrom;
            runJob("Full Factorial Sweep", listener -> {
                GridAxis.SweepConfig cfg = buildSweepConfig(configFile, axes, siteSelector.getSelectedSites());
                File runOrk = prepareRocket(rocketOptions, ork);
                File out = FullFactorialSweep.run(runOrk, cfg, finalResumeFrom, outDir, force, listener, leaderboardPanel::update);
                if (out != null) {
                    openFileLocation(out);
                    lastOutputFile[0] = out;
                    Findings.HOST.add(() -> Interpret.sweep(runOrk, FullFactorialSweep.summaryOf(out)));
                    Long safeResume = readSafeResumeIndex(out);
                    SwingUtilities.invokeLater(() -> {
                        reportButton.setEnabled(true);
                        if (safeResume != null) {
                            resumeIndexField.setText(String.valueOf(safeResume));
                            appendLog("Run stopped early -- \"Resume from index\" pre-filled with " + safeResume +
                                    ". Click Run again to continue where this one left off.\n");
                        } else {
                            resumeIndexField.setText("0");
                        }
                    });
                }
            });
        });

        reportButton.addActionListener(e -> {
            if (lastOutputFile[0] == null) return;
            runJob("Full Factorial Sweep: Generate PDF Report", listener -> {
                File parquet = lastOutputFile[0];
                File reportPdf = new File(parquet.getParentFile(), OutputNaming.baseName(parquet) + "_report.pdf");
                ReportGenerator.generateFullFactorialReport(parquet, reportPdf);
                System.out.println("Wrote " + reportPdf.getAbsolutePath());
                openFileLocation(reportPdf);
            });
        });

        JPanel panel = new JPanel(new BorderLayout());
        // Scrolls so the rocket row and options stay reachable at the default 960 x 780 window.
        JScrollPane formScroll = new JScrollPane(new WidthTrackingPanel(form.panel()));
        formScroll.setBorder(null);
        formScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        formScroll.getVerticalScrollBar().setUnitIncrement(16);
        leaderboardPanel.setMinimumSize(new Dimension(100, 90));
        JSplitPane formSplit = verticalSplit(formScroll, leaderboardPanel, 0.8);
        formSplit.setDividerLocation(0.72);
        panel.add(formSplit, BorderLayout.CENTER);
        panel.add(buttonRow(previewButton, runButton, reportButton), BorderLayout.SOUTH);
        return withPadding(panel);
    }

    private static Long readSafeResumeIndex(File parquetOutFile) {
        try {
            File summaryFile = new File(parquetOutFile.getParentFile(), OutputNaming.baseName(parquetOutFile) + "_summary.csv");
            if (!summaryFile.exists()) return null;
            CsvUtil.Table table = CsvUtil.read(summaryFile);
            for (List<String> row : table.rows) {
                if (row.size() >= 2 && row.get(0).equals("Safe resume index")) {
                    return Long.parseLong(row.get(1).trim());
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static GridAxis.SweepConfig buildSweepConfig(File configFile, AxisFields[] axes, List<LaunchSite> sites) throws Exception {
        GridAxis.SweepConfig cfg = GridAxis.load(configFile);
        cfg.windAvg = axes[0].toGridAxis();
        cfg.windStdDev = axes[1].toGridAxis();
        cfg.turbulencePct = axes[2].toGridAxis();
        cfg.windDir = axes[3].toGridAxis();
        cfg.temp = axes[4].toGridAxis();
        cfg.pressure = axes[5].toGridAxis();
        cfg.rodAngle = axes[6].toGridAxis();
        cfg.sites = sites;
        return cfg;
    }

    private static void saveAxisRangesToConfig(File configFile, AxisFields[] axes, List<String> siteSpecs) throws Exception {
        java.util.Properties props = new java.util.Properties();
        if (configFile.exists()) {
            try (java.io.FileInputStream in = new java.io.FileInputStream(configFile)) {
                props.load(in);
            }
        }
        for (AxisFields a : axes) {
            GridAxis g = a.toGridAxis();
            props.setProperty(a.propKey + ".min", String.valueOf(g.min));
            props.setProperty(a.propKey + ".max", String.valueOf(g.max));
            props.setProperty(a.propKey + ".step", String.valueOf(g.step));
        }
        props.setProperty("sites", String.join(",", siteSpecs));
        props.setProperty("maxCombosSafety", props.getProperty("maxCombosSafety", "50000000"));
        props.setProperty("threads", props.getProperty("threads", String.valueOf(Runtime.getRuntime().availableProcessors())));
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(configFile)) {
            props.store(out, "Full-factorial sweep grid for the Full Factorial Sweep.");
        }
    }

    private JPanel buildDesignTab() {
        JTextField orkField = new JTextField();
        JButton inspectButton = new JButton("Inspect Rocket");

        JComboBox<RocketInspector.Item<MassComponent>> ballastCombo = new JComboBox<>();
        JComboBox<RocketInspector.Item<Parachute>> parachuteCombo = new JComboBox<>();
        JComboBox<RocketInspector.Item<TrapezoidFinSet>> finSetCombo = new JComboBox<>();
        ballastCombo.setEnabled(false);
        parachuteCombo.setEnabled(false);
        finSetCombo.setEnabled(false);

        RocketPreviewPanel previewPanel = new RocketPreviewPanel();
        previewPanel.setPreferredSize(new Dimension(880, 180));
        previewPanel.setBorder(BorderFactory.createTitledBorder("Rocket preview"));

        SiteSelector siteSelector = new SiteSelector();
        JSpinner targetApogee = new JSpinner(new SpinnerNumberModel(243.84, 0.0, 100000.0, 1.0));
        JSpinner targetTimeMin = new JSpinner(new SpinnerNumberModel(37.5, 0.0, 600.0, 0.5));
        JSpinner targetTimeMax = new JSpinner(new SpinnerNumberModel(39.5, 0.0, 600.0, 0.5));
        JSpinner windAvg = new JSpinner(new SpinnerNumberModel(3.8, 0.0, 20.0, 0.1));
        JSpinner windStdDev = new JSpinner(new SpinnerNumberModel(0.6, 0.0, 5.0, 0.1));
        JSpinner turbulencePct = new JSpinner(new SpinnerNumberModel(17.0, 0.0, 50.0, 0.5));
        JSpinner windDir = new JSpinner(new SpinnerNumberModel(270.0, 0.0, 360.0, 0.5));
        JSpinner tempC = new JSpinner(new SpinnerNumberModel(7.06, -50.0, 60.0, 0.5));
        JSpinner pressureMbar = new JSpinner(new SpinnerNumberModel(999.76, 800.0, 1100.0, 0.5));

        JSpinner maxBallastKg = new JSpinner(new SpinnerNumberModel(5.0, 0.0, 1000.0, 0.5));
        JSpinner maxFinHeightM = new JSpinner(new SpinnerNumberModel(0.5, 0.01, 10.0, 0.05));
        JSpinner maxHoleRadiusIn = new JSpinner(new SpinnerNumberModel(3.5, 0.0, 4.0, 0.1));
        JSpinner maxSolverPasses = new JSpinner(new SpinnerNumberModel(1000, 1, 100000, 50));
        JTextField outDirField = new JTextField();
        JButton bigRocketButton = new JButton("Big rocket? Use larger bounds");
        bigRocketButton.addActionListener(e -> {
            DesignSolver.Bounds big = DesignSolver.Bounds.big();
            maxBallastKg.setValue(big.maxBallastKg);
            maxFinHeightM.setValue(big.maxFinHeightM);
        });

        bindPersistentText("engine2.orkFile", orkField);
        bindPersistentText("engine2.outDir", outDirField);
        bindPersistentSpinner("engine2.targetApogee", targetApogee);
        bindPersistentSpinner("engine2.targetTimeMin", targetTimeMin);
        bindPersistentSpinner("engine2.targetTimeMax", targetTimeMax);
        bindPersistentSpinner("engine2.windAvg", windAvg);
        bindPersistentSpinner("engine2.windStdDev", windStdDev);
        bindPersistentSpinner("engine2.turbulencePct", turbulencePct);
        bindPersistentSpinner("engine2.windDir", windDir);
        bindPersistentSpinner("engine2.tempC", tempC);
        bindPersistentSpinner("engine2.pressureMbar", pressureMbar);
        JComboBox<String> conditions = conditionsBox("engine2.conditions", "Entered below", hour -> {
            boolean on = hour > 0;
            siteSelector.lockToSpaar(on);
            if (on) {
                LateMarch.Afternoon march = LateMarch.typical(hour);
                windAvg.setValue(march.windMs());
                windStdDev.setValue(march.windSdMs());
                turbulencePct.setValue(100 * march.turbulence());
                windDir.setValue(march.fromDeg());
                tempC.setValue(march.tempC());
                pressureMbar.setValue(march.pressureMbar());
            }
            for (JSpinner sp : new JSpinner[]{windAvg, windStdDev, turbulencePct, windDir, tempC, pressureMbar}) sp.setEnabled(!on);
        });
        bindPersistentSpinner("engine2.maxBallastKg", maxBallastKg);
        bindPersistentSpinner("engine2.maxFinHeightM", maxFinHeightM);
        bindPersistentSpinner("engine2.maxHoleRadiusIn", maxHoleRadiusIn);
        bindPersistentSpinner("engine2.maxSolverPasses", maxSolverPasses);

        final SimRunner[] inspectedRunner = new SimRunner[1];

        final RocketOptionsPanel[] e2opts = new RocketOptionsPanel[1];
        final boolean[] inspectedPlain = new boolean[1];
        final JLabel recoveryLabel = new JLabel(" ");
        Runnable[] reinspect = new Runnable[1];
        java.util.function.Consumer<Boolean> doInspect = quiet -> {
            File ork = quiet ? new File(orkField.getText().trim()) : requireFile(orkField, "rocket .ork file");
            if (ork == null || !ork.isFile()) return;
            try {
                RocketOptionsPanel opts = e2opts[0];
                inspectedPlain[0] = opts == null || opts.options().isEmpty();
                inspectedRunner[0] = inspectInto(ork, opts, previewPanel, ballastCombo, parachuteCombo, finSetCombo, recoveryLabel, quiet, 2);
            } catch (Exception ex) {
                if (!quiet) JOptionPane.showMessageDialog(this, "Could not inspect rocket: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
            }
        };
        reinspect[0] = () -> {
            if (inspectedRunner[0] != null) doInspect.accept(true);
        };
        inspectButton.addActionListener(e -> doInspect.accept(false));

        FormBuilder rocketForm = new FormBuilder();
        rocketForm.addFileRow("Rocket (.ork) file:", orkField, true, "OpenRocket files (*.ork)", "ork");
        RocketOptionsPanel rocketOptions = newOptionsPanel("engine2");
        e2opts[0] = rocketOptions;
        rocketOptions.addChangeListener(() -> reinspect[0].run());
        rocketForm.addRow("", rocketOptions);
        rocketForm.addRow("", inspectButton);
        rocketForm.addRow("Ballast component:", ballastCombo);
        rocketForm.addRow("Parachute (held fixed):", parachuteCombo);
        rocketForm.addRow("Fin set to solve:", finSetCombo);
        rocketForm.addRow("", recoveryLabel);

        FormBuilder targetForm = new FormBuilder();
        targetForm.addRow("Target apogee (m):", targetApogee);
        targetForm.addRow("Target flight time min (s):", targetTimeMin);
        targetForm.addRow("Target flight time max (s):", targetTimeMax);
        targetForm.addRow("Launch site:", siteSelector);

        FormBuilder envForm = new FormBuilder();
        envForm.addRow("Conditions:", conditions);
        envForm.addRow("", hintLabel(LATE_MARCH_HINT));
        envForm.addRow("Wind average (m/s):", windAvg);
        envForm.addRow("Wind std dev (m/s):", windStdDev);
        envForm.addRow("Turbulence intensity (%):", turbulencePct);
        envForm.addRow("Wind direction (deg):", windDir);
        envForm.addRow("Temperature (C):", tempC);
        envForm.addRow("Pressure (mbar):", pressureMbar);

        FormBuilder boundsForm = new FormBuilder();
        boundsForm.addRow("Max ballast (kg):", maxBallastKg);
        boundsForm.addRow("Max fin height (m):", maxFinHeightM);
        boundsForm.addRow("Max parachute center hole radius (in, 4 in = 8 in diameter max):", maxHoleRadiusIn);
        boundsForm.addRow("Max solver passes (ballast+fin+hole rounds):", maxSolverPasses);
        boundsForm.addRow("", bigRocketButton);
        boundsForm.addDirRow("Output folder (blank = \"" + OutputNaming.OPENROCKET_SOLVES_FOLDER + "\" next to the rocket file):", outDirField);
        boundsForm.addRow("CAD parts:", new MeshSourceCheckBox("Use the team CAD model (ARC V2, MOD3C) for the exported parts (unchecked = generated solids)"));

        Box groupedForm = Box.createVerticalBox();
        groupedForm.add(titledGroup("Rocket & components", rocketForm.panel()));
        groupedForm.add(titledGroup("Targets & launch site", targetForm.panel()));
        groupedForm.add(titledGroup("Conditions to design for", envForm.panel()));
        groupedForm.add(titledGroup("Search bounds", boundsForm.panel()));

        LeaderboardPanel leaderboardPanel = new LeaderboardPanel(
                "Closest simulation to target seen so far (live)", "Error score");

        JButton runButton = new JButton("Solve Ballast + Fin Height + Parachute Hole");
        runButton.addActionListener(e -> {
            if (inspectedRunner[0] == null) {
                JOptionPane.showMessageDialog(this, "Click 'Inspect Rocket' first so the solver knows which " +
                        "ballast/parachute/fin set to use.", "Not inspected yet", JOptionPane.WARNING_MESSAGE);
                return;
            }
            LaunchSite site = siteSelector.getSelectedSite();

            DesignSolver.ComponentSelection selection = new DesignSolver.ComponentSelection();
            RocketInspector.Item<MassComponent> ballastItem = (RocketInspector.Item<MassComponent>) ballastCombo.getSelectedItem();
            RocketInspector.Item<Parachute> chuteItem = (RocketInspector.Item<Parachute>) parachuteCombo.getSelectedItem();
            RocketInspector.Item<TrapezoidFinSet> finItem = (RocketInspector.Item<TrapezoidFinSet>) finSetCombo.getSelectedItem();
            if (ballastItem != null) selection.ballastComponents = List.of(ballastItem.component);
            if (chuteItem != null) selection.parachute = chuteItem.component;
            if (finItem != null) selection.finSet = finItem.component;

            DesignSolver.Bounds bounds = new DesignSolver.Bounds();
            bounds.maxBallastKg = (Double) maxBallastKg.getValue();
            bounds.maxFinHeightM = (Double) maxFinHeightM.getValue();
            bounds.maxHoleRadiusM = (Double) maxHoleRadiusIn.getValue() * 0.0254;
            bounds.maxOuterIters = (Integer) maxSolverPasses.getValue();
            bounds.lateMarch = marchHour(conditions) > 0;
            bounds.hour = LateMarch.hour(marchHour(conditions));

            SimRunner runner = inspectedRunner[0];
            File ork = new File(orkField.getText().trim());
            File outDir = resolveOutDir(outDirField, ork, OutputNaming.OPENROCKET_SOLVES_FOLDER);

            leaderboardPanel.clear();
            runJob("Design Solver", listener -> {
                File runOrk = prepareRocket(rocketOptions, ork, selection.parachute);
                // The inspected rocket has the options applied in memory; reuse it only when it's exactly the file.
                boolean reuse = runOrk.equals(ork) && inspectedPlain[0];
                SimRunner runRunner = reuse ? runner : new SimRunner(runOrk);
                DesignSolver.ComponentSelection runSel = reuse ? selection
                        : RocketOptionsPanel.remap(selection, runRunner.getDocument().getRocket());
                boolean useCad = MeshSource.useCad();
                DesignSolver.Result solved = DesignSolver.run(
                    runRunner, runOrk,
                    (Double) targetApogee.getValue(),
                    (Double) targetTimeMin.getValue(),
                    (Double) targetTimeMax.getValue(),
                    site,
                    (Double) windAvg.getValue(),
                    (Double) windStdDev.getValue(),
                    (Double) turbulencePct.getValue(),
                    (Double) windDir.getValue(),
                    (Double) tempC.getValue(),
                    (Double) pressureMbar.getValue(),
                    runSel, bounds, outDir, listener, leaderboardPanel::update
                );
                Findings.HOST.add(() -> Interpret.solver(runOrk, solved, ArcScore.Targets.of((Double) targetApogee.getValue(), (Double) targetTimeMin.getValue(), (Double) targetTimeMax.getValue())));
                DesignSolver.exportParts(solved, runRunner, useCad);
            });
        });

        stylePrimaryButton(runButton);

        JPanel top = new JPanel(new BorderLayout());
        top.add(previewPanel, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(groupedForm);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        top.add(scroll, BorderLayout.CENTER);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(verticalSplit(top, leaderboardPanel, 0.6), BorderLayout.CENTER);
        panel.add(buttonRow(runButton), BorderLayout.SOUTH);
        return withPadding(panel);
    }

    private static final String LATE_MARCH_HINT = "Late March solves for the median of about 190 real days (dry, wind up to 20 mph) at that launch time, "
            + "20 to 31 March 2007 to 2026, with the wind measured at Lancaster Airport, then flies the design on every one of them and logs how often it scores.";

    /**
     * Late March at SPAAR, 2 pm (the default, first) or another launch time, or the tab's own conditions; {@code apply} gets the
     * hour, or 0 for the tab's own, now and on each change.
     */
    private static JComboBox<String> conditionsBox(String key, String other, java.util.function.IntConsumer apply) {
        JComboBox<String> box = new JComboBox<>();
        box.addItem(LateMarch.LABEL + " (default)");
        for (int h = LateMarch.FIRST_HOUR; h <= LateMarch.LAST_HOUR; h++) if (h != LateMarch.HOUR) box.addItem(LateMarch.label(h));
        box.addItem(other);
        box.setMaximumRowCount(14);
        String saved = AppConfig.get().getField(key, "march");
        if ("own".equals(saved)) box.setSelectedIndex(box.getItemCount() - 1);
        else if (saved.matches("march\\d+")) box.setSelectedItem(LateMarch.label(Integer.parseInt(saved.substring(5))));
        box.addActionListener(e -> {
            int h = marchHour(box);
            AppConfig.get().setField(key, h == 0 ? "own" : h == LateMarch.HOUR ? "march" : "march" + h);
            apply.accept(h);
        });
        apply.accept(marchHour(box));
        return box;
    }

    /** The launch hour picked in a {@link #conditionsBox}, or 0 for the tab's own conditions. */
    private static int marchHour(JComboBox<String> box) {
        int i = box.getSelectedIndex();
        if (i == 0) return LateMarch.HOUR;
        for (int h = LateMarch.FIRST_HOUR; h <= LateMarch.LAST_HOUR; h++) if (LateMarch.label(h).equals(box.getSelectedItem())) return h;
        return 0;
    }

    private JPanel buildGeometryExportTab() {
        JTextField orkField = new JTextField();
        JButton loadButton = new JButton("Load Rocket");
        RocketPreviewPanel previewPanel = new RocketPreviewPanel();
        previewPanel.setShowPointMasses(false);
        previewPanel.setPreferredSize(new Dimension(880, 180));
        previewPanel.setBorder(BorderFactory.createTitledBorder("Rocket preview"));

        JCheckBox stlBox = new JCheckBox("STL", true);
        JCheckBox objBox = new JCheckBox("OBJ", true);
        JTextField outDirField = new JTextField();
        bindPersistentText("engine3.orkFile", orkField);
        bindPersistentText("engine3.outDir", outDirField);

        final RocketGeometryExtractor.Geometry[] loadedGeometry = new RocketGeometryExtractor.Geometry[1];
        final File[] loadedOrk = new File[1];

        loadButton.addActionListener(e -> {
            File ork = requireFile(orkField, "rocket .ork file");
            if (ork == null) return;
            try {
                SimRunner runner = new SimRunner(ork);
                info.openrocket.core.rocketcomponent.Rocket rocket = runner.getDocument().getRocket();
                RocketGeometryExtractor.Geometry geo = RocketGeometryExtractor.extract(rocket);
                previewPanel.setGeometry(geo, ork.getName());
                loadedGeometry[0] = geo;
                loadedOrk[0] = ork;
                appendLog(String.format("Loaded %s: %d body section(s), %d fin set(s), total length %.3f m.%n",
                        ork.getName(), geo.bodies.size(), geo.fins.size(), geo.totalLength));
                if (!geo.skipped.isEmpty()) {
                    appendLog("Skipped (not renderable as external geometry): " + geo.skipped + "\n");
                }
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Could not load rocket: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
            }
        });

        FormBuilder form = new FormBuilder();
        form.addFileRow("Rocket (.ork) file:", orkField, true, "OpenRocket files (*.ork)", "ork");
        form.addRow("", loadButton);
        JPanel formatRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        formatRow.add(stlBox);
        formatRow.add(objBox);
        JCheckBox partsBox = new JCheckBox("Each part separately (one fin per fin set)", true);
        bindPersistentCheck("geometry.parts", partsBox);
        formatRow.add(partsBox);
        form.addRow("Export format(s):", formatRow);
        form.addRow("Mesh source:", new MeshSourceCheckBox("Use the team CAD model (ARC V2, MOD3C) (unchecked = generated mesh)"));
        form.addDirRow("Output folder (blank = \"" + OutputNaming.CAD_FILES_FOLDER + "\" next to the rocket file):", outDirField);
        form.addRow("", hintLabel("With 'Team CAD model' ticked (top right of the preview), an ARC V2 or MOD3C airframe exports the " +
                "real CAD geometry (thin-wall shells, airfoil fins resized to the loaded fin set, motor mount). " +
                "Unticked, or for any other rocket, it exports the generated body-of-revolution + flat-fin mesh, " +
                "which has no wall thickness, internals or airfoil sections. Units: millimeters. " +
                "Each run gets its own new subfolder (&lt;rocketName&gt;_geometry_&lt;timestamp&gt;/) inside the " +
                "output folder above, so nothing is ever overwritten and every export's files stay together."));

        JButton exportButton = new JButton("Export Mesh");
        stylePrimaryButton(exportButton);
        exportButton.addActionListener(e -> {
            if (loadedGeometry[0] == null) {
                JOptionPane.showMessageDialog(this, "Click 'Load Rocket' first.", "Not loaded yet", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (!stlBox.isSelected() && !objBox.isSelected()) {
                JOptionPane.showMessageDialog(this, "Pick at least one export format.", "Nothing to export", JOptionPane.WARNING_MESSAGE);
                return;
            }
            RocketGeometryExtractor.Geometry geo = loadedGeometry[0];
            File ork = loadedOrk[0];
            File outDir = resolveOutDir(outDirField, ork, OutputNaming.CAD_FILES_FOLDER);
            boolean doStl = stlBox.isSelected(), doObj = objBox.isSelected(), doParts = partsBox.isSelected();

            runJob("Geometry Exporter", listener -> {
                File runDir = OutputNaming.uniqueDir(ork, outDir, "geometry");
                String base = OutputNaming.baseName(ork);
                boolean useCad = MeshSource.useCad();
                System.out.println("Mesh source: " + (useCad ? "team CAD model (when the airframe is ARC V2 or MOD3C)" : "generated mesh"));
                List<MeshExporter.Triangle> tris = MeshExporter.buildMesh(geo, useCad);
                System.out.println("Built mesh: " + tris.size() + " triangles. Writing to " + runDir.getAbsolutePath());
                File written = null;
                if (doStl) {
                    File stlOut = new File(runDir, base + ".stl");
                    MeshExporter.writeStl(tris, stlOut, ork.getName());
                    System.out.println("Wrote " + stlOut.getAbsolutePath());
                    written = stlOut;
                }
                if (doObj) {
                    File objOut = new File(runDir, base + ".obj");
                    MeshExporter.writeObj(tris, objOut, ork.getName());
                    System.out.println("Wrote " + objOut.getAbsolutePath());
                    written = objOut;
                }
                if (doParts) CadParts.export(geo, useCad, new File(runDir, "parts"), base);
                if (written != null || doParts) openDirectory(runDir);
            });
        });

        JScrollPane scroll = new JScrollPane(form.panel());
        scroll.setBorder(null);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(verticalSplit(previewPanel, scroll, 0.4), BorderLayout.CENTER);
        panel.add(buttonRow(exportButton), BorderLayout.SOUTH);
        return withPadding(panel);
    }

    private JPanel buildWeatherTab() {
        RocketOptionsPanel rocketOptions3 = newOptionsPanel("engine3");
        WeatherClient weatherClient = new WeatherClient(weatherApiKey());
        SiteSelector weatherSiteSelector = new SiteSelector();

        JLabel weatherStatusLabel = new JLabel("Not fetched yet.");
        weatherStatusLabel.setForeground(Color.GRAY);
        JSpinner windAvgSpinner = new JSpinner(new SpinnerNumberModel(0.0, 0.0, 100.0, 0.1));
        JSpinner windGustSpinner = new JSpinner(new SpinnerNumberModel(0.0, 0.0, 150.0, 0.1));
        JSpinner windStdDevSpinner = new JSpinner(new SpinnerNumberModel(0.5, 0.0, 20.0, 0.1));
        JSpinner turbulencePctSpinner = new JSpinner(new SpinnerNumberModel(17.0, 0.0, 50.0, 0.5));
        JSpinner windDirSpinner = new JSpinner(new SpinnerNumberModel(0.0, 0.0, 360.0, 0.5));
        JSpinner tempSpinner = new JSpinner(new SpinnerNumberModel(15.0, -50.0, 60.0, 0.5));
        JSpinner pressureSpinner = new JSpinner(new SpinnerNumberModel(1013.25, 800.0, 1100.0, 0.5));

        JButton fetchButton = new JButton("Fetch Weather Now");

        java.util.function.Consumer<WeatherClient.Reading> applyReading = r -> {
            windAvgSpinner.setValue(r.windAvgMs);
            windGustSpinner.setValue(r.windGustMs);
            windStdDevSpinner.setValue(r.estimatedWindStdDevMs());
            windDirSpinner.setValue(r.windDirDeg);
            tempSpinner.setValue(r.tempC);
            pressureSpinner.setValue(r.pressureMbar);
            weatherStatusLabel.setText(String.format("%s -- \"%s\" -- fetched %s",
                    r.locationName, r.conditionText, r.formattedFetchTime()));
            appendLog(String.format("Weather pulled for %s: wind %.2f m/s (gust %.2f m/s), %.0f deg, " +
                            "%.1f C, %.1f mbar -- \"%s\" (fetched %s)%n",
                    r.locationName, r.windAvgMs, r.windGustMs, r.windDirDeg, r.tempC, r.pressureMbar,
                    r.conditionText, r.formattedFetchTime()));
        };

        Runnable[] doFetch = new Runnable[1];
        doFetch[0] = () -> {
            if (weatherApiKey() == null || weatherApiKey().isBlank()) {
                JOptionPane.showMessageDialog(this,
                        "No weather API key is configured yet. Set one under File > Preferences " +
                                "(a free key is available at weatherapi.com) to use live weather pulls.",
                        "Weather API key required", JOptionPane.WARNING_MESSAGE);
                return;
            }
            weatherClient.setApiKey(weatherApiKey());
            weatherStatusLabel.setText("Fetching...");
            fetchButton.setEnabled(false);
            LaunchSite site = weatherSiteSelector.getSelectedSite();
            Thread t = new Thread(() -> {
                try {
                    WeatherClient.Reading r = weatherClient.getCurrent(site.latitudeDeg, site.longitudeDeg).atPad(site.altitudeM);
                    WindsAloft.ensure(site, null);
                    SwingUtilities.invokeLater(() -> {
                        applyReading.accept(r);
                        long cooldownMin = weatherClient.msUntilNextAllowedFetch() / 60000;
                        weatherStatusLabel.setText(weatherStatusLabel.getText() +
                                String.format(" (next auto-refresh available in ~%d min)", cooldownMin));
                        fetchButton.setEnabled(true);
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        weatherStatusLabel.setText("Fetch failed: " + ex.getMessage());
                        fetchButton.setEnabled(true);
                    });
                }
            }, "weather-fetch");
            t.setDaemon(true);
            t.start();
        };
        fetchButton.addActionListener(e -> doFetch[0].run());

        JTextField forecastDateField = new JTextField(java.time.LocalDate.now().plusDays(1).toString());
        JSpinner forecastHourSpinner = new JSpinner(new SpinnerNumberModel(12, 0, 23, 1));
        JButton fetchForecastButton = new JButton("Fetch Forecast");
        JPanel forecastRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        forecastRow.add(new JLabel("Date (yyyy-mm-dd):"));
        forecastRow.add(forecastDateField);
        forecastRow.add(new JLabel("Hour (0-23, local time):"));
        forecastRow.add(forecastHourSpinner);
        forecastRow.add(fetchForecastButton);
        fetchForecastButton.addActionListener(e -> {
            if (weatherApiKey() == null || weatherApiKey().isBlank()) {
                JOptionPane.showMessageDialog(this,
                        "No weather API key is configured yet. Set one under File > Preferences.",
                        "Weather API key required", JOptionPane.WARNING_MESSAGE);
                return;
            }
            java.time.LocalDate date;
            try {
                date = java.time.LocalDate.parse(forecastDateField.getText().trim());
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Date must be in yyyy-mm-dd format.", "Bad date", JOptionPane.WARNING_MESSAGE);
                return;
            }
            int hour = (Integer) forecastHourSpinner.getValue();
            weatherClient.setApiKey(weatherApiKey());
            weatherStatusLabel.setText("Fetching forecast...");
            fetchForecastButton.setEnabled(false);
            LaunchSite site = weatherSiteSelector.getSelectedSite();
            Thread t = new Thread(() -> {
                try {
                    WeatherClient.Reading r = weatherClient.getForecast(site.latitudeDeg, site.longitudeDeg, date, hour).atPad(site.altitudeM);
                    WindsAloft.ensure(site, date.atTime(hour, 0));
                    SwingUtilities.invokeLater(() -> {
                        applyReading.accept(r);
                        fetchForecastButton.setEnabled(true);
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        weatherStatusLabel.setText("Forecast fetch failed: " + ex.getMessage());
                        fetchForecastButton.setEnabled(true);
                    });
                }
            }, "weather-forecast-fetch");
            t.setDaemon(true);
            t.start();
        });

        JSpinner[] weatherSpinners = {windAvgSpinner, windGustSpinner, windStdDevSpinner, turbulencePctSpinner, windDirSpinner, tempSpinner, pressureSpinner};
        JComboBox<String> conditions = conditionsBox("engine4.conditions", "Live weather or forecast", hour -> {
            boolean on = hour > 0;
            weatherSiteSelector.lockToSpaar(on);
            for (JSpinner sp : weatherSpinners) sp.setEnabled(!on);
            fetchButton.setEnabled(!on);
            fetchForecastButton.setEnabled(!on);
            if (on) {
                LateMarch.Afternoon march = LateMarch.typical(hour);
                windAvgSpinner.setValue(march.windMs());
                windGustSpinner.setValue(march.gustMs());
                windStdDevSpinner.setValue(march.windSdMs());
                turbulencePctSpinner.setValue(100 * march.turbulence());
                windDirSpinner.setValue(march.fromDeg());
                tempSpinner.setValue(march.tempC());
                pressureSpinner.setValue(march.pressureMbar());
                weatherStatusLabel.setText(LateMarch.label(hour) + ": " + LateMarch.reading(hour).conditionText);
            } else {
                turbulencePctSpinner.setValue(17.0);
                SwingUtilities.invokeLater(() -> doFetch[0].run());
            }
        });

        FormBuilder weatherForm = new FormBuilder();
        weatherForm.addRow("Weather to design for:", conditions);
        weatherForm.addRow("", hintLabel(LATE_MARCH_HINT));
        weatherForm.addRow("Launch site (weather pulled for this location):", weatherSiteSelector);
        weatherForm.addRow("", fetchButton);
        weatherForm.addRow("Or plan for a future launch time:", forecastRow);
        weatherForm.addRow("", hintLabel("Forecasts are limited by your weatherapi.com plan's window (a few days " +
                "ahead on the free tier) -- requesting further out returns an error. Fetching either current or " +
                "forecast weather fills in the same fields below, which you can still hand-edit afterward."));
        weatherForm.addRow("", weatherStatusLabel);
        weatherForm.addRow("Wind average (m/s, from API -- editable):", windAvgSpinner);
        weatherForm.addRow("Wind gust (m/s, from API -- editable):", windGustSpinner);
        weatherForm.addRow("Wind std dev (m/s, ESTIMATED from gust -- override if you know better):", windStdDevSpinner);
        weatherForm.addRow("Turbulence intensity (%, NOT from API -- typical default, override as needed):", turbulencePctSpinner);
        weatherForm.addRow("Wind direction (deg, from API -- editable):", windDirSpinner);
        weatherForm.addRow("Temperature (C, from API -- editable):", tempSpinner);
        weatherForm.addRow("Pressure at the pad (mbar, from API and the site's height -- editable):", pressureSpinner);
        weatherForm.addRow("", hintLabel("Wind std dev isn't reported by the weather API -- it's estimated from the " +
                "gust value ((gust - avg) / 2.5, a rough turbulence rule of thumb), pre-filled but editable. " +
                "Turbulence intensity isn't reported either and defaults to 17% -- override both if you have better " +
                "local knowledge (a nearby anemometer log, prior field experience, etc)."));

        JTextField orkField = new JTextField();
        JButton inspectButton = new JButton("Inspect Rocket");
        JComboBox<RocketInspector.Item<MassComponent>> ballastCombo = new JComboBox<>();
        JComboBox<RocketInspector.Item<Parachute>> parachuteCombo = new JComboBox<>();
        JComboBox<RocketInspector.Item<TrapezoidFinSet>> finSetCombo = new JComboBox<>();
        ballastCombo.setEnabled(false);
        parachuteCombo.setEnabled(false);
        finSetCombo.setEnabled(false);

        RocketPreviewPanel previewPanel = new RocketPreviewPanel();
        previewPanel.setShowPointMasses(false);
        previewPanel.setPreferredSize(new Dimension(880, 160));
        previewPanel.setBorder(BorderFactory.createTitledBorder("Rocket preview"));

        final SimRunner[] inspectedRunner = new SimRunner[1];

        final boolean[] inspectedPlain = new boolean[1];
        final JLabel recoveryLabel = new JLabel(" ");
        Runnable[] reinspect = new Runnable[1];
        java.util.function.Consumer<Boolean> doInspect = quiet -> {
            File ork = quiet ? new File(orkField.getText().trim()) : requireFile(orkField, "rocket .ork file");
            if (ork == null || !ork.isFile()) return;
            try {
                RocketOptionsPanel opts = rocketOptions3;
                inspectedPlain[0] = opts == null || opts.options().isEmpty();
                inspectedRunner[0] = inspectInto(ork, opts, previewPanel, ballastCombo, parachuteCombo, finSetCombo, recoveryLabel, quiet, 3);
            } catch (Exception ex) {
                if (!quiet) JOptionPane.showMessageDialog(this, "Could not inspect rocket: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
            }
        };
        reinspect[0] = () -> {
            if (inspectedRunner[0] != null) doInspect.accept(true);
        };
        inspectButton.addActionListener(e -> doInspect.accept(false));

        FormBuilder rocketForm = new FormBuilder();
        rocketForm.addFileRow("Rocket (.ork) file:", orkField, true, "OpenRocket files (*.ork)", "ork");
        rocketForm.addRow("", rocketOptions3);
        rocketForm.addRow("", inspectButton);
        rocketForm.addRow("Ballast component:", ballastCombo);
        rocketForm.addRow("Parachute (held fixed):", parachuteCombo);
        rocketForm.addRow("Fin set to solve:", finSetCombo);
        rocketForm.addRow("", recoveryLabel);
        rocketOptions3.addChangeListener(() -> reinspect[0].run());

        JSpinner targetApogee = new JSpinner(new SpinnerNumberModel(243.84, 0.0, 100000.0, 1.0));
        JSpinner targetTimeMin = new JSpinner(new SpinnerNumberModel(37.5, 0.0, 600.0, 0.5));
        JSpinner targetTimeMax = new JSpinner(new SpinnerNumberModel(39.5, 0.0, 600.0, 0.5));

        FormBuilder targetForm = new FormBuilder();
        targetForm.addRow("Target apogee (m):", targetApogee);
        targetForm.addRow("Target flight time min (s):", targetTimeMin);
        targetForm.addRow("Target flight time max (s):", targetTimeMax);

        JSpinner maxBallastKg = new JSpinner(new SpinnerNumberModel(5.0, 0.0, 1000.0, 0.5));
        JSpinner maxFinHeightM = new JSpinner(new SpinnerNumberModel(0.5, 0.01, 10.0, 0.05));
        JSpinner maxHoleRadiusIn = new JSpinner(new SpinnerNumberModel(3.5, 0.0, 4.0, 0.1));
        JSpinner maxSolverPasses = new JSpinner(new SpinnerNumberModel(1000, 1, 100000, 50));
        JSpinner localSweepSamples = new JSpinner(new SpinnerNumberModel(1000, 50, 200000, 100));
        JButton bigRocketButton = new JButton("Big rocket? Use larger bounds");
        bigRocketButton.addActionListener(e -> {
            DesignSolver.Bounds big = DesignSolver.Bounds.big();
            maxBallastKg.setValue(big.maxBallastKg);
            maxFinHeightM.setValue(big.maxFinHeightM);
        });

        bindPersistentText("engine4.orkFile", orkField);
        bindPersistentSpinner("engine4.targetApogee", targetApogee);
        bindPersistentSpinner("engine4.targetTimeMin", targetTimeMin);
        bindPersistentSpinner("engine4.targetTimeMax", targetTimeMax);
        bindPersistentSpinner("engine4.maxBallastKg", maxBallastKg);
        bindPersistentSpinner("engine4.maxFinHeightM", maxFinHeightM);
        bindPersistentSpinner("engine4.maxHoleRadiusIn", maxHoleRadiusIn);
        bindPersistentSpinner("engine4.maxSolverPasses", maxSolverPasses);
        bindPersistentSpinner("engine4.localSweepSamples", localSweepSamples);
        JCheckBox varyBuild = new JCheckBox("Vary motor impulse, dry mass and CG, parachute Cd and rod tilt too", true);
        varyBuild.setToolTipText("Each sweep sample also draws its own motor (3% impulse), mass (1%), CG (3 mm), parachute Cd (5%) and rod tilt (1 deg), so the ARC score +/- includes what changes between real launches.");
        bindPersistentCheck("engine4.varyBuild", varyBuild);

        FormBuilder boundsForm = new FormBuilder();
        boundsForm.addRow("Max ballast (kg):", maxBallastKg);
        boundsForm.addRow("Max fin height (m):", maxFinHeightM);
        boundsForm.addRow("Max parachute center hole radius (in, 4 in = 8 in diameter max):", maxHoleRadiusIn);
        boundsForm.addRow("Max solver passes (ballast+fin+hole rounds):", maxSolverPasses);
        boundsForm.addRow("Local-conditions sweep sample count:", localSweepSamples);
        boundsForm.addRow("", varyBuild);
        boundsForm.addRow("", bigRocketButton);
        boundsForm.addRow("", hintLabel("The local-conditions sweep re-uses the ALREADY-SOLVED design (fixed ballast/" +
                "fin height/hole radius) across a narrow, realistic day-of envelope centered on the pulled weather -- " +
                "not Full Factorial Sweep's wide worst-case envelope. Margin fin sets always re-solve fin height only at +/-0.5 " +
                "and +/-1.0 wind-speed std deviations around the pulled average, holding ballast and hole radius fixed."));

        JTextField outDirField = new JTextField();
        bindPersistentText("engine4.outDir", outDirField);
        FormBuilder outputForm = new FormBuilder();
        outputForm.addDirRow("Output folder (blank = \"" + OutputNaming.WEATHER_DESIGN_FOLDER + "\" next to the rocket file):", outDirField);
        outputForm.addRow("CAD export mesh:", new MeshSourceCheckBox("Use the team CAD model (ARC V2, MOD3C) for the main design and margin fin sets (unchecked = generated mesh)"));
        outputForm.addRow("", hintLabel("Each run gets its own new subfolder (&lt;rocketName&gt;_weatherdesign_&lt;timestamp&gt;/) " +
                "inside the output folder above -- the solved .ork, both CAD exports, the local sweep .xlsx, and all " +
                "four margin fin CAD pairs land together in that one run subfolder."));

        Box groupedForm = Box.createVerticalBox();
        groupedForm.add(titledGroup("Weather", weatherForm.panel()));
        groupedForm.add(titledGroup("Rocket & components", rocketForm.panel()));
        groupedForm.add(titledGroup("Targets", targetForm.panel()));
        groupedForm.add(titledGroup("Search bounds & local sweep settings", boundsForm.panel()));
        groupedForm.add(titledGroup("Output", outputForm.panel()));

        LeaderboardPanel mainLeaderboard = new LeaderboardPanel(
                "Closest simulation to target seen so far -- main solve (live)", "Error score");
        LeaderboardPanel localLeaderboard = new LeaderboardPanel(
                "Most favorable local conditions seen so far -- day-of variability check (live)", "Error score");
        JPanel leaderboards = new JPanel(new GridLayout(2, 1, 0, 6));
        leaderboards.add(mainLeaderboard);
        leaderboards.add(localLeaderboard);

        JLabel engine4EtaLabel = new JLabel(" ");
        engine4EtaLabel.setFont(engine4EtaLabel.getFont().deriveFont(Font.BOLD));

        JButton runButton = new JButton("Run Weather-Driven Design (Solve + CAD + Sweep + Margin Fins)");
        stylePrimaryButton(runButton);
        JButton reportButton = new JButton("Generate PDF Report");
        reportButton.setEnabled(false);
        reportButton.setToolTipText("Enabled after a run completes -- summarizes the solved design, weather used, and margin fin sets.");
        final WeatherDrivenDesign.Result[] lastResult = new WeatherDrivenDesign.Result[1];
        final WeatherClient.Reading[] lastWeather = new WeatherClient.Reading[1];
        final double[] lastTargets = new double[3];
        runButton.addActionListener(e -> {
            if (inspectedRunner[0] == null) {
                JOptionPane.showMessageDialog(this, "Click 'Inspect Rocket' first so the solver knows which " +
                        "ballast/parachute/fin set to use.", "Not inspected yet", JOptionPane.WARNING_MESSAGE);
                return;
            }
            boolean march = marchHour(conditions) > 0;
            if (!march && !weatherClient.hasCached()) {
                JOptionPane.showMessageDialog(this, "No weather data yet -- wait for the fetch to finish (see status above).",
                        "Weather not ready", JOptionPane.WARNING_MESSAGE);
                return;
            }
            LaunchSite site = weatherSiteSelector.getSelectedSite();

            DesignSolver.ComponentSelection selection = new DesignSolver.ComponentSelection();
            RocketInspector.Item<MassComponent> ballastItem = (RocketInspector.Item<MassComponent>) ballastCombo.getSelectedItem();
            RocketInspector.Item<Parachute> chuteItem = (RocketInspector.Item<Parachute>) parachuteCombo.getSelectedItem();
            RocketInspector.Item<TrapezoidFinSet> finItem = (RocketInspector.Item<TrapezoidFinSet>) finSetCombo.getSelectedItem();
            if (ballastItem != null) selection.ballastComponents = List.of(ballastItem.component);
            if (chuteItem != null) selection.parachute = chuteItem.component;
            if (finItem != null) selection.finSet = finItem.component;

            DesignSolver.Bounds bounds = new DesignSolver.Bounds();
            bounds.maxBallastKg = (Double) maxBallastKg.getValue();
            bounds.maxFinHeightM = (Double) maxFinHeightM.getValue();
            bounds.maxHoleRadiusM = (Double) maxHoleRadiusIn.getValue() * 0.0254;
            bounds.maxOuterIters = (Integer) maxSolverPasses.getValue();
            bounds.varyBuild = varyBuild.isSelected();
            bounds.lateMarch = march;
            bounds.hour = LateMarch.hour(marchHour(conditions));

            SimRunner runner = inspectedRunner[0];
            File ork = new File(orkField.getText().trim());
            File outDir = resolveOutDir(outDirField, ork, OutputNaming.WEATHER_DESIGN_FOLDER);
            int sweepSamples = (Integer) localSweepSamples.getValue();

            WeatherClient.Reading base = march ? LateMarch.reading(bounds.hour) : weatherClient.cachedReading();
            WeatherClient.Reading effective = new WeatherClient.Reading(
                    base.locationName, (Double) windAvgSpinner.getValue(), (Double) windGustSpinner.getValue(),
                    (Double) windDirSpinner.getValue(), (Double) tempSpinner.getValue(), (Double) pressureSpinner.getValue(),
                    base.conditionText, base.fetchedAt);
            double windStdDevMs = (Double) windStdDevSpinner.getValue();
            double turbulencePct = (Double) turbulencePctSpinner.getValue();

            mainLeaderboard.clear();
            localLeaderboard.clear();
            engine4EtaLabel.setText("Starting...");
            runJob("Weather-Driven Design", listener -> {
                ProgressListener combined = (processed, total, etaSeconds) -> {
                    listener.onProgress(processed, total, etaSeconds);
                    SwingUtilities.invokeLater(() -> {
                        if (total > 0) {
                            engine4EtaLabel.setText(String.format("Progress: %,d / %,d -- ETA %s",
                                    processed, total, Double.isNaN(etaSeconds) ? "--" : EtaTracker.formatDuration(etaSeconds)));
                        }
                    });
                };
                try {
                    File runOrk = prepareRocket(rocketOptions3, ork, selection.parachute);
                    // The inspected rocket has the options applied in memory; reuse it only when it's exactly the file.
                    boolean reuse = runOrk.equals(ork) && inspectedPlain[0];
                    SimRunner runRunner = reuse ? runner : new SimRunner(runOrk);
                    DesignSolver.ComponentSelection runSel = reuse ? selection
                            : RocketOptionsPanel.remap(selection, runRunner.getDocument().getRocket());
                    WeatherDrivenDesign.Result result = WeatherDrivenDesign.run(
                            runRunner, runOrk, effective, windStdDevMs, turbulencePct,
                            (Double) targetApogee.getValue(), (Double) targetTimeMin.getValue(), (Double) targetTimeMax.getValue(),
                            site, runSel, bounds, sweepSamples, outDir, combined, mainLeaderboard::update, localLeaderboard::update
                    );
                    if (result != null && result.runDir != null) openDirectory(result.runDir);
                    if (result != null) {
                        lastResult[0] = result;
                        Findings.HOST.add(() -> Interpret.weather(runOrk, result, ArcScore.Targets.of((Double) targetApogee.getValue(), (Double) targetTimeMin.getValue(), (Double) targetTimeMax.getValue())));
                        lastWeather[0] = effective;
                        lastTargets[0] = (Double) targetApogee.getValue();
                        lastTargets[1] = (Double) targetTimeMin.getValue();
                        lastTargets[2] = (Double) targetTimeMax.getValue();
                        SwingUtilities.invokeLater(() -> reportButton.setEnabled(true));
                    }
                } finally {
                    SwingUtilities.invokeLater(() -> engine4EtaLabel.setText("Done."));
                }
            });
        });

        reportButton.addActionListener(e -> {
            if (lastResult[0] == null) return;
            runJob("Weather-Driven Design: Generate PDF Report", listener -> {
                File runDir = lastResult[0].runDir != null ? lastResult[0].runDir : AppConfig.appDir();
                File reportPdf = new File(runDir, "weather_design_report.pdf");
                ReportGenerator.generateWeatherDesignReport(lastResult[0], lastWeather[0],
                        lastTargets[0], lastTargets[1], lastTargets[2], reportPdf);
                System.out.println("Wrote " + reportPdf.getAbsolutePath());
                openFileLocation(reportPdf);
            });
        });

        JPanel top = new JPanel(new BorderLayout());
        top.add(previewPanel, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(groupedForm);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        top.add(scroll, BorderLayout.CENTER);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(verticalSplit(top, leaderboards, 0.6), BorderLayout.CENTER);
        JPanel bottomRow = new JPanel(new BorderLayout());
        bottomRow.add(engine4EtaLabel, BorderLayout.NORTH);
        bottomRow.add(buttonRow(runButton, reportButton), BorderLayout.SOUTH);
        panel.add(bottomRow, BorderLayout.SOUTH);
        return withPadding(panel);
    }

    /**
     * Inspect Rocket for the Design Solver and Weather-Driven Design: loads the rocket, applies the tab's rocket options in memory (the file isn't
     * touched) so the components listed are the ones that will fly, fills the combos and the "Flies with" line. When
     * re-inspecting after an option changed ({@code quiet}), the picks are kept by component id, which the options
     * don't change.
     */
    @SuppressWarnings("unchecked")
    private SimRunner inspectInto(File ork, RocketOptionsPanel opts, RocketPreviewPanel previewPanel,
                                  JComboBox<RocketInspector.Item<MassComponent>> ballastCombo,
                                  JComboBox<RocketInspector.Item<Parachute>> parachuteCombo,
                                  JComboBox<RocketInspector.Item<TrapezoidFinSet>> finSetCombo,
                                  JLabel recovery, boolean quiet, int engine) throws Exception {
        java.util.UUID keepB = quiet ? idOfItem(ballastCombo) : null, keepC = quiet ? idOfItem(parachuteCombo) : null,
                keepF = quiet ? idOfItem(finSetCombo) : null;
        SimRunner runner = new SimRunner(ork);
        info.openrocket.core.rocketcomponent.Rocket rocket = runner.getDocument().getRocket();
        com.arc.sim.lib.RocketOptions o = opts == null ? new com.arc.sim.lib.RocketOptions() : opts.options();
        if (keepC != null) o.parachuteTarget = keepC.toString();
        String optionsError = null;
        if (!o.isEmpty()) {
            try {
                o.applyTo(runner.getDocument());
            } catch (IllegalArgumentException ex) {
                optionsError = ex.getMessage();
            }
        }
        previewPanel.setGeometry(RocketGeometryExtractor.extract(rocket), ork.getName());

        List<RocketInspector.Item<MassComponent>> masses = RocketInspector.listMassComponents(rocket);
        List<RocketInspector.Item<Parachute>> chutes = RocketInspector.listParachutes(rocket);
        List<RocketInspector.Item<TrapezoidFinSet>> fins = RocketInspector.listTrapezoidFinSets(rocket);
        ballastCombo.setModel(new DefaultComboBoxModel<>(masses.toArray(new RocketInspector.Item[0])));
        parachuteCombo.setModel(new DefaultComboBoxModel<>(chutes.toArray(new RocketInspector.Item[0])));
        finSetCombo.setModel(new DefaultComboBoxModel<>(fins.toArray(new RocketInspector.Item[0])));
        if (!selectById(ballastCombo, keepB)) selectMatching(ballastCombo, RocketInspector.suggestBallastDefault(rocket));
        if (!selectById(parachuteCombo, keepC)) selectMatching(parachuteCombo, RocketInspector.suggestMainParachuteDefault(chutes));
        if (!selectById(finSetCombo, keepF)) selectMatching(finSetCombo, RocketInspector.suggestFinSetDefault(fins));
        ballastCombo.setEnabled(!masses.isEmpty());
        parachuteCombo.setEnabled(!chutes.isEmpty());
        finSetCombo.setEnabled(!fins.isEmpty());

        RocketInspector.Item<Parachute> held = (RocketInspector.Item<Parachute>) parachuteCombo.getSelectedItem();
        String line = com.arc.sim.lib.RocketOptions.recoverySummary(rocket, held == null ? null : held.component);
        recovery.setText("<html><small>" + (optionsError == null ? "" : "<font color='#b01c2e'>Rocket options: "
                + optionsError.replace("<", "&lt;") + "</font><br>") + line.replace("<", "&lt;") + "</small></html>");
        if (!quiet) {
            appendLog(String.format("Inspected %s: found %d mass component(s), %d parachute(s), %d trapezoidal fin set(s).%s%n",
                    ork.getName(), masses.size(), chutes.size(), fins.size(),
                    engine == 2 ? " Defaults pre-selected -- override any of them below if the guess is wrong." : ""));
            if (!o.isEmpty()) appendLog("  With the rocket options (" + o.describe() + "). " + line + "\n");
            if (fins.isEmpty()) {
                appendLog(engine == 2 ? "WARNING: no trapezoidal fin sets found -- Design Solver needs one to drive fin height/sweep. "
                        + "If your fins are a different shape (freeform/elliptical), this engine can't solve fin geometry for this rocket.\n"
                        : "WARNING: no trapezoidal fin sets found -- Weather-Driven Design needs one, same as Design Solver.\n");
            }
        }
        return runner;
    }

    private static <T extends info.openrocket.core.rocketcomponent.RocketComponent> java.util.UUID idOfItem(JComboBox<RocketInspector.Item<T>> combo) {
        Object o = combo.getSelectedItem();
        return o instanceof RocketInspector.Item<?> it && it.component instanceof info.openrocket.core.rocketcomponent.RocketComponent c ? c.getID() : null;
    }

    private static <T extends info.openrocket.core.rocketcomponent.RocketComponent> boolean selectById(JComboBox<RocketInspector.Item<T>> combo, java.util.UUID id) {
        if (id == null) return false;
        for (int i = 0; i < combo.getModel().getSize(); i++) {
            if (combo.getModel().getElementAt(i).component.getID().equals(id)) {
                combo.setSelectedIndex(i);
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static <T> void selectMatching(JComboBox<RocketInspector.Item<T>> combo, T target) {
        if (target == null) return;
        ComboBoxModel<RocketInspector.Item<T>> model = combo.getModel();
        for (int i = 0; i < model.getSize(); i++) {
            if (model.getElementAt(i).component == target) {
                combo.setSelectedIndex(i);
                return;
            }
        }
    }

    /** For the Ask tab. Launch Day and Flight Logs are pages, not tabs. */
    private void openTab(String title) {
        int i = mainTabs == null ? -1 : mainTabs.indexOfTab(title);
        if (i >= 0) mainTabs.setSelectedIndex(i);
        else Dialogs.message(this, title + " is in the browser version. Start it on the Hosting tab.", "Ask", JOptionPane.INFORMATION_MESSAGE);
    }

    private class SiteSelector extends JPanel {
        private final JComboBox<Object> combo;
        private final JSpinner latSpinner;
        private final JSpinner lonSpinner;
        private final JSpinner altSpinner;
        private final JButton locateButton;

        private static final String CUSTOM = "Custom...";

        SiteSelector() {
            super(new FlowLayout(FlowLayout.LEFT, 6, 0));
            combo = new JComboBox<>();
            combo.addItem(LaunchSite.SPAAR_LANCASTER);
            combo.addItem(LaunchSite.MDRA_SOD_FARM);
            combo.addItem(LaunchSite.MDRA_HIGGS_FARM);
            combo.addItem(CUSTOM);
            for (LaunchSite s : LaunchSite.narClubs()) combo.addItem(s);
            combo.setPrototypeDisplayValue(LaunchSite.SPAAR_LANCASTER);
            combo.setMaximumRowCount(20);
            combo.setToolTipText(LaunchSite.NAR_NOTE);
            latSpinner = new JSpinner(new SpinnerNumberModel(39.0, -90.0, 90.0, 0.0001));
            lonSpinner = new JSpinner(new SpinnerNumberModel(-76.1, -180.0, 180.0, 0.0001));
            altSpinner = new JSpinner(new SpinnerNumberModel(100.0, -500.0, 10000.0, 1.0));
            ((JSpinner.NumberEditor) latSpinner.getEditor()).getFormat().setMaximumFractionDigits(5);
            ((JSpinner.NumberEditor) lonSpinner.getEditor()).getFormat().setMaximumFractionDigits(5);
            latSpinner.setPreferredSize(new Dimension(90, latSpinner.getPreferredSize().height));
            lonSpinner.setPreferredSize(new Dimension(90, lonSpinner.getPreferredSize().height));
            altSpinner.setPreferredSize(new Dimension(70, altSpinner.getPreferredSize().height));
            locateButton = new JButton("Use Current Location");
            locateButton.setToolTipText("Resolve this machine's current position (on-device fix if available, "
                    + "otherwise an IP-geolocation approximation) and fill it in as a Custom site.");

            setCustomFieldsEnabled(false);
            syncSpinnersToSelection();
            combo.addActionListener(e -> {
                setCustomFieldsEnabled(combo.getSelectedItem() == CUSTOM);
                syncSpinnersToSelection();
            });
            locateButton.addActionListener(e -> onLocateCurrentPosition());

            add(combo);
            add(new JLabel("lat:"));
            add(latSpinner);
            add(new JLabel("lon:"));
            add(lonSpinner);
            add(new JLabel("alt(m):"));
            add(altSpinner);
            add(locateButton);
        }

        private void onLocateCurrentPosition() {
            locateButton.setEnabled(false);
            locateButton.setText("Locating...");
            new SwingWorker<DeviceLocation.Reading, Void>() {
                @Override
                protected DeviceLocation.Reading doInBackground() throws Exception {
                    return DeviceLocation.fetch(weatherApiKey());
                }

                @Override
                protected void done() {
                    locateButton.setEnabled(true);
                    locateButton.setText("Use Current Location");
                    try {
                        DeviceLocation.Reading r = get();
                        combo.setSelectedItem(CUSTOM);
                        latSpinner.setValue(r.latitudeDeg);
                        lonSpinner.setValue(r.longitudeDeg);
                        altSpinner.setValue(r.altitudeM);
                        System.out.printf("Current location resolved via %s: %.5f, %.5f, %.0f m%n",
                                r.source, r.latitudeDeg, r.longitudeDeg, r.altitudeM);
                        System.out.println(r.accuracyNote);
                    } catch (Exception ex) {
                        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                        System.err.println("Could not resolve current location: " + cause.getMessage());
                        JOptionPane.showMessageDialog(SiteSelector.this,
                                "Could not resolve current location:\n" + cause.getMessage(),
                                "Location unavailable", JOptionPane.WARNING_MESSAGE);
                    }
                }
            }.execute();
        }

        private void setCustomFieldsEnabled(boolean enabled) {
            latSpinner.setEnabled(enabled);
            lonSpinner.setEnabled(enabled);
            altSpinner.setEnabled(enabled);
        }

        /** Late-March conditions belong to one field: show it and lock the choice. */
        void lockToSpaar(boolean lock) {
            if (lock) combo.setSelectedItem(LaunchSite.SPAAR_LANCASTER);
            combo.setEnabled(!lock);
            locateButton.setEnabled(!lock);
        }

        private void syncSpinnersToSelection() {
            LaunchSite preset = combo.getSelectedItem() instanceof LaunchSite l ? l : null;
            if (preset != null) {
                latSpinner.setValue(preset.latitudeDeg);
                lonSpinner.setValue(preset.longitudeDeg);
                altSpinner.setValue(preset.altitudeM);
            }
        }

        LaunchSite getSelectedSite() {
            if (combo.getSelectedItem() instanceof LaunchSite l) return l;
            return LaunchSite.custom((Double) latSpinner.getValue(), (Double) lonSpinner.getValue(), (Double) altSpinner.getValue());
        }
    }

    private class MultiSiteSelector extends JPanel {
        private final JCheckBox mdraBox;
        private final JCheckBox spaarBox;
        private final JCheckBox narBox;
        private final JComboBox<LaunchSite> narCombo;
        private final JCheckBox customBox;
        private final JSpinner latSpinner;
        private final JSpinner lonSpinner;
        private final JSpinner altSpinner;
        private final JButton locateButton;

        MultiSiteSelector() {
            super(new FlowLayout(FlowLayout.LEFT, 6, 0));
            mdraBox = new JCheckBox(LaunchSite.MDRA_SOD_FARM.label, true);
            narBox = new JCheckBox("NAR club:", false);
            narCombo = new JComboBox<>(LaunchSite.narClubs().toArray(new LaunchSite[0]));
            narCombo.setPrototypeDisplayValue(LaunchSite.SPAAR_LANCASTER);
            narCombo.setMaximumRowCount(20);
            narCombo.setToolTipText(LaunchSite.NAR_NOTE);
            narCombo.setEnabled(false);
            narBox.addActionListener(e -> narCombo.setEnabled(narBox.isSelected()));
            spaarBox = new JCheckBox(LaunchSite.SPAAR_LANCASTER.label, true);
            customBox = new JCheckBox("Custom...", false);
            latSpinner = new JSpinner(new SpinnerNumberModel(39.0, -90.0, 90.0, 0.0001));
            lonSpinner = new JSpinner(new SpinnerNumberModel(-76.1, -180.0, 180.0, 0.0001));
            altSpinner = new JSpinner(new SpinnerNumberModel(100.0, -500.0, 10000.0, 1.0));
            ((JSpinner.NumberEditor) latSpinner.getEditor()).getFormat().setMaximumFractionDigits(5);
            ((JSpinner.NumberEditor) lonSpinner.getEditor()).getFormat().setMaximumFractionDigits(5);
            latSpinner.setPreferredSize(new Dimension(90, latSpinner.getPreferredSize().height));
            lonSpinner.setPreferredSize(new Dimension(90, lonSpinner.getPreferredSize().height));
            altSpinner.setPreferredSize(new Dimension(70, altSpinner.getPreferredSize().height));
            locateButton = new JButton("Use Current Location");
            locateButton.setToolTipText("Resolve this machine's current position (on-device fix if available, "
                    + "otherwise an IP-geolocation approximation), check Custom, and fill it in.");

            setCustomFieldsEnabled(false);
            customBox.addActionListener(e -> setCustomFieldsEnabled(customBox.isSelected()));
            locateButton.addActionListener(e -> onLocateCurrentPosition());

            add(spaarBox);
            add(mdraBox);
            add(narBox);
            add(narCombo);
            add(customBox);
            add(new JLabel("lat:"));
            add(latSpinner);
            add(new JLabel("lon:"));
            add(lonSpinner);
            add(new JLabel("alt(m):"));
            add(altSpinner);
            add(locateButton);
        }

        private void onLocateCurrentPosition() {
            locateButton.setEnabled(false);
            locateButton.setText("Locating...");
            new SwingWorker<DeviceLocation.Reading, Void>() {
                @Override
                protected DeviceLocation.Reading doInBackground() throws Exception {
                    return DeviceLocation.fetch(weatherApiKey());
                }

                @Override
                protected void done() {
                    locateButton.setEnabled(true);
                    locateButton.setText("Use Current Location");
                    try {
                        DeviceLocation.Reading r = get();
                        customBox.setSelected(true);
                        setCustomFieldsEnabled(true);
                        latSpinner.setValue(r.latitudeDeg);
                        lonSpinner.setValue(r.longitudeDeg);
                        altSpinner.setValue(r.altitudeM);
                        System.out.printf("Current location resolved via %s: %.5f, %.5f, %.0f m%n",
                                r.source, r.latitudeDeg, r.longitudeDeg, r.altitudeM);
                        System.out.println(r.accuracyNote);
                    } catch (Exception ex) {
                        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                        System.err.println("Could not resolve current location: " + cause.getMessage());
                        JOptionPane.showMessageDialog(MultiSiteSelector.this,
                                "Could not resolve current location:\n" + cause.getMessage(),
                                "Location unavailable", JOptionPane.WARNING_MESSAGE);
                    }
                }
            }.execute();
        }

        private void setCustomFieldsEnabled(boolean enabled) {
            latSpinner.setEnabled(enabled);
            lonSpinner.setEnabled(enabled);
            altSpinner.setEnabled(enabled);
        }

        List<LaunchSite> getSelectedSites() {
            List<LaunchSite> sites = new java.util.ArrayList<>();
            if (spaarBox.isSelected()) sites.add(LaunchSite.SPAAR_LANCASTER);
            if (mdraBox.isSelected()) sites.add(LaunchSite.MDRA_SOD_FARM);
            if (narBox.isSelected()) sites.add((LaunchSite) narCombo.getSelectedItem());
            if (customBox.isSelected()) {
                sites.add(LaunchSite.custom((Double) latSpinner.getValue(), (Double) lonSpinner.getValue(), (Double) altSpinner.getValue()));
            }
            return sites;
        }

        void setSelectedSites(List<LaunchSite> sites) {
            mdraBox.setSelected(false);
            spaarBox.setSelected(false);
            narBox.setSelected(false);
            narCombo.setEnabled(false);
            customBox.setSelected(false);
            setCustomFieldsEnabled(false);
            for (LaunchSite site : sites) {
                if (site.latitudeDeg == LaunchSite.MDRA_SOD_FARM.latitudeDeg && site.longitudeDeg == LaunchSite.MDRA_SOD_FARM.longitudeDeg) {
                    mdraBox.setSelected(true);
                } else if (site.latitudeDeg == LaunchSite.SPAAR_LANCASTER.latitudeDeg && site.longitudeDeg == LaunchSite.SPAAR_LANCASTER.longitudeDeg) {
                    spaarBox.setSelected(true);
                } else if (site.id.startsWith("NAR_") && !narBox.isSelected()) {
                    narBox.setSelected(true);
                    narCombo.setEnabled(true);
                    narCombo.setSelectedItem(site);
                } else {
                    customBox.setSelected(true);
                    setCustomFieldsEnabled(true);
                    latSpinner.setValue(site.latitudeDeg);
                    lonSpinner.setValue(site.longitudeDeg);
                    altSpinner.setValue(site.altitudeM);
                }
            }
        }

        List<String> getSelectedSiteSpecs() {
            List<String> specs = new java.util.ArrayList<>();
            if (spaarBox.isSelected()) specs.add(LaunchSite.SPAAR_LANCASTER.id);
            if (mdraBox.isSelected()) specs.add(LaunchSite.MDRA_SOD_FARM.id);
            if (narBox.isSelected()) specs.add(((LaunchSite) narCombo.getSelectedItem()).id);
            if (customBox.isSelected()) {
                specs.add(String.format("CUSTOM:%s|%s|%s", latSpinner.getValue(), lonSpinner.getValue(), altSpinner.getValue()));
            }
            return specs;
        }
    }

    private static void bindPersistentText(String key, JTextField field) {
        String saved = AppConfig.get().getField(key, null);
        if (saved != null && !saved.isBlank()) field.setText(saved);
        javax.swing.event.DocumentListener listener = new javax.swing.event.DocumentListener() {
            private void save() { AppConfig.get().setField(key, field.getText()); }
            public void insertUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { save(); }
        };
        field.getDocument().addDocumentListener(listener);
    }

    /**
     * Public link through a Cloudflare tunnel. Quick tunnel by default (random trycloudflare.com address); a named
     * tunnel and hostname give a fixed address on your own domain. Emails, if given, gate a quick tunnel behind a
     * Cloudflare one-time PIN.
     */
    private void showPublicDialog() {
        int port = com.arc.sim.web.WebServer.DEFAULT_PORT;
        if (com.arc.sim.web.Tunnel.isRunning()) {
            showPublicLink(com.arc.sim.web.Tunnel.url() + "/?key=" + com.arc.sim.web.WebServer.currentShareKey());
            return;
        }
        if (com.arc.sim.web.Tunnel.findCloudflared() == null) {
            JOptionPane.showMessageDialog(this, "<html>The public link needs Cloudflare's <b>cloudflared</b>.<br>"
                    + "Install it once in Terminal with:<br><br><tt>brew install cloudflared</tt><br><br>then try again.</html>",
                    "Share publicly", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        AppConfig cfg = AppConfig.get();
        JTextField mail = new JTextField(cfg.getField("web.allowedMail", ""), 30);
        JTextField tunnel = new JTextField(cfg.getField("web.tunnelName", ""), 30);
        JTextField host = new JTextField(cfg.getField("web.tunnelHost", ""), 30);
        FormBuilder f = new FormBuilder();
        f.addRow("Only these emails (optional):", mail);
        f.addRow("", new JLabel("<html><small>Comma separated, e.g. you@gmail.com, @school.org. Visitors get a one-time PIN by email "
                + "before the page loads. Quick links only.</small></html>"));
        f.addRow("Named tunnel (optional):", tunnel);
        f.addRow("Its hostname:", host);
        f.addRow("", new JLabel("<html><small>Leave both blank for a quick link on trycloudflare.com that changes every time. "
                + "For a fixed address on your domain, see README &gt; Browser mode &gt; Your own domain.</small></html>"));
        int ok = JOptionPane.showConfirmDialog(this, f.panel(), "Share publicly with Cloudflare", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;
        cfg.setField("web.allowedMail", mail.getText().trim());
        cfg.setField("web.tunnelName", tunnel.getText().trim());
        cfg.setField("web.tunnelHost", host.getText().trim());
        cfg.save();
        appendLog("Starting Cloudflare tunnel...\n");
        new Thread(() -> {
            try {
                String link = com.arc.sim.web.WebServer.startPublic(port, blankToNull(tunnel.getText()),
                        blankToNull(host.getText()), blankToNull(mail.getText()));
                SwingUtilities.invokeLater(() -> showPublicLink(link));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, ex.getMessage(), "Share publicly",
                        JOptionPane.ERROR_MESSAGE));
            }
        }, "start-tunnel").start();
    }

    /** Sets the password shared and public visitors sign in with. Returns false if cancelled. */
    private boolean showPasswordDialog() {
        JPasswordField p1 = new JPasswordField(20), p2 = new JPasswordField(20);
        FormBuilder f = new FormBuilder();
        f.addRow("New password:", p1);
        f.addRow("Again:", p2);
        f.addRow("", new JLabel("<html><small>At least 8 characters. Leave both blank to remove the password.<br>"
                + "Changing it signs everyone out.</small></html>"));
        while (true) {
            int ok = JOptionPane.showConfirmDialog(this, f.panel(), "Arc-Sim access password", JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.PLAIN_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) return false;
            String a = new String(p1.getPassword()), b = new String(p2.getPassword());
            if (!a.equals(b)) {
                JOptionPane.showMessageDialog(this, "The two entries differ.", "Arc-Sim access password", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            try {
                com.arc.sim.web.WebServer.setPassword(a);
                appendLog(a.isBlank() ? "Access password removed.\n" : "Access password set.\n");
                return true;
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Arc-Sim access password", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    /** The host's own password for /admin, to manage hosting from another computer. */
    private void showAdminPasswordDialog() {
        JPasswordField p1 = new JPasswordField(20), p2 = new JPasswordField(20);
        FormBuilder f = new FormBuilder();
        f.addRow("New admin password:", p1);
        f.addRow("Again:", p2);
        f.addRow("", new JLabel("<html><small>At least 10 characters, and not the visitors' password. Sign in with it at<br>"
                + "&lt;your address&gt;/admin (the ngrok or Cloudflare link) to get the Hosting tab and every engine.<br>"
                + "Leave both blank to turn /admin off." + (com.arc.sim.web.WebServer.hasAdminPassword() ? " One is set now." : "") + "</small></html>"));
        while (true) {
            int ok = JOptionPane.showConfirmDialog(this, f.panel(), "Arc-Sim admin password", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) return;
            String a = new String(p1.getPassword()), b = new String(p2.getPassword());
            if (!a.equals(b)) {
                JOptionPane.showMessageDialog(this, "The two entries differ.", "Arc-Sim admin password", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            try {
                com.arc.sim.web.WebServer.setAdminPassword(a);
                appendLog(a.isBlank() ? "Admin password removed; /admin is closed.\n" : "Admin password set. Sign in at <your address>/admin.\n");
                return;
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Arc-Sim admin password", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    /** Fixed public address through ngrok's free dev domain or Tailscale Funnel, behind the access password. */
    private void showFixedAddressDialog() {
        int port = com.arc.sim.web.WebServer.DEFAULT_PORT;
        if (com.arc.sim.web.Ngrok.isRunning()) {
            showPublicLink(com.arc.sim.web.Ngrok.url() + "/", "ngrok");
            return;
        }
        if (com.arc.sim.web.Funnel.isRunning()) {
            showPublicLink(com.arc.sim.web.Funnel.url() + "/", "funnel");
            return;
        }
        boolean haveNgrok = com.arc.sim.web.Ngrok.findNgrok() != null, haveTs = com.arc.sim.web.Funnel.findTailscale() != null;
        String provider;
        if (haveNgrok && haveTs) {
            Object[] opts = {"ngrok", "Tailscale Funnel", "Cancel"};
            int c = JOptionPane.showOptionDialog(this, "Which service should carry the fixed address?", "Public fixed address",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, opts, opts[0]);
            if (c != 0 && c != 1) return;
            provider = c == 0 ? "ngrok" : "funnel";
        } else if (haveNgrok || haveTs) {
            provider = haveNgrok ? "ngrok" : "funnel";
        } else {
            JOptionPane.showMessageDialog(this, "<html>The fixed address goes through ngrok (free account, address like "
                    + "abc123.ngrok-free.dev).<br><br>1. Sign up at ngrok.com and copy your authtoken from the dashboard.<br>"
                    + "2. In Terminal: <tt>brew install ngrok</tt><br>3. Then: <tt>ngrok config add-authtoken &lt;your token&gt;</tt><br>"
                    + "4. Come back here and try again.</html>", "Public fixed address", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (!com.arc.sim.web.WebServer.hasPassword()) {
            JOptionPane.showMessageDialog(this, "Pick the password visitors will sign in with.", "Public fixed address",
                    JOptionPane.INFORMATION_MESSAGE);
            if (!showPasswordDialog() || !com.arc.sim.web.WebServer.hasPassword()) return;
        }
        appendLog(provider.equals("ngrok") ? "Starting ngrok...\n" : "Turning on Tailscale Funnel...\n");
        new Thread(() -> {
            try {
                String link = provider.equals("ngrok") ? com.arc.sim.web.WebServer.startNgrok(port)
                        : com.arc.sim.web.WebServer.startFunnel(port);
                SwingUtilities.invokeLater(() -> showPublicLink(link, provider));
            } catch (com.arc.sim.web.Funnel.NeedsApproval na) {
                SwingUtilities.invokeLater(() -> {
                    JOptionPane.showMessageDialog(this, "<html>Tailscale asks you to allow Funnel once.<br>"
                            + "A browser page will open; approve it, then choose this menu item again.</html>",
                            "Public fixed address", JOptionPane.INFORMATION_MESSAGE);
                    com.arc.sim.web.WebServer.openBrowser(na.approveUrl);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, ex.getMessage(), "Public fixed address",
                        JOptionPane.ERROR_MESSAGE));
            }
        }, "start-fixed-address").start();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private void showPublicLink(String link) {
        showPublicLink(link, "cloudflare");
    }

    private void showPublicLink(String link, String provider) {
        appendLog("Public link: " + link + "\n");
        JTextArea area = new JTextArea(link, 2, 60);
        area.setEditable(false);
        area.setLineWrap(true);
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.add(new JLabel("<html>" + (com.arc.sim.web.WebServer.hasPassword() && !link.contains("?key=")
                ? "Same address every time. Visitors sign in with your Arc-Sim password.<br>"
                : "Anyone with this link can use Arc-Sim on this Mac while the app stays open.<br>")
                + "They can only reach OpenRocket/ and motors/, and can't change settings.</html>"), BorderLayout.NORTH);
        p.add(new JScrollPane(area), BorderLayout.CENTER);
        Object[] options = {"Copy link", "Stop public link", "Close"};
        int choice = JOptionPane.showOptionDialog(this, p, "Public link", JOptionPane.DEFAULT_OPTION,
                JOptionPane.INFORMATION_MESSAGE, null, options, options[0]);
        if (choice == 0) {
            java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(link), null);
            appendLog("Copied public link.\n");
        } else if (choice == 1) {
            switch (provider) {
                case "funnel" -> com.arc.sim.web.Funnel.stop();
                case "ngrok" -> com.arc.sim.web.Ngrok.stop();
                default -> com.arc.sim.web.WebServer.stopPublic();
            }
            appendLog("Public link closed.\n");
        }
    }

    /** Turns sharing on (restarting browser mode if it was local-only) and shows the links to send. */
    private void showShareDialog() {
        int port = com.arc.sim.web.WebServer.DEFAULT_PORT;
        if (!com.arc.sim.web.WebServer.isShared()) {
            int ok = JOptionPane.showConfirmDialog(this,
                    "Anyone who has the link can run simulations and read, add or change files in the Arc-Sim folder.\n"
                            + "Send it only to your team. Only this computer can change Arc-Sim's settings.\n\nShare browser mode on your network?",
                    "Share browser mode", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) return;
        }
        try {
            com.arc.sim.web.WebServer.start(port, true);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Could not start browser mode: " + ex.getMessage(), "Share browser mode",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }
        java.util.List<String> urls = com.arc.sim.web.WebServer.shareUrls();
        JTextArea links = new JTextArea(String.join("\n", urls), Math.max(2, urls.size()), 60);
        links.setEditable(false);
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.add(new JLabel("<html>Send one of these links to people on the same network (Wi-Fi or Tailscale).<br>"
                + "If macOS asks whether Java may accept incoming connections, click Allow.</html>"), BorderLayout.NORTH);
        p.add(new JScrollPane(links), BorderLayout.CENTER);
        Object[] options = {"Copy first link", "New key", "Stop sharing", "Close"};
        int choice = JOptionPane.showOptionDialog(this, p, "Share browser mode", JOptionPane.DEFAULT_OPTION,
                JOptionPane.INFORMATION_MESSAGE, null, options, options[0]);
        try {
            if (choice == 0 && !urls.isEmpty()) {
                java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                        .setContents(new java.awt.datatransfer.StringSelection(urls.get(0)), null);
                appendLog("Copied share link.\n");
            } else if (choice == 1) {
                com.arc.sim.web.WebServer.newShareKey();
                com.arc.sim.web.WebServer.stop();
                com.arc.sim.web.WebServer.start(port, true);
                appendLog("New share key; old links no longer work.\n");
                showShareDialog();
            } else if (choice == 2) {
                com.arc.sim.web.WebServer.start(port, false);
                appendLog("Browser mode is back to this computer only.\n");
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Share browser mode", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void bindPersistentCheck(String key, JCheckBox box) {
        String saved = AppConfig.get().getField(key, null);
        if (saved != null) box.setSelected(Boolean.parseBoolean(saved));
        box.addActionListener(e -> AppConfig.get().setField(key, String.valueOf(box.isSelected())));
    }

    private static void bindPersistentSpinner(String key, JSpinner spinner) {
        String saved = AppConfig.get().getField(key, null);
        if (saved != null) {
            try {
                Object cur = spinner.getValue();
                if (cur instanceof Integer) spinner.setValue((int) Double.parseDouble(saved));
                else spinner.setValue(Double.parseDouble(saved));
            } catch (Exception ignored) {
            }
        }
        spinner.addChangeListener(e -> AppConfig.get().setField(key, String.valueOf(spinner.getValue())));
    }

    private interface Job {
        void run(ProgressListener listener) throws Exception;
    }

    private RocketOptionsPanel newOptionsPanel(String prefix) {
        RocketOptionsPanel p = new RocketOptionsPanel(prefix);
        optionPanels.add(p);
        return p;
    }

    /** Applies the tab's rocket options to a copy of {@code ork} (or returns {@code ork} if none are set). */
    private File prepareRocket(RocketOptionsPanel panel, File ork) throws Exception {
        return prepareRocket(panel, ork, null);
    }

    /** As above; a parachute option replaces {@code heldChute} (the one picked as held fixed), else the main one. */
    private File prepareRocket(RocketOptionsPanel panel, File ork, Parachute heldChute) throws Exception {
        StringBuilder sb = new StringBuilder();
        com.arc.sim.lib.RocketOptions o = panel.options();
        if (heldChute != null) o.parachuteTarget = heldChute.getID().toString();
        File f = o.prepare(ork, null, sb);
        if (sb.length() > 0) appendLog(sb.toString());
        return f;
    }

    /** Queues a job in the job list at the bottom of the window; several run at once, each with its own row. */
    private void runJob(String name, Job job) {
        jobs.submit(name, job::run);
    }

    private void refreshCpuButton() {
        cpuButton.setText(CpuLimit.enabled()
                ? "CPU: " + CpuLimit.cores() + " of " + CpuLimit.TOTAL + " cores" + (CpuLimit.efficiencyOnly() ? " (efficiency)" : "")
                : "CPU: all " + CpuLimit.TOTAL + " cores");
    }

    private final ThreadLocal<Boolean> atLineStart = ThreadLocal.withInitial(() -> true);

    /**
     * Prefixes each line a job prints with the job's number ("#2 ") while more than one job is running, so
     * interleaved output stays readable.
     */
    private String tagLines(String text) {
        String tag = JobsPanel.JOB_TAG.get();
        if (tag == null || jobs.runningCount() < 2 || text.isEmpty()) {
            if (!text.isEmpty()) atLineStart.set(text.endsWith("\n"));
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        boolean start = atLineStart.get();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (start && c != '\n') {
                sb.append('[').append(tag).append("] ");
                start = false;
            }
            sb.append(c);
            if (c == '\n') start = true;
        }
        atLineStart.set(start);
        return sb.toString();
    }

    private void appendLog(String text) {
        if (SwingUtilities.isEventDispatchThread()) {
            log.append(text);
            log.setCaretPosition(log.getDocument().getLength());
        } else {
            SwingUtilities.invokeLater(() -> appendLog(text));
        }
    }

    private void redirectSystemStreamsToLog() {
        PrintStream original = System.out;
        OutputStream teeOut = new OutputStream() {
            @Override
            public void write(int b) {
                original.write(b);
                appendLog(String.valueOf((char) b));
            }

            @Override
            public void write(byte[] b, int off, int len) {
                original.write(b, off, len);
                appendLog(tagLines(new String(b, off, len, StandardCharsets.UTF_8)));
            }
        };
        PrintStream teeStream = new PrintStream(teeOut, true, StandardCharsets.UTF_8);
        System.setOut(teeStream);
        System.setErr(teeStream);
    }

    private JPanel withPadding(JPanel p) {
        p.setBorder(new EmptyBorder(12, 12, 12, 12));
        return p;
    }

    private JPanel buttonRow(JButton... buttons) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT));
        for (JButton b : buttons) row.add(b);
        return row;
    }

    private JSplitPane verticalSplit(JComponent top, JComponent bottom, double resizeWeight) {
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, top, bottom);
        split.setResizeWeight(resizeWeight);
        split.setOneTouchExpandable(true);
        split.setContinuousLayout(true);
        split.setBorder(null);
        return split;
    }

    private JPanel titledGroup(String title, JComponent content) {
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder(title),
                new EmptyBorder(2, 4, 6, 4)));
        wrapper.add(content, BorderLayout.CENTER);
        wrapper.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.setAlignmentX(Component.LEFT_ALIGNMENT);
        return wrapper;
    }

    private void stylePrimaryButton(JButton b) {
        b.setFont(b.getFont().deriveFont(Font.BOLD));
        b.setMargin(new Insets(6, 16, 6, 16));
    }

    private JLabel hintLabel(String htmlBodyText) {
        JLabel label = new JLabel("<html><body style='width: 560px'><i>" + htmlBodyText + "</i></body></html>");
        label.setForeground(Color.GRAY);
        return label;
    }

    private File requireFile(JTextField field, String label) {
        String path = field.getText().trim();
        if (path.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Please choose a " + label + ".", "Missing input", JOptionPane.WARNING_MESSAGE);
            return null;
        }
        File f = new File(path);
        if (!f.exists()) {
            JOptionPane.showMessageDialog(this, "File not found: " + path, "Missing input", JOptionPane.WARNING_MESSAGE);
            return null;
        }
        return f;
    }

    private File requireExistingFile(JTextField field, String label) {
        return requireFile(field, label);
    }

    private File resolveOutDir(JTextField field, File orkFile, String defaultFolderName) {
        String path = field.getText().trim();
        if (!path.isEmpty()) return new File(path);
        return OutputNaming.namedSubfolder(orkFile, defaultFolderName);
    }

    private void openFileLocation(File f) {
        try {
            if (Desktop.isDesktopSupported() && f.getParentFile() != null) {
                Desktop.getDesktop().open(f.getParentFile());
            }
        } catch (Exception ignored) {}
    }

    private void openDirectory(File dir) {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(dir);
            }
        } catch (Exception ignored) {}
    }

    private void editPropertiesFile(File file) {
        try {
            String content = file.exists() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : "";
            JTextArea editor = new JTextArea(content, 28, 70);
            editor.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            JScrollPane scroll = new JScrollPane(editor);
            int choice = JOptionPane.showConfirmDialog(this, scroll, "Edit " + file.getName(),
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (choice == JOptionPane.OK_OPTION) {
                Files.write(file.toPath(), editor.getText().getBytes(StandardCharsets.UTF_8));
                appendLog("Saved " + file.getAbsolutePath() + "\n");
            }
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Could not read/write file: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private class FormBuilder {
        private final JPanel p = new JPanel(new GridBagLayout());
        private int row = 0;

        JPanel panel() { return p; }

        void addRow(String label, JComponent field) {
            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(4, 4, 4, 4);
            c.gridx = 0; c.gridy = row; c.anchor = GridBagConstraints.WEST;
            p.add(new JLabel(label), c);
            c.gridx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
            p.add(field, c);
            row++;
        }

        JPanel addDirRow(String label, JTextField field) {
            JPanel rowPanel = new JPanel(new BorderLayout(4, 0));
            rowPanel.add(field, BorderLayout.CENTER);
            JPanel buttonsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            JButton browse = new JButton("Browse...");
            browse.addActionListener(e -> {
                JFileChooser chooser = new JFileChooser(lastDir);
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                int picked = chooser.showOpenDialog(ArcSimGui.this);
                if (picked == JFileChooser.APPROVE_OPTION) {
                    File f = chooser.getSelectedFile();
                    field.setText(f.getPath());
                    lastDir = f;
                }
            });
            buttonsPanel.add(browse);
            rowPanel.add(buttonsPanel, BorderLayout.EAST);

            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(4, 4, 4, 4);
            c.gridx = 0; c.gridy = row; c.anchor = GridBagConstraints.WEST;
            p.add(new JLabel(label), c);
            c.gridx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
            p.add(rowPanel, c);
            row++;
            return buttonsPanel;
        }

        JPanel addAxisRow(String label, JSpinner minSpinner, JSpinner maxSpinner, JSpinner countSpinner) {
            JPanel rowPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            minSpinner.setPreferredSize(new Dimension(75, minSpinner.getPreferredSize().height));
            maxSpinner.setPreferredSize(new Dimension(75, maxSpinner.getPreferredSize().height));
            countSpinner.setPreferredSize(new Dimension(60, countSpinner.getPreferredSize().height));
            rowPanel.add(minSpinner);
            rowPanel.add(new JLabel("to"));
            rowPanel.add(maxSpinner);
            rowPanel.add(new JLabel("at"));
            rowPanel.add(countSpinner);
            rowPanel.add(new JLabel("steps"));
            addRow(label, rowPanel);
            return rowPanel;
        }

        JPanel addFileRow(String label, JTextField field, boolean open, String filterDesc, String ext) {
            JPanel rowPanel = new JPanel(new BorderLayout(4, 0));
            rowPanel.add(field, BorderLayout.CENTER);
            JPanel buttonsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            JButton browse = new JButton("Browse...");
            browse.addActionListener(e -> {
                JFileChooser chooser = new JFileChooser(lastDir);
                chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter(filterDesc, ext));
                int picked = open ? chooser.showOpenDialog(ArcSimGui.this) : chooser.showSaveDialog(ArcSimGui.this);
                if (picked == JFileChooser.APPROVE_OPTION) {
                    File f = chooser.getSelectedFile();
                    if (!open && !f.getName().toLowerCase().endsWith("." + ext)) {
                        f = new File(f.getParentFile(), f.getName() + "." + ext);
                    }
                    field.setText(f.getPath());
                    lastDir = f.getParentFile() != null ? f.getParentFile() : lastDir;
                }
            });
            buttonsPanel.add(browse);
            if (open && "ork".equals(ext)) {
                JButton arc = new JButton("ARC designs \u25BE");
                arc.setToolTipText("Use a bundled ARC rocket: MOD3C-CAD (the default), another of the CSW designs from MOD1E on, or the V2 CAD template");
                arc.addActionListener(e -> {
                    javax.swing.JPopupMenu menu = new javax.swing.JPopupMenu();
                    for (com.arc.sim.lib.Designs.Design d : com.arc.sim.lib.Designs.defaultFirst()) {
                        javax.swing.JMenuItem item = new javax.swing.JMenuItem(d.menuLabel());
                        item.setToolTipText("<html><div style='width:360px'>" + d.summary + "<br><i>" + d.motors + "</i></div></html>");
                        item.addActionListener(ev -> {
                            try {
                                field.setText(com.arc.sim.lib.Designs.extract(d).getPath());
                            } catch (Exception ex) {
                                javax.swing.JOptionPane.showMessageDialog(ArcSimGui.this, "Could not write the design: " + ex.getMessage(),
                                        "ARC designs", javax.swing.JOptionPane.ERROR_MESSAGE);
                            }
                        });
                        menu.add(item);
                    }
                    menu.addSeparator();
                    for (PrintMaterial m : PrintMaterial.values()) {
                        javax.swing.JMenuItem item = new javax.swing.JMenuItem("ARC V2 CAD template, " + m.toString());
                        item.addActionListener(ev -> {
                            try {
                                File dir = new File(AppConfig.appDir(), "OpenRocket");
                                dir.mkdirs();
                                File dest = new File(dir, m.templateFileName());
                                java.nio.file.Files.copy(CadTemplate.extractBundled(m).toPath(), dest.toPath(),
                                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                                field.setText(dest.getPath());
                                PrintMaterial.setCurrent(m);
                            } catch (Exception ex) {
                                javax.swing.JOptionPane.showMessageDialog(ArcSimGui.this,
                                        "Could not write the template: " + ex.getMessage(), "ARC V2 template",
                                        javax.swing.JOptionPane.ERROR_MESSAGE);
                            }
                        });
                        menu.add(item);
                    }
                    menu.show(arc, 0, arc.getHeight());
                });
                buttonsPanel.add(arc);
            }
            rowPanel.add(buttonsPanel, BorderLayout.EAST);

            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(4, 4, 4, 4);
            c.gridx = 0; c.gridy = row; c.anchor = GridBagConstraints.WEST;
            p.add(new JLabel(label), c);
            c.gridx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
            p.add(rowPanel, c);
            row++;
            return buttonsPanel;
        }
    }

    private static final class AxisFields {
        final String propKey;
        final JSpinner min, max, count;

        AxisFields(String propKey, double defMin, double defMax, int defCount, double spinnerStep) {
            this.propKey = propKey;
            this.min = new JSpinner(new SpinnerNumberModel(defMin, -100000.0, 100000.0, spinnerStep));
            this.max = new JSpinner(new SpinnerNumberModel(defMax, -100000.0, 100000.0, spinnerStep));
            this.count = new JSpinner(new SpinnerNumberModel(defCount, 1, 5000, 1));
        }

        GridAxis toGridAxis() {
            return GridAxis.fromRangeAndCount((Double) min.getValue(), (Double) max.getValue(), (Integer) count.getValue());
        }

        void loadFrom(GridAxis axis) {
            min.setValue(axis.min);
            max.setValue(axis.max);
            count.setValue(axis.count());
        }
    }

    private static void installTheme() {
        Theme.installClassic();
        fixTextComponentClipboardShortcuts();
    }

    private static void fixTextComponentClipboardShortcuts() {
        int shortcut;
        try {
            shortcut = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (Exception e) {
            return;
        }
        String[] inputMapKeys = {
                "TextField.focusInputMap", "FormattedTextField.focusInputMap",
                "PasswordField.focusInputMap", "TextArea.focusInputMap", "EditorPane.focusInputMap",
                "TextPane.focusInputMap"
        };
        for (String key : inputMapKeys) {
            Object entry = UIManager.get(key);
            if (!(entry instanceof InputMap)) continue;
            InputMap im = (InputMap) entry;
            im.put(KeyStroke.getKeyStroke(KeyEvent.VK_C, shortcut), DefaultEditorKit.copyAction);
            im.put(KeyStroke.getKeyStroke(KeyEvent.VK_V, shortcut), DefaultEditorKit.pasteAction);
            im.put(KeyStroke.getKeyStroke(KeyEvent.VK_X, shortcut), DefaultEditorKit.cutAction);
            im.put(KeyStroke.getKeyStroke(KeyEvent.VK_A, shortcut), DefaultEditorKit.selectAllAction);
        }
    }

    private static Image loadAppIcon() {
        try {
            java.net.URL url = ArcSimGui.class.getResource("/com/arc/sim/icon.png");
            if (url == null) return null;
            return Toolkit.getDefaultToolkit().createImage(url);
        } catch (Exception e) {
            return null;
        }
    }

    private static void installDockIcon(Image icon) {
        if (icon == null) return;
        try {
            if (Taskbar.isTaskbarSupported()) {
                Taskbar taskbar = Taskbar.getTaskbar();
                if (taskbar.isSupported(Taskbar.Feature.ICON_IMAGE)) {
                    taskbar.setIconImage(icon);
                }
            }
        } catch (UnsupportedOperationException | SecurityException ignored) {}
    }

    void showWindow() {
        setVisible(true);
        if ((getExtendedState() & JFrame.ICONIFIED) != 0) setExtendedState(getExtendedState() & ~JFrame.ICONIFIED);
        toFront();
        requestFocus();
        try {
            // Without a Dock icon macOS leaves the new window behind the app in front.
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_REQUEST_FOREGROUND)) Desktop.getDesktop().requestForeground(true);
        } catch (UnsupportedOperationException | SecurityException ignored) {
        }
        if (tray != null) tray.refresh();
    }

    private void hideWindow() {
        AppConfig.get().save();
        setVisible(false);
        if (tray != null) tray.refresh();
    }

    /** Whether Arc-Sim is meant to live in the menu bar, without a Dock icon. */
    private static boolean menuBarOnly() {
        return CpuLimit.os() == CpuLimit.Os.MAC && Hosting.bool(Hosting.MENU_BAR_ONLY, false);
    }

    /** Shows or hides the Dock icon to match the setting. */
    private void applyDockIcon() {
        MacDock.show(tray == null || !menuBarOnly(), t -> SwingUtilities.invokeLater(() -> appendLog(t)), () -> {
            if (isVisible()) showWindow();
        });
    }

    void showHostingTab() {
        showWindow();
        if (mainTabs != null && hostingPanel != null) mainTabs.setSelectedComponent(hostingPanel);
    }

    /** Stops hosting (signing visitors out) and exits. */
    void quit() {
        Hosting.markQuit(true); // quit on purpose: "Keep Arc-Sim running" leaves it closed
        AppConfig.get().save();
        if (Hosting.isOn()) Hosting.stop();
        System.exit(0);
    }

    /** macOS: clicking the Dock icon (or opening the app again) brings the hidden window back. */
    private void installReopenHandler() {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
                // Cmd+Q and the app menu's Quit go through quit() too, so they count as quitting on purpose.
                Desktop.getDesktop().setQuitHandler((e, response) -> SwingUtilities.invokeLater(this::quit));
            }
        } catch (UnsupportedOperationException | SecurityException ignored) {
        }
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().addAppEventListener((java.awt.desktop.AppReopenedListener) e -> SwingUtilities.invokeLater(this::showWindow));
            }
        } catch (UnsupportedOperationException | SecurityException ignored) {
        }
    }

    /** Starts hosting at launch when asked to (setting or login item) and it can start without questions. */
    private void maybeStartHosting() {
        if (!(background || Hosting.bool(Hosting.AUTO_START, false))) return;
        if (Hosting.providerReady() && com.arc.sim.web.WebServer.hasPassword()) {
            appendLog("Starting hosting...\n");
            Hosting.startAsync();
        } else if (background) {
            appendLog("Hosting did not start at login: " + (Hosting.providerReady() ? "no access password set."
                    : Hosting.provider() != Hosting.Provider.NGROK && !Hosting.cloudflareReady() ? "Cloudflare isn't set up." : "ngrok is not installed.") + "\n");
        }
    }

    private JMenuBar buildMenuBar() {
        JMenuBar bar = new JMenuBar();

        JMenu fileMenu = new JMenu("File");
        JMenuItem prefsItem = new JMenuItem("Preferences...");
        prefsItem.addActionListener(e -> showPreferencesDialog(this, false));
        JMenuItem webItem = new JMenuItem("Open Browser Mode");
        webItem.setToolTipText("Serves the full app at http://127.0.0.1:" + com.arc.sim.web.WebServer.DEFAULT_PORT + "/ and opens it");
        webItem.addActionListener(e -> {
            try {
                // Keeps network sharing and any public link on if they were on.
                String url = com.arc.sim.web.WebServer.start(com.arc.sim.web.WebServer.DEFAULT_PORT);
                appendLog("Browser mode running at " + url + "\n");
                com.arc.sim.web.WebServer.openBrowser(url);
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Could not start browser mode: " + ex.getMessage(), "Browser mode",
                        JOptionPane.ERROR_MESSAGE);
            }
        });
        JMenuItem shareItem = new JMenuItem("Share Browser Mode on Network...");
        shareItem.setToolTipText("Lets other computers on your network open the app with a link that carries an access key");
        shareItem.addActionListener(e -> showShareDialog());
        JMenuItem fixedItem = new JMenuItem("Public Fixed Address...");
        fixedItem.setToolTipText("Same https address every time, password protected; through ngrok (free account) or Tailscale Funnel");
        fixedItem.addActionListener(e -> showFixedAddressDialog());
        JMenuItem passwordItem = new JMenuItem("Set Access Password...");
        passwordItem.addActionListener(e -> showPasswordDialog());
        JMenuItem adminItem = new JMenuItem("Set Admin Password...");
        adminItem.setToolTipText("Your own password for <address>/admin: the Hosting tab and every engine from another computer");
        adminItem.addActionListener(e -> showAdminPasswordDialog());
        JMenuItem publicItem = new JMenuItem("Share Publicly with Cloudflare...");
        publicItem.setToolTipText("A public https link through a Cloudflare tunnel; needs cloudflared (brew install cloudflared)");
        publicItem.addActionListener(e -> showPublicDialog());
        JCheckBoxMenuItem tempItem = new JCheckBoxMenuItem("Correct Motor Thrust for Temperature", Variation.motorTemperature());
        tempItem.setToolTipText("Thrust about 0.2% higher per degree C above 20 C (lower below), burn shorter in step, same impulse. Applies to every flight.");
        tempItem.addActionListener(e -> {
            AppConfig.get().setField(Variation.MOTOR_TEMPERATURE, String.valueOf(tempItem.isSelected()));
            AppConfig.get().save();
        });
        JCheckBoxMenuItem aloftItem = new JCheckBoxMenuItem("Use Forecast Winds Aloft", WindsAloft.enabled());
        aloftItem.setToolTipText("When weather is fetched, flights use Open-Meteo's forecast wind at 10-180 m and the 1000-800 hPa levels, scaled to the surface wind, instead of a power law above 10 m.");
        aloftItem.addActionListener(e -> {
            AppConfig.get().setField(WindsAloft.SETTING, String.valueOf(aloftItem.isSelected()));
            AppConfig.get().save();
        });
        JCheckBoxMenuItem chuteItem = new JCheckBoxMenuItem("Model Parachute Opening", ChuteOpening.enabled());
        chuteItem.setToolTipText("Motor-delay scatter (NFPA 1125 tolerance as 3 sd) and canopy fill time (Knacke, n = 8) in every flight.");
        chuteItem.addActionListener(e -> {
            AppConfig.get().setField(ChuteOpening.SETTING, String.valueOf(chuteItem.isSelected()));
            AppConfig.get().save();
        });
        JMenuItem exitItem = new JMenuItem("Exit");
        exitItem.addActionListener(e -> quit());
        JMenuItem hostingItem = new JMenuItem("Hosting...");
        hostingItem.setToolTipText("Host the web version through ngrok or Cloudflare, see who is on it, and manage their jobs");
        hostingItem.addActionListener(e -> showHostingTab());
        fileMenu.add(prefsItem);
        fileMenu.add(tempItem);
        fileMenu.add(aloftItem);
        fileMenu.add(chuteItem);
        fileMenu.add(webItem);
        fileMenu.add(hostingItem);
        fileMenu.add(shareItem);
        fileMenu.add(fixedItem);
        fileMenu.add(publicItem);
        fileMenu.add(passwordItem);
        fileMenu.add(adminItem);
        fileMenu.addSeparator();
        fileMenu.add(exitItem);

        JMenu helpMenu = new JMenu("Help");
        JMenuItem quickstartItem = new JMenuItem("Open Quickstart Guide");
        quickstartItem.addActionListener(e -> openQuickstartGuide());
        JMenuItem aboutItem = new JMenuItem("About Arc-Sim");
        aboutItem.addActionListener(e -> showAboutDialog(this));
        helpMenu.add(quickstartItem);
        helpMenu.addSeparator();
        helpMenu.add(aboutItem);

        bar.add(fileMenu);
        bar.add(helpMenu);
        return bar;
    }

    private void openQuickstartGuide() {
        File guide = new File(lastDir, "QUICKSTART.md");
        if (!guide.isFile()) {
            File candidate = new File(AppConfig.appDir(), "QUICKSTART.md");
            if (candidate.isFile()) guide = candidate;
        }
        if (!guide.isFile()) {
            JOptionPane.showMessageDialog(this,
                    "QUICKSTART.md was not found alongside the application. It should be distributed " +
                            "in the same folder as the jar/launcher.",
                    "Quickstart guide not found", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            if (!Desktop.isDesktopSupported()) throw new UnsupportedOperationException("no desktop");
            Desktop.getDesktop().open(guide);
        } catch (Exception e) {
            // Windows has no default app for .md files, so show the text in the app instead of failing.
            try {
                JTextArea text = new JTextArea(new String(Files.readAllBytes(guide.toPath()), StandardCharsets.UTF_8), 30, 90);
                text.setEditable(false);
                text.setLineWrap(true);
                text.setWrapStyleWord(true);
                text.setCaretPosition(0);
                JOptionPane.showMessageDialog(this, new JScrollPane(text), "Arc-Sim Quickstart", JOptionPane.PLAIN_MESSAGE);
            } catch (Exception readFailure) {
                JOptionPane.showMessageDialog(this, "Could not open " + guide.getAbsolutePath() + ": " + e.getMessage(),
                        "Could not open guide", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    private static void showPreferencesDialog(Component parent, boolean firstRun) {
        AppConfig cfg = AppConfig.get();

        JTextField apiKeyField = new JTextField(cfg.weatherApiKey, 28);

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(4, 4, 4, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.gridx = 0; gc.gridy = 0;
        int row = 0;

        if (firstRun) {
            JLabel welcome = new JLabel("<html><b>Welcome to Arc-Sim</b><br>" +
                    "This app is self-contained -- it always opens file dialogs starting in its own " +
                    "folder, and writes nothing elsewhere on this computer except the optional " +
                    "setting below.</html>");
            gc.gridx = 0; gc.gridy = row++; gc.gridwidth = 2;
            form.add(welcome, gc);
            gc.gridwidth = 1;
        }

        gc.gridx = 0; gc.gridy = row;
        form.add(new JLabel("Weather API key (optional):"), gc);
        gc.gridx = 0; gc.gridy = ++row; gc.gridwidth = 2;
        form.add(apiKeyField, gc);
        gc.gridwidth = 1;
        row++;

        JLabel hint = new JLabel("<html><font color=gray>Used by Weather-Driven Design (live weather) and " +
                "\"Use Current Location\". Get a free key at weatherapi.com &mdash; you can skip " +
                "this and set it later via File &gt; Preferences.</font></html>");
        gc.gridx = 0; gc.gridy = ++row; gc.gridwidth = 2;
        form.add(hint, gc);

        String title = firstRun ? "Arc-Sim -- First-Run Setup" : "Preferences";
        String[] options = firstRun ? new String[]{"Get Started"} : new String[]{"OK", "Cancel"};
        int choice = JOptionPane.showOptionDialog(parent, form, title, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]);

        boolean accepted = choice == 0;
        if (accepted) {
            cfg.weatherApiKey = apiKeyField.getText().trim();
            cfg.firstRunComplete = true;
            cfg.save();
        } else if (firstRun) {
            cfg.firstRunComplete = true;
            cfg.save();
        }
    }

    private static void showAboutDialog(Component parent) {
        String message = "<html><div style='width:340px'>" +
                "<h2 style='margin-bottom:0'>Arc-Sim</h2>" +
                "<p style='margin-top:2px'>Version " + APP_VERSION + "</p>" +
                "<p>Rocket flight simulation and design toolkit built on the OpenRocket core " +
                "simulation engine (RK4 integration, Barrowman aerodynamics). Three engines: " +
                "Full Factorial Sweep, Design Solver, and Weather-Driven Design. Plus a Rocket " +
                "Builder, Geometry Exporter, and Data Viewer.</p>" +
                "<p style='color:gray'>OpenRocket core is used under its own open-source license; " +
                "see the project README for third-party notices.</p>" +
                "</div></html>";
        JOptionPane.showMessageDialog(parent, message, "About Arc-Sim", JOptionPane.PLAIN_MESSAGE,
                loadAppIcon() != null ? new ImageIcon(loadAppIcon().getScaledInstance(64, 64, Image.SCALE_SMOOTH)) : null);
    }

    public static void main(String[] args) {
        System.setProperty("log4j2.loggerContextFactory", "org.apache.logging.log4j.simple.SimpleLoggerContextFactory");
        // `java -jar ArcSim.jar <command> ...` runs the command-line tool instead of the window.
        if (args.length > 0 && java.util.Set.of("fullsweep", "design", "web", "admin-password", "motors", "motorsync", "prepare", "password").contains(args[0])) {
            try {
                Main.main(args);
            } catch (Exception e) {
                e.printStackTrace();
                System.exit(1);
            }
            return;
        }
        if (java.util.Arrays.asList(args).contains("--web")) {
            try {
                com.arc.sim.web.WebServer.main(args);
            } catch (Exception e) {
                e.printStackTrace();
                System.exit(1);
            }
            return;
        }
        background = java.util.Arrays.asList(args).contains("--background");
        Hosting.markQuit(false); // running again: "Keep Arc-Sim running" may reopen it if it closes unexpectedly
        Hosting.refreshAgents();
        Hosting.watchStartRequests(); // the "Start from a message" agent asks a running Arc-Sim to start hosting
        com.arc.sim.cfd.CfdResume.resumeAll(); // finite-volume runs a crash or restart interrupted, from their checkpoints
        installDockIcon(loadAppIcon());
        if (!AppConfig.get().firstRunComplete) {
            SwingUtilities.invokeLater(() -> {
                installTheme();
                showPreferencesDialog(null, true);
                ArcSimGui gui = new ArcSimGui();
                gui.setVisible(true);
                gui.applyDockIcon();
            });
        } else {
            SwingUtilities.invokeLater(() -> {
                installTheme();
                ArcSimGui gui = new ArcSimGui();
                // At login: menu bar only, no window (unless there is no menu bar icon to get it back with).
                if (!background || gui.tray == null) gui.setVisible(true);
                gui.applyDockIcon();
                gui.maybeStartHosting();
            });
        }
    }
}

