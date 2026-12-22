package com.arc.sim.loads;

import com.arc.sim.AppConfig;
import com.arc.sim.CadTemplate;
import com.arc.sim.EnvironmentPoint;
import com.arc.sim.LaunchSite;
import com.arc.sim.PrintMaterial;
import com.arc.sim.SimRunner;
import com.arc.sim.cfd.CfdPanel;
import com.arc.sim.cfd.PlotPanel;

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
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * The "Structural Loads" and "Dynamic Stability" tabs: one flight through {@link AirframeAnalysis}, shown either as
 * the airframe's loads and margins or as its pitch dynamics.
 */
public final class AirframePanel extends JPanel {

    public enum Mode { LOADS, STABILITY }

    private final CfdPanel.Host host;
    private final Mode mode;
    private final String key;

    private final JTextField orkField = new JTextField(14);
    private final JSpinner wind = spinner(3, 0, 15, 0.5);
    private final JSpinner turbulence = spinner(10, 0, 50, 1);
    private final JSpinner rod = spinner(0, 0, 20, 1);
    private final JSpinner tempC = spinner(15, -20, 45, 1);
    private final JSpinner pressure = spinner(1013, 850, 1080, 1);
    private final JComboBox<String> site = new JComboBox<>(new String[]{"MDRA_SOD_FARM", "SPAAR_LANCASTER"});
    private final JSpinner gust = spinner(5, 0, 20, 0.5);
    private final JSpinner seed = new JSpinner(new SpinnerNumberModel(1, 1, 1_000_000, 1));
    private final JSpinner tubeStrength = spinner(35, 1, 500, 1);
    private final JSpinner tubeModulus = spinner(2160, 100, 200_000, 10);
    private final JSpinner tubeWall = new JSpinner(new SpinnerNumberModel(0.84, 0.0, 10.0, 0.02));
    private final JSpinner finStrength = spinner(76, 1, 1000, 1);
    private final JSpinner safety = spinner(1.5, 1, 5, 0.1);
    private final JButton run = new JButton();
    private final JTextArea summary = new JTextArea();
    private final Airframe3D view3d;
    private final PlotPanel plotA = new PlotPanel(), plotB = new PlotPanel(), plotC = new PlotPanel(), plotD = new PlotPanel();

    public AirframePanel(CfdPanel.Host host, Mode mode) {
        super(new BorderLayout());
        this.host = host;
        this.mode = mode;
        this.key = mode == Mode.LOADS ? "loads." : "stability.";
        this.view3d = new Airframe3D(mode);
        run.setText(mode == Mode.LOADS ? "Run Loads" : "Run Stability");
        bind("orkFile", orkField);
        bind("wind", wind);
        bind("turbulence", turbulence);
        bind("rod", rod);
        bind("tempC", tempC);
        bind("pressure", pressure);
        bind("gust", gust);
        bind("seed", seed);
        bind("tubeStrength", tubeStrength);
        bind("tubeModulus", tubeModulus);
        bind("tubeWall", tubeWall);
        bind("finStrength", finStrength);
        bind("safety", safety);
        String savedSite = AppConfig.get().getField(key + "site", null);
        if (savedSite != null) site.setSelectedItem(savedSite);
        site.addActionListener(e -> AppConfig.get().setField(key + "site", String.valueOf(site.getSelectedItem())));
        if (orkField.getText().isBlank()) {
            String cfd = AppConfig.get().getField("cfd.orkFile", "");
            if (!cfd.isBlank()) orkField.setText(cfd);
        }

        if (mode == Mode.LOADS) {
            plotA.title("Bending moment along the airframe (worst moment of the flight)").labels("Distance from the nose tip (mm)", "Bending moment (N m)")
                    .emptyText("Run Loads.");
            plotB.title("Axial force along the airframe (compression +)").labels("Distance from the nose tip (mm)", "Axial force (N)")
                    .emptyText("Run Loads.");
            plotC.title("Share of the wall's allowable used, with the safety factor (100% = at the limit)")
                    .labels("Distance from the nose tip (mm)", "Used (%)").emptyText("Run Loads.");
            plotD.title("Largest bending moment through the flight").labels("Time (s)", "Bending moment (N m)").emptyText("Run Loads.");
        } else {
            plotA.title("Pitch natural frequency").labels("Time (s)", "f_n (Hz)").emptyText("Run Stability.");
            plotB.title("Damping ratio (1 = no overshoot; small = long wobble)").labels("Time (s)", "zeta").emptyText("Run Stability.");
            plotC.title("Static margin").labels("Time (s)", "Calibers").emptyText("Run Stability.");
            plotD.title("Response to a side gust").labels("Time after the gust (s)", "Angle of attack (deg)").emptyText("Run Stability.");
        }
        JPanel plots = new JPanel(new GridLayout(2, 2, 6, 6));
        plots.add(plotA);
        plots.add(plotB);
        plots.add(plotC);
        plots.add(plotD);
        summary.setEditable(false);
        summary.setLineWrap(true);
        summary.setWrapStyleWord(true);
        summary.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        summary.setText(mode == Mode.LOADS
                ? "Loads on the airframe through one flight: thrust, drag, and the side force from the flight's angle of attack plus a design gust, "
                + "against what the printed walls and fin roots can take. Pick a rocket and press Run Loads."
                : "How the rocket swings back after a disturbance through one flight: pitch frequency, damping, static margin, the turn into "
                + "the wind off the rail, and the wobble after a side gust. Pick a rocket and press Run Stability.");
        JPanel right = new JPanel(new BorderLayout(0, 6));
        javax.swing.JTabbedPane tabs = new javax.swing.JTabbedPane();
        tabs.addTab(mode == Mode.LOADS ? "On the Rocket" : "Swing in 3D", view3d);
        tabs.addTab("Plots", plots);
        right.add(tabs, BorderLayout.CENTER);
        JScrollPane sp = new JScrollPane(summary);
        sp.setPreferredSize(new java.awt.Dimension(400, 170));
        right.add(sp, BorderLayout.SOUTH);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(controls()), right);
        split.setResizeWeight(0);
        split.setDividerLocation(340);
        add(split, BorderLayout.CENTER);
        run.addActionListener(e -> start());
    }

    private JComponent controls() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(new EmptyBorder(8, 8, 8, 8));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 2, 2, 2);
        c.fill = GridBagConstraints.HORIZONTAL;
        int[] row = {0};
        JButton browse = new JButton("Browse...");
        browse.addActionListener(e -> com.arc.sim.Dialogs.chooseInto(this, orkField,
                orkField.getText().isBlank() ? AppConfig.appDir() : new File(orkField.getText()).getParentFile(), false, "ork", "OpenRocket files (*.ork)"));
        JButton template = new JButton("ARC V2");
        template.setToolTipText("Use the bundled ARC V2 CAD rocket in the current print material");
        template.addActionListener(e -> {
            try {
                PrintMaterial m = PrintMaterial.current();
                File dir = new File(AppConfig.appDir(), "OpenRocket");
                dir.mkdirs();
                File dest = new File(dir, m.templateFileName());
                java.nio.file.Files.copy(CadTemplate.extractBundled(m).toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                orkField.setText(dest.getPath());
            } catch (Exception ex) {
                error("Could not write the template: " + ex.getMessage());
            }
        });
        JPanel file = new JPanel(new BorderLayout(4, 0));
        file.add(orkField, BorderLayout.CENTER);
        JPanel fb = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        fb.add(browse);
        fb.add(template);
        file.add(fb, BorderLayout.SOUTH);
        header(p, c, row, "Rocket");
        line(p, c, row, "File", file);
        header(p, c, row, "Launch conditions");
        line(p, c, row, "Wind (m/s)", wind);
        line(p, c, row, "Turbulence (%)", turbulence);
        line(p, c, row, "Rail tilt (deg)", rod);
        line(p, c, row, "Temperature (C)", tempC);
        line(p, c, row, "Pressure (mbar)", pressure);
        line(p, c, row, "Site", site);
        line(p, c, row, "Gust seed", seed);
        header(p, c, row, "Disturbance");
        gust.setToolTipText("A side gust added to the flight's own angle of attack after the rail (alpha = atan(gust / V))");
        line(p, c, row, "Design gust (m/s)", gust);
        if (mode == Mode.LOADS) {
            header(p, c, row, "Material (Bambu PLA Basic data sheet)");
            tubeStrength.setToolTipText("Tube printed upright: bending pulls the layers apart, so the across-layer (Z) tensile strength. PLA Basic: 35 MPa.");
            tubeModulus.setToolTipText("Wall stiffness along the tube for shell buckling. PLA Basic, Z: 2160 MPa.");
            finStrength.setToolTipText("Fin printed flat: in-plane (X-Y) bending strength. PLA Basic: 76 MPa.");
            tubeWall.setToolTipText("The wall you print. 0 uses the file's, which is 2.00 mm in the ARC files; the CAD prints 0.84 mm (nose tube, mid) and 1.26 mm (lower body).");
            line(p, c, row, "Printed wall (mm, 0 = file)", tubeWall);
            line(p, c, row, "Tube strength (MPa)", tubeStrength);
            line(p, c, row, "Tube modulus (MPa)", tubeModulus);
            line(p, c, row, "Fin strength (MPa)", finStrength);
            line(p, c, row, "Safety factor", safety);
        }
        c.gridx = 0;
        c.gridy = row[0]++;
        c.gridwidth = 2;
        c.insets = new Insets(10, 2, 2, 2);
        p.add(run, c);
        c.gridy = row[0]++;
        c.weighty = 1;
        p.add(new JLabel(" "), c);
        return p;
    }

    private static void header(JPanel p, GridBagConstraints c, int[] row, String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD));
        l.setBorder(BorderFactory.createEmptyBorder(8, 0, 2, 0));
        c.gridx = 0;
        c.gridy = row[0]++;
        c.gridwidth = 2;
        c.weightx = 1;
        p.add(l, c);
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

    private void start() {
        File ork = new File(orkField.getText().trim());
        if (!ork.isFile()) {
            error("Pick an .ork file first (or press ARC V2).");
            return;
        }
        EnvironmentPoint env = new EnvironmentPoint(num(wind), 0, num(turbulence) / 100, 270, num(tempC), num(pressure), num(rod),
                LaunchSite.parse(String.valueOf(site.getSelectedItem())));
        AirframeAnalysis.Options o = new AirframeAnalysis.Options();
        o.gustMs = num(gust);
        o.seed = ((Number) seed.getValue()).longValue();
        o.tubeStrengthMPa = num(tubeStrength);
        o.tubeModulusMPa = num(tubeModulus);
        o.wallMm = num(tubeWall);
        o.finStrengthMPa = num(finStrength);
        o.safetyFactor = num(safety);
        run.setEnabled(false);
        host.run((mode == Mode.LOADS ? "Structural loads: " : "Dynamic stability: ") + ork.getName(), listener -> {
            try {
                AirframeAnalysis.Result r = AirframeAnalysis.run(new SimRunner(ork), env, o);
                SwingUtilities.invokeLater(() -> show(r, ork.getName()));
                host.log((mode == Mode.LOADS ? loadsText(r, ork.getName()) : stabilityText(r, ork.getName())) + "\n");
            } finally {
                SwingUtilities.invokeLater(() -> run.setEnabled(true));
            }
        });
    }

    void show(AirframeAnalysis.Result r, String name) {
        for (PlotPanel pp : List.of(plotA, plotB, plotC, plotD)) pp.clear();
        view3d.show(r);
        if (mode == Mode.LOADS) {
            int n = r.stations.size() - 1;
            double sf = r.options.safetyFactor;
            double[] x = new double[n], bm = new double[n], ax = new double[n], mt = new double[n], mb = new double[n];
            for (int i = 0; i < n; i++) {
                AirframeAnalysis.Station s = r.stations.get(i);
                x[i] = s.x * 1000;
                bm[i] = s.maxBendingNm;
                ax[i] = s.maxAxialN;
                mt[i] = s.area > 0 ? 100 * sf * Math.max(0, s.tensionMPa) / r.options.tubeStrengthMPa : Double.NaN;
                mb[i] = s.area > 0 ? 100 * sf * Math.max(0, s.compressionMPa) / s.compressionAllowMPa : Double.NaN;
            }
            plotA.add("Bending moment", x, bm, PlotPanel.Kind.LINE);
            plotB.add("Axial force", x, ax, PlotPanel.Kind.LINE);
            plotC.add("Tension side", x, mt, PlotPanel.Kind.LINE);
            plotC.add("Compression side (buckling or crushing)", x, mb, PlotPanel.Kind.LINE);
            double[] t = new double[r.samples.size()], m = new double[r.samples.size()];
            for (int i = 0; i < t.length; i++) {
                t[i] = r.samples.get(i).t;
                m[i] = r.samples.get(i).maxBendingNm;
            }
            plotD.add("Peak bending moment", t, m, PlotPanel.Kind.LINE);
            summary.setText(loadsText(r, name));
        } else {
            int n = 0;
            for (AirframeAnalysis.Sample s : r.samples) if (!Double.isNaN(s.zeta)) n++;
            double[] t = new double[n], fn = new double[n], z = new double[n], mc = new double[n];
            int k = 0;
            for (AirframeAnalysis.Sample s : r.samples) {
                if (Double.isNaN(s.zeta)) continue;
                t[k] = s.t;
                fn[k] = s.fn;
                z[k] = s.zeta;
                mc[k] = s.marginCal;
                k++;
            }
            plotA.add("f_n", t, fn, PlotPanel.Kind.LINE);
            plotB.add("Damping ratio", t, z, PlotPanel.Kind.LINE);
            plotC.add("Static margin", t, mc, PlotPanel.Kind.LINE);
            if (r.gustRail != null) plotD.add("Gust at rail exit", r.gustT, r.gustRail, PlotPanel.Kind.LINE);
            if (r.gustBurnout != null) plotD.add("Gust at burnout", r.gustT, r.gustBurnout, PlotPanel.Kind.LINE);
            summary.setText(stabilityText(r, name));
        }
        summary.setCaretPosition(0);
        for (PlotPanel pp : List.of(plotA, plotB, plotC, plotD)) pp.repaint();
    }

    static String loadsText(AirframeAnalysis.Result r, String name) {
        StringBuilder b = new StringBuilder();
        AirframeAnalysis.Options o = r.options;
        b.append(String.format(Locale.ROOT, "Structural loads, %s: %.0f mm, %.0f g at launch, flight to %.2f s; design gust %.1f m/s, safety factor %.1f.%n",
                name, r.lengthM * 1000, r.launchMassKg * 1000, r.endT, o.gustMs, o.safetyFactor));
        double maxM = 0, xM = 0, tM = 0, maxN = 0, xN = 0, tN = 0;
        for (AirframeAnalysis.Station s : r.stations) {
            if (s.maxBendingNm > maxM) {
                maxM = s.maxBendingNm;
                xM = s.x;
                tM = s.tBending;
            }
            if (s.maxAxialN > maxN) {
                maxN = s.maxAxialN;
                xN = s.x;
                tN = s.tAxial;
            }
        }
        b.append(String.format(Locale.ROOT, "Largest bending moment %.3f N m at %.0f mm (t = %.2f s). Largest compression %.1f N at %.0f mm (t = %.2f s).%n",
                maxM, xM * 1000, tM, maxN, xN * 1000, tN));
        if (r.weakest != null) {
            AirframeAnalysis.Station w = r.weakest;
            b.append(String.format(Locale.ROOT, "Weakest section: %s at %.0f mm, %.2f mm wall on %.1f mm diameter. %s; "
                            + "compression %.2f MPa against %.1f MPa (%s) (margin %s), at t = %.2f s.%n",
                    w.part, w.x * 1000, w.wall * 1000, 2 * w.outerR * 1000,
                    w.tensionMPa > 0 ? String.format(Locale.ROOT, "Tension %.2f MPa against %.0f MPa (margin %s)", w.tensionMPa, o.tubeStrengthMPa, margin(w.tensionMargin)) : "No tension in the wall",
                    w.compressionMPa, w.compressionAllowMPa, !Double.isNaN(w.bucklingMPa) && w.bucklingMPa < o.tubeStrengthMPa ? "shell buckling" : "crushing",
                    margin(w.bucklingMargin), w.tWorst));
        }
        for (AirframeAnalysis.FinLoad f : r.fins) {
            b.append(String.format(Locale.ROOT, "Fins (%s, %d): up to %.2f N on one fin at %.0f mm out, root moment %.3f N m, %.2f MPa on a %.0f x %.2f mm root "
                            + "against %.0f MPa (margin %s), t = %.2f s.%n", f.name, f.count, f.forceN, f.spanCentroidM * 1000, f.rootMomentNm,
                    f.stressMPa, f.rootChordM * 1000, f.thicknessM * 1000, o.finStrengthMPa, margin(f.margin), f.t));
        }
        b.append("Margin of safety = allowable / (safety factor x stress) - 1; 0 is at the limit. The section is the plain printed wall: "
                + "threads, joints, couplers, fin tabs and fillets are weaker and are not modelled, so read a big margin as \"the tube isn't the problem\". "
                + "The rocket is one rigid body; motor thrust is taken as reaching the airframe at the tail.");
        for (String n : r.notes) b.append('\n').append(n);
        return b.toString();
    }

    static String stabilityText(AirframeAnalysis.Result r, String name) {
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "Dynamic stability, %s: CNa %.2f per rad, Barrowman CP %.0f mm from the tip.%n", name, r.cnAlpha, r.cpBarrowmanM * 1000));
        b.append(String.format(Locale.ROOT, "Off the rail at %.2f s and %.1f m/s, angle of attack %.1f deg. Pitch frequency %.2f Hz, damping ratio %.3f (a wobble halves in %s).%n",
                r.railExitT, r.railExitV, r.railExitAlphaDeg, r.fnRail, r.zetaRail, cycles(r.zetaRail)));
        if (!Double.isNaN(r.fnBurnout)) b.append(String.format(Locale.ROOT, "At burnout (%.2f s): %.2f Hz, damping ratio %.3f (halves in %s).%n",
                r.burnoutT, r.fnBurnout, r.zetaBurnout, cycles(r.zetaBurnout)));
        if (!Double.isNaN(r.minZeta)) b.append(String.format(Locale.ROOT, "Least damping %.3f at %.2f s.%n", r.minZeta, r.tMinZeta));
        if (!Double.isNaN(r.windTurnDeg)) b.append(String.format(Locale.ROOT, "Turn into the wind: tipped %.1f deg from the rail's direction 2 s after leaving it, at most %.1f deg before burnout.%n",
                r.windTurnDeg, r.maxTiltDeg));
        b.append(String.format(Locale.ROOT, "Gust: a %.1f m/s side gust turns the relative wind by %.1f deg at rail exit; the plot shows how the angle dies away.%n",
                r.options.gustMs, r.gustRail == null ? Double.NaN : r.gustRail[0]));
        b.append("Damping ratio = (C2a + C2r) / (2 sqrt(C1 I)): C1 = q A CNa (x_cp - x_cg), C2a = rho V A / 2 sum CNa_i (x_i - x_cg)^2, "
                + "jet damping C2r = mdot (x_nozzle - x_cg)^2; coefficients frozen at each instant (Barrowman parts, OpenRocket's CG, CP and inertia).");
        for (String n : r.notes) b.append('\n').append(n);
        return b.toString();
    }

    private static String cycles(double z) {
        double c = AirframeAnalysis.halvingCycles(z);
        if (Double.isNaN(c)) return "-";
        if (c == 0) return "no overshoot";
        if (Double.isInfinite(c)) return "never";
        return String.format(Locale.ROOT, "%.1f cycles", c);
    }

    private static String margin(double m) {
        if (Double.isNaN(m)) return "-";
        if (Double.isInfinite(m)) return "no load";
        return String.format(Locale.ROOT, "%+.1f", m);
    }

    private void bind(String k, JTextField f) {
        String saved = AppConfig.get().getField(key + k, null);
        if (saved != null) f.setText(saved);
        f.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            void save() { AppConfig.get().setField(key + k, f.getText()); }
            public void insertUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { save(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { save(); }
        });
    }

    private void bind(String k, JSpinner s) {
        String saved = AppConfig.get().getField(key + k, null);
        if (saved != null) {
            try {
                if (s.getValue() instanceof Integer) s.setValue((int) Double.parseDouble(saved));
                else s.setValue(Double.parseDouble(saved));
            } catch (Exception ignored) {
            }
        }
        s.addChangeListener(e -> AppConfig.get().setField(key + k, String.valueOf(s.getValue())));
    }

    private static JSpinner spinner(double v, double min, double max, double step) {
        return new JSpinner(new SpinnerNumberModel(v, min, max, step));
    }

    private static double num(JSpinner s) {
        return ((Number) s.getValue()).doubleValue();
    }

    private void error(String msg) {
        com.arc.sim.Dialogs.message(this, msg, mode == Mode.LOADS ? "Structural Loads" : "Dynamic Stability", JOptionPane.WARNING_MESSAGE);
    }
}
