package com.arc.sim;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.GeneralPath;
import java.util.Arrays;
import java.util.List;

public class RocketPreviewPanel extends JPanel {

    private RocketGeometryExtractor.Geometry geometry;
    private String rocketName = "";
    private boolean showPointMasses = true;

    // Team CAD view, ARC V2 or MOD3C (null when the generated schematic is shown).
    private String cadName = "", cadMass = "";
    private CadModel.Flat cadScene;
    private MeshRenderer renderer;
    private java.awt.image.BufferedImage frame;
    /** True while the user drags or zooms: frames render without supersampling, then once more sharp. */
    private boolean interacting;
    private final Timer settleTimer = new Timer(160, e -> {
        interacting = false;
        repaint();
    });
    private String cadFallbackReason;
    private double viewRoll = 0.55, viewTilt = 0.30, viewZoom = 1.0, panX, panY;
    private boolean panning;
    private int dragX, dragY;
    private boolean dragging;
    private final JCheckBox cadToggle = new JCheckBox("Team CAD model");
    private final Runnable settingListener = this::onSettingChanged;
    private final javax.swing.JComboBox<PrintMaterial> materialBox = new javax.swing.JComboBox<>(PrintMaterial.values());

    public RocketPreviewPanel() {
        super(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        settleTimer.setRepeats(false);
        cadToggle.setOpaque(false);
        cadToggle.setForeground(Theme.CANVAS_TEXT);
        cadToggle.setFocusable(false);
        cadToggle.setSelected(MeshSource.useCad());
        cadToggle.setToolTipText("On: show and export the team's CAD parts when the rocket is the ARC V2 or MOD3C airframe. Off: the generated body-of-revolution mesh.");
        cadToggle.addActionListener(e -> MeshSource.setUseCad(cadToggle.isSelected()));
        add(cadToggle);
        materialBox.setFocusable(false);
        materialBox.setSelectedItem(PrintMaterial.current());
        materialBox.setToolTipText("Print material of the ARC V2 rocket, for the printed mass shown here.");
        materialBox.addActionListener(e -> {
            PrintMaterial m = (PrintMaterial) materialBox.getSelectedItem();
            if (m != null) PrintMaterial.setCurrent(m);
        });
        add(materialBox);
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                dragX = e.getX();
                dragY = e.getY();
                dragging = cadScene != null;
                panning = dragging && (SwingUtilities.isRightMouseButton(e) || SwingUtilities.isMiddleMouseButton(e)
                        || e.isShiftDown());
                interacting = dragging;
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                dragging = false;
                interacting = false;
                repaint();
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (cadScene == null) return;
                if (panning) {
                    panX += e.getX() - dragX;
                    panY += e.getY() - dragY;
                } else {
                    viewRoll += (e.getX() - dragX) * 0.012;
                    viewTilt = Math.max(-1.4, Math.min(1.4, viewTilt + (e.getY() - dragY) * 0.012));
                }
                dragX = e.getX();
                dragY = e.getY();
                repaint();
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (cadScene != null && e.getClickCount() == 2) {
                    viewRoll = 0.55;
                    viewTilt = 0.30;
                    viewZoom = 1.0;
                    panX = panY = 0;
                    repaint();
                }
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                if (cadScene == null) return;
                double z1 = Math.max(0.4, Math.min(24.0, viewZoom * Math.pow(1.1, -e.getPreciseWheelRotation())));
                // Zoom toward the cursor: keep the point under it fixed.
                double r = z1 / viewZoom;
                double mx = e.getX() - getWidth() / 2.0, my = e.getY() - (getHeight() / 2.0 + 4);
                panX = mx - (mx - panX) * r;
                panY = my - (my - panY) * r;
                viewZoom = z1;
                interacting = true;
                settleTimer.restart();
                repaint();
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        MeshSource.addListener(settingListener);
        PrintMaterial.addListener(settingListener);
        onSettingChanged();
    }

    @Override
    public void removeNotify() {
        MeshSource.removeListener(settingListener);
        PrintMaterial.removeListener(settingListener);
        super.removeNotify();
    }

    private void onSettingChanged() {
        SwingUtilities.invokeLater(() -> {
            cadToggle.setSelected(MeshSource.useCad());
            materialBox.setSelectedItem(PrintMaterial.current());
            rebuildCadScene();
            repaint();
        });
    }

    /** Picks up a changed CAD toggle or print material now (browser mode draws this panel outside a window). */
    public void refreshSettings() {
        cadToggle.setSelected(MeshSource.useCad());
        materialBox.setSelectedItem(PrintMaterial.current());
        rebuildCadScene();
        repaint();
    }

    private void rebuildCadScene() {
        cadScene = null;
        renderer = null;
        cadFallbackReason = null;
        materialBox.setVisible(false);
        if (geometry == null || !MeshSource.useCad()) return;
        try {
            CadModel model = CadModel.match(geometry);
            if (model != null) {
                materialBox.setVisible(model == CadModel.get());   // only V2 was weighed in both filaments
                cadName = model.name();
                cadMass = model.massNote(geometry);
                cadScene = model.build(geometry, false);
                renderer = new MeshRenderer(cadScene.xyz, cadScene.cls);
            }
            else cadFallbackReason = CadModel.noMatchReason(geometry);
        } catch (Throwable t) {
            cadFallbackReason = "the CAD meshes could not be loaded (" + t.getClass().getSimpleName() + ")";
        }
    }

    /** What a browser needs to draw this preview itself (WebGL): triangles, classes, their unit and the captions. */
    public static final class WebScene {
        public final float[] xyz;
        public final byte[] cls;
        /** Multiply coordinates by this to get metres (both meshes are in mm). */
        public final double toMetres;
        public final boolean cad;
        public final String caption, footer, warning;
        public final RocketGeometryExtractor.Geometry geometry;
        public final boolean showPointMasses;

        WebScene(float[] xyz, byte[] cls, double toMetres, boolean cad, String caption, String footer, String warning,
                 RocketGeometryExtractor.Geometry geometry, boolean showPointMasses) {
            this.xyz = xyz;
            this.cls = cls;
            this.toMetres = toMetres;
            this.cad = cad;
            this.caption = caption;
            this.footer = footer;
            this.warning = warning;
            this.geometry = geometry;
            this.showPointMasses = showPointMasses;
        }
    }

    /** True while the print material changes what is shown (the ARC V2 CAD). */
    public boolean usesPrintMaterial() {
        return materialBox.isVisible();
    }

    /** The scene for a browser to draw (call on the EDT). Null geometry gives an empty scene. */
    public WebScene webScene() {
        if (geometry == null || geometry.totalLength <= 0) {
            return new WebScene(new float[0], new byte[0], 1, false, "No rocket loaded yet.", "", null, null, showPointMasses);
        }
        String warn = geometry.skipped.isEmpty() ? null : "Not rendered (unsupported/unreadable): " + String.join(", ", geometry.skipped);
        if (cadScene != null) {
            return new WebScene(cadScene.xyz, cadScene.cls, 0.001, true, rocketName + "   (length " + String.format("%.0f", geometry.totalLength * 1000.0)
                    + " mm, max diameter " + String.format("%.0f", geometry.maxRadius * 2000.0) + " mm, " + cadMass + ")",
                    cadName + " CAD model. Drag to rotate, right-drag (or Shift-drag, or two fingers) to pan, wheel or pinch to zoom, "
                            + "double-click to reset.", warn, geometry, showPointMasses);
        }
        CadModel.Flat f = MeshExporter.generatedFlat(geometry);
        String footer = cadFallbackReason != null
                ? "Team CAD model not shown because " + cadFallbackReason + ". Showing the generated schematic."
                : "Generated schematic (body of revolution + flat fins). Drag to rotate, right-drag to pan, wheel to zoom.";
        return new WebScene(f.xyz, f.cls, 0.001, false, rocketName + "   (length \u2248 " + String.format("%.2f", geometry.totalLength) + " m, "
                + "max diameter \u2248 " + String.format("%.3f", geometry.maxRadius * 2) + " m)", footer, warn, geometry, showPointMasses);
    }

    public void setGeometry(RocketGeometryExtractor.Geometry geometry, String rocketName) {
        this.geometry = geometry;
        this.rocketName = rocketName;
        rebuildCadScene();
        repaint();
    }

    public void setShowPointMasses(boolean showPointMasses) {
        this.showPointMasses = showPointMasses;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        Graphics2D g = (Graphics2D) g0;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        java.awt.Insets ins = getInsets();
        g.setColor(Theme.CANVAS);
        g.fillRect(ins.left, ins.top, getWidth() - ins.left - ins.right, getHeight() - ins.top - ins.bottom);
        g.clipRect(ins.left, ins.top, getWidth() - ins.left - ins.right, getHeight() - ins.top - ins.bottom);

        if (geometry == null || geometry.totalLength <= 0) {
            g.setColor(Theme.CANVAS_AXIS);
            g.drawString("No rocket loaded yet.", getInsets().left + 12, getInsets().top + 18);
            return;
        }

        int margin = 40;
        int w = getWidth() - 2 * margin;
        int h = getHeight() - 2 * margin;
        if (w <= 10 || h <= 10) return;

        if (cadScene != null) {
            paintCad(g, margin);
            return;
        }

        double maxDim = Math.max(geometry.totalLength, geometry.maxRadius * 2 * 1.6);
        double scale = Math.min(w / geometry.totalLength, h / (geometry.maxRadius * 2 * 2.2));
        int centerY = getHeight() / 2;

        g.setColor(new Color(170, 196, 228));
        g.setStroke(new BasicStroke(1.5f));
        g.setFont(g.getFont().deriveFont(11f));

        for (RocketGeometryExtractor.BodyShape s : geometry.bodies) {
            double[] profile = s.profileR;
            int stations = profile.length;
            double dx = s.length / (double) (stations - 1);

            GeneralPath top = new GeneralPath();
            GeneralPath bottom = new GeneralPath();
            for (int i = 0; i < stations; i++) {
                int x = margin + (int) ((s.xStart + i * dx) * scale);
                int rTop = centerY - (int) (profile[i] * scale);
                int rBot = centerY + (int) (profile[i] * scale);
                if (i == 0) { top.moveTo(x, rTop); bottom.moveTo(x, rBot); }
                else { top.lineTo(x, rTop); bottom.lineTo(x, rBot); }
            }

            GeneralPath path = new GeneralPath(top);
            for (int i = stations - 1; i >= 0; i--) {
                int x = margin + (int) ((s.xStart + i * dx) * scale);
                int rBot = centerY + (int) (profile[i] * scale);
                path.lineTo(x, rBot);
            }
            path.closePath();

            g.setColor(new Color(52, 58, 72));
            g.fill(path);
            g.setColor(new Color(170, 196, 228));
            g.draw(path);
        }

        for (RocketGeometryExtractor.FinShape f : geometry.fins) {
            int rootX1 = margin + (int) (f.xStart * scale);
            int rootX2 = margin + (int) ((f.xStart + f.rootChord) * scale);
            int tipX1 = margin + (int) ((f.xStart + f.sweep) * scale);
            int tipX2 = margin + (int) ((f.xStart + f.sweep + f.tipChord) * scale);
            int bodyTop = centerY - (int) (f.parentRadius * scale);
            int bodyBottom = centerY + (int) (f.parentRadius * scale);
            int finTipTop = bodyTop - (int) (f.height * scale);
            int finTipBottom = bodyBottom + (int) (f.height * scale);

            g.setColor(new Color(200, 90, 60, 180));
            GeneralPath top = new GeneralPath();
            top.moveTo(rootX1, bodyTop);
            top.lineTo(tipX1, finTipTop);
            top.lineTo(tipX2, finTipTop);
            top.lineTo(rootX2, bodyTop);
            top.closePath();
            g.fill(top);
            g.setColor(new Color(240, 140, 100));
            g.draw(top);

            g.setColor(new Color(200, 90, 60, 180));
            GeneralPath bottom = new GeneralPath();
            bottom.moveTo(rootX1, bodyBottom);
            bottom.lineTo(tipX1, finTipBottom);
            bottom.lineTo(tipX2, finTipBottom);
            bottom.lineTo(rootX2, bodyBottom);
            bottom.closePath();
            g.fill(bottom);
            g.setColor(new Color(240, 140, 100));
            g.draw(bottom);
        }

        for (RocketGeometryExtractor.AppendageShape a : geometry.appendages) {
            int cx = margin + (int) (a.xCenter * scale);
            int halfLen = Math.max(1, (int) (a.lengthAlongAxis * scale / 2));
            int bodyTop = centerY - (int) (a.parentRadius * scale);
            int protrusion = Math.max(2, (int) (a.protrusionHeight * scale));
            Color fill = a.kind == RocketGeometryExtractor.AppendageKind.RAIL_BUTTON
                    ? new Color(60, 140, 70, 220) : new Color(90, 90, 170, 220);
            int rectW = Math.max(2, halfLen * 2);
            g.setColor(fill);
            g.fillRect(cx - halfLen, bodyTop - protrusion, rectW, protrusion);
            g.setColor(fill.darker());
            g.drawRect(cx - halfLen, bodyTop - protrusion, rectW, protrusion);
        }

        if (showPointMasses && !geometry.pointMasses.isEmpty()) {
            int bodyBottom = centerY + (int) (geometry.maxRadius * scale);
            int tickBaseY = Math.min(getHeight() - 46, bodyBottom + 16);
            g.setFont(g.getFont().deriveFont(9f));
            boolean altRow = false;
            for (RocketGeometryExtractor.PointMassShape m : geometry.pointMasses) {
                int cx = margin + (int) (m.xCenter * scale);
                int y = tickBaseY + (altRow ? 13 : 0);
                g.setColor(new Color(196, 156, 236));
                g.fillOval(cx - 3, y - 3, 6, 6);
                g.drawString(m.label + String.format(" (%.0fg)", m.massKg * 1000.0), cx + 5, y + 3);
                altRow = !altRow;
            }
        }

        g.setColor(Theme.CANVAS_TEXT);
        g.setFont(g.getFont().deriveFont(Font.PLAIN, 11f));
        g.drawString(rocketName + "   (length \u2248 " + String.format("%.2f", geometry.totalLength) + " m, "
                + "max diameter \u2248 " + String.format("%.3f", geometry.maxRadius * 2) + " m)", margin, getInsets().top + 16);
        g.setFont(g.getFont().deriveFont(Font.ITALIC, 10f));
        g.setColor(Theme.CANVAS_AXIS);
        String footer = "Generated schematic (body of revolution + flat fins), approximate axial positions. Serial staging only.";
        if (cadFallbackReason != null) {
            footer = "Team CAD model not shown because " + cadFallbackReason + ". Showing the generated schematic.";
        }
        g.drawString(footer, margin, getHeight() - getInsets().bottom - 8);

        if (!geometry.skipped.isEmpty()) {
            g.setColor(new Color(240, 180, 60));
            g.drawString("Not rendered (unsupported/unreadable): " + String.join(", ", geometry.skipped), margin, getInsets().top + 30);
        }
    }

    private void paintCad(Graphics2D g, int margin) {
        java.awt.Insets ins = getInsets();
        int W = getWidth() - ins.left - ins.right, H = getHeight() - ins.top - ins.bottom;
        if (W <= 0 || H <= 0 || renderer == null) return;
        // Draw at the screen's own pixels (2 per point on a Retina display), not one per point stretched.
        double ds = Math.max(1, Math.min(3, g.getTransform().getScaleX()));
        int fw = (int) Math.round(W * ds), fh = (int) Math.round(H * ds);
        if (frame == null || frame.getWidth() != fw || frame.getHeight() != fh) {
            frame = new java.awt.image.BufferedImage(fw, fh, java.awt.image.BufferedImage.TYPE_INT_RGB);
        }
        MeshRenderer.View v = new MeshRenderer.View();
        v.roll = viewRoll;
        v.tilt = viewTilt;
        v.xCentre = geometry.totalLength * 500.0;                       // mid-length in mm
        v.scale = Math.min((getWidth() - 2.0 * margin) / (geometry.totalLength * 1000.0 * 1.03),
                (getHeight() - 2.0 * margin) / 170.0) * viewZoom * ds;
        v.cx = (getWidth() / 2.0 - ins.left + panX) * ds;
        v.cy = (getHeight() / 2.0 + 4 - ins.top + panY) * ds;
        renderer.render(frame, v, Theme.CANVAS.getRGB() & 0xFFFFFF, interacting || (long) fw * fh > 2_500_000L ? 1 : 2);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(frame, ins.left, ins.top, W, H, null);
        // Keep the caption lines readable when the model is zoomed in behind them.
        Color c = Theme.CANVAS;
        g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 190));
        g.fillRect(ins.left, ins.top, getWidth(), 22);
        g.fillRect(ins.left, getHeight() - ins.bottom - 22, getWidth(), 22);

        g.setColor(Theme.CANVAS_TEXT);
        g.setFont(g.getFont().deriveFont(Font.PLAIN, 11f));
        g.drawString(rocketName + "   (length " + String.format("%.0f", geometry.totalLength * 1000.0) + " mm, max diameter "
                + String.format("%.0f", geometry.maxRadius * 2000.0) + " mm, " + cadMass + ")", margin, getInsets().top + 16);
        g.setFont(g.getFont().deriveFont(Font.ITALIC, 10f));
        g.setColor(Theme.CANVAS_AXIS);
        g.drawString(cadName + " CAD model. Drag to rotate, right-drag (or Shift-drag) to pan, wheel to zoom at the cursor, double-click to reset.",
                margin, getHeight() - getInsets().bottom - 8);
    }
}

