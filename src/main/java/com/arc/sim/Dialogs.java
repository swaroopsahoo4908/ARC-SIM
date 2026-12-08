package com.arc.sim;

import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.JTextField;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.Component;
import java.awt.Desktop;
import java.io.File;

/**
 * Message boxes, file choosers and "show in Finder" for panels that browser mode also serves. In the window they are
 * the usual Swing dialogs. When the panel belongs to a browser page (a {@link Sink} is set on it), the message goes
 * to the page, a file chooser becomes the page's own picker inside the Arc-Sim folder, and saves go to the suggested
 * file, so nothing ever opens on the host computer's screen.
 */
public final class Dialogs {

    /** Client property holding the {@link Sink} of a panel served to a browser. */
    public static final String SINK = "arcsim.webSink";

    public interface Sink {
        void message(String title, String text, int type);

        /** Ask the page for a file (or folder) and put its path in {@code target}. */
        void chooseInto(JTextField target, boolean dirs, String ext);

        /** Where a save goes when there is no dialog to ask in: the suggested file, kept inside the app folder. */
        File saveTarget(File suggested);

        void opened(File f);
    }

    private Dialogs() {
    }

    public static Sink sink(Component c) {
        for (Component k = c; k != null; k = k.getParent()) {
            if (k instanceof JComponent j && j.getClientProperty(SINK) instanceof Sink s) return s;
        }
        return null;
    }

    public static void message(Component c, Object msg, String title, int type) {
        Sink s = sink(c);
        if (s != null) s.message(title, String.valueOf(msg), type);
        else JOptionPane.showMessageDialog(c, msg, title, type);
    }

    /** Browse...: a file (ext) or a folder into {@code target}. */
    public static void chooseInto(Component c, JTextField target, File start, boolean dirs, String ext, String desc) {
        Sink s = sink(c);
        if (s != null) {
            s.chooseInto(target, dirs, ext);
            return;
        }
        JFileChooser fc = new JFileChooser(start);
        if (dirs) fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        else if (ext != null) fc.setFileFilter(new FileNameExtensionFilter(desc, ext));
        if (fc.showOpenDialog(c) == JFileChooser.APPROVE_OPTION) target.setText(fc.getSelectedFile().getPath());
    }

    /** Save dialog starting at {@code suggested}; null if cancelled. */
    public static File chooseSave(Component c, File suggested) {
        Sink s = sink(c);
        if (s != null) return s.saveTarget(suggested);
        JFileChooser fc = new JFileChooser(suggested.getParentFile());
        fc.setSelectedFile(suggested);
        return fc.showSaveDialog(c) == JFileChooser.APPROVE_OPTION ? fc.getSelectedFile() : null;
    }

    /** Shows a written file or folder: Finder / Explorer in the window, a download link in a browser. */
    public static void open(Component c, File f) {
        Sink s = sink(c);
        if (s != null) {
            s.opened(f);
            return;
        }
        try {
            if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(f);
        } catch (Exception ignored) {
        }
    }
}
