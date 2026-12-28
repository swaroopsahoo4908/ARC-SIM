package com.arc.sim;

import com.arc.sim.web.Jobs;
import com.arc.sim.web.Users;
import com.arc.sim.web.WebServer;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * The Arc-Sim icon in the macOS menu bar (the system tray elsewhere). Shows whether the site is up, who is on it and
 * what they are running, and lets the host open or hide the window, ask Skye, start or stop hosting, change the web
 * core count, kick users, or quit. The menu is rebuilt only when what it shows has changed.
 */
final class HostingTray {

    private final TrayIcon icon;
    private final Image base;
    private final Runnable showWindow, hideWindow, ask, showHosting, quit;
    private final BooleanSupplier open;
    private final BooleanSupplier askPassword;
    private String shown = "";
    private Boolean dotShown;

    private HostingTray(Image base, BooleanSupplier open, Runnable showWindow, Runnable hideWindow, Runnable ask, Runnable showHosting, Runnable quit, BooleanSupplier askPassword) {
        this.base = base;
        this.open = open;
        this.showWindow = showWindow;
        this.hideWindow = hideWindow;
        this.ask = ask;
        this.showHosting = showHosting;
        this.quit = quit;
        this.askPassword = askPassword;
        icon = new TrayIcon(iconImage(false), "Arc-Sim");
        icon.setImageAutoSize(true);
    }

    /**
     * Adds the icon, or returns null where the desktop has no menu bar extras / tray.
     *
     * @param open whether the window is showing
     */
    static HostingTray install(Image appIcon, BooleanSupplier open, Runnable showWindow, Runnable hideWindow, Runnable ask, Runnable showHosting, Runnable quit, BooleanSupplier askPassword) {
        if (GraphicsEnvironment.isHeadless() || !SystemTray.isSupported()) return null;
        try {
            System.setProperty("apple.awt.enableTemplateImages", "true"); // see glyph()
            HostingTray t = new HostingTray(appIcon, open, showWindow, hideWindow, ask, showHosting, quit, askPassword);
            SystemTray.getSystemTray().add(t.icon);
            t.refresh();
            Hosting.addListener(() -> SwingUtilities.invokeLater(t::refresh));
            new Timer(2000, e -> t.refresh()).start();
            return t;
        } catch (Exception e) {
            System.out.println("No menu bar icon: " + e.getMessage());
            return null;
        }
    }

    /** The app icon with a green dot in the corner while hosting; on the Mac a plain rocket, with a dot beside its tail. */
    private Image iconImage(boolean hosting) {
        if (CpuLimit.os() == CpuLimit.Os.MAC) return glyph(hosting, 88);
        int s = 44;
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        if (base != null) {
            g.drawImage(base.getScaledInstance(s, s, Image.SCALE_SMOOTH), 0, 0, null);
        } else {
            g.setColor(Theme.ACCENT);
            g.fillOval(4, 4, s - 8, s - 8);
        }
        if (hosting) {
            g.setColor(Color.WHITE);
            g.fillOval(s - 18, s - 18, 18, 18);
            g.setColor(new Color(0x2e, 0xb8, 0x4b));
            g.fillOval(s - 16, s - 16, 14, 14);
        }
        g.dispose();
        return img;
    }

    /**
     * A rocket in one colour. macOS takes only its shape and draws it white or black to suit the menu bar (a "template"
     * image), so nothing in it may depend on colour: the porthole and the ring around the dot are holes.
     */
    static BufferedImage glyph(boolean hosting, int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.scale(size / 22.0, size / 22.0);
        java.awt.geom.AffineTransform flat = g.getTransform();
        g.rotate(Math.PI / 4, 11, 11);
        g.setColor(Color.BLACK);
        java.awt.geom.Path2D body = new java.awt.geom.Path2D.Double();
        body.moveTo(11, -0.6);
        body.curveTo(13.6, 1.8, 14.3, 4.6, 14.3, 7.5);
        body.lineTo(14.3, 15.2);
        body.lineTo(7.7, 15.2);
        body.lineTo(7.7, 7.5);
        body.curveTo(7.7, 4.6, 8.4, 1.8, 11, -0.6);
        body.closePath();
        g.fill(body);
        for (int side = -1; side <= 1; side += 2) {
            java.awt.geom.Path2D fin = new java.awt.geom.Path2D.Double();
            fin.moveTo(11 + side * 3.0, 10.2);
            fin.lineTo(11 + side * 6.6, 14.2);
            fin.lineTo(11 + side * 6.6, 17.6);
            fin.lineTo(11 + side * 3.0, 15.2);
            fin.closePath();
            g.fill(fin);
        }
        g.fill(new java.awt.geom.RoundRectangle2D.Double(9.2, 16.3, 3.6, 4.2, 2.6, 2.6));
        g.setComposite(AlphaComposite.DstOut);
        g.fill(new java.awt.geom.Ellipse2D.Double(9.2, 5.6, 3.6, 3.6));
        if (hosting) {
            g.setTransform(flat);
            g.fill(new java.awt.geom.Ellipse2D.Double(13.6, 13.6, 8.8, 8.8));
            g.setComposite(AlphaComposite.SrcOver);
            g.fill(new java.awt.geom.Ellipse2D.Double(15.2, 15.2, 5.6, 5.6));
        }
        g.dispose();
        return img;
    }

    void refresh() {
        boolean on = Hosting.isOn();
        if (dotShown == null || dotShown != on) {
            icon.setImage(iconImage(on));
            dotShown = on;
        }
        List<Map<String, Object>> users = Users.list();
        StringBuilder sig = new StringBuilder().append(open.getAsBoolean()).append(on).append(Hosting.isStarting()).append(Hosting.link()).append(Hosting.provider()).append(Hosting.cloudflareReady())
                .append(CpuLimit.webCores()).append(Jobs.memoryBudgetMb());
        for (Map<String, Object> u : users) sig.append('|').append(u.get("id")).append(u.get("connected"));
        int running = 0, queued = 0;
        for (Map<String, Object> j : Jobs.all()) {
            if (j.get("owner") == null) continue;
            if ("running".equals(j.get("state"))) running++;
            else if ("queued".equals(j.get("state"))) queued++;
        }
        sig.append('#').append(running).append('/').append(queued);
        if (sig.toString().equals(shown)) return;
        shown = sig.toString();

        String summary = Hosting.isStarting() ? "Starting " + Hosting.providerName(Hosting.provider()) + "..."
                : on ? "Hosting via " + Hosting.providerName(Hosting.active()) + ": " + Users.connectedCount() + " connected"
                : "Not hosting";
        icon.setToolTip("Arc-Sim. " + summary);

        PopupMenu m = new PopupMenu();
        m.add(open.getAsBoolean() ? item("Hide Arc-Sim", hideWindow) : item("Open Arc-Sim", showWindow));
        m.add(item("Ask Skye...", ask));
        m.addSeparator();
        m.add(disabled(summary));
        if (on) m.add(disabled(Hosting.link()));
        if (on && Hosting.secondLink() != null) m.add(disabled(Hosting.secondLink()));
        m.addSeparator();
        if (on) {
            m.add(item("Copy Link", () -> Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new java.awt.datatransfer.StringSelection(Hosting.link()), null)));
            m.add(item("Open Link", () -> WebServer.openBrowser(Hosting.link())));
            m.add(item("Stop Hosting", Hosting::stop));
        } else {
            MenuItem start = item("Start Hosting", () -> {
                showWindow.run();
                HostingPanel.startHosting(null, askPassword);
            });
            start.setEnabled(!Hosting.isStarting());
            m.add(start);
        }
        if (!on && !Hosting.isStarting()) {
            Menu via = new Menu("Host Through");
            for (Hosting.Provider p : Hosting.Provider.values()) {
                CheckboxMenuItem c = new CheckboxMenuItem(Hosting.providerName(p)
                        + (p != Hosting.Provider.NGROK && !Hosting.cloudflareReady() ? " (not set up)" : ""), p == Hosting.provider());
                c.addItemListener(e -> SwingUtilities.invokeLater(() -> Hosting.setProvider(p)));
                via.add(c);
            }
            m.add(via);
        }
        m.addSeparator();

        Menu cores = new Menu("Web CPU Cores (" + CpuLimit.webCores() + " of " + CpuLimit.TOTAL + ")");
        for (int n = 1; n <= CpuLimit.TOTAL; n++) {
            final int k = n;
            CheckboxMenuItem c = new CheckboxMenuItem(n + (n == 1 ? " core" : " cores"), n == CpuLimit.webCores());
            c.addItemListener(e -> SwingUtilities.invokeLater(() -> Jobs.setAtOnce(k)));
            cores.add(c);
        }
        m.add(cores);

        Menu who = new Menu("Users (" + users.size() + ")");
        if (users.isEmpty()) who.add(disabled("Nobody signed in"));
        for (Map<String, Object> u : users) {
            String id = String.valueOf(u.get("id"));
            Menu one = new Menu(id + (Boolean.TRUE.equals(u.get("connected")) ? "" : " (away)"));
            one.add(item("Kick " + id, () -> Users.kick(id)));
            one.add(item("Block " + id, () -> Users.block(id)));
            who.add(one);
        }
        m.add(who);
        m.add(disabled("Web jobs: " + running + " running, " + queued + " queued"));
        m.addSeparator();
        m.add(item("Hosting Tab...", showHosting));
        m.addSeparator();
        m.add(item("Quit Arc-Sim", quit));
        icon.setPopupMenu(m);
    }

    private static MenuItem disabled(String text) {
        MenuItem i = new MenuItem(text);
        i.setEnabled(false);
        return i;
    }

    private static MenuItem item(String text, Runnable r) {
        MenuItem i = new MenuItem(text);
        i.addActionListener(e -> SwingUtilities.invokeLater(r));
        return i;
    }
}
