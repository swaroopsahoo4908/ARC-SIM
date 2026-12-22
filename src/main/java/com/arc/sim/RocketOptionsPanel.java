package com.arc.sim;

import com.arc.sim.lib.Library;
import com.arc.sim.lib.MotorLibrary;
import com.arc.sim.lib.ParachuteSpec;
import com.arc.sim.lib.PayloadPreset;
import com.arc.sim.lib.PrintProfile;
import com.arc.sim.lib.RocketOptions;
import com.arc.sim.lib.ShockCordSpec;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.rocketcomponent.TrapezoidFinSet;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * "Rocket options" group shown in every engine tab: fly the selected .ork with another motor, payload, parachute,
 * shock cord, ballast or print profile without editing the file. Blank fields keep what the file has. Values persist
 * per engine through the app config.
 */
public class RocketOptionsPanel extends JPanel {

    private static final String KEEP = "(as in the .ork)";

    private final String prefix;
    private final JTextField motorField = new JTextField(16);
    private final JTextField delayField = new JTextField(4);
    private final JComboBox<Object> payloadBox = new JComboBox<>();
    private final JComboBox<Object> chuteBox = new JComboBox<>();
    private final JComboBox<Object> cordBox = new JComboBox<>();
    private final JTextField cordLengthField = new JTextField(4);
    private final JTextField ballastField = new JTextField(5);
    private final JComboBox<Object> printBox = new JComboBox<>();
    private final JCheckBox printOverrides = new JCheckBox("also replace mass overrides");

    public RocketOptionsPanel(String configPrefix) {
        super(new GridBagLayout());
        this.prefix = configPrefix;
        setBorder(BorderFactory.createTitledBorder("Rocket options (blank = as saved in the .ork)"));
        reloadChoices();

        JButton pick = new JButton("Pick motor...");
        pick.addActionListener(e -> {
            ThrustCurveMotor m = MotorPickerDialog.pick(this, motorField.getText());
            if (m != null) {
                motorField.setText(MotorLibrary.key(m));
                motorField.setToolTipText(m.getManufacturer().getSimpleName() + " " + m.getDesignation() + String.format(Locale.ROOT,
                        ", %.2f Ns curve (%d points). Type a name instead (F42T, AeroTech|F42T) to use OpenRocket's default curve.",
                        m.getTotalImpulseEstimate(), m.getSampleSize()));
                double[] d = m.getStandardDelays();
                if (delayField.getText().isBlank() && d != null && d.length > 0) delayField.setText(fmt(d[0]));
            }
        });
        JButton clear = new JButton("Reset");
        clear.addActionListener(e -> {
            motorField.setText("");
            delayField.setText("");
            payloadBox.setSelectedIndex(0);
            chuteBox.setSelectedIndex(0);
            cordBox.setSelectedIndex(0);
            cordLengthField.setText("");
            ballastField.setText("");
            printBox.setSelectedIndex(0);
            printOverrides.setSelected(false);
        });
        motorField.setToolTipText("Any motor in the library: F42T, AeroTech|F42T, Estes|F15 ... (Pick motor... to search)");

        int r = 0;
        row(r++, "Motor:", flow(motorField, pick, new JLabel("delay (s):"), delayField, clear));
        row(r++, "Payload:", payloadBox);
        row(r++, "Parachute:", chuteBox);
        row(r++, "Shock cord:", flow(cordBox, new JLabel("length (m):"), cordLengthField));
        row(r++, "Ballast (g):", flow(ballastField, new JLabel("total, split over the ballast components")));
        row(r, "Print profile:", flow(printBox, printOverrides));

        restore();
        Runnable save = this::persist;
        for (JTextField f : new JTextField[]{motorField, delayField, cordLengthField, ballastField}) {
            f.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                public void insertUpdate(javax.swing.event.DocumentEvent e) { save.run(); }
                public void removeUpdate(javax.swing.event.DocumentEvent e) { save.run(); }
                public void changedUpdate(javax.swing.event.DocumentEvent e) { save.run(); }
            });
        }
        for (JComboBox<Object> b : List.of(payloadBox, chuteBox, cordBox, printBox)) b.addActionListener(e -> persist());
        printOverrides.addActionListener(e -> persist());
    }

    private void row(int r, String label, JComponent c) {
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(3, 4, 3, 4);
        g.gridx = 0;
        g.gridy = r;
        g.anchor = GridBagConstraints.WEST;
        add(new JLabel(label), g);
        g.gridx = 1;
        g.weightx = 1;
        g.fill = GridBagConstraints.HORIZONTAL;
        add(c, g);
    }

    private static JPanel flow(JComponent... cs) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        for (JComponent c : cs) p.add(c);
        return p;
    }

    /** Re-reads the library lists (call after the user edits the library). */
    public void reloadChoices() {
        Object p = payloadBox.getSelectedItem(), c = chuteBox.getSelectedItem(), k = cordBox.getSelectedItem(), pr = printBox.getSelectedItem();
        fill(payloadBox, new ArrayList<>(Library.get().payloads()));
        fill(chuteBox, new ArrayList<>(Library.get().parachutes()));
        fill(cordBox, new ArrayList<>(Library.get().cords()));
        fill(printBox, new ArrayList<>(Library.get().profiles()));
        reselect(payloadBox, p);
        reselect(chuteBox, c);
        reselect(cordBox, k);
        reselect(printBox, pr);
    }

    private static void fill(JComboBox<Object> box, List<Object> items) {
        box.removeAllItems();
        box.addItem(KEEP);
        for (Object o : items) box.addItem(o);
    }

    private static void reselect(JComboBox<Object> box, Object prev) {
        if (prev == null) return;
        for (int i = 0; i < box.getItemCount(); i++) {
            if (box.getItemAt(i).toString().equals(prev.toString())) {
                box.setSelectedIndex(i);
                return;
            }
        }
    }

    public RocketOptions options() {
        RocketOptions o = new RocketOptions();
        o.motor = motorField.getText().isBlank() ? null : motorField.getText().trim();
        o.delayS = parse(delayField.getText());
        if (payloadBox.getSelectedItem() instanceof PayloadPreset pp) o.payloadPresetId = pp.id;
        if (chuteBox.getSelectedItem() instanceof ParachuteSpec ps) o.parachuteId = ps.id;
        if (cordBox.getSelectedItem() instanceof ShockCordSpec cs) o.cordId = cs.id;
        o.cordLengthM = parse(cordLengthField.getText());
        double bg = parse(ballastField.getText());
        o.ballastKg = Double.isNaN(bg) ? Double.NaN : bg / 1000.0;
        if (printBox.getSelectedItem() instanceof PrintProfile pf) o.printProfileId = pf.id;
        o.printReplacesOverrides = printOverrides.isSelected();
        return o;
    }

    private static double parse(String s) {
        if (s == null || s.isBlank()) return Double.NaN;
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.2f", d);
    }

    private final List<Runnable> changeListeners = new ArrayList<>();
    private javax.swing.Timer changeTimer;

    /** Called (on the event thread, after typing pauses) whenever an option changes, e.g. to inspect again. */
    public void addChangeListener(Runnable r) {
        changeListeners.add(r);
    }

    private void persist() {
        AppConfig cfg = AppConfig.get();
        cfg.setField(prefix + ".options", com.arc.sim.lib.Json.write(options().toJson()));
        if (changeListeners.isEmpty()) return;
        if (changeTimer == null) {
            changeTimer = new javax.swing.Timer(400, e -> {
                for (Runnable r : changeListeners) r.run();
            });
            changeTimer.setRepeats(false);
        }
        changeTimer.restart();
    }

    private void restore() {
        String s = AppConfig.get().getField(prefix + ".options", null);
        if (s == null) return;
        try {
            RocketOptions o = RocketOptions.fromJson(com.arc.sim.lib.Json.obj(com.arc.sim.lib.Json.parse(s)));
            if (o.motor != null) motorField.setText(o.motor);
            if (!Double.isNaN(o.delayS)) delayField.setText(fmt(o.delayS));
            select(payloadBox, Library.get().payload(o.payloadPresetId));
            select(chuteBox, Library.get().parachute(o.parachuteId));
            select(cordBox, Library.get().cord(o.cordId));
            if (!Double.isNaN(o.cordLengthM)) cordLengthField.setText(fmt(o.cordLengthM));
            if (!Double.isNaN(o.ballastKg)) ballastField.setText(fmt(o.ballastKg * 1000));
            select(printBox, Library.get().profile(o.printProfileId));
            printOverrides.setSelected(o.printReplacesOverrides);
        } catch (Exception ignored) {
        }
    }

    private static void select(JComboBox<Object> box, Object item) {
        if (item != null) box.setSelectedItem(item);
    }

    // ----------------------------------------------------------------------------------------------------------------

    /**
     * The Design Solver and Weather-Driven Design choose components on the loaded rocket. After {@link RocketOptions#prepare} writes a modified
     * copy, this finds the same components (by OpenRocket component id) in the copy's rocket.
     */
    public static DesignSolver.ComponentSelection remap(DesignSolver.ComponentSelection sel, Rocket target) {
        if (sel == null) return null;
        DesignSolver.ComponentSelection out = new DesignSolver.ComponentSelection();
        if (sel.ballastComponents != null) {
            out.ballastComponents = new ArrayList<>();
            for (MassComponent m : sel.ballastComponents) {
                RocketComponent c = byId(target, m.getID());
                if (c instanceof MassComponent mc) out.ballastComponents.add(mc);
            }
        }
        if (sel.parachute != null && byId(target, sel.parachute.getID()) instanceof Parachute p) out.parachute = p;
        if (sel.finSet != null && byId(target, sel.finSet.getID()) instanceof TrapezoidFinSet f) out.finSet = f;
        return out;
    }

    private static RocketComponent byId(Rocket r, java.util.UUID id) {
        for (RocketComponent c : r) if (c.getID().equals(id)) return c;
        return null;
    }
}
