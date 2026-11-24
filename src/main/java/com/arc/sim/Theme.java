package com.arc.sim;

import javax.swing.UIManager;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.metal.MetalLookAndFeel;
import javax.swing.plaf.metal.OceanTheme;
import java.awt.Color;
import java.awt.Font;

/**
 * The app's look: Swing's classic Metal / Ocean theme (light grey chrome, blue-tinted gradient buttons and tabs,
 * titled group boxes), identical on macOS, Windows and Linux, with dark "instrument" canvases for plots, previews and
 * the log console.
 */
public final class Theme {

    /** Dark canvas used by plots, 3D views, the rocket preview and the log. */
    public static final Color CANVAS = new Color(0x15, 0x15, 0x19);
    public static final Color CANVAS_GRID = new Color(0x2c, 0x2c, 0x36);
    public static final Color CANVAS_AXIS = new Color(0x9a, 0x9a, 0xa8);
    public static final Color CANVAS_TEXT = new Color(0xe8, 0xe8, 0xec);
    public static final Color ACCENT = new Color(0xff, 0x7a, 0x3d);
    /** Light-green row highlight for tables on the light chrome. */
    public static final Color ROW_HIGHLIGHT = new Color(0xd6, 0xef, 0xd6);
    public static final Color DANGER = new Color(0xb0, 0x1c, 0x2e);
    public static final Color SEPARATOR = new Color(0xa3, 0xb8, 0xcc);

    private Theme() {
    }

    public static void installClassic() {
        try {
            MetalLookAndFeel.setCurrentTheme(new OceanTheme());
            UIManager.setLookAndFeel(new MetalLookAndFeel());
        } catch (Exception ignored) {
            return;
        }
        // Ocean's defaults, with the bold menu and title fonts toned down a touch (as in the classic 2000s look).
        UIManager.put("swing.boldMetal", Boolean.FALSE);
        Font plain = new FontUIResource(Font.DIALOG, Font.PLAIN, 12);
        for (String k : new String[]{"Button.font", "ToggleButton.font", "CheckBox.font", "RadioButton.font", "Label.font",
                "TabbedPane.font", "TitledBorder.font", "ComboBox.font", "Menu.font", "MenuItem.font", "MenuBar.font",
                "Table.font", "TableHeader.font", "Tree.font", "List.font", "ToolTip.font", "Spinner.font",
                "TextField.font", "FormattedTextField.font", "ProgressBar.font"}) {
            UIManager.put(k, plain);
        }
        UIManager.put("Table.gridColor", new Color(0xd0, 0xd4, 0xda));
        UIManager.put("Table.selectionBackground", new Color(0xb8, 0xcf, 0xe5));
        UIManager.put("Table.selectionForeground", Color.BLACK);
    }
}
