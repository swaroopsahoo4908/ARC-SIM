package com.arc.sim.cfd;

import com.arc.sim.AppConfig;
import com.arc.sim.EnvironmentPoint;
import com.arc.sim.LaunchSite;
import com.arc.sim.Theme;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * "Live Launch" sub-tab of the CFD tab: an OpenRocket flight of the loaded design played back with a CFD solution at
 * every frame (each second and each flight event): the rocket body up to parachute deployment, the canopy under it.
 * Frames appear as they are solved, and the timeline plays the flight back at a chosen speed.
 */
public final class LaunchPanel extends JPanel {

    private final CfdPanel.Host host;

    private final JTextField orkField = new JTextField(12);
    private final JSpinner wind = spinner(3, 0, 20, 0.5);
    private final JSpinner gust = spinner(0.5, 0, 10, 0.1);
    private final JSpinner temperature = spinner(15, -20, 45, 1);
    private final JSpinner pressure = spinner(1013, 800, 1100, 1);
    private final JSpinner rodAngle = spinner(0, 0, 20, 1);
    private final JComboBox<String> site = new JComboBox<>(new String[]{"MDRA (Maryland)", "Lancaster (Pennsylvania)"});
    private final JSpinner interval = spinner(0.25, 0.1, 5, 0.05);
    private final JSpinner speedStep = spinner(8, 0, 50, 1);
    private final JComboBox<CfdStudy.Density> density = new JComboBox<>(CfdStudy.Density.values());
    private final JSpinner inflated = spinner(0.70, 0.5, 1.0, 0.01);
    private final JSpinner dome = spinner(0.6, 0.3, 1.0, 0.05);
    private final JComboBox<String> canopyModel = new JComboBox<>(new String[]{"Hollow shell, open mouth", "Closed body (older model)"});
    private final JSpinner vent = spinner(0.0, 0.0, 0.4, 0.01);
    private final JSpinner fill = spinner(8, 0, 20, 0.5);
    private final JComboBox<String> finModel = new JComboBox<>(new String[]{"Fin-section CFD", "Fast model"});
    private final JCheckBox rough = new JCheckBox("Wall roughness from the .ork finish", true);
    private final JCheckBox anchor = new JCheckBox("Anchor base pressure to wind-tunnel data", true);
    private final javax.swing.JEditorPane results = new javax.swing.JEditorPane("text/html", "");
    private final JComboBox<String> speed = new JComboBox<>(new String[]{"0.25 ×", "0.5 ×", "1 × (real time)", "2 ×", "5 ×"});
    private final JCheckBox follow = new JCheckBox("Follow the solver while it runs", true);

    private final TrajectoryView trajectory = new TrajectoryView();
    private final FieldView field = new FieldView();
    private final FlightView flight = new FlightView();
    private final TimelineBar timeline = new TimelineBar();
    private final JLabel fieldCaption = new JLabel(" ");
    private final JLabel readout = new JLabel(" ");
    private final JComboBox<FlowField.Quantity> quantity = new JComboBox<>(FlowField.Quantity.values());
    private final JButton play = new JButton("Play");
    private final PlotPanel cdPlot = new PlotPanel().title("Drag coefficient through the flight").labels("Time (s)", "Cd")
            .emptyText("Simulate a launch.");
    private final PlotPanel dragPlot = new PlotPanel().title("Drag force").labels("Time (s)", "Drag (N)")
            .emptyText("Simulate a launch.");
    private final PlotPanel flightPlot = new PlotPanel().title("Altitude and airspeed").labels("Time (s)", "m  /  m/s")
            .emptyText("Simulate a launch.");

    private LaunchTrajectory tr;
    private LaunchStudy study;
    private final List<LaunchStudy.Frame> done = new ArrayList<>();
    private LaunchStudy.Frame shown;
    private double now;
    private final Timer player;
    private long lastTick;

    public LaunchPanel(CfdPanel.Host host) {
        super(new BorderLayout());
        this.host = host;
        setBorder(new EmptyBorder(8, 8, 8, 8));
        bindText("cfd.orkFile", orkField);
        bind("launch.wind", wind);
        bind("launch.gust", gust);
        bind("launch.temperature", temperature);
        bind("launch.pressure", pressure);
        bind("launch.rod", rodAngle);
        // New keys: a value saved under the old ones (a frame a second) would hide the denser default.
        bind("launch.frameInterval", interval);
        bind("launch.speedStep", speedStep);
        density.setSelectedItem(CfdStudy.Density.COARSE);
        speed.setSelectedIndex(2);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, controls(), views());
        split.setDividerLocation(330);
        add(split, BorderLayout.CENTER);
        player = new Timer(33, e -> tick());
        play.addActionListener(e -> togglePlay());
        timeline.seek = t -> {
            stop();
            setTime(t);
        };
        quantity.addActionListener(e -> field.setQuantity((FlowField.Quantity) quantity.getSelectedItem()));
    }

    // ------------------------------------------------------------------------------------------------ layout

    private JComponent controls() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        Form rocket = new Form("Rocket");
        JPanel fileRow = new JPanel(new BorderLayout(4, 0));
        fileRow.add(orkField, BorderLayout.CENTER);
        JButton browse = new JButton("Browse…");
        browse.addActionListener(e -> {
            JFileChooser fc = new JFileChooser(new File(orkField.getText().trim()).getParentFile());
            fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("OpenRocket files (*.ork)", "ork"));
            if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) orkField.setText(fc.getSelectedFile().getPath());
        });
        fileRow.add(browse, BorderLayout.EAST);
        rocket.row("Design", fileRow);
        rocket.hint("The same .ork as the Rocket tab. OpenRocket's first simulation of it sets the motor, the recovery "
                + "and the deployment events.");
        p.add(rocket.panel);

        Form env = new Form("Launch conditions");
        env.row("Wind (m/s)", wind);
        env.row("Gust spread (m/s)", gust);
        env.row("Air temperature (°C)", temperature);
        env.row("Pressure (mbar)", pressure);
        env.row("Rod angle (deg)", rodAngle);
        env.row("Site", site);
        p.add(env.panel);

        Form cfd = new Form("CFD frames");
        cfd.row("Frame every (s)", interval);
        cfd.row("Max airspeed change per frame (%)", speedStep);
        cfd.row("Mesh", density);
        cfd.row("Canopy inflated / flat diameter", inflated);
        cfd.row("Canopy dome depth (× radius)", dome);
        cfd.row("Canopy model", canopyModel);
        cfd.row("Spill hole / flat diameter", vent);
        cfd.row("Canopy fill constant n (0 = instant)", fill);
        cfd.row("Fin drag", finModel);
        cfd.row("", rough);
        cfd.row("", anchor);
        cfd.hint("A frame every interval, one at each event (rail clear, burnout, ejection, deployment, apogee, landing), "
                + "eight through the canopy opening, and extra frames wherever the airspeed would otherwise jump by more than the "
                + "set percentage between two frames (0 turns that off). Up to deployment each frame solves the rocket body and the fin section at "
                + "that instant's airspeed and air; under the parachute it solves the inflated canopy, open at the mouth. Each "
                + "frame starts from the last one and stops once its drag has settled. The body, the fin section and the canopy "
                + "solve on separate threads, up to the CPU Limit setting. Afterwards the flight is re-flown with the CFD "
                + "drag; see Results.");
        JButton run = new JButton("Simulate Launch");
        run.setFont(run.getFont().deriveFont(Font.BOLD));
        run.addActionListener(e -> simulate());
        cfd.row("", run);
        p.add(cfd.panel);

        Form pb = new Form("Playback");
        pb.row("Speed", speed);
        pb.row("", follow);
        JButton csv = new JButton("Export Frames CSV");
        csv.addActionListener(e -> exportCsv());
        pb.row("", csv);
        p.add(pb.panel);

        JScrollPane sp = new JScrollPane(p);
        sp.setBorder(null);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        sp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setMinimumSize(new Dimension(300, 200));
        return sp;
    }

    private JComponent views() {
        JTabbedPane tabs = new JTabbedPane();
        JPanel live = new JPanel(new BorderLayout(4, 4));

        JPanel right = new JPanel(new BorderLayout(2, 2));
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        bar.add(new JLabel("Show"));
        bar.add(quantity);
        JCheckBox stream = new JCheckBox("Streamlines", true);
        stream.addActionListener(e -> field.setStreamlines(stream.isSelected()));
        bar.add(stream);
        right.add(bar, BorderLayout.NORTH);
        right.add(field, BorderLayout.CENTER);
        fieldCaption.setFont(fieldCaption.getFont().deriveFont(11f));
        right.add(fieldCaption, BorderLayout.SOUTH);

        JSplitPane views = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, trajectory, right);
        views.setResizeWeight(0.38);
        views.setDividerLocation(360);
        live.add(views, BorderLayout.CENTER);

        tabs.addTab("Launch", live);

        JPanel fv = new JPanel(new BorderLayout(2, 2));
        JPanel fbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        JCheckBox heat = new JCheckBox("CFD heatmap", true);
        JComboBox<FlowField.Quantity> fq = new JComboBox<>(FlowField.Quantity.values());
        JCheckBox lines = new JCheckBox("Contours", true);
        JCheckBox fstream = new JCheckBox("Streamlines", false);
        JCheckBox tracers = new JCheckBox("Moving tracers", true);
        JCheckBox trails = new JCheckBox("Trails", true);
        Runnable apply = () -> {
            flight.heatmap = heat.isSelected();
            flight.quantity = (FlowField.Quantity) fq.getSelectedItem();
            flight.contours = lines.isSelected();
            flight.streamlines = fstream.isSelected();
            flight.tracers = tracers.isSelected();
            flight.trails = trails.isSelected();
            fq.setEnabled(heat.isSelected());
            lines.setEnabled(heat.isSelected());
            fstream.setEnabled(heat.isSelected());
            trails.setEnabled(tracers.isSelected());
            flight.repaint();
        };
        for (JComponent c : new JComponent[]{heat, lines, fstream, tracers, trails})
            ((javax.swing.AbstractButton) c).addActionListener(e -> apply.run());
        fq.addActionListener(e -> apply.run());
        fbar.add(heat);
        fbar.add(fq);
        fbar.add(lines);
        fbar.add(fstream);
        fbar.add(new JLabel("   "));
        fbar.add(tracers);
        fbar.add(trails);
        fv.add(fbar, BorderLayout.NORTH);
        fv.add(flight, BorderLayout.CENTER);
        tabs.addTab("Flight View", fv);

        JPanel plots = new JPanel(new GridLayout(3, 1, 4, 4));
        plots.add(cdPlot);
        plots.add(dragPlot);
        plots.add(flightPlot);
        tabs.addTab("Plots", plots);
        results.setEditable(false);
        results.putClientProperty(javax.swing.JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        results.setText(resultsHtml());
        tabs.addTab("Results", new JScrollPane(results));

        JPanel all = new JPanel(new BorderLayout(4, 4));
        all.add(tabs, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout(6, 2));
        bottom.add(play, BorderLayout.WEST);
        bottom.add(timeline, BorderLayout.CENTER);
        readout.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        readout.setBorder(new EmptyBorder(2, 4, 2, 4));
        bottom.add(readout, BorderLayout.SOUTH);
        all.add(bottom, BorderLayout.SOUTH);
        return all;
    }

    // ------------------------------------------------------------------------------------------------ run

    private EnvironmentPoint environment() {
        LaunchSite s = site.getSelectedIndex() == 1 ? LaunchSite.SPAAR_LANCASTER : LaunchSite.MDRA_SOD_FARM;
        double w = num(wind);
        return new EnvironmentPoint(w, num(gust), w > 0 ? num(gust) / Math.max(w, 0.1) : 0, 0, num(temperature),
                num(pressure), num(rodAngle), s);
    }

    private void simulate() {
        File ork = new File(orkField.getText().trim());
        if (!ork.isFile()) {
            JOptionPane.showMessageDialog(this, "Pick the rocket's .ork file first.", "Live Launch", JOptionPane.WARNING_MESSAGE);
            return;
        }
        EnvironmentPoint env = environment();
        LaunchStudy.Config cfg = new LaunchStudy.Config();
        cfg.interval = num(interval);
        cfg.maxSpeedStep = num(speedStep) / 100;
        cfg.density = (CfdStudy.Density) density.getSelectedItem();
        cfg.inflatedRatio = num(inflated);
        cfg.domeDepth = num(dome);
        cfg.canopyShell = canopyModel.getSelectedIndex() == 0;
        cfg.ventRatio = num(vent);
        cfg.fillConstant = num(fill);
        cfg.finCfd = finModel.getSelectedIndex() == 0;
        cfg.roughWalls = rough.isSelected();
        cfg.anchorBase = anchor.isSelected();
        stop();
        host.run("Live launch: " + ork.getName(), pl -> {
            host.log("Live launch: simulating the flight of " + ork.getName() + " in OpenRocket.\n");
            LaunchTrajectory t = LaunchTrajectory.simulate(ork, env);
            CfdStudy st = new CfdStudy(ork);
            LaunchStudy ls = new LaunchStudy(cfg, t, st);
            host.log(String.format(Locale.ROOT, "  apogee %.1f m at %.2f s, landing at %.1f s and %.2f m/s; %d CFD frames.%n",
                    t.apogee, t.timeOf(LaunchTrajectory.Kind.APOGEE, Double.NaN), t.flightTime, t.groundSpeed, ls.frames.size()));
            SwingUtilities.invokeLater(() -> start(t, ls));
            ls.run((f, k, n) -> SwingUtilities.invokeLater(() -> arrived(f)), pl, host::log);
            SwingUtilities.invokeLater(this::refreshPlots);
            host.log("Live launch finished.\n");
        });
    }

    private void start(LaunchTrajectory t, LaunchStudy ls) {
        tr = t;
        study = ls;
        done.clear();
        shown = null;
        trajectory.tr = t;
        timeline.tr = t;
        double vmax = 1;
        for (int i = 0; i < t.mach.length; i++)
            if (Double.isFinite(t.mach[i] * t.sos[i])) vmax = Math.max(vmax, t.mach[i] * t.sos[i]);
        flight.setVehicle(ls.study.body, ls.study.fins, vmax);
        timeline.frames = ls.frames;
        timeline.done = done;
        setTime(0);
        refreshPlots();
    }

    private void arrived(LaunchStudy.Frame f) {
        done.add(f);
        // Frames come in from several solver threads, out of time order. Following the solver means showing the end of
        // the unbroken run of solved frames from launch, so the view moves forward and never jumps back and forth.
        double edge = -1;
        if (study != null) {
            java.util.Set<LaunchStudy.Frame> solved = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            solved.addAll(done);
            for (LaunchStudy.Frame g : study.frames) {
                if (!solved.contains(g)) break;
                edge = g.time;
            }
        }
        if (follow.isSelected() && !player.isRunning() && edge >= 0) {
            if (Math.abs(edge - now) > 1e-9) setTime(edge);
            else timeline.repaint();
        } else {
            timeline.repaint();
            if (shown == null || f.time <= now + 1e-9) setTime(now);
        }
        if (done.size() % 3 == 0) refreshPlots();
    }

    // ------------------------------------------------------------------------------------------------ playback

    private void togglePlay() {
        if (tr == null) return;
        if (player.isRunning()) stop();
        else {
            if (now >= tr.flightTime - 1e-6) setTime(0);
            lastTick = System.nanoTime();
            player.start();
            play.setText("Pause");
        }
    }

    private void stop() {
        player.stop();
        play.setText("Play");
    }

    private void tick() {
        long t = System.nanoTime();
        double dt = (t - lastTick) / 1e9;
        lastTick = t;
        double[] rates = {0.25, 0.5, 1, 2, 5};
        double nt = now + dt * rates[speed.getSelectedIndex()];
        if (nt >= tr.flightTime) {
            nt = tr.flightTime;
            stop();
        }
        setTime(nt);
    }

    private void setTime(double t) {
        if (tr == null) return;
        now = Math.max(0, Math.min(tr.flightTime, t));
        LaunchTrajectory.State s = tr.state(now);
        trajectory.now = now;
        trajectory.state = s;
        trajectory.chuteOpen = tr.chuteAt(now) != null;
        timeline.now = now;
        // The frame on screen: the latest solved frame at or before now.
        LaunchStudy.Frame best = null;
        for (LaunchStudy.Frame f : done) if (f.time <= now + 1e-9 && (best == null || f.time > best.time)) best = f;
        if (best != shown) {
            shown = best;
            if (best != null && best.field != null) {
                field.setField(best.field, best.shape);
                field.setQuantity((FlowField.Quantity) quantity.getSelectedItem());
            } else field.setField(null, null);
        }
        fieldCaption.setText("<html>" + caption(shown) + "</html>");
        readout.setText(readoutText(s, shown));
        LaunchStudy.Frame after = null;
        for (LaunchStudy.Frame f : done) if (f.time > now + 1e-9 && (after == null || f.time < after.time)) after = f;
        // Only blend across a gap with no unsolved frame in it, so the heatmap never interpolates over a hole.
        if (after != null && shown != null && study != null)
            for (LaunchStudy.Frame f : study.frames) if (f.time > shown.time + 1e-9 && f.time < after.time - 1e-9) { after = null; break; }
        flight.show(now, s, shown, after, tr.chuteAt(now), tr.chuteAt(tr.flightTime));
        trajectory.repaint();
        timeline.repaint();
    }

    private static String caption(LaunchStudy.Frame f) {
        if (f == null) return "No solved frame yet at this time.";
        String head = String.format(Locale.ROOT, "Frame at t = %.2f s, %s%s. ", f.time, f.phase.label,
                f.events.isEmpty() ? "" : " (" + f.events + ")");
        return switch (f.model) {
            case BODY -> head + String.format(Locale.ROOT, "Rocket body at %.1f m/s, Re %.2e. %s", f.velocity, f.reynolds, f.note);
            case CANOPY -> head + String.format(Locale.ROOT, "Canopy at %.1f m/s, Re %.2e. %s", f.velocity, f.reynolds, f.note);
            default -> head + f.note;
        };
    }

    private String readoutText(LaunchTrajectory.State s, LaunchStudy.Frame f) {
        String flight = String.format(Locale.ROOT, "t %6.2f s   altitude %6.1f m   downrange %6.1f m   airspeed %5.1f m/s   Mach %.3f",
                s.time, s.altitude, s.downrange, s.airspeed, s.mach);
        String cfd;
        if (f == null) cfd = "CFD: waiting for the first frame";
        else if (f.model == LaunchStudy.Model.BODY)
            cfd = String.format(Locale.ROOT, "CFD %.2f s: Cd %.3f (body %.3f + fins %.3f) vs OpenRocket %.3f   drag %.2f N vs %.2f N",
                    f.time, f.cdCfd, f.cdBody, f.cdFins, f.cdOpenRocket, f.dragCfd, f.dragOpenRocket);
        else if (f.model == LaunchStudy.Model.CANOPY)
            cfd = String.format(Locale.ROOT, "CFD %.2f s: canopy Cd %.3f on the flat area vs OpenRocket %.2f   canopy-only descent %.2f m/s vs %.2f m/s",
                    f.time, f.cdNominal, f.cdNominalOpenRocket, f.descentRateCfd, Math.abs(f.state.vz));
        else cfd = String.format(Locale.ROOT, "CFD %.2f s: %s", f.time, f.note);
        return "<html>" + flight + "<br>" + cfd + "</html>";
    }

    private void refreshPlots() {
        cdPlot.clear();
        dragPlot.clear();
        flightPlot.clear();
        if (tr == null) return;
        int n = tr.t.length;
        List<double[]> orCd = new ArrayList<>(), orDrag = new ArrayList<>();
        for (int k = 0; k < n; k++) {
            if (Double.isFinite(tr.cd[k]) && tr.cd[k] > 0 && tr.cd[k] < 5) orCd.add(new double[]{tr.t[k], tr.cd[k]});
            if (Double.isFinite(tr.drag[k])) orDrag.add(new double[]{tr.t[k], tr.drag[k]});
        }
        add(cdPlot, "OpenRocket (whole vehicle)", orCd, null, false);
        add(dragPlot, "OpenRocket", orDrag, null, false);
        List<double[]> cfdCd = new ArrayList<>(), canopyCd = new ArrayList<>(), cfdDrag = new ArrayList<>();
        for (LaunchStudy.Frame f : done) {
            if (f.model == LaunchStudy.Model.BODY) {
                cfdCd.add(new double[]{f.time, f.cdCfd});
                cfdDrag.add(new double[]{f.time, f.dragCfd});
            } else if (f.model == LaunchStudy.Model.CANOPY) {
                canopyCd.add(new double[]{f.time, f.cdNominal});
                cfdDrag.add(new double[]{f.time, f.dragCfd});
            }
        }
        cfdCd.sort((a, b) -> Double.compare(a[0], b[0]));
        canopyCd.sort((a, b) -> Double.compare(a[0], b[0]));
        cfdDrag.sort((a, b) -> Double.compare(a[0], b[0]));
        add(cdPlot, "CFD rocket (body + fins + appendages)", cfdCd, PlotPanel.Kind.LINE, true);
        add(cdPlot, "CFD canopy, on the flat canopy area", canopyCd, PlotPanel.Kind.LINE, true);
        LaunchTrajectory.Chute chute = tr.chuteAt(tr.flightTime);
        if (chute != null && !Double.isNaN(chute.deployTime)) {
            List<double[]> ref = new ArrayList<>();
            ref.add(new double[]{chute.deployTime, chute.cd});
            ref.add(new double[]{tr.flightTime, chute.cd});
            add(cdPlot, String.format(Locale.ROOT, "OpenRocket canopy Cd (%.2f)", chute.cd), ref, PlotPanel.Kind.LINE, false);
        }
        add(dragPlot, "CFD (rocket, then canopy alone)", cfdDrag, PlotPanel.Kind.LINE, true);
        double[] tt = tr.t.clone(), al = tr.alt.clone(), as = new double[n];
        for (int k = 0; k < n; k++) as[k] = tr.state(tr.t[k]).airspeed;
        flightPlot.add("Altitude, OpenRocket (m)", tt, al, PlotPanel.Kind.LINE);
        flightPlot.add("Airspeed, OpenRocket (m/s)", tt, as, PlotPanel.Kind.LINE);
        if (study != null && study.coupled != null) {
            List<double[]> ca = new ArrayList<>(), cv = new ArrayList<>(), cdr = new ArrayList<>();
            for (double[] p : study.coupled.samples) {
                ca.add(new double[]{p[0], p[1]});
                cv.add(new double[]{p[0], p[3]});
                cdr.add(new double[]{p[0], p[4]});
            }
            add(flightPlot, "Altitude, re-flown with the CFD drag (m)", ca, PlotPanel.Kind.LINE, true);
            add(flightPlot, "Airspeed, re-flown with the CFD drag (m/s)", cv, PlotPanel.Kind.LINE, true);
            add(dragPlot, "CFD drag re-flown in 3-DOF, canopy opening included", cdr, PlotPanel.Kind.LINE, false);
        }
        results.setText(resultsHtml());
        results.setCaretPosition(0);
    }

    /** Summary of the run: what each phase gave against OpenRocket, the re-flown trajectory, and the validation cases. */
    private String resultsHtml() {
        StringBuilder h = new StringBuilder("<html><body style='font-family:sans-serif;font-size:11px;padding:6px'>");
        if (study == null || done.isEmpty()) {
            h.append("<p>Simulate a launch to see the results here.</p>");
            return h.append(validationHtml()).append("</body></html>").toString();
        }
        double[] asc = stats(f -> f.model == LaunchStudy.Model.BODY ? f.cdCfd : Double.NaN);
        double[] ascOr = stats(f -> f.model == LaunchStudy.Model.BODY ? f.cdOpenRocket : Double.NaN);
        double[] base = stats(f -> f.model == LaunchStudy.Model.BODY ? f.cdBodyBase : Double.NaN);
        double[] baseRaw = stats(f -> f.model == LaunchStudy.Model.BODY ? f.cdBodyBaseRaw : Double.NaN);
        double[] visc = stats(f -> f.model == LaunchStudy.Model.BODY ? f.cdBodyViscous : Double.NaN);
        double[] fins = stats(f -> f.model == LaunchStudy.Model.BODY ? f.cdFins : Double.NaN);
        double[] can = stats(f -> f.model == LaunchStudy.Model.CANOPY && f.inflation >= 1 ? f.cdNominal : Double.NaN);
        h.append("<h3>Drag, CFD against OpenRocket</h3><table border='0' cellpadding='3'>")
                .append("<tr><th align='left'></th><th align='right'>CFD</th><th align='right'>OpenRocket</th></tr>");
        row(h, "Rocket Cd, ascent (mean over the frames)", fmt(asc[0], 3) + range(asc), fmt(ascOr[0], 3));
        row(h, "&nbsp;&nbsp;body friction (viscous)", fmt(visc[0], 3), "");
        row(h, "&nbsp;&nbsp;base", fmt(base[0], 3) + (Math.abs(base[0] - baseRaw[0]) > 1e-6 ? " (raw CFD " + fmt(baseRaw[0], 3) + ")" : ""), "0.12 × base area");
        row(h, "&nbsp;&nbsp;fins, lugs and buttons", fmt(fins[0], 3), "");
        LaunchTrajectory.Chute chute = tr.chuteAt(tr.flightTime);
        row(h, "Canopy Cd on the flat area", fmt(can[0], 3) + range(can), chute != null ? fmt(chute.cd, 2) : "");
        h.append("</table><p>Measured flat circular canopies: C<sub>D0</sub> 0.75 to 0.80 (Knacke, NWC TP 6575).</p>");
        CfdTrajectory rp = study.replay, cp = study.coupled;
        if (rp != null && cp != null) {
            h.append("<h3>Trajectory re-flown in 3-DOF</h3><p>Thrust, mass, wind and air density from the OpenRocket run; "
                    + "the first row flies OpenRocket's own Cd through the 3-DOF model, which checks the model against "
                    + "OpenRocket's 6-DOF result. The last column scales OpenRocket's figure by the CFD/OpenRocket ratio "
                    + "from the same 3-DOF model, which cancels most of the model's own error.</p><table cellpadding='3'>")
                    .append("<tr><th align='left'></th><th>OpenRocket 6-DOF</th><th>3-DOF, OpenRocket Cd</th>"
                            + "<th>3-DOF, CFD drag</th><th>OpenRocket × CFD ratio</th></tr>");
            double orT = tr.timeOf(LaunchTrajectory.Kind.APOGEE, Double.NaN);
            traj(h, "Apogee (m)", tr.apogee, rp.apogee, cp.apogee, 1);
            traj(h, "Time to apogee (s)", orT, rp.apogeeTime, cp.apogeeTime, 2);
            traj(h, "Flight time (s)", tr.flightTime, rp.flightTime, cp.flightTime, 1);
            traj(h, "Descent rate, last 30% (m/s)", orDescent(), rp.descentRate, cp.descentRate, 2);
            traj(h, "Airspeed at deployment (m/s)", tr.state(tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.NaN)).airspeed,
                    rp.deployAirspeed, cp.deployAirspeed, 1);
            h.append(String.format(Locale.ROOT, "<tr><td>Peak opening load (N)</td><td align='right'>(instant opening)</td>"
                    + "<td align='right'>%s</td><td align='right'>%s</td><td></td></tr>", fmt(rp.peakOpeningForce, 1), fmt(cp.peakOpeningForce, 1)));
            h.append("</table>");
            if (study.fillTime() > 0)
                h.append(String.format(Locale.ROOT, "<p>Canopy opening: Knacke fill time %.2f s (n = %.1f), drag area growing as "
                        + "(t / t<sub>f</sub>)<sup>%.0f</sup>. OpenRocket opens the canopy instantly.</p>", study.fillTime(),
                        study.cfg.fillConstant, study.cfg.fillExponent));
        }
        return h.append(validationHtml()).append("</body></html>").toString();
    }

    private static String validationHtml() {
        return "<h3>Validation of the CFD models</h3><table cellpadding='3'>"
                + "<tr><th align='left'>Case (Re about 1e5)</th><th>This solver</th><th>Measured</th></tr>"
                + "<tr><td>Hemispherical cup, open side into the flow</td><td align='right'>1.587</td><td align='right'>1.42 (Hoerner)</td></tr>"
                + "<tr><td>Hemisphere, flat face forward</td><td align='right'>1.376</td><td align='right'>1.17 (Hoerner)</td></tr>"
                + "<tr><td>Flat disk</td><td align='right'>1.42</td><td align='right'>1.17 (Hoerner)</td></tr>"
                + "<tr><td>Flat circular canopy, C<sub>D0</sub> (shell model)</td><td align='right'>0.783 / 0.787 / 0.792 (coarse / medium / fine)</td><td align='right'>0.75 to 0.80 (Knacke)</td></tr>"
                + "<tr><td>Blunt-based body of revolution, base C<sub>p</sub> (coarse / medium mesh)</td><td align='right'>"
                + fmt(LaunchStudy.baseCfdCp(CfdStudy.Density.COARSE), 3) + " / " + fmt(LaunchStudy.baseCfdCp(CfdStudy.Density.MEDIUM), 3)
                + "</td><td align='right'>" + fmt(LaunchStudy.BASE_MEASURED_CP, 3) + " (Rigas et al. 2014)</td></tr>"
                + "</table><p>Steady RANS over-predicts drag behind bluff bodies by 12 to 21% here, and the suction on a blunt "
                + "base by about a factor of two, because it cannot shed the wake's unsteady vortices. The canopy as a whole "
                + "still lands inside the measured range, so it is left as computed; the rocket's base drag is anchored to "
                + "the measured base pressure unless that option is off, and the raw value is shown beside it. The full "
                + "physics checks are in docs/PHYSICS_AUDIT.md.</p>";
    }

    private interface Pick {
        double of(LaunchStudy.Frame f);
    }

    /** Mean, min and max of a frame quantity over the solved frames where it is finite. */
    private double[] stats(Pick p) {
        double sum = 0, lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        int n = 0;
        for (LaunchStudy.Frame f : done) {
            double v = p.of(f);
            if (!Double.isFinite(v)) continue;
            sum += v;
            lo = Math.min(lo, v);
            hi = Math.max(hi, v);
            n++;
        }
        return n == 0 ? new double[]{Double.NaN, Double.NaN, Double.NaN} : new double[]{sum / n, lo, hi};
    }

    private static String range(double[] s) {
        return Double.isFinite(s[1]) && s[2] - s[1] > 1e-4 ? " (" + fmt(s[1], 3) + " to " + fmt(s[2], 3) + ")" : "";
    }

    private static String fmt(double v, int d) {
        return Double.isFinite(v) ? String.format(Locale.ROOT, "%." + d + "f", v) : "n/a";
    }

    private static void row(StringBuilder h, String a, String b, String c) {
        h.append("<tr><td>").append(a).append("</td><td align='right'>").append(b).append("</td><td align='right'>").append(c).append("</td></tr>");
    }

    private void traj(StringBuilder h, String label, double or, double rp, double cp, int d) {
        double scaled = Double.isFinite(or) && rp != 0 ? or * cp / rp : Double.NaN;
        h.append("<tr><td>").append(label).append("</td><td align='right'>").append(fmt(or, d)).append("</td><td align='right'>")
                .append(fmt(rp, d)).append("</td><td align='right'>").append(fmt(cp, d)).append("</td><td align='right'>")
                .append(fmt(scaled, d)).append("</td></tr>");
    }

    private double orDescent() {
        double from = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, tr.timeOf(LaunchTrajectory.Kind.APOGEE, 0)) + 2;
        from += 0.7 * Math.max(0, tr.flightTime - from);
        double sum = 0;
        int n = 0;
        for (int k = 0; k < tr.t.length; k++) if (tr.t[k] >= from && tr.t[k] < tr.flightTime) {
            sum += -tr.vz[k];
            n++;
        }
        return n > 0 ? sum / n : Double.NaN;
    }

    private static void add(PlotPanel p, String name, List<double[]> pts, PlotPanel.Kind kind, boolean solid) {
        if (pts.isEmpty()) return;
        double[] x = new double[pts.size()], y = new double[pts.size()];
        for (int k = 0; k < pts.size(); k++) {
            x[k] = pts.get(k)[0];
            y[k] = pts.get(k)[1];
        }
        PlotPanel.Series s = p.add(name, x, y, kind == null ? PlotPanel.Kind.LINE : kind);
        if (!solid) {
            s.dashed = true;
            s.width = 1.3f;
        }
    }

    private void exportCsv() {
        if (study == null) {
            JOptionPane.showMessageDialog(this, "Simulate a launch first.", "Live Launch", JOptionPane.WARNING_MESSAGE);
            return;
        }
        File dir = new File(new File(AppConfig.appDir(), "OpenRocket"), "CFD");
        dir.mkdirs();
        JFileChooser fc = new JFileChooser(dir);
        fc.setSelectedFile(new File(dir, "live_launch_frames.csv"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            Files.writeString(fc.getSelectedFile().toPath(), study.csv(), StandardCharsets.UTF_8);
            host.log("Wrote " + fc.getSelectedFile().getPath() + "\n");
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Could not write the file: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------------------------------------ views

    /** Altitude against downrange with the vehicle drawn at its current position and attitude. */
    static final class TrajectoryView extends JComponent {
        LaunchTrajectory tr;
        LaunchTrajectory.State state;
        double now;
        boolean chuteOpen;

        TrajectoryView() {
            setPreferredSize(new Dimension(360, 400));
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Theme.CANVAS);
            g.fillRect(0, 0, getWidth(), getHeight());
            if (tr == null) {
                g.setColor(Theme.CANVAS_TEXT);
                g.drawString("Simulate a launch to see the flight.", 16, 28);
                return;
            }
            int W = getWidth(), H = getHeight(), ml = 52, mr = 16, mt = 30, mb = 40;
            double xMin = 0, xMax = 0;
            for (double v : tr.x) {
                if (!Double.isFinite(v)) continue;
                xMin = Math.min(xMin, v);
                xMax = Math.max(xMax, v);
            }
            double span = Math.max(xMax - xMin, 0.15 * tr.apogee);
            double pad = 0.12 * span;
            xMin -= pad;
            xMax = xMin + span + 2 * pad;
            double yMax = tr.apogee * 1.12;
            // Same metres per pixel on both axes when it fits, so the path keeps its shape.
            double sx = (W - ml - mr) / (xMax - xMin), sy = (H - mt - mb) / yMax;
            double s = Math.min(sx, sy);
            double ox = ml + ((W - ml - mr) - s * (xMax - xMin)) / 2 - xMin * s, oy = H - mb;
            g.setColor(Theme.CANVAS_GRID);
            double step = niceStep(yMax / 5);
            g.setFont(getFont().deriveFont(10f));
            for (double y = 0; y <= yMax; y += step) {
                int py = (int) (oy - y * s);
                g.drawLine(ml, py, W - mr, py);
                g.setColor(Theme.CANVAS_AXIS);
                g.drawString(String.format(Locale.ROOT, "%.0f", y), 6, py + 4);
                g.setColor(Theme.CANVAS_GRID);
            }
            g.setColor(new Color(0x4a, 0x5a, 0x3a));
            g.fillRect(0, (int) oy, W, H - (int) oy);
            g.setColor(Theme.CANVAS_AXIS);
            g.drawString("altitude (m)", 6, mt - 12);
            g.drawString("downrange (m)  " + String.format(Locale.ROOT, "%.0f", xMin + pad) + " … "
                    + String.format(Locale.ROOT, "%.0f", xMax - pad), ml, H - 8);
            // Full path, then the flown part.
            Path2D.Double full = new Path2D.Double(), flown = new Path2D.Double();
            boolean f0 = true, f1 = true;
            for (int k = 0; k < tr.t.length; k++) {
                if (!Double.isFinite(tr.alt[k])) continue;
                double px = ox + tr.x[k] * s, py = oy - Math.max(0, tr.alt[k]) * s;
                if (f0) { full.moveTo(px, py); f0 = false; } else full.lineTo(px, py);
                if (tr.t[k] <= now) {
                    if (f1) { flown.moveTo(px, py); f1 = false; } else flown.lineTo(px, py);
                }
            }
            g.setStroke(new BasicStroke(1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{4, 4}, 0));
            g.setColor(new Color(0x70, 0x70, 0x80));
            g.draw(full);
            g.setStroke(new BasicStroke(2.2f));
            g.setColor(Theme.ACCENT);
            g.draw(flown);
            // Events.
            g.setStroke(new BasicStroke(1f));
            int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE;
            String lastLabel = null;
            List<Object[]> labels = new ArrayList<>();
            for (LaunchTrajectory.Event e : tr.events) {
                if (e.kind == LaunchTrajectory.Kind.LAUNCH || e.kind == LaunchTrajectory.Kind.LIFTOFF) continue;
                LaunchTrajectory.State es = tr.state(e.time);
                int px = (int) (ox + es.downrange * s), py = (int) (oy - Math.max(0, es.altitude) * s);
                g.setColor(e.time <= now ? Color.WHITE : Theme.CANVAS_AXIS);
                g.fillOval(px - 3, py - 3, 6, 6);
                if (e.kind == LaunchTrajectory.Kind.DEPLOYMENT || e.kind == LaunchTrajectory.Kind.RAIL_CLEAR) continue;
                // Events a few pixels apart (ejection at apogee, say) share one label.
                if (lastLabel != null && Math.abs(px - lastX) < 40 && Math.abs(py - lastY) < 12) {
                    Object[] l = labels.get(labels.size() - 1);
                    l[0] = l[0] + " / " + e.label();
                    continue;
                }
                labels.add(new Object[]{e.label(), px, py, e.time <= now});
                lastX = px;
                lastY = py;
                lastLabel = e.label();
            }
            for (Object[] l : labels) {
                g.setColor((Boolean) l[3] ? Color.WHITE : Theme.CANVAS_AXIS);
                String text = (String) l[0];
                int px = (Integer) l[1], py = (Integer) l[2];
                int w = g.getFontMetrics().stringWidth(text);
                int tx = px + 6 + w > getWidth() - 4 ? px - 6 - w : px + 6;
                g.drawString(text, tx, py - 4);
            }
            // Wind.
            g.setColor(Theme.CANVAS_TEXT);
            g.drawString(String.format(Locale.ROOT, "wind %.1f m/s", tr.windSpeed), W - 110, mt - 12);
            if (state == null) return;
            double px = ox + state.downrange * s, py = oy - Math.max(0, state.altitude) * s;
            drawVehicle(g, px, py, state, chuteOpen, tr.x[tr.x.length - 1] >= 0 ? 1 : -1);
        }

        private static void drawVehicle(Graphics2D g, double px, double py, LaunchTrajectory.State st, boolean chute, int dir) {
            AffineTransform save = g.getTransform();
            g.translate(px, py);
            if (chute) {
                // Canopy above, lines to the rocket hanging below it.
                g.setColor(new Color(0xff, 0x7a, 0x3d));
                g.fillArc(-16, -46, 32, 24, 0, 180);
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(0.8f));
                g.drawLine(-16, -34, 0, -10);
                g.drawLine(16, -34, 0, -10);
                g.drawLine(0, -34, 0, -10);
                g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(-9, -6, 9, -9);
            } else {
                double elev = Double.isFinite(st.theta) ? st.theta : Math.PI / 2;
                g.rotate(-(dir > 0 ? elev : Math.PI - elev));
                Path2D.Double body = new Path2D.Double();
                body.moveTo(16, 0);
                body.lineTo(9, -3);
                body.lineTo(-12, -3);
                body.lineTo(-16, -7);
                body.lineTo(-16, 7);
                body.lineTo(-12, 3);
                body.lineTo(9, 3);
                body.closePath();
                g.setColor(Color.WHITE);
                g.fill(body);
                if (st.thrust > 0.5) {
                    g.setColor(new Color(0xff, 0xb0, 0x30));
                    Path2D.Double flame = new Path2D.Double();
                    flame.moveTo(-16, -2);
                    flame.lineTo(-30, 0);
                    flame.lineTo(-16, 2);
                    flame.closePath();
                    g.fill(flame);
                }
            }
            g.setTransform(save);
        }

        private static double niceStep(double raw) {
            double p = Math.pow(10, Math.floor(Math.log10(Math.max(raw, 1e-9))));
            double r = raw / p;
            return (r < 1.5 ? 1 : r < 3.5 ? 2 : r < 7.5 ? 5 : 10) * p;
        }
    }

    /** Flight timeline: phases, events, frames (solved ones filled) and the playhead; click or drag to seek. */
    static final class TimelineBar extends JComponent {
        LaunchTrajectory tr;
        List<LaunchStudy.Frame> frames, done;
        double now;
        java.util.function.DoubleConsumer seek;

        TimelineBar() {
            setPreferredSize(new Dimension(400, 46));
            MouseAdapter ma = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    go(e);
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    go(e);
                }

                private void go(MouseEvent e) {
                    if (tr == null || seek == null) return;
                    double f = (e.getX() - 8.0) / Math.max(1, getWidth() - 16);
                    seek.accept(Math.max(0, Math.min(1, f)) * tr.flightTime);
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Theme.CANVAS);
            g.fillRect(0, 0, getWidth(), getHeight());
            if (tr == null) return;
            int x0 = 8, x1 = getWidth() - 8, y = 18, h = 10;
            double T = tr.flightTime;
            java.util.function.DoubleToIntFunction X = t -> (int) Math.round(x0 + (x1 - x0) * t / T);
            double rail = tr.timeOf(LaunchTrajectory.Kind.RAIL_CLEAR, 0), burn = tr.timeOf(LaunchTrajectory.Kind.BURNOUT, rail);
            double dep = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, T);
            double[][] seg = {{0, burn}, {burn, dep}, {dep, T}};
            Color[] col = {new Color(0xc0, 0x50, 0x30), new Color(0x40, 0x70, 0xb0), new Color(0x40, 0x90, 0x60)};
            for (int k = 0; k < 3; k++) {
                g.setColor(col[k]);
                g.fillRect(X.applyAsInt(seg[k][0]), y, Math.max(1, X.applyAsInt(seg[k][1]) - X.applyAsInt(seg[k][0])), h);
            }
            if (frames != null) {
                for (LaunchStudy.Frame f : frames) {
                    boolean solved = done != null && done.contains(f);
                    g.setColor(solved ? Color.WHITE : new Color(0x60, 0x60, 0x6a));
                    int px = X.applyAsInt(f.time);
                    g.fillRect(px - 1, y + h + 2, 2, solved ? 6 : 4);
                }
            }
            g.setFont(getFont().deriveFont(10f));
            int labelEnd = Integer.MIN_VALUE;
            String pending = null;
            int pendingX = 0;
            for (LaunchTrajectory.Event e : tr.events) {
                if (e.kind == LaunchTrajectory.Kind.LAUNCH || e.kind == LaunchTrajectory.Kind.LIFTOFF
                        || e.kind == LaunchTrajectory.Kind.DEPLOYMENT) continue;
                int px = X.applyAsInt(e.time);
                g.setColor(Theme.CANVAS_TEXT);
                g.drawLine(px, y - 3, px, y + h);
                // Labels that would overlap join the one before ("Ejection / Apogee").
                if (pending != null && px < labelEnd + 4) {
                    pending = pending + " / " + e.label();
                    labelEnd = pendingX + 2 + g.getFontMetrics().stringWidth(pending);
                    continue;
                }
                if (pending != null) g.drawString(pending, pendingX + 2, y - 5);
                pending = e.label();
                pendingX = px;
                labelEnd = px + 2 + g.getFontMetrics().stringWidth(pending);
            }
            if (pending != null) {
                int w = g.getFontMetrics().stringWidth(pending);
                g.drawString(pending, Math.min(pendingX + 2, getWidth() - 4 - w), y - 5);
            }
            int px = X.applyAsInt(now);
            g.setColor(Theme.ACCENT);
            g.setStroke(new BasicStroke(2f));
            g.drawLine(px, 2, px, getHeight() - 2);
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private final class Form {
        final JPanel panel = new JPanel(new GridBagLayout());
        int row;

        Form(String title) {
            panel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createTitledBorder(title), new EmptyBorder(2, 4, 4, 4)));
            panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        void row(String label, JComponent c) {
            GridBagConstraints g = new GridBagConstraints();
            g.insets = new Insets(2, 2, 2, 2);
            g.gridy = row++;
            g.gridx = 0;
            g.anchor = GridBagConstraints.WEST;
            if (!label.isEmpty()) panel.add(new JLabel(label), g);
            g.gridx = label.isEmpty() ? 0 : 1;
            g.gridwidth = label.isEmpty() ? 2 : 1;
            g.weightx = 1;
            g.fill = GridBagConstraints.HORIZONTAL;
            panel.add(c, g);
        }

        void hint(String text) {
            JLabel l = new JLabel("<html><body style='width:220px'>" + text + "</body></html>");
            l.setFont(l.getFont().deriveFont(11f));
            row("", l);
        }
    }

    private static JSpinner spinner(double v, double lo, double hi, double step) {
        JSpinner s = new JSpinner(new SpinnerNumberModel(v, lo, hi, step));
        ((JSpinner.DefaultEditor) s.getEditor()).getTextField().setColumns(6);
        return s;
    }

    private static double num(JSpinner s) {
        return ((Number) s.getValue()).doubleValue();
    }

    private static void bind(String key, JSpinner s) {
        String saved = AppConfig.get().getField(key, null);
        if (saved != null) {
            try {
                s.setValue(Double.parseDouble(saved));
            } catch (Exception ignored) {
            }
        }
        s.addChangeListener(e -> AppConfig.get().setField(key, String.valueOf(s.getValue())));
    }

    private static void bindText(String key, JTextField f) {
        String saved = AppConfig.get().getField(key, null);
        if (saved != null) f.setText(saved);
        f.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            void save() {
                AppConfig.get().setField(key, f.getText());
            }

            @Override
            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                save();
            }

            @Override
            public void removeUpdate(javax.swing.event.DocumentEvent e) {
                save();
            }

            @Override
            public void changedUpdate(javax.swing.event.DocumentEvent e) {
                save();
            }
        });
    }
}
