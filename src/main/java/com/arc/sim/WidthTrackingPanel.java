package com.arc.sim;

import javax.swing.*;
import java.awt.*;

/** Wraps a form so a scroll pane only scrolls it vertically; the form takes the viewport's width. */
public final class WidthTrackingPanel extends JPanel implements Scrollable {

    public WidthTrackingPanel(JComponent content) {
        super(new BorderLayout());
        add(content, BorderLayout.CENTER);
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle r, int orientation, int direction) {
        return 16;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle r, int orientation, int direction) {
        return Math.max(16, r.height - 32);
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return false;
    }
}
