package com.arc.sim.atmo;

import com.arc.sim.AppConfig;
import com.arc.sim.CadTemplate;
import com.arc.sim.LaunchSite;
import com.arc.sim.PrintMaterial;
import com.arc.sim.SimRunner;
import com.arc.sim.cfd.CfdPanel;
import com.arc.sim.cfd.PlotPanel;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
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

/** The "Atmosphere" tab: the launch-day air in detail and what each part of it does to the flight. */
public final class AtmospherePanel extends JPanel {

    private static final String KEY = "atmo.";
    private static final double FT = 0.3048;

    private final CfdPanel.Host host;
    private final JTextField orkField = new JTextField(14);
    private final JComboBox<String> site = new JComboBox<>(new String[]{"MDRA_SOD_FARM", "SPAAR_LANCASTER"});
    private final JSpinner tempC = spinner(15, -20, 45, 0.5);
    private final JSpinner pressure = spinner(1013, 850, 1080, 0.5);
    private final JCheckBox seaLevel = new JCheckBox("Sea-level pressure (as in a weather report)", true);
    private final JSpinner humidity = spinner(50, 0, 100, 1);
    private final JSpinner wind = spinner(3, 0, 15, 0.5);
    private final JSpinner turbulence = spinner(10, 0, 50, 1);
    private final JCheckBox forecast = new JCheckBox("Fetch the winds-aloft forecast", true);
    private final JSpinner hours = new JSpinner(new SpinnerNumberModel(0, 0, 120, 1));
    private final JSpinner seeds = new JSpinner(new SpinnerNumberModel(6, 1, 50, 1));
    private final JButton run = new JButton("Run Atmosphere");
    private final JTextArea summary = new JTextArea();
    private final PlotPanel density = new PlotPanel().title("Air density with height above the pad").labels("Density (kg/m3)", "Height above the pad (m)")
            .emptyText("Run Atmosphere.");
    private final PlotPanel windSpeed = new PlotPanel().title("Wind speed with height").labels("Wind speed (m/s)", "Height above the pad (m)")
            .emptyText("Run Atmosphere.");
    private final PlotPanel windDir = new PlotPanel().title("Wind direction with height (from)").labels("Direction (deg)", "Height above the pad (m)")
            .emptyText("Run Atmosphere (with the forecast).");
    private final PlotPanel apogee = new PlotPanel().title("Apogee against a standard day, one change at a time").labels("", "Change in apogee (ft)")
            .emptyText("Run Atmosphere.");

    public AtmospherePanel(CfdPanel.Host host) {
        super(new BorderLayout());
        this.host = host;
        bind("orkFile", orkField);
        bind("tempC", tempC);
        bind("pressure", pressure);
        bind("humidity", humidity);
        bind("wind", wind);
        bind("turbulence", turbulence);
        bind("hours", hours);
        bind("seeds", seeds);
        bind("seaLevel", seaLevel);
        bind("forecast", forecast);
        String s = AppConfig.get().getField(KEY + "site", null);
        if (s != null) site.setSelectedItem(s);
        site.addActionListener(e -> AppConfig.get().setField(KEY + "site", String.valueOf(site.getSelectedItem())));
        if (orkField.getText().isBlank()) orkField.setText(AppConfig.get().getField("cfd.orkFile", ""));

        JPanel plots = new JPanel(new GridLayout(2, 2, 6, 6));
        plots.add(density);
        plots.add(windSpeed);
        plots.add(windDir);
        plots.add(apogee);
        summary.setEditable(false);
        summary.setLineWrap(true);
        summary.setWrapStyleWord(true);
        summary.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        summary.setText("The launch-day air: pressure at the pad, humidity, density and density altitude, the wind with height, "
                + "and the apogee as each is added in turn. Pick a rocket and press Run Atmosphere.");
        JPanel right = new JPanel(new BorderLayout(0, 6));
        right.add(plots, BorderLayout.CENTER);
        JScrollPane sp = new JScrollPane(summary);
        sp.setPreferredSize(new java.awt.Dimension(400, 170));
        right.add(sp, BorderLayout.SOUTH);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(controls()), right);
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
        header(p, c, row, "Air at the field");
        line(p, c, row, "Site", site);
        line(p, c, row, "Temperature (C)", tempC);
        line(p, c, row, "Pressure (mbar)", pressure);
        full(p, c, row, seaLevel);
        humidity.setToolTipText("Relative humidity. Water vapour is lighter than dry air, so humid air is a little thinner.");
        line(p, c, row, "Humidity (%)", humidity);
        header(p, c, row, "Wind");
        line(p, c, row, "Surface wind (m/s)", wind);
        line(p, c, row, "Turbulence (%)", turbulence);
        full(p, c, row, forecast);
        line(p, c, row, "Hours from now", hours);
        line(p, c, row, "Flights per case", seeds);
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

    private void start() {
        File ork = new File(orkField.getText().trim());
        if (!ork.isFile()) {
            error("Pick an .ork file first (or press ARC V2).");
            return;
        }
        AtmosphereStudy.Options o = new AtmosphereStudy.Options();
        o.tempC = num(tempC);
        o.pressureMbar = num(pressure);
        o.seaLevelPressure = seaLevel.isSelected();
        o.humidityPct = num(humidity);
        o.windMs = num(wind);
        o.turbulencePct = num(turbulence);
        o.forecast = forecast.isSelected();
        o.hoursAhead = ((Number) hours.getValue()).intValue();
        o.seeds = ((Number) seeds.getValue()).intValue();
        LaunchSite ls = LaunchSite.parse(String.valueOf(site.getSelectedItem()));
        run.setEnabled(false);
        host.run("Atmosphere: " + ork.getName(), listener -> {
            try {
                int total = o.seeds * 5;
                int[] done = {0};
                AtmosphereStudy.Result r = AtmosphereStudy.run(new SimRunner(ork), ls, o, () -> {
                    done[0]++;
                    if (listener != null) listener.onProgress(done[0], total, Double.NaN);
                });
                SwingUtilities.invokeLater(() -> show(r, ork.getName()));
                host.log(text(r, ork.getName()) + "\n");
            } finally {
                SwingUtilities.invokeLater(() -> run.setEnabled(true));
            }
        });
    }

    private void show(AtmosphereStudy.Result r, String name) {
        for (PlotPanel pp : List.of(density, windSpeed, windDir, apogee)) pp.clear();
        double top = 0;
        for (AtmosphereStudy.Step s : r.steps) if (!Double.isNaN(s.apogeeM)) top = Math.max(top, s.apogeeM);
        top = Math.max(100, Math.ceil(top * 1.2 / 50) * 50);
        int n = 41;
        double[] z = new double[n], today = new double[n], std = new double[n];
        double[] isa = AtmosphereStudy.isa(r.site.altitudeM);
        double ratio = r.moistDensity / r.dryDensity;
        for (int i = 0; i < n; i++) {
            z[i] = top * i / (n - 1);
            today[i] = AtmosphereStudy.densityAt(r.padPressurePa, r.padTempK, z[i], ratio);
            std[i] = AtmosphereStudy.densityAt(isa[1], isa[0], z[i], 1);
        }
        density.add("Today (with humidity)", today, z, PlotPanel.Kind.LINE);
        density.add("Standard day", std, z, PlotPanel.Kind.LINE);
        double[] pw = new double[n];
        for (int i = 0; i < n; i++) pw[i] = r.options.windMs * Math.pow(Math.max(z[i], 0.5) / 10.0, 0.14);
        windSpeed.add("Power law from the surface wind", pw, z, PlotPanel.Kind.LINE);
        if (r.profile != null) {
            double zmax = Math.max(top, 300);
            int m = 0;
            for (double h : r.profile.heightM) if (h <= zmax * 1.5) m++;
            double[] hz = new double[m], sp = new double[m], dir = new double[m];
            int k = 0;
            for (int i = 0; i < r.profile.heightM.length; i++) {
                if (r.profile.heightM[i] > zmax * 1.5) continue;
                hz[k] = r.profile.heightM[i];
                sp[k] = r.profile.speedMs[i];
                dir[k] = r.profile.fromDeg[i];
                k++;
            }
            windSpeed.add("Forecast", sp, hz, PlotPanel.Kind.LINE);
            windSpeed.add("Forecast levels", sp, hz, PlotPanel.Kind.SCATTER);
            windDir.add("Forecast", dir, hz, PlotPanel.Kind.LINE);
            windDir.add("Forecast levels", dir, hz, PlotPanel.Kind.SCATTER);
        }
        String[] labels = new String[r.steps.size()];
        double[] xs = new double[labels.length], ys = new double[labels.length];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = r.steps.get(i).name;
            xs[i] = i;
            ys[i] = (r.steps.get(i).apogeeM - r.steps.get(0).apogeeM) / FT;
        }
        apogee.bars(labels);
        apogee.add("Change from a standard day", xs, ys, PlotPanel.Kind.BAR);
        summary.setText(text(r, name));
        summary.setCaretPosition(0);
        for (PlotPanel pp : List.of(density, windSpeed, windDir, apogee)) pp.repaint();
    }

    static String text(AtmosphereStudy.Result r, String name) {
        StringBuilder b = new StringBuilder();
        AtmosphereStudy.Options o = r.options;
        b.append(String.format(Locale.ROOT, "Atmosphere, %s at %s (%.0f m above sea level).%n", name, r.site.label, r.site.altitudeM));
        b.append(String.format(Locale.ROOT, "Pad: %.1f C, %.1f mbar%s; humidity %.0f%% puts %.1f mbar of water vapour in the air.%n",
                o.tempC, r.padPressurePa / 100, o.seaLevelPressure ? String.format(Locale.ROOT, " (%.1f mbar at sea level)", o.pressureMbar) : "",
                o.humidityPct, r.vapourPa / 100));
        b.append(String.format(Locale.ROOT, "Density %.4f kg/m3 (dry air at the same pressure: %.4f, %.2f%% denser); standard day here: %.4f, so today's air is %+.1f%% against it. "
                        + "Density altitude %.0f m (%.0f ft), against the field's %.0f m.%n",
                r.moistDensity, r.dryDensity, 100 * (r.dryDensity / r.moistDensity - 1), r.isaDensityAtSite, 100 * (r.moistDensity / r.isaDensityAtSite - 1),
                r.densityAltitudeM, r.densityAltitudeM / FT, r.site.altitudeM));
        double prev = Double.NaN;
        for (AtmosphereStudy.Step s : r.steps) {
            b.append(String.format(Locale.ROOT, "%-22s %6.0f ft +/- %3.0f, %5.1f s%s   (%s)%n", s.name, s.apogeeM / FT, s.apogeeSdM / FT, s.timeS,
                    Double.isNaN(prev) || s.name.startsWith("Forecast") ? "        " : String.format(Locale.ROOT, ", %+4.0f ft", (s.apogeeM - prev) / FT), s.detail));
            if (!s.name.startsWith("Forecast")) prev = s.apogeeM;
        }
        if (r.steps.size() == 5) {
            double d = r.steps.get(4).apogeeM - r.steps.get(3).apogeeM;
            b.append(String.format(Locale.ROOT, "Forecast winds against the power law: %+.0f ft.%n", d / FT));
        }
        if (r.forecastNote != null) b.append(r.forecastNote).append('\n');
        b.append(String.format(Locale.ROOT, "Each case is the mean of %d flights with different gusts and ejection timing (the +/- is their spread). OpenRocket models dry air, "
                + "so the humid cases fly at the pressure that gives dry air the same density.", o.seeds));
        for (String n : r.notes) b.append('\n').append(n);
        return b.toString();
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

    private void bind(String k, JSpinner s) {
        String saved = AppConfig.get().getField(KEY + k, null);
        if (saved != null) {
            try {
                if (s.getValue() instanceof Integer) s.setValue((int) Double.parseDouble(saved));
                else s.setValue(Double.parseDouble(saved));
            } catch (Exception ignored) {
            }
        }
        s.addChangeListener(e -> AppConfig.get().setField(KEY + k, String.valueOf(s.getValue())));
    }

    private void bind(String k, JCheckBox b) {
        String saved = AppConfig.get().getField(KEY + k, null);
        if (saved != null) b.setSelected(Boolean.parseBoolean(saved));
        b.addActionListener(e -> AppConfig.get().setField(KEY + k, String.valueOf(b.isSelected())));
    }

    private static JSpinner spinner(double v, double min, double max, double step) {
        return new JSpinner(new SpinnerNumberModel(v, min, max, step));
    }

    private static double num(JSpinner s) {
        return ((Number) s.getValue()).doubleValue();
    }

    private void error(String msg) {
        com.arc.sim.Dialogs.message(this, msg, "Atmosphere", JOptionPane.WARNING_MESSAGE);
    }
}
