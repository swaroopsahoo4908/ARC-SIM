package com.arc.sim.loads;

import com.arc.sim.CadModel;
import com.arc.sim.MeshRenderer;
import com.arc.sim.cfd.PlotPanel;
import com.arc.sim.view.Scene3D;
import com.arc.sim.view.Shapes;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.List;
import java.util.Locale;

/**
 * The rocket itself with one flight's loads or pitch dynamics on it.
 * <p>Loads: the wall coloured at every point by the stress there (it bends, so one side is pulled while the other is
 * pushed), or by the share of the allowable used, the bending moment or the axial force; each part's side force, thrust,
 * drag and the wind as arrows; the bend itself, enlarged. Any instant of the flight, or played through.
 * <p>Stability: the rocket swinging back after a side gust in real or slowed time, with CG, CP and the restoring force.
 * <p>The wind and forces are drawn in the pitch plane (x along the rocket, y up).
 */
final class Airframe3D extends JPanel {

    private static final int GREEN = 0x5FC98B, ORANGE = 0xF0A040, BLUE = 0x6FA8FF, RED = 0xE8604C, WHITE = 0xE6EAF2, VIOLET = 0xC49CEC;
    private static final int[] PAL = {GREEN, ORANGE, BLUE, RED, WHITE, VIOLET};
    private static final byte G = 0, O = 1, B = 2, R = 3, W = 4, V = 5;

    private final AirframePanel.Mode mode;
    private final View view = new View();
    private final JComboBox<String> quantity = new JComboBox<>(new String[]{"Wall stress (tension +, MPa)", "Allowable used, with safety factor (%)",
            "Bending moment (N m)", "Axial force (compression +, N)"});
    private final JComboBox<String> when = new JComboBox<>(new String[]{"Gust at rail exit", "Gust at burnout"});
    private final JComboBox<String> speed = new JComboBox<>(new String[]{"Real time", "1/4 speed", "1/10 speed"});
    private final JCheckBox bend = new JCheckBox("Show the bend", true), arrows = new JCheckBox("Forces", true), fixed = new JCheckBox("Same scale all flight");
    private final JSlider time = new JSlider(0, 1000, 0);
    private final JButton play = new JButton("Play"), worst = new JButton("Worst moment");
    private final JLabel info = new JLabel(" ");
    private final Timer timer = new Timer(40, e -> tick());

    private AirframeAnalysis.Result r;
    private CadModel.Flat mesh;
    private MeshRenderer rocket;
    private float[] moved;
    private AirframeAnalysis.Sample now;
    private double radius, clock;
    private long last;
    private boolean setting;

    private static final class View extends Scene3D {
        List<MeshRenderer> layers() {
            return layers;
        }

        List<Label> labels() {
            return labels;
        }

        void set(String title, String footer, Probe p) {
            this.title = title;
            this.footer = footer;
            this.probe = p;
        }

        void empty(String t) {
            emptyText = t;
        }

        void bar(int[] lut, double lo, double hi, String label) {
            barLut = lut;
            barLo = lo;
            barHi = hi;
            barLabel = label;
        }

        void box(double mid, double hx, double rad) {
            fit(mid, hx, rad);
        }
    }

    Airframe3D(AirframePanel.Mode mode) {
        super(new BorderLayout(0, 2));
        this.mode = mode;
        view.empty(mode == AirframePanel.Mode.LOADS ? "Run Loads to see the forces and stresses on the rocket." : "Run Stability to watch the rocket answer a gust.");
        view.startAngles(-20, 12);
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        if (mode == AirframePanel.Mode.LOADS) {
            top.add(new JLabel("Colour"));
            top.add(quantity);
            fixed.setToolTipText("Off: the colours span this instant's values. On: the whole flight's, to compare one instant with another.");
            top.add(fixed);
            top.add(arrows);
            bend.setToolTipText("How the tube bends under the side loads, enlarged so you can see it (the real size is in the caption)");
            top.add(bend);
            top.add(worst);
        } else {
            top.add(when);
            top.add(speed);
            speed.setSelectedIndex(1);
        }
        JPanel bottom = new JPanel(new BorderLayout(6, 0));
        bottom.setBorder(BorderFactory.createEmptyBorder(0, 4, 2, 4));
        bottom.add(play, BorderLayout.WEST);
        bottom.add(time, BorderLayout.CENTER);
        info.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        bottom.add(info, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);
        add(view, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        quantity.addActionListener(e -> build());
        arrows.addActionListener(e -> build());
        fixed.addActionListener(e -> build());
        bend.addActionListener(e -> build());
        when.addActionListener(e -> {
            clock = 0;
            build();
        });
        worst.addActionListener(e -> toWorst());
        time.addChangeListener(e -> {
            if (setting || r == null) return;
            clock = time.getValue() / 1000.0 * span();
            build();
        });
        play.addActionListener(e -> {
            if (timer.isRunning()) stop();
            else if (r != null) {
                if (clock >= span() - 1e-6) clock = 0;
                last = System.nanoTime();
                play.setText("Pause");
                view.setMoving(true);
                timer.start();
            }
        });
    }

    private void stop() {
        timer.stop();
        play.setText("Play");
        view.setMoving(false);
        view.repaint();
    }

    private double t0() {
        return r.samples.isEmpty() ? 0 : r.samples.get(0).t;
    }

    private double span() {
        if (mode == AirframePanel.Mode.STABILITY) return r.gustT == null ? 2 : r.gustT[r.gustT.length - 1];
        return r.samples.isEmpty() ? 1 : Math.max(1e-3, r.samples.get(r.samples.size() - 1).t - t0());
    }

    private void tick() {
        long n = System.nanoTime();
        double k = mode == AirframePanel.Mode.STABILITY ? new double[]{1, 0.25, 0.1}[Math.max(0, speed.getSelectedIndex())] : 0.5;
        clock += Math.min(0.5, (n - last) / 1e9) * k;
        last = n;
        if (clock >= span()) {
            clock = span();
            stop();
        }
        build();
    }

    Scene3D scene() {
        return view;
    }

    void show(AirframeAnalysis.Result res) {
        if (timer.isRunning()) stop();
        r = res;
        if (r.geometry == null || r.samples.isEmpty()) {
            r = null;
            view.layers().clear();
            view.empty("No 3D view for this rocket; the numbers are under Plots.");
            view.repaint();
            return;
        }
        mesh = Scene3D.split(Scene3D.rocketMetres(r.geometry), r.lengthM / 36);
        rocket = new MeshRenderer(mesh.xyz, mesh.cls);
        rocket.twoSided = true;
        moved = new float[mesh.xyz.length];
        radius = r.geometry.maxRadius;
        double reach = radius;
        for (com.arc.sim.RocketGeometryExtractor.FinShape f : r.geometry.fins) reach = Math.max(reach, f.parentRadius + f.height);
        view.box(r.lengthM * 0.52, r.lengthM * (mode == AirframePanel.Mode.LOADS ? 0.66 : 0.72), mode == AirframePanel.Mode.LOADS ? reach + r.lengthM * 0.19 : r.lengthM * 0.33);
        clock = 0;
        if (mode == AirframePanel.Mode.LOADS) toWorst();
        else build();
    }

    /** The instant of the largest bending moment. */
    private void toWorst() {
        if (r == null) return;
        if (timer.isRunning()) stop();
        AirframeAnalysis.Sample best = r.samples.get(0);
        for (AirframeAnalysis.Sample s : r.samples) if (s.maxBendingNm > best.maxBendingNm) best = s;
        clock = best.t - t0();
        build();
    }

    private void build() {
        if (r == null) return;
        setting = true;
        time.setValue((int) Math.round(1000 * clock / span()));
        setting = false;
        if (mode == AirframePanel.Mode.LOADS) buildLoads();
        else buildStability();
        view.repaint();
    }

    // -------------------------------------------------------------------------------------------------- loads

    private double lerp(float[] a, double x) {
        double u = Math.max(0, Math.min(a.length - 1.001, x / r.lengthM * (a.length - 1)));
        int i = (int) u;
        return a[i] + (a[i + 1] - a[i]) * (u - i);
    }

    private AirframeAnalysis.Station station(double x) {
        int n = r.stations.size();
        return r.stations.get((int) Math.max(0, Math.min(n - 1, Math.round(x / r.lengthM * (n - 1)))));
    }

    /** Stress in the wall at (x, y), MPa, tension positive: the axial force squeezes, bending pulls one side. */
    private double wallStress(AirframeAnalysis.Sample s, double x, double y) {
        AirframeAnalysis.Station st = station(x);
        if (st.area <= 0) return Double.NaN;
        double yy = Math.max(-st.outerR, Math.min(st.outerR, y));
        return (-lerp(s.axialN, x) / st.area - lerp(s.bendingNm, x) * yy / st.inertia) / 1e6;
    }

    private double finStress(AirframeAnalysis.Sample s, double x, double rad) {
        for (int k = 0; k < r.fins.size(); k++) {
            AirframeAnalysis.FinLoad f = r.fins.get(k);
            double root = finRoot(k), out = rad - root;
            if (out < -0.002 || out > f.spanM[f.spanM.length - 1] + 0.002) continue;
            double u = Math.max(0, Math.min(f.spanM.length - 1.001, out / f.spanM[f.spanM.length - 1] * (f.spanM.length - 1)));
            int i = (int) u;
            return Math.abs(r.finForce(k, s)) * (f.stressPerN[i] + (f.stressPerN[i + 1] - f.stressPerN[i]) * (u - i));
        }
        return Double.NaN;
    }

    private double finRoot(int k) {
        return k < r.geometry.fins.size() ? r.geometry.fins.get(k).parentRadius : radius;
    }

    private double used(AirframeAnalysis.Sample s, double x, double y) {
        AirframeAnalysis.Station st = station(x);
        double sig = wallStress(s, x, y);
        if (Double.isNaN(sig)) return Double.NaN;
        return 100 * r.options.safetyFactor * (sig >= 0 ? sig / r.options.tubeStrengthMPa : -sig / st.compressionAllowMPa);
    }

    private static double nice(double v) {
        if (!(v > 0)) return 1;
        double p = Math.pow(10, Math.floor(Math.log10(v))), m = v / p;
        for (double c : new double[]{1, 1.5, 2, 3, 4, 5, 6, 8, 10}) if (m <= c * 1.0001) return c * p;
        return 10 * p;
    }

    private void buildLoads() {
        AirframeAnalysis.Sample s = r.samples.get(0);
        double t = t0() + clock;
        for (AirframeAnalysis.Sample q : r.samples) {
            if (Math.abs(q.t - t) < Math.abs(s.t - t)) s = q;
        }
        now = s;
        final AirframeAnalysis.Sample f = s;
        int q = quantity.getSelectedIndex();
        double top = 0;
        boolean signed = q == 0;
        for (AirframeAnalysis.Sample a : fixed.isSelected() ? r.samples : List.of(f)) {
            for (int k = 0; k < r.stations.size() - 1; k += 2) {
                AirframeAnalysis.Station st = r.stations.get(k);
                if (st.area <= 0) continue;
                double v = switch (q) {
                    case 0 -> Math.max(Math.abs(wallStress(a, st.x, st.outerR)), Math.abs(wallStress(a, st.x, -st.outerR)));
                    case 1 -> Math.max(used(a, st.x, st.outerR), used(a, st.x, -st.outerR));
                    case 2 -> Math.abs(a.bendingNm[k]);
                    default -> Math.abs(a.axialN[k]);
                };
                if (v > top) top = v;
            }
            if (q == 1) for (int k = 0; k < r.fins.size(); k++)
                top = Math.max(top, 100 * r.options.safetyFactor * Math.abs(r.finForce(k, a)) * r.fins.get(k).stressPerN[0] / r.options.finStrengthMPa);
        }
        final double hi = nice(top), lo = signed ? -hi : 0;
        rocket.lut = signed ? Scene3D.DIVERGING : Scene3D.TURBO;
        final byte[] cls = mesh.cls;
        rocket.paint = (x, y, z, tri) -> {
            double v;
            if (cls[tri] == CadModel.CLASS_FIN) {
                double sf = q == 1 ? finStress(f, x, Math.hypot(y, z)) : Double.NaN;
                v = 100 * r.options.safetyFactor * sf / r.options.finStrengthMPa;
            } else if (cls[tri] != CadModel.CLASS_AIRFRAME) {
                v = Double.NaN;
            } else {
                v = switch (q) {
                    case 0 -> wallStress(f, x, y);
                    case 1 -> used(f, x, y);
                    case 2 -> Math.abs(lerp(f.bendingNm, x));
                    default -> Math.max(0, lerp(f.axialN, x));
                };
            }
            return (float) ((v - lo) / (hi - lo));
        };
        rocket.classColours = new int[]{0xAEB6C6, 0x8E96A8, 0x5E626C};
        String unit = new String[]{"MPa", "% used", "N m", "N"}[q];
        view.bar(rocket.lut, lo, hi, unit);

        // The bend, enlarged so its largest is 5% of the length at the worst instant of the flight.
        double[] w = r.deflection(f);
        double most = 0, here = 0;
        for (double d : w) here = Math.max(here, Math.abs(d));
        for (int i = 0; i < r.samples.size(); i += Math.max(1, r.samples.size() / 40)) for (double d : r.deflection(r.samples.get(i))) most = Math.max(most, Math.abs(d));
        most = Math.max(most, here);
        double gain = bend.isSelected() && most > 0 ? 0.035 * r.lengthM / most : 0;
        gain = gain > 0 ? Math.min(20000, nice(gain)) : 0;
        float[] wf = new float[w.length];
        for (int i = 0; i < w.length; i++) wf[i] = (float) (w[i] * gain);
        if (gain > 0) {
            for (int i = 0; i < moved.length; i += 3) {
                double x = mesh.xyz[i], dy = lerp(wf, x), sl = (lerp(wf, x + 0.004) - lerp(wf, x - 0.004)) / 0.008;
                moved[i] = (float) (x - sl * mesh.xyz[i + 1]);
                moved[i + 1] = (float) (mesh.xyz[i + 1] + dy);
                moved[i + 2] = mesh.xyz[i + 2];
            }
            rocket.moved = moved;
        } else {
            rocket.moved = null;
        }

        view.layers().clear();
        view.labels().clear();
        view.layers().add(rocket);
        double len = r.lengthM, a = 0.0042 * len / 0.65;
        if (arrows.isSelected()) {
            Shapes sh = new Shapes();
            List<AirframeAnalysis.PartForce> parts = r.forces(f);
            double maxF = 1e-9;
            for (AirframeAnalysis.Sample b : r.samples) for (AirframeAnalysis.PartForce p : r.forces(b)) maxF = Math.max(maxF, Math.abs(p.forceN()));
            for (AirframeAnalysis.PartForce p : parts) {
                double L = 0.17 * len * Math.abs(p.forceN()) / maxF;
                if (Math.abs(p.forceN()) < 0.02 * maxF) continue;
                AirframeAnalysis.Station st = station(p.x());
                double off = (st.outerR > 0 ? st.outerR : radius) + 0.003, mid = lerp(wf, p.x()), dir = p.forceN() >= 0 ? 1 : -1;
                for (int k = 0; k < r.fins.size(); k++) {
                    if (r.fins.get(k).name.equals(p.name())) off = finRoot(k) + r.fins.get(k).spanM[r.fins.get(k).spanM.length - 1] + 0.003;
                }
                // Drawn pushing on the side it comes from.
                sh.arrow(new double[]{p.x(), mid - dir * (off + L), 0}, new double[]{p.x(), mid - dir * off, 0}, a * 0.7, O);
                view.labels().add(new Scene3D.Label(p.x(), mid - dir * (off + L), 0, String.format(Locale.ROOT, "%s %.2f N", p.name(), Math.abs(p.forceN())), new Color(ORANGE)));
            }
            double maxT = 1e-9;
            for (AirframeAnalysis.Sample b : r.samples) maxT = Math.max(maxT, Math.max(b.thrust, b.drag));
            if (f.thrust > 0.02 * maxT) {
                double L = 0.16 * len * f.thrust / maxT, y = lerp(wf, len);
                sh.arrow(new double[]{len + 0.02 * len + L, y, 0}, new double[]{len + 0.02 * len, y, 0}, a, G);
                view.labels().add(new Scene3D.Label(len * 1.02 + L, y, 0, String.format(Locale.ROOT, "Thrust %.1f N", f.thrust), new Color(GREEN)));
            }
            if (f.drag > 0.02 * maxT) {
                double L = 0.16 * len * f.drag / maxT, y = lerp(wf, 0);
                sh.arrow(new double[]{-0.02 * len - L, y, 0}, new double[]{-0.02 * len, y, 0}, a, R);
                view.labels().add(new Scene3D.Label(-0.02 * len - L, y, 0, String.format(Locale.ROOT, "Drag %.1f N", f.drag), new Color(RED)));
            }
            marks(sh, f, wf);
            view.layers().add(sh.layer(PAL, null));
        }
        double al = f.alphaFlightDeg + f.alphaGustDeg;
        view.set(String.format(Locale.ROOT, "%s at t = %.2f s", quantity.getItemAt(q), f.t),
                String.format(Locale.ROOT, "Drag: orbit   Right-drag: pan   Wheel: zoom   Double-click: reset%s",
                        gain > 0 ? String.format(Locale.ROOT, "      Bend drawn %,.0fx (really %.3f mm)", gain, here * 1000) : ""),
                (x, y, z) -> probe(f, x, y, z, wf));
        info.setText(String.format(Locale.ROOT, "t %.2f s   %.1f m/s   angle of attack %.1f deg (flight %.1f + gust %.1f)   thrust %.1f N   drag %.2f N   most bending %.3f N m",
                f.t, f.v, f.alphaRad == 0 ? 0 : al, f.alphaRad == 0 ? 0 : f.alphaFlightDeg, f.alphaGustDeg, f.thrust, f.drag, f.maxBendingNm));
    }

    private String probe(AirframeAnalysis.Sample s, double x, double y, double z, float[] wf) {
        double yy = y - lerp(wf, x), rad = Math.hypot(yy, z);
        if (x < 0 || x > r.lengthM) return null;
        AirframeAnalysis.Station st = station(x);
        if (rad > st.outerR + 0.003) {
            double sf = finStress(s, x, rad);
            return Double.isNaN(sf) ? null : String.format(Locale.ROOT, "Fin, %.0f mm out: %.2f MPa bending (%.1f%% of the allowable with the safety factor)",
                    (rad - st.outerR) * 1000, sf, 100 * r.options.safetyFactor * sf / r.options.finStrengthMPa);
        }
        double w = wallStress(s, x, yy);
        if (Double.isNaN(w)) return null;
        return String.format(Locale.ROOT, "%s, %.0f mm from the nose: %+.2f MPa (%.1f%% used)   M %.3f N m   N %.1f N", st.part, x * 1000, w, used(s, x, yy),
                Math.abs(lerp(s.bendingNm, x)), lerp(s.axialN, x));
    }

    private void marks(Shapes sh, AirframeAnalysis.Sample s, float[] wf) {
        double rr = 0.0022 * r.lengthM / 0.65;
        if (!Double.isNaN(s.cg)) {
            sh.ring(s.cg, wf == null ? 0 : lerp(wf, s.cg), station(s.cg).outerR + 1.5 * rr, rr, B);
            view.labels().add(new Scene3D.Label(s.cg, (wf == null ? 0 : lerp(wf, s.cg)) + station(s.cg).outerR + 2 * rr, 0, String.format(Locale.ROOT, "CG %.0f mm", s.cg * 1000), new Color(BLUE)));
        }
        if (!Double.isNaN(s.cp)) {
            sh.ring(s.cp, wf == null ? 0 : lerp(wf, s.cp), station(s.cp).outerR + 1.5 * rr, rr, V);
            view.labels().add(new Scene3D.Label(s.cp, (wf == null ? 0 : lerp(wf, s.cp)) + station(s.cp).outerR + 2 * rr, 0, String.format(Locale.ROOT, "CP %.0f mm", s.cp * 1000), new Color(VIOLET)));
        }
    }

    // ---------------------------------------------------------------------------------------------- stability

    private void buildStability() {
        boolean burn = when.getSelectedIndex() == 1;
        double[] y = burn ? r.gustBurnout : r.gustRail;
        double ts = burn ? r.burnoutT : r.railExitT;
        view.layers().clear();
        view.labels().clear();
        if (y == null) {
            view.empty("The flight never reached this point.");
            info.setText(" ");
            return;
        }
        AirframeAnalysis.Sample s = null;
        for (AirframeAnalysis.Sample q : r.samples) if (s == null && q.t >= ts && !Double.isNaN(q.zeta)) s = q;
        if (s == null) return;
        double u = Math.max(0, Math.min(y.length - 1.001, clock / span() * (y.length - 1)));
        int i = (int) u;
        double deg = y[i] + (y[i + 1] - y[i]) * (u - i), a0 = y[0];
        // Seen in the wind's frame: the air comes along x, the rocket's nose starts a0 away from it and swings back.
        double th = Math.toRadians(deg), c = Math.cos(th), sn = Math.sin(th), cg = s.cg;
        for (int k = 0; k < moved.length; k += 3) {
            double dx = mesh.xyz[k] - cg, dy = mesh.xyz[k + 1];
            moved[k] = (float) (cg + dx * c + dy * sn);
            moved[k + 1] = (float) (-dx * sn + dy * c);
            moved[k + 2] = mesh.xyz[k + 2];
        }
        rocket.moved = moved;       // the light stays with the rocket through these few degrees, which nobody will see
        view.layers().add(rocket);
        double len = r.lengthM, a = 0.0042 * len / 0.65;
        Shapes sh = new Shapes();
        for (int k = -2; k <= 2; k++) sh.arrow(new double[]{-0.24 * len, k * 0.075 * len, 0}, new double[]{-0.09 * len, k * 0.075 * len, 0}, a * 0.55, W);
        view.labels().add(new Scene3D.Label(-0.24 * len, 0.16 * len, 0, String.format(Locale.ROOT, "Relative wind %.1f m/s", Math.hypot(s.v, r.options.gustMs)), new Color(WHITE)));
        double cpx = cg + (s.cp - cg) * c, cpy = -(s.cp - cg) * sn;
        double f = s.q * r.refAreaM2 * r.cnAlpha * th, f0 = Math.abs(s.q * r.refAreaM2 * r.cnAlpha * Math.toRadians(a0));
        if (f0 > 0 && Math.abs(f) > 0.02 * f0) {
            double L = 0.22 * len * f / f0;
            sh.arrow(new double[]{cpx, cpy, 0}, new double[]{cpx + L * sn, cpy + L * c, 0}, a, O);
            view.labels().add(new Scene3D.Label(cpx + L * sn, cpy + L * c, 0, String.format(Locale.ROOT, "Restoring force %.2f N", Math.abs(f)), new Color(ORANGE)));
        }
        sh.ball(new double[]{cg, 0, station(cg).outerR + a}, 2.2 * a, B);
        sh.ball(new double[]{cpx, cpy, station(s.cp).outerR + a}, 2.2 * a, V);
        view.labels().add(new Scene3D.Label(cg, 0, station(cg).outerR + a, "CG", new Color(BLUE)));
        view.labels().add(new Scene3D.Label(cpx, cpy, station(s.cp).outerR + a, "CP", new Color(VIOLET)));
        view.layers().add(sh.layer(PAL, null));
        view.bar(null, 0, 1, "");
        view.set(String.format(Locale.ROOT, "%.1f m/s side gust %s: %.2f s after it, nose %+.1f deg from the wind", r.options.gustMs, burn ? "at burnout" : "at rail exit", clock, deg), "", null);
        info.setText(String.format(Locale.ROOT, "t+%.2f s   angle %+.2f deg   %.2f Hz   damping ratio %.3f   margin %.2f cal   %.1f m/s", clock, deg, s.fn, s.zeta, s.marginCal, s.v));
    }
}
