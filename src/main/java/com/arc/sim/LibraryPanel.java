package com.arc.sim;

import com.arc.sim.lib.Designs;
import com.arc.sim.lib.Filament;
import com.arc.sim.lib.Library;
import com.arc.sim.lib.MaterialLibrary;
import com.arc.sim.lib.MotorLibrary;
import com.arc.sim.lib.ParachuteSpec;
import com.arc.sim.lib.PayloadPreset;
import com.arc.sim.lib.PrintProfile;
import com.arc.sim.lib.ShockCordSpec;
import info.openrocket.core.material.Material;
import info.openrocket.core.motor.ThrustCurveMotor;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The "Component Library" tab: browse and extend every catalog the engines and the Rocket Builder draw from.
 * Changes are saved to arc-sim-library.json next to the app.
 */
public class LibraryPanel extends JPanel {

    private final List<Runnable> onChange = new ArrayList<>();
    private final Consumer<File> openInBuilder;

    public LibraryPanel(Consumer<File> openInBuilder) {
        super(new BorderLayout());
        this.openInBuilder = openInBuilder;
        setBorder(new EmptyBorder(8, 8, 8, 8));
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Motors", motorsTab());
        tabs.addTab("3D Print", printTab());
        tabs.addTab("Materials", materialsTab());
        tabs.addTab("Parachutes", parachutesTab());
        tabs.addTab("Shock Cords", cordsTab());
        tabs.addTab("Payloads", payloadsTab());
        tabs.addTab("ARC Designs", designsTab());
        add(tabs, BorderLayout.CENTER);
        JLabel foot = new JLabel("Library file: " + Library.get().file().getAbsolutePath()
                + "   |   motor folder: " + new File(AppConfig.appDir(), MotorLibrary.MOTOR_DIR).getAbsolutePath());
        foot.setForeground(Color.GRAY);
        add(foot, BorderLayout.SOUTH);
    }

    /** Called after any library edit, so engine option boxes can refresh. */
    public void addChangeListener(Runnable r) {
        onChange.add(r);
    }

    private void changed() {
        for (Runnable r : onChange) r.run();
    }

    // ------------------------------------------------------------------------------------------------- helpers

    private static DefaultTableModel model(String... cols) {
        return new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }
        };
    }

    private static JTable table(DefaultTableModel m) {
        JTable t = new JTable(m);
        t.setAutoCreateRowSorter(true);
        t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        return t;
    }

    private static JPanel withButtons(JComponent center, JComponent... buttons) {
        JPanel p = new JPanel(new BorderLayout(6, 6));
        p.add(center, BorderLayout.CENTER);
        JPanel b = new JPanel(new FlowLayout(FlowLayout.LEFT));
        for (JComponent c : buttons) b.add(c);
        p.add(b, BorderLayout.SOUTH);
        return p;
    }

    private static String g(double kg) {
        return Double.isNaN(kg) ? "computed" : String.format(Locale.ROOT, "%.1f", kg * 1000);
    }

    private static double ask(Component parent, String prompt, double def) {
        String s = JOptionPane.showInputDialog(parent, prompt, def);
        if (s == null) throw new IllegalStateException("cancelled");
        return Double.parseDouble(s.trim());
    }

    private void error(Exception e) {
        if (!"cancelled".equals(e.getMessage())) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "Library", JOptionPane.WARNING_MESSAGE);
        }
    }

    // ------------------------------------------------------------------------------------------------- motors

    private JPanel motorsTab() {
        JPanel browser = MotorPickerDialog.browserPanel("");
        Runnable research = (Runnable) browser.getClientProperty("search");
        JButton importBtn = new JButton("Import .eng / .rse / .zip...");
        importBtn.addActionListener(e -> {
            JFileChooser ch = new JFileChooser(AppConfig.appDir());
            ch.setMultiSelectionEnabled(true);
            ch.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Motor files (*.eng, *.rse, *.zip)", "eng", "rse", "zip"));
            if (ch.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
            int n = 0;
            for (File f : ch.getSelectedFiles()) {
                try {
                    n += MotorLibrary.importFile(f).size();
                } catch (Exception ex) {
                    error(ex);
                }
            }
            JOptionPane.showMessageDialog(this, n + " motor(s) imported and copied into the motors folder.");
            research.run();
        });
        JButton sync = new JButton("Sync from ThrustCurve.org...");
        sync.setToolTipText("Downloads thrust curves for every ThrustCurve.org motor that OpenRocket's database lacks.");
        JLabel status = new JLabel(" ");
        JCheckBox certCurves = new JCheckBox("also certification curves");
        certCurves.setToolTipText("For motors OpenRocket already has, also download the NAR/TMT certification curve as another curve choice.");
        sync.addActionListener(e -> {
            int ok = JOptionPane.showConfirmDialog(this, "Download every ThrustCurve.org motor missing from the local\n" +
                    "database into the motors folder? This makes a few dozen requests to thrustcurve.org.", "Motor sync",
                    JOptionPane.OK_CANCEL_OPTION);
            if (ok != JOptionPane.OK_OPTION) return;
            boolean cert = certCurves.isSelected();
            sync.setEnabled(false);
            new SwingWorker<MotorLibrary.SyncResult, String>() {
                @Override
                protected MotorLibrary.SyncResult doInBackground() throws Exception {
                    return MotorLibrary.syncFromThrustCurve((m, d, t) -> publish(m + " (" + d + "/" + t + ")"), cert);
                }

                @Override
                protected void process(List<String> chunks) {
                    status.setText(chunks.get(chunks.size() - 1));
                }

                @Override
                protected void done() {
                    sync.setEnabled(true);
                    try {
                        MotorLibrary.SyncResult r = get();
                        status.setText(String.format("Listed %d, already had %d, added %d motor(s)%s", r.listed, r.skippedKnown,
                                r.added, r.errors.isEmpty() ? "" : ", " + r.errors.size() + " error(s)"));
                        research.run();
                    } catch (Exception ex) {
                        status.setText("Sync failed: " + ex.getMessage());
                    }
                }
            }.execute();
        });
        return withButtons(browser, importBtn, sync, certCurves, status);
    }

    // ------------------------------------------------------------------------------------------------- 3D print

    private JPanel printTab() {
        DefaultTableModel fm = model("Filament", "Density (g/cm³)", "Foam factor", "Printed solid (g/cm³)", "Source");
        DefaultTableModel pm = model("Profile", "Walls", "Line (mm)", "Infill", "Skin/face (mm)", "Calibration", "Default");
        JTable ft = table(fm), pt = table(pm);
        Runnable reload = () -> {
            fm.setRowCount(0);
            for (Filament f : Library.get().filaments()) {
                fm.addRow(new Object[]{f.name, f.densityGcm3, f.foamFactor, String.format(Locale.ROOT, "%.3f", f.printedSolidGcm3()), f.source});
            }
            pm.setRowCount(0);
            for (PrintProfile p : Library.get().profiles()) {
                pm.addRow(new Object[]{p.name, p.walls, p.lineWidthMm, String.format(Locale.ROOT, "%.0f%%", p.infill * 100),
                        String.format(Locale.ROOT, "%.3f", p.skinMm()), p.calibration,
                        p == Library.get().defaultProfile() ? "yes" : ""});
            }
        };
        reload.run();

        JButton addFil = new JButton("Add filament...");
        addFil.addActionListener(e -> {
            try {
                String name = JOptionPane.showInputDialog(this, "Filament name:");
                if (name == null || name.isBlank()) return;
                double rho = ask(this, "Solid density from the data sheet (g/cm³):", 1.24);
                double foam = ask(this, "Foam factor (1 for normal filament, below 1 for foaming ones):", 1.0);
                Library.get().addFilament(new Filament("user-" + name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-"),
                        name.trim(), rho, foam, "User defined", false));
                reload.run();
                changed();
            } catch (Exception ex) {
                error(ex);
            }
        });

        JComboBox<Filament> filBox = new JComboBox<>(Library.get().filaments().toArray(new Filament[0]));
        JSpinner walls = new JSpinner(new SpinnerNumberModel(2, 1, 10, 1));
        JSpinner line = new JSpinner(new SpinnerNumberModel(0.42, 0.2, 1.2, 0.01));
        JSpinner infill = new JSpinner(new SpinnerNumberModel(15.0, 0.0, 100.0, 1.0));
        JSpinner calib = new JSpinner(new SpinnerNumberModel(1.0, 0.5, 1.5, 0.005));
        JSpinner thick = new JSpinner(new SpinnerNumberModel(2.66, 0.2, 50.0, 0.05));
        JLabel result = new JLabel(" ");
        Runnable calc = () -> {
            Filament f = (Filament) filBox.getSelectedItem();
            if (f == null) return;
            PrintProfile p = new PrintProfile("calc", "calc", f, (Integer) walls.getValue(), (Double) line.getValue(),
                    (Double) infill.getValue() / 100.0, Double.NaN, (Double) calib.getValue());
            double t = (Double) thick.getValue();
            result.setText(String.format(Locale.ROOT, "Skin %.3f mm/face, solid fraction %.3f -> %.0f kg/m³ (%.3f g/cm³) at %.2f mm",
                    p.skinMm(), p.solidFraction(t), p.effectiveDensityKgM3(t / 1000), p.effectiveDensityKgM3(t / 1000) / 1000, t));
        };
        for (JComponent c : new JComponent[]{walls, line, infill, calib, thick}) ((JSpinner) c).addChangeListener(e -> calc.run());
        filBox.addActionListener(e -> calc.run());
        calc.run();
        JButton saveProf = new JButton("Save as profile");
        saveProf.addActionListener(e -> {
            Filament f = (Filament) filBox.getSelectedItem();
            PrintProfile p = PrintProfile.of(f, (Integer) walls.getValue(), (Double) line.getValue(), (Double) infill.getValue() / 100.0);
            p = new PrintProfile(p.id + ((Double) calib.getValue() != 1.0 ? "-cal" : ""), p.name +
                    ((Double) calib.getValue() != 1.0 ? String.format(Locale.ROOT, ", x%.3f", (Double) calib.getValue()) : ""),
                    f, p.walls, p.lineWidthMm, p.infill, Double.NaN, (Double) calib.getValue());
            Library.get().addProfile(p);
            reload.run();
            changed();
        });
        JButton makeDefault = new JButton("Make selected profile the default");
        makeDefault.addActionListener(e -> {
            int r = pt.getSelectedRow();
            if (r < 0) return;
            Library.get().setDefaultProfile(Library.get().profiles().get(pt.convertRowIndexToModel(r)).id);
            reload.run();
        });
        JButton calibBtn = new JButton("Calibrate from a weighed part...");
        calibBtn.addActionListener(e -> {
            try {
                double cad = ask(this, "Part volume from CAD (cm³):", 10.0);
                double tt = ask(this, "Its wall thickness (mm):", 1.26);
                double weighed = ask(this, "Weighed mass of the print (g):", 12.0);
                Filament f = (Filament) filBox.getSelectedItem();
                PrintProfile p = new PrintProfile("calc", "calc", f, (Integer) walls.getValue(), (Double) line.getValue(),
                        (Double) infill.getValue() / 100.0, Double.NaN, 1.0);
                double predicted = cad * p.effectiveDensityKgM3(tt / 1000) / 1000;
                calib.setValue(weighed / predicted);
            } catch (Exception ex) {
                error(ex);
            }
        });

        JPanel calcForm = new JPanel(new FlowLayout(FlowLayout.LEFT));
        calcForm.setBorder(BorderFactory.createTitledBorder("Print density calculator"));
        calcForm.add(new JLabel("Filament"));
        calcForm.add(filBox);
        calcForm.add(new JLabel("walls"));
        calcForm.add(walls);
        calcForm.add(new JLabel("line mm"));
        calcForm.add(line);
        calcForm.add(new JLabel("infill %"));
        calcForm.add(infill);
        calcForm.add(new JLabel("calibration"));
        calcForm.add(calib);
        calcForm.add(new JLabel("part thickness mm"));
        calcForm.add(thick);
        calcForm.add(saveProf);
        calcForm.add(calibBtn);
        JPanel calcBox = new JPanel(new BorderLayout());
        calcBox.add(calcForm, BorderLayout.CENTER);
        calcBox.add(result, BorderLayout.SOUTH);
        JLabel note = new JLabel("<html><font color=gray>Density = filament x foam factor x solid fraction x calibration. Solid fraction: " +
                "walls thinner than two skins print solid; thicker parts get two skins plus infill. The default skin (walls x line width x 1.112) " +
                "reproduces the ARC V2 fin and airframe weigh-ins. Apply a profile to a rocket from the Rocket Builder or an engine's Rocket options.</font></html>");

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, withButtons(new JScrollPane(ft), addFil),
                withButtons(new JScrollPane(pt), makeDefault));
        split.setResizeWeight(0.5);
        JPanel p = new JPanel(new BorderLayout(6, 6));
        p.add(split, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout());
        south.add(calcBox, BorderLayout.CENTER);
        south.add(note, BorderLayout.SOUTH);
        p.add(south, BorderLayout.SOUTH);
        return p;
    }

    // ------------------------------------------------------------------------------------------------- materials

    private JPanel materialsTab() {
        DefaultTableModel m = model("Type", "Name", "Density", "Unit", "Source");
        JTable t = table(m);
        Runnable reload = () -> {
            m.setRowCount(0);
            for (Material.Type ty : new Material.Type[]{Material.Type.BULK, Material.Type.SURFACE, Material.Type.LINE}) {
                for (Material mat : MaterialLibrary.list(ty)) {
                    m.addRow(new Object[]{ty.name(), mat.getName(), mat.getDensity(), MaterialLibrary.unit(ty), MaterialLibrary.sourceOf(mat)});
                }
            }
        };
        reload.run();
        JButton add = new JButton("Add custom material...");
        add.addActionListener(e -> {
            try {
                Material.Type ty = (Material.Type) JOptionPane.showInputDialog(this, "Type:", "Custom material",
                        JOptionPane.PLAIN_MESSAGE, null, new Material.Type[]{Material.Type.BULK, Material.Type.SURFACE, Material.Type.LINE},
                        Material.Type.BULK);
                if (ty == null) return;
                String name = JOptionPane.showInputDialog(this, "Name:");
                if (name == null || name.isBlank()) return;
                double d = ask(this, "Density (" + MaterialLibrary.unit(ty) + "):", ty == Material.Type.BULK ? 1000 : 0.05);
                MaterialLibrary.addCustom(ty, name, d);
                reload.run();
                changed();
            } catch (Exception ex) {
                error(ex);
            }
        });
        JButton remove = new JButton("Remove selected custom material");
        remove.addActionListener(e -> {
            int r = t.getSelectedRow();
            if (r < 0) return;
            int mr = t.convertRowIndexToModel(r);
            if (!MaterialLibrary.removeCustom(Material.Type.valueOf((String) m.getValueAt(mr, 0)), (String) m.getValueAt(mr, 1))) {
                JOptionPane.showMessageDialog(this, "Only custom materials can be removed.");
            }
            reload.run();
            changed();
        });
        return withButtons(new JScrollPane(t), add, remove);
    }

    // ------------------------------------------------------------------------------------------------- parachutes

    private JPanel parachutesTab() {
        DefaultTableModel m = model("Parachute", "Diameter (in)", "Cd", "Mass (g)", "Canopy", "Lines", "Spill hole (in)", "Source");
        JTable t = table(m);
        Runnable reload = () -> {
            m.setRowCount(0);
            for (ParachuteSpec p : Library.get().parachutes()) {
                m.addRow(new Object[]{p.label(), String.format(Locale.ROOT, "%.1f", p.diameterIn()),
                        Double.isNaN(p.cd) ? "auto (0.8)" : String.valueOf(p.cd), g(p.massKg), p.canopyMaterial, p.lineCount,
                        String.format(Locale.ROOT, "%.1f", p.spillHoleDiameterM / 0.0254), p.source});
            }
        };
        reload.run();
        JButton add = new JButton("Add parachute...");
        add.addActionListener(e -> {
            try {
                String brand = JOptionPane.showInputDialog(this, "Brand:", "Custom");
                if (brand == null) return;
                String name = JOptionPane.showInputDialog(this, "Model name:");
                if (name == null || name.isBlank()) return;
                double d = ask(this, "Nominal diameter (in):", 18);
                String cdS = JOptionPane.showInputDialog(this, "Cd (blank = OpenRocket automatic 0.8):", "");
                String massS = JOptionPane.showInputDialog(this, "Weighed or published mass in g (blank = compute from canopy):", "");
                double spill = ask(this, "Spill hole diameter (in, 0 for none):", 0);
                Library.get().addParachute(new ParachuteSpec("user-" + System.currentTimeMillis(), brand.trim(), name.trim(),
                        d * 0.0254, cdS == null || cdS.isBlank() ? Double.NaN : Double.parseDouble(cdS.trim()),
                        massS == null || massS.isBlank() ? Double.NaN : Double.parseDouble(massS.trim()) / 1000.0,
                        "Ripstop nylon", 6, 0, spill * 0.0254, "User defined", false));
                reload.run();
                changed();
            } catch (Exception ex) {
                error(ex);
            }
        });
        return withButtons(new JScrollPane(t), add);
    }

    // ------------------------------------------------------------------------------------------------- cords

    private JPanel cordsTab() {
        DefaultTableModel m = model("Shock cord", "g/m", "Rated (lb)", "Source");
        JTable t = table(m);
        Runnable reload = () -> {
            m.setRowCount(0);
            for (ShockCordSpec c : Library.get().cords()) {
                m.addRow(new Object[]{c.name, String.format(Locale.ROOT, "%.2f", c.linearDensityKgM * 1000),
                        Double.isNaN(c.ratedLb) ? "" : String.format(Locale.ROOT, "%.0f", c.ratedLb), c.source});
            }
        };
        reload.run();
        JButton add = new JButton("Add shock cord...");
        add.addActionListener(e -> {
            try {
                String name = JOptionPane.showInputDialog(this, "Name:");
                if (name == null || name.isBlank()) return;
                double len = ask(this, "Length of a weighed sample (m):", 1.0);
                double mass = ask(this, "Its mass (g):", 5.0);
                Library.get().addCord(new ShockCordSpec("user-" + System.currentTimeMillis(), name.trim(), mass / 1000.0 / len,
                        Double.NaN, "User weighed sample", false));
                reload.run();
                changed();
            } catch (Exception ex) {
                error(ex);
            }
        });
        return withButtons(new JScrollPane(t), add);
    }

    // ------------------------------------------------------------------------------------------------- payloads

    private JPanel payloadsTab() {
        DefaultTableModel m = model("Payload preset", "Items", "Total (g)", "Description");
        JTable t = table(m);
        Runnable reload = () -> {
            m.setRowCount(0);
            for (PayloadPreset p : Library.get().payloads()) {
                StringBuilder items = new StringBuilder();
                for (PayloadPreset.Item i : p.items) {
                    if (items.length() > 0) items.append(", ");
                    items.append(i.name).append(' ').append(String.format(Locale.ROOT, "%.0f g", i.massKg * 1000));
                }
                m.addRow(new Object[]{p.name, items.toString(), String.format(Locale.ROOT, "%.1f", p.totalMassKg() * 1000), p.description});
            }
        };
        reload.run();
        JButton add = new JButton("New payload preset...");
        add.addActionListener(e -> {
            try {
                String name = JOptionPane.showInputDialog(this, "Preset name:");
                if (name == null || name.isBlank()) return;
                String spec = JOptionPane.showInputDialog(this, "<html>Items as <i>name=grams</i>, comma separated<br>" +
                        "e.g. Egg 1=61, Egg 2=61, Foam cradle=9</html>", "Egg 1=59, Egg 2=59");
                if (spec == null) return;
                List<PayloadPreset.Item> items = new ArrayList<>();
                for (String part : spec.split(",")) {
                    String[] kv = part.split("=");
                    if (kv.length != 2) continue;
                    items.add(new PayloadPreset.Item(kv[0].trim(), Double.parseDouble(kv[1].trim()) / 1000.0, 0.045, 0.0225));
                }
                if (items.isEmpty()) throw new IllegalArgumentException("No items understood.");
                Library.get().addPayload(new PayloadPreset("user-" + System.currentTimeMillis(), name.trim(), "User defined", items, false));
                reload.run();
                changed();
            } catch (Exception ex) {
                error(ex);
            }
        });
        return withButtons(new JScrollPane(t), add);
    }

    // ------------------------------------------------------------------------------------------------- designs

    private JPanel designsTab() {
        DefaultTableModel m = model("Design", "Title", "Date", "Motors", "Mass model", "Layout", "Notes");
        JTable t = table(m);
        for (Designs.Design d : Designs.all()) {
            m.addRow(new Object[]{d.id, d.title, d.date, d.motors, d.massModel, d.layout, d.summary});
        }
        JButton open = new JButton("Open in Rocket Builder");
        open.addActionListener(e -> {
            int r = t.getSelectedRow();
            if (r < 0) return;
            try {
                File f = Designs.extract(Designs.all().get(t.convertRowIndexToModel(r)));
                if (openInBuilder != null) openInBuilder.accept(f);
            } catch (Exception ex) {
                error(ex);
            }
        });
        JButton extract = new JButton("Copy to OpenRocket/Designs");
        extract.addActionListener(e -> {
            int r = t.getSelectedRow();
            if (r < 0) return;
            try {
                File f = Designs.extract(Designs.all().get(t.convertRowIndexToModel(r)));
                JOptionPane.showMessageDialog(this, "Written to " + f.getAbsolutePath());
            } catch (Exception ex) {
                error(ex);
            }
        });
        return withButtons(new JScrollPane(t), open, extract);
    }
}
