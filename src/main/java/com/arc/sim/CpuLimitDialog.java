package com.arc.sim;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Window;
import java.util.function.Consumer;

/** The "CPU Limit..." dialog: on/off, how many cores, which cores (Windows, Linux), efficiency cores (macOS). */
final class CpuLimitDialog {

    private CpuLimitDialog() {
    }

    static void show(Component parent, Consumer<String> log, Runnable onApplied) {
        Window owner = SwingUtilities.getWindowAncestor(parent);
        JDialog d = new JDialog(owner, "CPU Limit", JDialog.ModalityType.APPLICATION_MODAL);
        JPanel body = new JPanel();
        body.setLayout(new javax.swing.BoxLayout(body, javax.swing.BoxLayout.Y_AXIS));
        body.setBorder(new EmptyBorder(12, 14, 8, 14));

        int total = CpuLimit.TOTAL;
        JCheckBox on = new JCheckBox("Limit how much CPU Arc-Sim uses", CpuLimit.enabled());
        body.add(row(on));

        JSpinner count = new JSpinner(new SpinnerNumberModel(Math.min(CpuLimit.cores(), total), 1, total, 1));
        JPanel countRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        countRow.add(new JLabel("Use at most"));
        countRow.add(count);
        countRow.add(new JLabel("of " + total + " cores"));
        body.add(countRow);

        JCheckBox[] coreBoxes = new JCheckBox[Math.min(total, 64)];
        JPanel coresPanel = new JPanel(new GridLayout(0, 8, 4, 2));
        long mask = CpuLimit.mask();
        for (int i = 0; i < coreBoxes.length; i++) {
            coreBoxes[i] = new JCheckBox(String.valueOf(i), (mask >> i & 1) == 1);
            coresPanel.add(coreBoxes[i]);
        }
        JPanel pinWrap = new JPanel(new BorderLayout());
        pinWrap.setBorder(BorderFactory.createTitledBorder("Cores to run on"));
        pinWrap.add(coresPanel, BorderLayout.CENTER);
        JCheckBox efficiency = new JCheckBox("Efficiency cores only (leaves the performance cores free)", CpuLimit.efficiencyOnly());
        int eCores = CpuLimit.efficiencyCores();
        if (CpuLimit.canPin()) {
            body.add(pinWrap);
            count.setEnabled(false);
            count.setToolTipText("Set by the cores ticked below.");
        } else if (CpuLimit.os() == CpuLimit.Os.MAC) {
            body.add(row(efficiency));
            body.add(note("macOS doesn't let apps pick individual cores. This option moves Arc-Sim to the efficiency cores"
                    + (eCores > 0 ? " (" + eCores + " on this Mac)" : "") + "; runs are slower, but the rest of the Mac stays "
                    + "fast. The core count above caps how many threads each engine starts."));
        }
        JCheckBox low = new JCheckBox("Lower priority so other apps get the CPU first", CpuLimit.lowPriority());
        body.add(row(low));
        body.add(note("Changes apply to new runs; a run already going keeps its thread count. Lowering the priority "
                + (CpuLimit.os() == CpuLimit.Os.WINDOWS ? "can be undone here." : "lasts until Arc-Sim restarts.")));

        Runnable sync = () -> {
            boolean e = on.isSelected();
            count.setEnabled(e && !CpuLimit.canPin());
            for (JCheckBox b : coreBoxes) b.setEnabled(e);
            efficiency.setEnabled(e);
            low.setEnabled(e);
            if (CpuLimit.canPin()) {
                int n = 0;
                for (JCheckBox b : coreBoxes) if (b.isSelected()) n++;
                count.setValue(Math.max(1, n));
            }
        };
        on.addActionListener(e -> sync.run());
        for (JCheckBox b : coreBoxes) b.addActionListener(e -> sync.run());
        efficiency.addActionListener(e -> {
            if (efficiency.isSelected() && eCores > 0) count.setValue(eCores);
        });
        sync.run();

        JButton apply = new JButton("Apply");
        JButton cancel = new JButton("Cancel");
        apply.addActionListener(e -> {
            long m = 0;
            for (int i = 0; i < coreBoxes.length; i++) if (coreBoxes[i].isSelected()) m |= 1L << i;
            if (m == 0) m = CpuLimit.allMask();
            String msg = CpuLimit.apply(on.isSelected(), ((Number) count.getValue()).intValue(), m, low.isSelected(),
                    efficiency.isSelected());
            log.accept(msg + "\n");
            onApplied.run();
            d.dispose();
        });
        cancel.addActionListener(e -> d.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(cancel);
        buttons.add(apply);
        d.getRootPane().setDefaultButton(apply);

        d.getContentPane().add(body, BorderLayout.CENTER);
        d.getContentPane().add(buttons, BorderLayout.SOUTH);
        d.pack();
        d.setLocationRelativeTo(owner);
        d.setVisible(true);
    }

    private static JPanel row(Component c) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        p.add(c);
        return p;
    }

    private static JPanel note(String text) {
        JLabel l = new JLabel("<html><body style='width:380px'>" + text + "</body></html>");
        l.setFont(l.getFont().deriveFont(java.awt.Font.ITALIC, 11f));
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        p.add(l);
        return p;
    }
}
