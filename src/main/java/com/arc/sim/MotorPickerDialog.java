package com.arc.sim;

import com.arc.sim.lib.MotorLibrary;
import info.openrocket.core.motor.ThrustCurveMotor;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Searchable table over the whole motor library, with a thrust-curve preview. */
public final class MotorPickerDialog {

    private MotorPickerDialog() {
    }

    static final class MotorTableModel extends AbstractTableModel {
        private static final String[] COLS = {"Manufacturer", "Designation", "Class", "Dia (mm)", "Len (mm)",
                "Impulse (Ns)", "Avg (N)", "Burn (s)", "Mass (g)", "Delays", "In prod.", "Points", "Curve source"};
        List<ThrustCurveMotor> rows = new ArrayList<>();

        public int getRowCount() { return rows.size(); }

        public int getColumnCount() { return COLS.length; }

        public String getColumnName(int c) { return COLS[c]; }

        public Class<?> getColumnClass(int c) {
            return c >= 3 && c <= 8 ? Double.class : c == 10 ? Boolean.class : c == 11 ? Integer.class : String.class;
        }

        public Object getValueAt(int r, int c) {
            ThrustCurveMotor m = rows.get(r);
            return switch (c) {
                case 0 -> m.getManufacturer().getDisplayName();
                case 1 -> m.getDesignation();
                case 2 -> MotorLibrary.impulseClass(m.getTotalImpulseEstimate());
                case 3 -> round(m.getDiameter() * 1000, 1);
                case 4 -> round(m.getLength() * 1000, 1);
                case 5 -> round(m.getTotalImpulseEstimate(), 2);
                case 6 -> round(m.getAverageThrustEstimate(), 1);
                case 7 -> round(m.getBurnTimeEstimate(), 2);
                case 8 -> round(m.getLaunchMass() * 1000, 1);
                case 9 -> delays(m.getStandardDelays());
                case 10 -> m.isAvailable();
                case 11 -> m.getSampleSize();
                default -> m.getDescription() == null ? "" : m.getDescription().replace('\n', ' ');
            };
        }

        private static double round(double v, int d) {
            double f = Math.pow(10, d);
            return Math.round(v * f) / f;
        }

        static String delays(double[] d) {
            if (d == null || d.length == 0) return "";
            StringBuilder sb = new StringBuilder();
            for (double x : d) {
                if (sb.length() > 0) sb.append(',');
                sb.append(x == Math.rint(x) ? String.valueOf((long) x) : String.format(Locale.ROOT, "%.1f", x));
            }
            return sb.toString();
        }
    }

    /** Thrust curve of one motor, drawn with axes. */
    static final class CurvePanel extends JPanel {
        ThrustCurveMotor motor;

        CurvePanel() {
            setPreferredSize(new Dimension(320, 200));
            setBackground(new Color(0x15, 0x15, 0x19));
        }

        void show(ThrustCurveMotor m) {
            motor = m;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight(), l = 46, b = 28, t = 18, r = 12;
            g.setColor(new Color(0x60, 0x60, 0x70));
            g.drawRect(l, t, w - l - r, h - t - b);
            if (motor == null) {
                g.drawString("Select a motor", l + 10, t + 20);
                return;
            }
            double[] ts = motor.getTimePoints(), fs = motor.getThrustPoints();
            double tMax = ts[ts.length - 1], fMax = 0;
            for (double f : fs) fMax = Math.max(fMax, f);
            if (tMax <= 0 || fMax <= 0) return;
            g.setColor(new Color(0xa0, 0xa0, 0xb0));
            g.drawString(String.format(Locale.ROOT, "%.0f N", fMax), 4, t + 10);
            g.drawString("0", l - 12, h - b);
            g.drawString(String.format(Locale.ROOT, "%.2f s", tMax), w - r - 46, h - 8);
            g.drawString(motor.getManufacturer().getSimpleName() + " " + motor.getDesignation(), l + 6, t - 4);
            g.setColor(new Color(0xff, 0x7a, 0x3d));
            g.setStroke(new BasicStroke(2f));
            int px = -1, py = -1;
            for (int i = 0; i < ts.length; i++) {
                int x = l + (int) Math.round(ts[i] / tMax * (w - l - r));
                int y = h - b - (int) Math.round(fs[i] / fMax * (h - t - b));
                if (px >= 0) g.drawLine(px, py, x, y);
                px = x;
                py = y;
            }
        }
    }

    /** Opens the picker; returns the chosen motor or null. */
    public static ThrustCurveMotor pick(Component parent, String initialQuery) {
        JDialog d = new JDialog(SwingUtilities.getWindowAncestor(parent), "Motor library", Dialog.ModalityType.APPLICATION_MODAL);
        JPanel panel = browserPanel(initialQuery);
        ThrustCurveMotor[] chosen = new ThrustCurveMotor[1];
        JButton ok = new JButton("Use selected motor");
        JButton cancel = new JButton("Cancel");
        @SuppressWarnings("unchecked") JTable table = (JTable) panel.getClientProperty("table");
        MotorTableModel model = (MotorTableModel) table.getModel();
        Runnable accept = () -> {
            int row = table.getSelectedRow();
            if (row >= 0) {
                chosen[0] = model.rows.get(table.convertRowIndexToModel(row));
                d.dispose();
            }
        };
        ok.addActionListener(e -> accept.run());
        cancel.addActionListener(e -> d.dispose());
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) accept.run();
            }
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(cancel);
        buttons.add(ok);
        d.getContentPane().add(panel, BorderLayout.CENTER);
        d.getContentPane().add(buttons, BorderLayout.SOUTH);
        d.setSize(1100, 640);
        d.setLocationRelativeTo(parent);
        d.setVisible(true);
        return chosen[0];
    }

    /** Search form, results table and curve. The table is available as client property "table". */
    public static JPanel browserPanel(String initialQuery) {
        JTextField query = new JTextField(initialQuery == null ? "" : initialQuery, 14);
        JComboBox<String> cls = new JComboBox<>(new String[]{"any", "1/8A", "1/4A", "1/2A", "A", "B", "C", "D", "E", "F",
                "G", "H", "I", "J", "K", "L", "M", "N", "O"});
        JComboBox<String> dia = new JComboBox<>(new String[]{"any", "6", "10.5", "13", "18", "24", "29", "38", "54", "75", "98"});
        JCheckBox current = new JCheckBox("in production only");
        JLabel count = new JLabel(" ");
        MotorTableModel model = new MotorTableModel();
        JTable table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        CurvePanel curve = new CurvePanel();
        table.getSelectionModel().addListSelectionListener(e -> {
            int r = table.getSelectedRow();
            curve.show(r < 0 ? null : model.rows.get(table.convertRowIndexToModel(r)));
        });
        Runnable search = () -> {
            MotorLibrary.Query q = new MotorLibrary.Query();
            q.text = query.getText();
            q.impulseClass = "any".equals(cls.getSelectedItem()) ? null : (String) cls.getSelectedItem();
            q.diameterMm = "any".equals(dia.getSelectedItem()) ? null : Double.parseDouble((String) dia.getSelectedItem());
            q.includeOutOfProduction = !current.isSelected();
            q.limit = 5000;
            model.rows = MotorLibrary.search(q);
            model.fireTableDataChanged();
            count.setText(model.rows.size() + " of " + MotorLibrary.motorCount() + " motors");
        };
        JButton go = new JButton("Search");
        go.addActionListener(e -> search.run());
        query.addActionListener(e -> search.run());
        cls.addActionListener(e -> search.run());
        dia.addActionListener(e -> search.run());
        current.addActionListener(e -> search.run());
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel("Search:"));
        top.add(query);
        top.add(new JLabel("Class:"));
        top.add(cls);
        top.add(new JLabel("Diameter (mm):"));
        top.add(dia);
        top.add(current);
        top.add(go);
        top.add(count);
        JPanel p = new JPanel(new BorderLayout(6, 6));
        p.add(top, BorderLayout.NORTH);
        p.add(new JScrollPane(table), BorderLayout.CENTER);
        p.add(curve, BorderLayout.EAST);
        p.putClientProperty("table", table);
        p.putClientProperty("search", search);
        SwingUtilities.invokeLater(search);
        return p;
    }
}
