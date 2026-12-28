package com.arc.sim.web;

import com.arc.sim.MeshSource;
import com.arc.sim.PrintMaterial;
import com.arc.sim.RocketGeometryExtractor;
import com.arc.sim.RocketPreviewPanel;
import com.arc.sim.lib.Json;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The desktop app's own drawing components (the rocket preview, and the CFD and Fin Lab views) living on the server
 * for browser mode. The page shows each as an image the size of its box and forwards mouse drags, clicks and the
 * wheel, so they look and handle exactly like the window's. Each page keeps its own instances under ids it makes up;
 * idle ones are dropped after half an hour.
 */
final class Views {

    private static final long IDLE_MS = 30 * 60 * 1000L;
    private static final int MAX_VIEWS = 400;

    static final class View {
        final JComponent comp;
        volatile long used = System.currentTimeMillis();
        String settings = "";
        /** The component a press went to; drags and the release follow it, like Swing's mouse grab. */
        Component grab;
        /** Messages, file requests and written files for the page, drained by {@link #map}. */
        final java.util.List<Object> events = new java.util.ArrayList<>();
        javax.swing.JTextField chooseTarget;
        /** Turns an absolute path inside the app folder into what the page may show; null for this computer. */
        java.util.function.UnaryOperator<String> shownPath;
        long frameHash;
        /** Web user whose page made it; null = the host. */
        volatile String owner;

        View(JComponent comp) {
            this.comp = comp;
        }

        void event(Object e) {
            synchronized (events) {
                events.add(e);
                if (events.size() > 50) events.remove(0);
            }
        }
    }

    private static final Map<String, View> views = new ConcurrentHashMap<>();

    private Views() {
    }

    static View get(String id) {
        View v = views.get(id);
        if (v == null) throw new WebServer.HttpError(404, "No view " + id);
        v.used = System.currentTimeMillis();
        return v;
    }

    static View find(String id) {
        return id == null ? null : views.get(id);
    }

    /** The view under {@code id}, made by {@code make} the first time. Ids are the page's; any short token works. */
    static View getOrCreate(String id, Supplier<JComponent> make) {
        if (id == null || !id.matches("[A-Za-z0-9_.-]{4,80}")) throw new WebServer.HttpError(400, "Bad view id.");
        View v = views.get(id);
        if (v != null) {
            v.used = System.currentTimeMillis();
            return v;
        }
        sweep();
        if (views.size() >= MAX_VIEWS) throw new WebServer.HttpError(503, "Too many open views; reload the page.");
        JComponent[] c = new JComponent[1];
        onEdt(() -> c[0] = make.get());
        View nv = new View(c[0]);
        View prev = views.putIfAbsent(id, nv);
        return prev != null ? prev : nv;
    }

    /** Drops every view a kicked user's pages had. */
    static void dropOwner(String owner) {
        views.values().removeIf(v -> owner.equalsIgnoreCase(v.owner));
    }

    private static void sweep() {
        long now = System.currentTimeMillis();
        views.entrySet().removeIf(e -> now - e.getValue().used > IDLE_MS);
    }

    /** A rocket preview like the engine tabs' (point masses off) or the Rocket Builder's (on). */
    static RocketPreviewPanel preview(String id, boolean pointMasses) {
        View v = getOrCreate(id, () -> {
            RocketPreviewPanel p = new RocketPreviewPanel();
            p.setShowPointMasses(pointMasses);
            p.setBorder(null);
            // The CAD toggle and material box are drawn by the page on top of the image.
            for (Component k : p.getComponents()) k.setVisible(false);
            return p;
        });
        return (RocketPreviewPanel) v.comp;
    }

    static void setGeometry(String id, boolean pointMasses, RocketGeometryExtractor.Geometry g, String name) {
        RocketPreviewPanel p = preview(id, pointMasses);
        onEdt(() -> p.setGeometry(g, name));
    }

    /**
     * A rocket preview as a mesh for the page to draw with WebGL, so turning and zooming cost no traffic: a small JSON
     * header (captions, bounds, point masses) and the triangles quantised to 16 bits per coordinate. Null when the
     * page already has this exact mesh ({@code have}). Layout: "AMSH", uint32 header length, header (padded to 4),
     * int16 x 9 per triangle, uint8 class per triangle; little-endian.
     */
    static byte[] mesh(String id, java.util.Set<Long> have, long[] hashOut) {
        View v = get(id);
        RocketPreviewPanel.WebScene[] out = new RocketPreviewPanel.WebScene[1];
        boolean[] material = new boolean[1];
        onEdt(() -> {
            if (v.comp instanceof RocketPreviewPanel p) {
                String now = MeshSource.useCad() + "|" + PrintMaterial.current();
                if (!now.equals(v.settings)) {
                    v.settings = now;
                    p.refreshSettings();
                }
                out[0] = p.webScene();
                material[0] = p.usesPrintMaterial();
            }
        });
        RocketPreviewPanel.WebScene s = out[0];
        if (s == null) throw new IllegalStateException("Not a rocket preview");
        int n = s.cls.length;
        float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i < s.xyz.length; i++) {
            lo[i % 3] = Math.min(lo[i % 3], s.xyz[i]);
            hi[i % 3] = Math.max(hi[i % 3], s.xyz[i]);
        }
        if (n == 0) {
            lo = new float[]{0, 0, 0};
            hi = new float[]{1, 1, 1};
        }
        List<Object> masses = new ArrayList<>();
        if (s.geometry != null && s.showPointMasses) {
            for (RocketGeometryExtractor.PointMassShape m : s.geometry.pointMasses) {
                masses.add(com.arc.sim.lib.Json.map("x", m.xCenter, "label", m.label, "g", m.massKg * 1000));
            }
        }
        Map<String, Object> head = com.arc.sim.lib.Json.map("n", n, "lo", List.of(lo[0], lo[1], lo[2]), "hi", List.of(hi[0], hi[1], hi[2]),
                "toMetres", s.toMetres, "cad", s.cad, "printMaterial", material[0], "caption", s.caption, "footer", s.footer, "warning", s.warning,
                "masses", masses, "length", s.geometry == null ? 0 : s.geometry.totalLength,
                "maxRadius", s.geometry == null ? 0 : s.geometry.maxRadius, "sections", sections(s.geometry), "fins", fins(s.geometry));
        byte[] json = com.arc.sim.lib.Json.write(head).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int pad = (4 - json.length % 4) % 4;
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(8 + json.length + pad + n * 18 + n).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.put(new byte[]{'A', 'M', 'S', 'H'}).putInt(json.length).put(json);
        for (int i = 0; i < pad; i++) bb.put((byte) ' ');
        for (int i = 0; i < s.xyz.length; i++) {
            int a = i % 3;
            float span = Math.max(1e-9f, hi[a] - lo[a]);
            bb.putShort((short) (Math.round((s.xyz[i] - lo[a]) / span * 65535.0) - 32768));
        }
        bb.put(s.cls);
        byte[] bytes = bb.array();
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(bytes);
        hashOut[0] = crc.getValue();
        return have.contains(hashOut[0]) ? null : bytes;
    }

    /** Body sections (metres from the nose) for the 3D view's part list and exploded view. */
    private static List<Object> sections(RocketGeometryExtractor.Geometry g) {
        List<Object> out = new ArrayList<>();
        if (g == null) return out;
        for (RocketGeometryExtractor.BodyShape b : g.bodies) {
            out.add(com.arc.sim.lib.Json.map("x0", b.xStart, "x1", b.xStart + b.length, "label", b.label == null ? b.kind.toString() : b.label,
                    "kind", b.kind.toString(), "fore", b.foreRadius, "aft", b.aftRadius));
        }
        return out;
    }

    private static List<Object> fins(RocketGeometryExtractor.Geometry g) {
        List<Object> out = new ArrayList<>();
        if (g == null) return out;
        for (RocketGeometryExtractor.FinShape f : g.fins) {
            out.add(com.arc.sim.lib.Json.map("x0", f.xStart, "root", f.rootChord, "height", f.height, "count", f.finCount,
                    "label", f.label == null ? "Fins" : f.label));
        }
        return out;
    }

    /** Paints the view as a PNG, or returns null when the picture is the one the page already has ({@code have}). */
    static byte[] png(String id, int w, int h, double scale, long have, long[] hashOut) throws Exception {
        View v = get(id);
        BufferedImage img = render(v, w, h, scale);
        int[] px = ((java.awt.image.DataBufferInt) img.getRaster().getDataBuffer()).getData();
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(px.length * 4);
        bb.asIntBuffer().put(px);
        crc.update(bb.array());
        long hash = crc.getValue() ^ ((long) img.getWidth() << 40) ^ ((long) img.getHeight() << 20);
        hashOut[0] = hash;
        if (hash == have) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    /** Paints the view at {@code w} x {@code h} CSS pixels, {@code scale} device pixels each, as a PNG. */
    static byte[] png(String id, int w, int h, double scale) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(render(get(id), w, h, scale), "png", out);
        return out.toByteArray();
    }

    private static BufferedImage render(View v, int w, int h, double scale) {
        w = Math.max(20, Math.min(4000, w));
        h = Math.max(20, Math.min(3000, h));
        double s = Math.max(1, Math.min(3, scale));
        BufferedImage img = new BufferedImage((int) Math.round(w * s), (int) Math.round(h * s), BufferedImage.TYPE_INT_RGB);
        int fw = w, fh = h;
        onEdt(() -> {
            if (v.comp instanceof RocketPreviewPanel p) {
                String now = MeshSource.useCad() + "|" + PrintMaterial.current();
                if (!now.equals(v.settings)) {
                    v.settings = now;
                    p.refreshSettings();
                }
            }
            v.comp.setSize(fw, fh);
            layout(v.comp);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.scale(s, s);
            v.comp.printAll(g);
            if (v.shownPath != null) hidePaths(v, v.comp, g);
            g.dispose();
        });
        return img;
    }

    /** For another computer: text fields holding a host path show it relative to the Arc-Sim folder. */
    private static void hidePaths(View v, Component c, Graphics2D g) {
        if (c instanceof javax.swing.JTextField tf && !(tf instanceof javax.swing.JFormattedTextField)) {
            String t = tf.getText();
            String shown = t == null || t.isEmpty() ? t : v.shownPath.apply(t);
            java.awt.Rectangle vis = tf.getVisibleRect();
            if (shown != null && !shown.equals(t) && !vis.isEmpty()) {
                java.awt.Rectangle r = SwingUtilities.convertRectangle(tf.getParent(), tf.getBounds(), v.comp);
                java.awt.Insets in = tf.getInsets();
                Graphics2D g2 = (Graphics2D) g.create();
                g2.clip(SwingUtilities.convertRectangle(tf, vis, v.comp));
                g2.setColor(tf.getBackground());
                g2.fillRect(r.x + in.left, r.y + in.top, r.width - in.left - in.right, r.height - in.top - in.bottom);
                g2.setColor(tf.isEnabled() ? tf.getForeground() : tf.getDisabledTextColor());
                g2.setFont(tf.getFont());
                java.awt.FontMetrics fm = g2.getFontMetrics();
                g2.drawString(shown, r.x + in.left + 1, r.y + in.top + (r.height - in.top - in.bottom - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
        }
        if (c instanceof Container k) for (Component ch : k.getComponents()) if (ch.isVisible()) hidePaths(v, ch, g);
    }

    // ------------------------------------------------------------------------------------------------ panels

    /** The controls the page draws its own editors over: combos, text fields and spinner editors, with where they are. */
    static Map<String, Object> map(String id) {
        View v = get(id);
        java.util.List<Object> out = new java.util.ArrayList<>();
        onEdt(() -> collect(v.comp, v.comp, new java.util.ArrayList<>(), out, v));
        java.util.List<Object> ev;
        synchronized (v.events) {
            ev = new java.util.ArrayList<>(v.events);
            v.events.clear();
        }
        return Json.map("controls", out, "events", ev);
    }

    private static void collect(JComponent root, Component c, java.util.List<Integer> path, java.util.List<Object> out, View v) {
        if (!c.isVisible()) return;
        if (c instanceof javax.swing.JComboBox<?> cb || c instanceof javax.swing.JTextField || c instanceof javax.swing.JSpinner) {
            java.awt.Rectangle vis = ((JComponent) c).getVisibleRect();
            if (vis.isEmpty()) return;
            java.awt.Rectangle r = SwingUtilities.convertRectangle(c, vis, root);
            java.awt.Rectangle full = SwingUtilities.convertRectangle(c.getParent(), c.getBounds(), root);
            Map<String, Object> m = Json.map("path", new java.util.ArrayList<>(path), "x", r.x, "y", r.y, "w", r.width, "h", r.height,
                    "fx", full.x, "fy", full.y, "fw", full.width, "fh", full.height, "enabled", c.isEnabled());
            if (c instanceof javax.swing.JComboBox<?> box) {
                java.util.List<Object> items = new java.util.ArrayList<>();
                for (int i = 0; i < box.getItemCount(); i++) items.add(String.valueOf(box.getItemAt(i)));
                m.put("kind", "combo");
                m.put("items", items);
                m.put("index", box.getSelectedIndex());
                out.add(m);
                return;
            }
            if (c instanceof javax.swing.JSpinner sp) {
                // Only the number box is edited on the page; the arrows take clicks like any button.
                JComponent ed = sp.getEditor();
                if (ed instanceof javax.swing.JSpinner.DefaultEditor de) {
                    javax.swing.JFormattedTextField tf = de.getTextField();
                    java.awt.Rectangle er = SwingUtilities.convertRectangle(tf.getParent(), tf.getBounds(), root);
                    m.put("kind", "text");
                    m.put("x", er.x);
                    m.put("y", er.y);
                    m.put("w", er.width);
                    m.put("h", er.height);
                    m.put("value", tf.getText());
                    m.put("align", "right");
                    m.put("editable", sp.isEnabled());
                    out.add(m);
                }
                return;
            }
            javax.swing.JTextField tf = (javax.swing.JTextField) c;
            m.put("kind", "text");
            String t = tf.getText();
            m.put("value", v.shownPath == null || t.isEmpty() ? t : v.shownPath.apply(t));
            m.put("editable", tf.isEditable() && tf.isEnabled());
            if (isProse(tf)) m.put("prose", true);
            m.put("align", tf.getHorizontalAlignment() == javax.swing.JTextField.RIGHT || tf.getHorizontalAlignment() == javax.swing.JTextField.TRAILING ? "right" : "left");
            out.add(m);
            return;
        }
        if (c instanceof Container k) {
            Component[] kids = k.getComponents();
            for (int i = 0; i < kids.length; i++) {
                path.add(i);
                collect(root, kids[i], path, out, v);
                path.remove(path.size() - 1);
            }
        }
    }

    static Component at(View v, java.util.List<Object> path) {
        Component c = v.comp;
        for (Object o : path) {
            int i = ((Number) o).intValue();
            if (!(c instanceof Container k) || i < 0 || i >= k.getComponentCount()) throw new WebServer.HttpError(409, "The form changed; try again.");
            c = k.getComponent(i);
        }
        return c;
    }

    /** Whether what the page typed goes into a field of plain words (the Ask tab's prompt), not a path or a number. */
    static boolean prose(String id, Map<String, Object> b) {
        View v = get(id);
        java.util.List<Object> path = Json.arr(b.get("path"));
        boolean[] out = {false};
        onEdt(() -> out[0] = isProse(at(v, path)));
        return out[0];
    }

    private static boolean isProse(Component c) {
        return c instanceof JComponent j && Boolean.TRUE.equals(j.getClientProperty(com.arc.sim.AskPanel.PROSE));
    }

    /** The page picked a combo item or finished typing into a field. */
    static void set(String id, Map<String, Object> b, java.util.function.UnaryOperator<String> checkPath) {
        View v = get(id);
        java.util.List<Object> path = Json.arr(b.get("path"));
        onEdt(() -> {
            Component c = at(v, path);
            if (!c.isEnabled()) return;
            if (c instanceof javax.swing.JComboBox<?> box) {
                int i = (int) Json.num(b, "index", -1);
                if (i >= 0 && i < box.getItemCount()) box.setSelectedIndex(i);
            } else if (c instanceof javax.swing.JSpinner sp) {
                if (sp.getEditor() instanceof javax.swing.JSpinner.DefaultEditor de) {
                    javax.swing.JFormattedTextField tf = de.getTextField();
                    tf.setText(Json.str(b, "text", ""));
                    try {
                        tf.commitEdit();
                    } catch (java.text.ParseException ignored) {
                        tf.setValue(tf.getValue());
                    }
                }
            } else if (c instanceof javax.swing.JTextField tf && tf.isEditable()) {
                String text = Json.str(b, "text", "");
                if (checkPath != null) text = checkPath.apply(text);
                tf.setText(text);
                // Leaving the prompt box keeps the words; only Enter runs them.
                if (!isProse(tf) || Json.bool(b, "enter", false)) tf.postActionEvent();
            }
        });
    }

    /** The page's answer to a Browse... request. */
    static void chosen(String id, String absPath) {
        View v = get(id);
        onEdt(() -> {
            if (v.chooseTarget != null && absPath != null) {
                v.chooseTarget.setText(absPath);
                v.chooseTarget.postActionEvent();
            }
            v.chooseTarget = null;
        });
    }

    /**
     * Lays the panel out the way validate() would in a window. Outside a window validate() does nothing and an
     * invalidate() stops at the first already-invalid parent, so layout caches (BoxLayout's, for one) would go stale
     * when a label grows; clear them all first, then lay out top-down.
     */
    private static void layout(Component c) {
        invalidateAll(c);
        doLayouts(c);
    }

    private static void invalidateAll(Component c) {
        if (c instanceof Container k) for (Component ch : k.getComponents()) invalidateAll(ch);
        c.invalidate();
    }

    private static void doLayouts(Component c) {
        if (c instanceof Container k) {
            k.doLayout();
            for (Component ch : k.getComponents()) doLayouts(ch);
        }
    }

    /** A mouse event from the page: press, release, drag, move, click, wheel; x/y in CSS pixels of the image box. */
    static void event(String id, Map<String, Object> e) {
        View v = get(id);
        String type = Json.str(e, "type", "");
        int x = (int) Json.num(e, "x", 0), y = (int) Json.num(e, "y", 0);
        int button = (int) Json.num(e, "button", 0);
        int clicks = (int) Json.num(e, "clicks", 1);
        boolean shift = Json.bool(e, "shift", false), alt = Json.bool(e, "alt", false), ctrl = Json.bool(e, "ctrl", false),
                meta = Json.bool(e, "meta", false);
        int mods = (shift ? InputEvent.SHIFT_DOWN_MASK : 0) | (alt ? InputEvent.ALT_DOWN_MASK : 0)
                | (ctrl ? InputEvent.CTRL_DOWN_MASK : 0) | (meta ? InputEvent.META_DOWN_MASK : 0);
        int awtButton = button == 2 ? MouseEvent.BUTTON3 : button == 1 ? MouseEvent.BUTTON2 : MouseEvent.BUTTON1;
        int buttonMask = button == 2 ? InputEvent.BUTTON3_DOWN_MASK : button == 1 ? InputEvent.BUTTON2_DOWN_MASK : InputEvent.BUTTON1_DOWN_MASK;
        long when = System.currentTimeMillis();
        JComponent c = v.comp;
        onEdt(() -> {
            Component hit = deepestAt(c, x, y);
            Component target;
            if ((type.equals("drag") || type.equals("release") || type.equals("click")) && v.grab != null) target = v.grab;
            else target = listening(hit, type.equals("wheel") ? 2 : type.equals("move") ? 1 : 0);
            if (type.equals("press")) v.grab = target;
            java.awt.Point p = SwingUtilities.convertPoint(c, x, y, target);
            MouseEvent ev = switch (type) {
                case "press" -> new MouseEvent(target, MouseEvent.MOUSE_PRESSED, when, mods | buttonMask, p.x, p.y, clicks, false, awtButton);
                case "release" -> new MouseEvent(target, MouseEvent.MOUSE_RELEASED, when, mods, p.x, p.y, clicks, false, awtButton);
                case "click" -> new MouseEvent(target, MouseEvent.MOUSE_CLICKED, when, mods, p.x, p.y, clicks, false, awtButton);
                case "drag" -> new MouseEvent(target, MouseEvent.MOUSE_DRAGGED, when, mods | buttonMask, p.x, p.y, 0, false, MouseEvent.NOBUTTON);
                case "move" -> new MouseEvent(target, MouseEvent.MOUSE_MOVED, when, mods, p.x, p.y, 0, false, MouseEvent.NOBUTTON);
                case "wheel" -> new MouseWheelEvent(target, MouseEvent.MOUSE_WHEEL, when, mods, p.x, p.y, p.x, p.y, 0, false,
                        MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, (int) Math.signum(Json.num(e, "delta", 0)), Json.num(e, "delta", 0));
                default -> null;
            };
            if (ev != null) target.dispatchEvent(ev);
            if (type.equals("click")) v.grab = null;
        });
    }

    /** The innermost visible component under the point. */
    private static Component deepestAt(Component c, int x, int y) {
        if (c instanceof Container k) {
            for (Component ch : k.getComponents()) {
                if (ch.isVisible() && ch.getBounds().contains(x, y)) return deepestAt(ch, x - ch.getX(), y - ch.getY());
            }
        }
        return c;
    }

    /** That component or the nearest ancestor that listens for the event kind (0 mouse, 1 motion, 2 wheel). */
    private static Component listening(Component c, int kind) {
        for (Component k = c; k != null; k = k.getParent()) {
            boolean has = switch (kind) {
                case 1 -> k.getMouseMotionListeners().length > 0;
                case 2 -> k.getMouseWheelListeners().length > 0;
                default -> k.getMouseListeners().length > 0;
            };
            if (has) return k;
        }
        return c;
    }

    static void onEdt(Runnable r) {
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
            return;
        }
        try {
            SwingUtilities.invokeAndWait(r);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable t = e.getCause();
            if (t instanceof RuntimeException re) throw re;
            throw new IllegalStateException(t);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
