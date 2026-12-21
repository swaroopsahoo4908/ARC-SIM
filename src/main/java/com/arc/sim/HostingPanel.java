package com.arc.sim;

import com.arc.sim.web.Jobs;
import com.arc.sim.web.Users;
import com.arc.sim.web.WebServer;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * The Hosting tab: the public address (ngrok or a Cloudflare tunnel), how much of this Mac the web version may use, who is signed in, and
 * every web job, which the host can reorder, cancel, or end by kicking its user.
 */
public final class HostingPanel extends JPanel {

    private final BooleanSupplier askPassword;
    private final JLabel status = new JLabel(" ");
    private final JTextField linkField = new JTextField(36);
    private final JButton startStop = new JButton("Start Hosting");
    private final JButton copy = new JButton("Copy Link");
    private final JButton open = new JButton("Open");
    private final JRadioButton viaNgrok = new JRadioButton("ngrok");
    private final JRadioButton viaCloudflare = new JRadioButton("Cloudflare");
    private final JRadioButton viaBoth = new JRadioButton("Both");
    private final JTextField link2Field = new JTextField(36);
    private final JTextField cfHost = new JTextField(Hosting.cfHostname(), 18);
    private final JTextField cfTunnel = new JTextField(Hosting.cfTunnel(), 8);
    private final JButton cfSetUp = new JButton("Set Up Cloudflare...");
    private final JLabel cfStatus = new JLabel(" ");
    private final JPanel cfBox = new JPanel();
    private final JSpinner cores = new JSpinner(new SpinnerNumberModel(CpuLimit.webCores(), 1, CpuLimit.TOTAL, 1));
    private final JSpinner memory;
    private final JLabel memoryNote = new JLabel();
    private final JCheckBox autoStart = new JCheckBox("Start hosting when Arc-Sim opens");
    private final JCheckBox keepInMenuBar = new JCheckBox("Keep running in the menu bar when the window closes");
    private final JCheckBox menuBarOnly = new JCheckBox("Hide the Dock icon (menu bar only, from the next launch)");
    private final JCheckBox keepAwake = new JCheckBox("Keep the Mac awake while hosting");
    private final JCheckBox converge = new JCheckBox("Web runs stop when converged");
    private final JCheckBox atLogin = new JCheckBox("Open Arc-Sim in the background at login");
    private final JCheckBox keepRunning = new JCheckBox("Keep Arc-Sim running (reopen it within a minute if it closes)");
    private final UsersModel users = new UsersModel();
    private final JobsModel jobs = new JobsModel();
    private final JTable usersTable = new JTable(users);
    private final JTable jobsTable = new JTable(jobs);
    private final JLabel usersTitle = new JLabel();
    private final JLabel jobsTitle = new JLabel();
    private boolean updating;

    public HostingPanel(BooleanSupplier askPassword) {
        super(new BorderLayout(0, 8));
        this.askPassword = askPassword;
        setBorder(new EmptyBorder(8, 8, 8, 8));

        double maxGb = Math.max(1, Runtime.getRuntime().maxMemory() / 1024.0 / 1024 / 1024);
        memory = new JSpinner(new SpinnerNumberModel(Math.round(Jobs.memoryBudgetMb() / 1024.0 * 2) / 2.0, 0.5, 64.0, 0.5));

        JPanel top = new JPanel(new GridLayout(1, 4, 8, 0));
        top.add(addressBox());
        top.add(limitsBox(maxGb));
        top.add(backgroundBox());
        top.add(alertsBox());
        add(top, BorderLayout.NORTH);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, usersBox(), jobsBox());
        split.setResizeWeight(0.4);
        split.setBorder(null);
        add(split, BorderLayout.CENTER);

        Hosting.addListener(() -> SwingUtilities.invokeLater(this::refresh));
        new Timer(1000, e -> {
            if (isShowing()) refresh();
        }).start();
        refresh();
    }

    // ---- Public address ----

    private JComponent addressBox() {
        JPanel p = titled("Public Address");
        linkField.setEditable(false);
        startStop.addActionListener(e -> toggleHosting());
        copy.addActionListener(e -> {
            String l = Hosting.link();
            if (l != null) Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(l), null);
        });
        open.addActionListener(e -> {
            String l = Hosting.link();
            if (l != null) WebServer.openBrowser(l);
        });
        JButton password = new JButton("Set Access Password...");
        password.addActionListener(e -> askPassword.getAsBoolean());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        buttons.add(startStop);
        buttons.add(copy);
        buttons.add(open);
        JPanel buttons2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        buttons2.add(password);

        ButtonGroup via = new ButtonGroup();
        via.add(viaNgrok);
        via.add(viaCloudflare);
        via.add(viaBoth);
        (switch (Hosting.provider()) {
            case CLOUDFLARE -> viaCloudflare;
            case BOTH -> viaBoth;
            default -> viaNgrok;
        }).setSelected(true);
        viaNgrok.addActionListener(e -> Hosting.setProvider(Hosting.Provider.NGROK));
        viaCloudflare.addActionListener(e -> Hosting.setProvider(Hosting.Provider.CLOUDFLARE));
        viaBoth.addActionListener(e -> Hosting.setProvider(Hosting.Provider.BOTH));
        link2Field.setEditable(false);
        JPanel viaRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        viaRow.add(new JLabel("Through:"));
        viaRow.add(viaNgrok);
        viaRow.add(viaCloudflare);
        viaRow.add(viaBoth);
        viaNgrok.setToolTipText("Free plan: 1 GB of data a month, warning page on first visit, *.ngrok-free.dev address");
        viaCloudflare.setToolTipText("Free: no data cap, no warning page; needs a domain on Cloudflare (a free one works)");
        viaBoth.setToolTipText("The Cloudflare address and an ngrok one at the same time; if one goes down the other still works");
        JLabel viaNote = note("<html>ngrok: 1 GB a month free. Cloudflare: no data cap, needs a domain on Cloudflare "
                + "(a free one works).</html>");

        cfBox.setLayout(new BoxLayout(cfBox, BoxLayout.Y_AXIS));
        JPanel cfRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        cfRow.add(new JLabel("Hostname:"));
        cfRow.add(cfHost);
        cfRow.add(new JLabel("Tunnel:"));
        cfRow.add(cfTunnel);
        cfHost.setToolTipText("Your domain on Cloudflare, e.g. arcsim.dpdns.org (free from DigitalPlat FreeDomain)");
        cfTunnel.setToolTipText("Name of the Cloudflare tunnel to create or reuse");
        java.awt.event.FocusAdapter saveCf = new java.awt.event.FocusAdapter() {
            @Override
            public void focusLost(java.awt.event.FocusEvent e) {
                Hosting.setCloudflare(cfTunnel.getText(), cfHost.getText());
            }
        };
        cfHost.addFocusListener(saveCf);
        cfTunnel.addFocusListener(saveCf);
        cfSetUp.setToolTipText("Installs cloudflared if needed, signs in to Cloudflare in your browser, creates the tunnel "
                + "and points the hostname at it. Safe to run again.");
        cfSetUp.addActionListener(e -> setUpCloudflare());
        JPanel cfRow2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        cfRow2.add(cfSetUp);
        cfRow2.add(cfStatus);
        cfBox.add(cfRow);
        cfBox.add(cfRow2);

        p.add(viaRow);
        p.add(row(viaNote));
        p.add(cfBox);
        p.add(row(status));
        p.add(row(linkField));
        p.add(row(link2Field));
        p.add(buttons);
        p.add(buttons2);
        p.add(row(note("<html>Visitors pick a user ID on the sign-in page and enter your password. Each ID gets its own "
                + "folder (OpenRocket/Web Users/&lt;ID&gt;), rockets, jobs and log. You can manage all of this from another "
                + "computer at &lt;address&gt;/admin with the admin password (File &gt; Set Admin Password...).</html>")));
        return p;
    }

    private void setUpCloudflare() {
        if (com.arc.sim.web.CloudflareSetup.cleanHost(cfHost.getText()) == null) {
            JOptionPane.showMessageDialog(this, "<html>Enter the hostname first, e.g. <tt>arcsim.dpdns.org</tt>.<br><br>"
                    + "No domain yet? A free one works:<br>1. Register one at domain.digitalplat.org (e.g. arcsim.dpdns.org).<br>"
                    + "2. At dash.cloudflare.com add it as a site (Free plan) and note the two nameservers Cloudflare gives you.<br>"
                    + "3. Put those nameservers on the domain in the DigitalPlat dashboard and wait until Cloudflare says it's active.<br>"
                    + "4. Come back, enter the hostname here and press Set Up Cloudflare.</html>", "Cloudflare", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (Hosting.isOn()) {
            JOptionPane.showMessageDialog(this, "Stop hosting first.", "Cloudflare", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (Hosting.provider() == Hosting.Provider.NGROK) {
            Hosting.setProvider(Hosting.Provider.CLOUDFLARE);
            viaCloudflare.setSelected(true);
        }
        String host = cfHost.getText(), tunnel = cfTunnel.getText();
        new Thread(() -> {
            try {
                Hosting.setUpCloudflare(tunnel, host, line -> System.out.println(line));
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, "Cloudflare is set up. Press Start Hosting "
                        + "to put Arc-Sim on https://" + Hosting.cfHostname() + "/", "Cloudflare", JOptionPane.INFORMATION_MESSAGE));
            } catch (Exception ex) {
                System.out.println("Cloudflare setup stopped: " + ex.getMessage());
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, ex.getMessage(), "Cloudflare",
                        JOptionPane.ERROR_MESSAGE));
            }
        }, "cloudflare-setup").start();
    }

    private void toggleHosting() {
        if (Hosting.isOn()) {
            int ok = JOptionPane.showConfirmDialog(this, "Stop hosting? Everyone signed in is signed out and their jobs stop.",
                    "Hosting", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (ok == JOptionPane.OK_OPTION) Hosting.stop();
            return;
        }
        startHosting(this, askPassword);
    }

    /** Shared by the tab and the menu bar icon: checks the provider and the password, then starts in the background. */
    static void startHosting(Component parent, BooleanSupplier askPassword) {
        if (Hosting.provider() != Hosting.Provider.NGROK && !Hosting.cloudflareReady()) {
            JOptionPane.showMessageDialog(parent, "Cloudflare isn't set up on this Mac yet. On the Hosting tab, enter your "
                    + "hostname and press Set Up Cloudflare.", "Hosting", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (Hosting.provider() != Hosting.Provider.CLOUDFLARE && !Hosting.ngrokInstalled()) {
            JOptionPane.showMessageDialog(parent, "<html>Hosting goes through ngrok (free account, address like "
                    + "abc123.ngrok-free.dev).<br><br>1. Sign up at ngrok.com and copy your authtoken from the dashboard.<br>"
                    + "2. In Terminal: <tt>brew install ngrok</tt><br>3. Then: <tt>ngrok config add-authtoken &lt;your token&gt;</tt><br>"
                    + "4. Come back and press Start Hosting.</html>", "Hosting", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (!WebServer.hasPassword()) {
            JOptionPane.showMessageDialog(parent, "Pick the password visitors will sign in with.", "Hosting",
                    JOptionPane.INFORMATION_MESSAGE);
            if (!askPassword.getAsBoolean() || !WebServer.hasPassword()) return;
        }
        new Thread(() -> {
            try {
                Hosting.start();
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(parent, ex.getMessage(), "Hosting",
                        JOptionPane.ERROR_MESSAGE));
            }
        }, "start-hosting").start();
    }

    // ---- Limits ----

    private JComponent limitsBox(double maxGb) {
        JPanel p = titled("Web Limits");
        cores.addChangeListener(e -> {
            if (!updating) Jobs.setAtOnce((Integer) cores.getValue());
        });
        memory.addChangeListener(e -> {
            if (!updating) {
                Jobs.setMemoryBudgetMb((int) Math.round(((Number) memory.getValue()).doubleValue() * 1024));
                updateMemoryNote();
            }
        });
        JPanel r1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        r1.add(new JLabel("CPU cores for the web:"));
        r1.add(cores);
        r1.add(new JLabel("of " + CpuLimit.TOTAL));
        JPanel r2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        r2.add(new JLabel("Memory for the web (GB):"));
        r2.add(memory);
        p.add(r1);
        p.add(r2);
        p.add(row(memoryNote));
        p.add(row(note("<html>Web jobs together use at most this many threads, so this many cores at full load; your own "
                + "work in the window is not limited. macOS has no way to pin an app to particular cores. Jobs wait in "
                + "the queue (highest priority first) until cores and memory free up; each user may have 3 going.</html>")));
        converge.setSelected(Resolution.webSetting());
        converge.addActionListener(e -> Resolution.setWebSetting(converge.isSelected()));
        p.add(row(converge));
        p.add(row(note("<html>Finite volume runs from the web stop once Cd is projected within 0.5% of its final value "
                + "(continuity residual below 1e-4) instead of running to the full criterion. Runs in this window always "
                + "go to the full criterion.</html>")));
        updateMemoryNote();
        return p;
    }

    private final JTextField ntfyTopic = new JTextField(16);
    private final JCheckBox twoFactor = new JCheckBox("Two-factor /admin (code to my phone)");
    private final JTextField hcUrl = new JTextField(16);
    private final JLabel alertStatus = new JLabel(" ");

    /** ntfy pushes to the phone (sign-in codes, link down/up) and the healthchecks.io check that notices a dead Mac. */
    private JComponent alertsBox() {
        JPanel p = titled("Phone Alerts");
        ntfyTopic.setEditable(false);
        JButton newTopic = new JButton("New Topic");
        newTopic.addActionListener(e -> {
            if (com.arc.sim.web.Alerts.topic() != null && JOptionPane.showConfirmDialog(this,
                    "Make a new topic? The phone has to subscribe to the new one, and the old one stops getting alerts.", "New Topic",
                    JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            com.arc.sim.web.Alerts.newTopic();
            refreshAlerts();
        });
        JButton test = new JButton("Send Test");
        test.addActionListener(e -> new Thread(() -> {
            String err = com.arc.sim.web.Alerts.sendNow("Arc-Sim test", "Alerts from Arc-Sim reach this phone.", 3, "bell");
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, err == null ? "Sent. It should be on your phone now." : err,
                    "Send Test", err == null ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.WARNING_MESSAGE));
        }, "ntfy-test").start());
        twoFactor.setToolTipText("After the admin password, /admin asks for a 6-digit code pushed to the ntfy topic. The Mac itself never asks.");
        twoFactor.addActionListener(e -> {
            try {
                com.arc.sim.web.Alerts.setTwoFactor(twoFactor.isSelected());
            } catch (IllegalStateException ex) {
                twoFactor.setSelected(false);
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Two-factor", JOptionPane.WARNING_MESSAGE);
            }
        });
        JButton save = new JButton("Save");
        save.addActionListener(e -> {
            try {
                com.arc.sim.web.Alerts.setHealthcheckUrl(hcUrl.getText());
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "healthchecks.io", JOptionPane.WARNING_MESSAGE);
            }
        });
        JPanel r1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        r1.add(new JLabel("ntfy topic:"));
        r1.add(ntfyTopic);
        JPanel r2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        r2.add(newTopic);
        r2.add(test);
        JPanel r3 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        r3.add(new JLabel("healthchecks.io ping URL:"));
        r3.add(hcUrl);
        r3.add(save);
        p.add(r1);
        p.add(r2);
        p.add(row(note("<html>Install the ntfy app on your phone and subscribe to this topic (server ntfy.sh). Anyone who knows "
                + "the name can read it, so keep it to yourself.</html>")));
        p.add(row(twoFactor));
        p.add(r3);
        p.add(row(note("<html>Arc-Sim checks the public link each minute and pings this URL while it answers. On healthchecks.io make "
                + "a check (period 1 min, grace 5 min) with the ntfy integration on this topic, so a Mac that is off or asleep still "
                + "reaches your phone.</html>")));
        p.add(row(alertStatus));
        return p;
    }

    private void refreshAlerts() {
        String t = com.arc.sim.web.Alerts.topic();
        ntfyTopic.setText(t == null ? "(none yet: press New Topic)" : t);
        twoFactor.setEnabled(t != null);
        twoFactor.setSelected(com.arc.sim.web.Alerts.twoFactor());
        if (!hcUrl.isFocusOwner()) {
            String u = com.arc.sim.web.Alerts.healthcheckUrl();
            hcUrl.setText(u == null ? "" : u);
        }
        alertStatus.setText(com.arc.sim.web.Alerts.status());
    }

    private void updateMemoryNote() {
        double heapGb = Runtime.getRuntime().maxMemory() / 1024.0 / 1024 / 1024;
        double want = ((Number) memory.getValue()).doubleValue();
        memoryNote.setText(String.format("<html><small>Java can use %.1f GB in all right now%s</small></html>", heapGb,
                heapGb < want + 2 ? "; ArcSim.app raises this to the web amount + 3 GB on its next launch." : "."));
    }

    // ---- Background ----

    private JComponent backgroundBox() {
        JPanel p = titled("Running in the Background");
        bind(autoStart, Hosting.AUTO_START, false);
        bind(keepInMenuBar, Hosting.KEEP_IN_MENU_BAR, true);
        bind(menuBarOnly, Hosting.MENU_BAR_ONLY, false);
        bind(keepAwake, Hosting.KEEP_AWAKE, true);
        atLogin.setSelected(Hosting.opensAtLogin());
        atLogin.setEnabled(CpuLimit.os() == CpuLimit.Os.MAC);
        atLogin.addActionListener(e -> {
            try {
                Hosting.setOpenAtLogin(atLogin.isSelected());
            } catch (Exception ex) {
                atLogin.setSelected(Hosting.opensAtLogin());
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Open at login", JOptionPane.ERROR_MESSAGE);
            }
        });
        keepRunning.setSelected(Hosting.keepsRunning());
        keepRunning.setEnabled(CpuLimit.os() == CpuLimit.Os.MAC);
        keepRunning.setToolTipText("Reopens Arc-Sim in the background after a crash, a force quit or a restart of the Mac. Quitting it yourself leaves it closed.");
        keepRunning.addActionListener(e -> {
            try {
                Hosting.setKeepRunning(keepRunning.isSelected());
            } catch (Exception ex) {
                keepRunning.setSelected(Hosting.keepsRunning());
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Keep Arc-Sim running", JOptionPane.ERROR_MESSAGE);
            }
        });
        for (JCheckBox b : new JCheckBox[]{autoStart, keepInMenuBar, menuBarOnly, keepAwake, atLogin, keepRunning}) p.add(row(b));
        p.add(row(note("<html>With the window closed, Arc-Sim stays in the menu bar and keeps hosting. Quit from the "
                + "menu bar icon. Keeping awake stops idle sleep only; closing the lid on battery still sleeps the Mac.</html>")));
        return p;
    }

    private static void bind(JCheckBox b, String key, boolean def) {
        b.setSelected(Hosting.bool(key, def));
        b.addActionListener(e -> Hosting.set(key, b.isSelected()));
    }

    // ---- Users ----

    private JComponent usersBox() {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.add(usersTitle, BorderLayout.NORTH);
        usersTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        usersTable.setRowHeight(22);
        widths(usersTable, 140, 90, 200, 130, 90, 90, 90, 70, 160);
        p.add(new JScrollPane(usersTable), BorderLayout.CENTER);
        JButton kick = new JButton("Kick");
        kick.setToolTipText("Signs the user out and stops their jobs. They can sign back in with the password.");
        kick.addActionListener(e -> {
            for (String id : selectedUsers()) Users.kick(id);
        });
        JButton block = new JButton("Block");
        block.setToolTipText("Kicks the user and refuses that ID and its network address until you unblock or restart Arc-Sim.");
        block.addActionListener(e -> {
            List<String> ids = selectedUsers();
            if (ids.isEmpty()) return;
            int ok = JOptionPane.showConfirmDialog(this, "Block " + String.join(", ", ids) + "?", "Block",
                    JOptionPane.OK_CANCEL_OPTION);
            if (ok == JOptionPane.OK_OPTION) for (String id : ids) Users.block(id);
        });
        JButton unblock = new JButton("Unblock All");
        unblock.addActionListener(e -> Users.unblockAll());
        JPanel b = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        b.add(kick);
        b.add(block);
        b.add(unblock);
        p.add(b, BorderLayout.SOUTH);
        return p;
    }

    private List<String> selectedUsers() {
        List<String> out = new ArrayList<>();
        for (int r : usersTable.getSelectedRows()) out.add(String.valueOf(users.rows.get(usersTable.convertRowIndexToModel(r)).get("id")));
        return out;
    }

    // ---- Jobs ----

    private JComponent jobsBox() {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.add(jobsTitle, BorderLayout.NORTH);
        jobsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        jobsTable.setRowHeight(22);
        widths(jobsTable, 40, 110, 260, 70, 80, 150, 70, 100, 170);
        p.add(new JScrollPane(jobsTable), BorderLayout.CENTER);
        JButton up = new JButton("Raise Priority");
        up.addActionListener(e -> bump(1));
        JButton down = new JButton("Lower Priority");
        down.addActionListener(e -> bump(-1));
        JButton top = new JButton("Run Next");
        top.setToolTipText("Puts the job ahead of everything else in the queue.");
        top.addActionListener(e -> {
            Integer id = selectedJob();
            if (id != null) Jobs.moveToTop(id);
        });
        JButton cancel = new JButton("Cancel Job");
        cancel.addActionListener(e -> {
            Integer id = selectedJob();
            if (id != null) Jobs.cancel(id);
        });
        JButton kickOwner = new JButton("Kick Its User");
        kickOwner.addActionListener(e -> {
            int r = jobsTable.getSelectedRow();
            if (r < 0) return;
            Object owner = jobs.rows.get(jobsTable.convertRowIndexToModel(r)).get("owner");
            if (owner != null) Users.kick(owner.toString());
        });
        JPanel b = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        b.add(up);
        b.add(down);
        b.add(top);
        b.add(cancel);
        b.add(kickOwner);
        p.add(b, BorderLayout.SOUTH);
        return p;
    }

    private Integer selectedJob() {
        int r = jobsTable.getSelectedRow();
        return r < 0 ? null : ((Number) jobs.rows.get(jobsTable.convertRowIndexToModel(r)).get("id")).intValue();
    }

    private void bump(int d) {
        int r = jobsTable.getSelectedRow();
        if (r < 0) return;
        Map<String, Object> j = jobs.rows.get(jobsTable.convertRowIndexToModel(r));
        Jobs.setPriority(((Number) j.get("id")).intValue(), ((Number) j.get("priority")).intValue() + d);
    }

    // ---- Refresh ----

    void refresh() {
        updating = true;
        try {
            refreshAlerts();
            boolean on = Hosting.isOn();
            String err = Hosting.lastError();
            boolean cf = Hosting.provider() != Hosting.Provider.NGROK;
            cfBox.setVisible(cf);
            viaNgrok.setEnabled(!on && !Hosting.isStarting());
            viaCloudflare.setEnabled(!on && !Hosting.isStarting());
            viaBoth.setEnabled(!on && !Hosting.isStarting());
            cfSetUp.setEnabled(!on && !Hosting.isSettingUp());
            cfStatus.setText(Hosting.isSettingUp() ? "Setting up... (see the Log)"
                    : Hosting.cloudflareReady() ? "Ready" : "Not set up yet");
            String via = Hosting.providerName(Hosting.provider());
            status.setText(Hosting.isStarting() ? "Starting " + via + "..."
                    : on ? "<html>Hosting. " + Users.connectedCount() + " connected." + (err == null ? "" : " <font color='#b01c2e'>" + err + "</font>") + "</html>"
                    : err != null ? "<html>Not hosting. <font color='#b01c2e'>" + err + "</font></html>"
                    : Hosting.providerReady() ? "Not hosting."
                    : cf && !Hosting.cloudflareReady() ? "Not hosting. Cloudflare isn't set up yet." : "Not hosting. ngrok is not installed yet.");
            linkField.setText(on ? Hosting.link() : "");
            String l2 = Hosting.secondLink();
            link2Field.setText(l2 == null ? "" : l2);
            link2Field.setVisible(l2 != null);
            startStop.setText(on ? "Stop Hosting" : "Start Hosting");
            startStop.setEnabled(!Hosting.isStarting());
            copy.setEnabled(on);
            open.setEnabled(on);
            if (!cores.getValue().equals(CpuLimit.webCores())) cores.setValue(CpuLimit.webCores());

            List<Map<String, Object>> u = Users.list();
            List<String> sel = selectedUsers();
            users.set(u);
            for (int i = 0; i < u.size(); i++) {
                if (sel.contains(String.valueOf(u.get(i).get("id")))) usersTable.addRowSelectionInterval(i, i);
            }
            List<String> blocked = Users.blockedIds();
            usersTitle.setText("Users: " + u.size() + " signed in, " + Users.connectedCount() + " connected"
                    + (blocked.isEmpty() ? "" : ", blocked: " + String.join(", ", blocked)));

            Integer job = selectedJob();
            List<Map<String, Object>> all = new ArrayList<>();
            for (Map<String, Object> j : Jobs.all()) if (j.get("owner") != null) all.add(j);
            all.sort((a, b) -> {
                int sa = rank(a), sb = rank(b);
                if (sa != sb) return Integer.compare(sa, sb);
                int pa = ((Number) a.get("priority")).intValue(), pb = ((Number) b.get("priority")).intValue();
                if (pa != pb) return Integer.compare(pb, pa);
                return Integer.compare(((Number) a.get("id")).intValue(), ((Number) b.get("id")).intValue());
            });
            jobs.set(all);
            for (int i = 0; i < all.size(); i++) {
                if (job != null && ((Number) all.get(i).get("id")).intValue() == job) jobsTable.setRowSelectionInterval(i, i);
            }
            jobsTitle.setText(String.format("Web jobs: %d MB of the %d MB memory budget in use, %d %s", Jobs.memoryInUseMb(),
                    Jobs.memoryBudgetMb(), CpuLimit.webCores(), CpuLimit.webCores() == 1 ? "core" : "cores"));
        } finally {
            updating = false;
        }
    }

    private static int rank(Map<String, Object> j) {
        return switch (String.valueOf(j.get("state"))) {
            case "running" -> 0;
            case "queued" -> 1;
            default -> 2;
        };
    }

    // ---- Helpers ----

    private static void widths(JTable t, int... w) {
        for (int i = 0; i < w.length && i < t.getColumnCount(); i++) t.getColumnModel().getColumn(i).setPreferredWidth(w[i]);
    }

    private static JPanel titled(String title) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(BorderFactory.createTitledBorder(title));
        return p;
    }

    private static JComponent row(JComponent c) {
        JPanel r = new JPanel(new BorderLayout());
        r.setBorder(new EmptyBorder(2, 4, 2, 4));
        r.add(c, BorderLayout.CENTER);
        r.setMaximumSize(new Dimension(Integer.MAX_VALUE, r.getPreferredSize().height + 40));
        return r;
    }

    private static JLabel note(String html) {
        JLabel l = new JLabel(html.replace("<html>", "<html><small>").replace("</html>", "</small></html>"));
        l.setForeground(Color.DARK_GRAY);
        return l;
    }

    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss");

    private static String time(Object ms) {
        return ms instanceof Number n ? TIME.format(new Date(n.longValue())) : "";
    }

    private static String ago(Object ms) {
        if (!(ms instanceof Number n)) return "";
        long s = (System.currentTimeMillis() - n.longValue()) / 1000;
        return s < 5 ? "now" : s < 120 ? s + " s ago" : s / 60 + " min ago";
    }

    private static final class UsersModel extends AbstractTableModel {
        final List<Map<String, Object>> rows = new ArrayList<>();
        final String[] cols = {"User ID", "Status", "Looking at", "Address", "Via", "Signed in", "Last seen", "Browsers", "Jobs"};

        void set(List<Map<String, Object>> r) {
            rows.clear();
            rows.addAll(r);
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }

        @Override
        public Object getValueAt(int r, int c) {
            Map<String, Object> u = rows.get(r);
            return switch (c) {
                case 0 -> u.get("id") + (Boolean.TRUE.equals(u.get("admin")) ? " (you, /admin)" : "");
                case 1 -> Boolean.TRUE.equals(u.get("connected")) ? "Connected" : "Away";
                case 2 -> u.get("tab");
                case 3 -> u.get("address");
                case 4 -> u.get("via");
                case 5 -> time(u.get("signedIn"));
                case 6 -> ago(u.get("lastSeen"));
                case 7 -> u.get("sessions");
                default -> jobsOf(String.valueOf(u.get("id")));
            };
        }

        private static String jobsOf(String id) {
            int run = 0, q = 0;
            for (Map<String, Object> j : Jobs.all()) {
                if (!id.equalsIgnoreCase(String.valueOf(j.get("owner")))) continue;
                if ("running".equals(j.get("state"))) run++;
                else if ("queued".equals(j.get("state"))) q++;
            }
            if (run + q == 0) return "";
            return run == 0 ? q + " queued" : run + " running" + (q > 0 ? ", " + q + " queued" : "");
        }
    }

    private static final class JobsModel extends AbstractTableModel {
        final List<Map<String, Object>> rows = new ArrayList<>();
        final String[] cols = {"#", "User", "Job", "Priority", "State", "Progress", "Threads", "Memory (MB)", "Time"};

        void set(List<Map<String, Object>> r) {
            rows.clear();
            rows.addAll(r);
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }

        @Override
        public Object getValueAt(int r, int c) {
            Map<String, Object> j = rows.get(r);
            return switch (c) {
                case 0 -> j.get("id");
                case 1 -> j.get("owner");
                case 2 -> j.get("name");
                case 3 -> j.get("priority");
                case 4 -> Boolean.TRUE.equals(j.get("stopping")) ? "stopping" : j.get("state");
                case 5 -> {
                    long done = ((Number) j.get("processed")).longValue(), total = ((Number) j.get("total")).longValue();
                    yield total > 0 ? String.format("%d / %d (%.0f%%)", done, total, 100.0 * done / total) : "";
                }
                case 6 -> "running".equals(j.get("state")) ? j.get("threads") : "";
                case 7 -> j.get("memMb");
                default -> "queued".equals(j.get("state"))
                        ? "waiting " + EtaTracker.formatDuration(((Number) j.get("waiting")).doubleValue())
                        : j.get("elapsed") == null ? "" : j.get("elapsed") + (j.get("eta") != null ? ", " + j.get("eta") + " left" : "");
            };
        }
    }
}
