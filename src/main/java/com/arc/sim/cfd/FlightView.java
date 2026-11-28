package com.arc.sim.cfd;

import javax.swing.JComponent;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.Locale;
import java.util.Random;

/**
 * The vehicle in flight inside its CFD field: the same smooth heatmap as the flow-field viewer (|U| / U∞, axial
 * velocity, Cp or eddy-viscosity ratio, with contour lines), mirrored about the axis and rotated onto the flight
 * angle, with the rocket drawn at that angle (or the canopy with the rocket hanging below).
 *
 * Between two solved frames on the same mesh the field is blended linearly in time, so the heatmap changes
 * continuously as the launch plays instead of jumping from frame to frame. Tracer particles ride on top, carried by the
 * cell velocity rescaled to the current airspeed and slowed for display; in the boundary layer and wake they also
 * take a random walk with the local eddy viscosity as its diffusivity.
 */
final class FlightView extends JComponent {

    // vehicle
    private BodyProfile rocket;
    private FinSpec fins;
    private double maxAirspeed = 1;

    // what is on screen
    private LaunchStudy.Frame frame;
    private LaunchTrajectory.State state;
    private LaunchTrajectory.Chute chute;
    private boolean chuteOpen;
    private double time;

    private LaunchStudy.Frame next;
    private double blend;

    // options
    boolean heatmap = true, trails = true, tracers = true, contours = true, streamlines = false;
    FlowField.Quantity quantity = FlowField.Quantity.SPEED;

    // tracers, in model coordinates (x along the CFD axis, r signed about it)
    private static final int TRAIL = 7;
    private int n;
    private double[][] tx = new double[0][], tr = new double[0][];
    private double[] age;
    private int[] head;
    private final Random rnd = new Random(7);
    private LaunchStudy.Model tracerModel = LaunchStudy.Model.NONE;
    private FlowField tracerField;

    // scene geometry in model coordinates, refreshed each paint
    private double sceneXc, sceneHalf, scale;
    private double ax, ay, bx, by, cx, cy;

    private Heat heat;
    private BufferedImage heatImage;
    private String heatKey = "";
    private final java.util.Map<LaunchStudy.Frame, float[]> vertexCache = new java.util.IdentityHashMap<>();
    private FlowField.Quantity cachedQuantity;
    private final java.util.Map<LaunchStudy.Frame, java.util.List<double[][]>> lineCache = new java.util.IdentityHashMap<>();

    private long last = System.nanoTime();
    private double zoom = 1;
    private double slowdown = Double.NaN;

    FlightView() {
        setOpaque(true);
        setPreferredSize(new java.awt.Dimension(520, 520));
        addMouseWheelListener(e -> {
            zoom = Math.max(1, Math.min(12, zoom * Math.pow(1.15, -e.getPreciseWheelRotation())));
            repaint();
        });
        addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) {
                    zoom = 1;
                    repaint();
                }
            }
        });
        setToolTipText("Wheel to zoom in on the vehicle, double-click to reset");
        Timer t = new Timer(30, e -> {
            if (isShowing()) step();
            else last = System.nanoTime();
        });
        t.start();
    }

    void setVehicle(BodyProfile body, FinSpec fins, double maxAirspeed) {
        this.rocket = body;
        this.fins = fins;
        this.maxAirspeed = Math.max(1, maxAirspeed);
        frame = null;
        tracerModel = LaunchStudy.Model.NONE;
        tracerField = null;
        heat = null;
        heatImage = null;
        vertexCache.clear();
        lineCache.clear();
        repaint();
    }

    void show(double time, LaunchTrajectory.State s, LaunchStudy.Frame f, LaunchStudy.Frame after,
              LaunchTrajectory.Chute chuteNow, LaunchTrajectory.Chute chuteEver) {
        this.time = time;
        this.state = s;
        this.frame = f;
        // Blend toward the next solved frame when it is the same model on the same mesh.
        boolean same = f != null && after != null && f.field != null && after.field != null
                && f.model == after.model && f.field.mesh == after.field.mesh && after.time > f.time;
        this.next = same ? after : null;
        this.blend = same ? Math.max(0, Math.min(1, (time - f.time) / (after.time - f.time))) : 0;
        this.chuteOpen = chuteNow != null;
        this.chute = chuteNow != null ? chuteNow : chuteEver;
        repaint();
    }

    // ------------------------------------------------------------------------------------------------ scene

    private LaunchStudy.Model model() {
        if (frame == null || frame.field == null) return LaunchStudy.Model.NONE;
        // A body frame stays on screen until the next solved frame; do not draw it once the canopy is out.
        if (frame.model == LaunchStudy.Model.BODY && chuteOpen) return LaunchStudy.Model.NONE;
        return frame.model;
    }

    private boolean canopyScene() {
        return chuteOpen || (frame != null && frame.model == LaunchStudy.Model.CANOPY);
    }

    /** Canopy geometry: shape length, inflated radius, flat diameter; the hanging rocket is drawn below the mouth. */
    private double canopyLength() {
        return frame != null && frame.model == LaunchStudy.Model.CANOPY && frame.shape != null ? frame.shape.length
                : 0.6 * canopyRadius();
    }

    private double canopyRadius() {
        if (frame != null && frame.model == LaunchStudy.Model.CANOPY && frame.shape != null) return frame.shape.maxRadius;
        return chute != null && chute.diameter > 0 ? 0.35 * chute.diameter : 0.15;
    }

    private double lineLength() {
        double d0 = chute != null && chute.diameter > 0 ? chute.diameter : 2 * canopyRadius() / 0.7;
        return 0.9 * d0;
    }

    private void layoutScene(int w, int h) {
        double L = rocket != null ? rocket.length : 1;
        if (canopyScene()) {
            // Canopy about a quarter of the view across and a third of the way down, so its wake has room above;
            // the lines and the hanging rocket run toward the bottom edge.
            double rp = canopyRadius(), lt = canopyLength();
            double s1 = 0.27 * Math.min(w, h) / (2 * rp);
            double x1 = 0.5 * lt - 0.17 * h / s1;
            // Over the last few metres, zoom out to the whole system with the ground in view for the touchdown.
            double alt = state != null && Double.isFinite(state.altitude) ? Math.max(0, state.altitude) : 1e9;
            double bottom = -(lineLength() + 0.08 + (rocket != null ? rocket.length : 1));
            double top = lt + 2 * rp;
            double s2 = Math.min(0.8 * h / (top - bottom + 0.6), 0.8 * w / (6 * rp));
            double x2 = 0.5 * (top + bottom - 0.6);
            double b = Math.max(0, Math.min(1, (5 - alt) / 4));
            b = b * b * (3 - 2 * b);
            scale = s1 + (s2 - s1) * b;
            sceneXc = x1 + (x2 - x1) * b;
            ax = 0;
            ay = -1;                                           // relative wind blows up into the mouth
        } else {
            sceneXc = 0.5 * L;
            scale = 0.62 * Math.min(w, h) / L;
            double th = state != null && Double.isFinite(state.theta) ? state.theta : Math.PI / 2;
            ax = -Math.cos(th);                                // model +x runs nose to tail
            ay = Math.sin(th);
        }
        if (zoom > 1) {
            // Zoom about the vehicle: the rocket's middle, or the canopy.
            double focus = canopyScene() ? 0.5 * canopyLength() : sceneXc;
            scale *= zoom;
            sceneXc = focus;
        }
        bx = -ay;
        by = ax;
        cx = 0.5 * w;
        cy = 0.5 * h;
        sceneHalf = 0.5 * Math.hypot(w, h) / scale + 0.02 * sceneSpan();
    }

    private double sceneSpan() {
        return canopyScene() ? canopyLength() + lineLength() + (rocket != null ? rocket.length : 1) : (rocket != null ? rocket.length : 1);
    }

    private AffineTransform modelToScreen() {
        return new AffineTransform(scale * ax, scale * ay, scale * bx, scale * by,
                cx - scale * sceneXc * ax, cy - scale * sceneXc * ay);
    }

    // ------------------------------------------------------------------------------------------------ tracers

    private double visualSpeed() {
        double u = state != null && Double.isFinite(state.airspeed) ? state.airspeed : 0;
        if (frame != null && frame.model == LaunchStudy.Model.CANOPY) u = Math.max(u, frame.velocity);
        double ref = canopyScene() ? 3.5 * canopyRadius() : (rocket != null ? rocket.length : 1);
        // Divided by the zoom so tracers keep the same speed across the screen when zoomed in.
        return ref * (0.45 + 1.4 * Math.min(1, u / maxAirspeed)) / zoom;
    }

    private void step() {
        long t = System.nanoTime();
        double dt = Math.min(0.06, (t - last) / 1e9);
        last = t;
        int w = getWidth(), h = getHeight();
        if (w < 10 || h < 10) return;
        layoutScene(w, h);
        LaunchStudy.Model m = model();
        FlowField f = m == LaunchStudy.Model.NONE ? null : frame.field;
        if (m != tracerModel) {
            tracerModel = m;
            seedAll(m == LaunchStudy.Model.NONE ? 0 : m == LaunchStudy.Model.CANOPY ? 1000 : 800);
        }
        tracerField = f;
        if (f != null) advance(f, dt);
        repaint();
    }

    private void seedAll(int count) {
        n = count;
        tx = new double[n][TRAIL];
        tr = new double[n][TRAIL];
        age = new double[n];
        head = new int[n];
        for (int k = 0; k < n; k++) spawn(k, true);
    }

    private void spawn(int k, boolean anywhere) {
        double x = anywhere ? sceneXc + (2 * rnd.nextDouble() - 1) * sceneHalf : sceneXc - sceneHalf * (1 + 0.1 * rnd.nextDouble());
        double r = (2 * rnd.nextDouble() - 1) * sceneHalf;
        for (int j = 0; j < TRAIL; j++) {
            tx[k][j] = x;
            tr[k][j] = r;
        }
        head[k] = 0;
        age[k] = anywhere ? rnd.nextDouble() * 3 : 0;
    }

    private BodyProfile solidShape() {
        return frame != null ? frame.shape : null;
    }

    /** Turbulent Schmidt number of a passive dye (Tominaga and Stathopoulos, Atmos. Environ. 2007: 0.7 is typical). */
    static final double SCHMIDT_T = 0.7;

    /** Local flow for a tracer: {u, v, nu_t} at (x, r), with r signed (the lower half is the mirror image). */
    interface Sampler {
        /** Null inside a solid; freestream values outside the mesh. */
        double[] at(double x, double r);
    }

    /**
     * One tracer step of length dtFlow (seconds of flow), the Ito form of turbulent diffusion with eddy diffusivity
     * K = nu_t / Sc_t: dx = (u + grad K) dt + sqrt(2 K) dW. The grad K drift is what keeps an evenly spread dye even
     * where K varies (the well-mixed condition, Thomson 1987); without it tracers pile up where K is small, which is
     * the near-wall layer and the edge of the wake. The gradient is a central difference over gradStep.
     *
     * @return false if the step ends inside a solid
     */
    static boolean tracerStep(double[] xr, Sampler f, double dtFlow, double gradStep, Random rnd) {
        double x = xr[0], r = xr[1];
        double[] q = f.at(x, r);
        if (q == null) return false;
        double K = Math.max(0, q[2]) / SCHMIDT_T;
        double dKx = 0, dKr = 0;
        if (K > 0 || gradStep > 0) {
            double[] xp = f.at(x + gradStep, r), xm = f.at(x - gradStep, r);
            double[] rp = f.at(x, r + gradStep), rm = f.at(x, r - gradStep);
            // One-sided next to a wall (a solid neighbour has no diffusivity to speak of).
            double kxp = xp != null ? Math.max(0, xp[2]) / SCHMIDT_T : K, kxm = xm != null ? Math.max(0, xm[2]) / SCHMIDT_T : K;
            double krp = rp != null ? Math.max(0, rp[2]) / SCHMIDT_T : K, krm = rm != null ? Math.max(0, rm[2]) / SCHMIDT_T : K;
            double wx = (xp != null ? 1 : 0) + (xm != null ? 1 : 0), wr = (rp != null ? 1 : 0) + (rm != null ? 1 : 0);
            dKx = wx > 0 ? (kxp - kxm) / (wx * gradStep) : 0;
            dKr = wr > 0 ? (krp - krm) / (wr * gradStep) : 0;
        }
        double sig = Math.sqrt(2 * K * dtFlow);
        x += (q[0] + dKx) * dtFlow + sig * rnd.nextGaussian();
        r += (q[1] + dKr) * dtFlow + sig * rnd.nextGaussian();
        if (f.at(x, r) == null) return false;
        xr[0] = x;
        xr[1] = r;
        return true;
    }

    private void advance(FlowField f, double dt) {
        double uInf = Math.max(1e-6, f.uInf);
        double vis = visualSpeed();
        double k = vis / uInf;                                // seconds of flow per second on screen
        slowdown = 1 / k;
        int sub = 2;
        double h = dt / sub;
        double grad = 0.002 * sceneSpan();
        Sampler sampler = (x, r) -> {
            double ar = Math.abs(r);
            int c = f.locate(x, ar);
            if (c >= 0) return new double[]{f.u[c], r >= 0 ? f.v[c] : -f.v[c], f.nut != null ? Math.max(0, f.nut[c]) : 0};
            if (isSolid(x, ar)) return null;
            return new double[]{uInf, 0, 0};
        };
        double[] xr = new double[2];
        for (int p = 0; p < n; p++) {
            int i = head[p];
            xr[0] = tx[p][i];
            xr[1] = tr[p][i];
            boolean dead = false;
            for (int s = 0; s < sub && !dead; s++) dead = !tracerStep(xr, sampler, k * h, grad, rnd);
            double x = xr[0], r = xr[1];
            age[p] += dt;
            if (dead || x > sceneXc + sceneHalf || Math.abs(r) > sceneHalf || x < sceneXc - 1.3 * sceneHalf) {
                spawn(p, false);
                continue;
            }
            if (age[p] > 6) {
                spawn(p, true);
                continue;
            }
            int nh = (i + 1) % TRAIL;
            tx[p][nh] = x;
            tr[p][nh] = r;
            head[p] = nh;
        }
    }

    // ------------------------------------------------------------------------------------------------ painting

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        int w = getWidth(), h = getHeight();
        layoutScene(w, h);
        double alt = state != null && Double.isFinite(state.altitude) ? Math.max(0, state.altitude) : 0;
        // Sky darkens a little with altitude; the ground comes into view near the pad and at landing.
        float fade = (float) Math.min(1, alt / 400);
        Color top = blend(new Color(0x5d, 0x8f, 0xc9), new Color(0x1d, 0x3f, 0x77), fade);
        Color bottom = blend(new Color(0xb9, 0xd4, 0xee), new Color(0x57, 0x86, 0xc0), fade);
        AffineTransform at = modelToScreen();
        LaunchStudy.Model m = model();
        boolean field = heatmap && m != LaunchStudy.Model.NONE;
        if (field) {
            double[] range = range();
            int free = colour(freestream(), range);
            g.setColor(new Color(free));
            g.fillRect(0, 0, w, h);
            drawHeat(g, at, range);
        } else {
            g.setPaint(new GradientPaint(0, 0, top, 0, h, bottom));
            g.fillRect(0, 0, w, h);
        }
        if (field && streamlines) drawStreamlines(g, at);
        if (tracers && m != LaunchStudy.Model.NONE) drawTracers(g);
        drawGround(g, alt);
        if (canopyScene()) drawCanopyScene(g, at);
        else drawRocket(g, at, 0, true);
        drawHud(g, w, h, m);
        g.dispose();
    }

    private void drawGround(Graphics2D g, double alt) {
        if (rocket == null) return;
        // The screen centre is the vehicle's altitude; the ground sits that far below the lowest drawn point.
        double below = canopyScene() ? sceneXc + lineLength() + 0.08 + rocket.length : 0.5 * rocket.length * Math.abs(ay);
        double gy = cy + (below + alt) * scale;
        if (gy > getHeight() + 2) return;
        int y = (int) Math.round(gy);
        g.setPaint(new GradientPaint(0, y, new Color(0x5f, 0x7d, 0x3c), 0, getHeight(), new Color(0x3e, 0x52, 0x27)));
        g.fillRect(0, y, getWidth(), Math.max(1, getHeight() - y));
        g.setColor(new Color(0x2c, 0x3a, 0x1b));
        g.drawLine(0, y, getWidth(), y);
    }

    private boolean isSolid(double x, double ar) {
        // The mesh knows the solid cells, including a hollow canopy's thin shell with air inside it.
        if (frame != null && frame.field != null && frame.field.cellAt(x, ar) != -1) return frame.field.solidAt(x, ar);
        BodyProfile solid = solidShape();
        return solid != null && x >= 0 && x <= solid.length && ar <= solid.radius(x) * 1.02 + 1e-6;
    }

    /** Colour range for the quantity, the same as the flow-field viewer. */
    private double[] range() {
        switch (quantity) {
            case SPEED: return new double[]{0, 1.15, 0};
            case AXIAL: return new double[]{-0.4, 1.15, 0};
            case CP: return new double[]{-0.6, 0.6, 1};
            default: {
                double hi = 1;
                for (LaunchStudy.Frame f : new LaunchStudy.Frame[]{frame, next}) {
                    if (f == null || f.field == null) continue;
                    for (int c = 0; c < f.field.mesh.nc; c++)
                        if (!f.field.solid[c]) hi = Math.max(hi, f.field.value(quantity, c));
                }
                return new double[]{0, hi, 0};
            }
        }
    }

    private double freestream() {
        return switch (quantity) {
            case SPEED, AXIAL -> 1;
            case CP -> 0;
            case NUT -> 0.21;      // SA inlet ν̃ = 3ν gives νt = 0.21ν
        };
    }

    private static int colour(double v, double[] range) {
        double t = Math.max(0, Math.min(1, (v - range[0]) / (range[1] - range[0])));
        return (range[2] > 0 ? Colormap.diverging(t) : Colormap.turbo(t)).getRGB();
    }

    private float[] vertices(LaunchStudy.Frame f) {
        if (cachedQuantity != quantity) {
            vertexCache.clear();
            cachedQuantity = quantity;
        }
        return vertexCache.computeIfAbsent(f, k -> FieldView.vertexValues(k.field, quantity));
    }

    private void drawHeat(Graphics2D g, AffineTransform at, double[] range) {
        FlowField f = frame.field;
        int res = (int) Math.max(400, Math.min(1000, 0.7 * Math.hypot(getWidth(), getHeight())));
        // The pixel map (which cell and where in it) is kept until the view moves or grows noticeably.
        if (heat == null || heat.mesh != f.mesh || heat.res != res || Math.abs(heat.half - sceneHalf) > 0.08 * heat.half
                || Math.abs(heat.xc - sceneXc) > 0.08 * heat.half) {
            heat = new Heat(f.mesh, f.solid, sceneXc, 1.05 * sceneHalf, res);
            heatKey = "";
        }
        float[] va = vertices(frame), vb = next != null ? vertices(next) : null;
        String key = System.identityHashCode(heat) + ":" + System.identityHashCode(frame) + ":" + System.identityHashCode(next)
                + ":" + Math.round(blend * 400) + ":" + quantity + ":" + contours + ":" + range[1];
        if (heatImage == null || !key.equals(heatKey)) {
            heatImage = heat.render(va, vb, blend, range[0], range[1], range[2] > 0, contours, freestream());
            heatKey = key;
        }
        AffineTransform img = new AffineTransform(at);
        img.translate(heat.xc - heat.half, -heat.half);
        img.scale(2 * heat.half / heat.res, 2 * heat.half / heat.res);
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.drawImage(heatImage, img, null);
        g2.dispose();
    }

    private void drawStreamlines(Graphics2D g, AffineTransform at) {
        if (frame.shape == null) return;
        java.util.List<double[][]> lines = lineCache.computeIfAbsent(frame, f -> FieldView.traceStreamlines(f.field, f.shape));
        g.setColor(new Color(255, 255, 255, 150));
        g.setStroke(new BasicStroke(1f));
        for (double[][] ln : lines) {
            for (int side = -1; side <= 1; side += 2) {
                Path2D p = new Path2D.Double();
                p.moveTo(ln[0][0], side * ln[0][1]);
                for (int k = 1; k < ln.length; k++) p.lineTo(ln[k][0], side * ln[k][1]);
                g.draw(at.createTransformedShape(p));
            }
        }
    }

    /**
     * A square raster over the meridian plane, mirrored about the axis. Each pixel stores its cell and its
     * bilinear position between that cell's vertices, so a new colouring (another frame, another blend weight,
     * another quantity) costs one pass with no searching.
     */
    static final class Heat {
        final AxiMesh mesh;
        final double xc, half;
        final int res;
        final int[] cell, vertex;
        final float[] ft, fs;

        Heat(AxiMesh m, boolean[] solid, double xc, double half, int res) {
            this.mesh = m;
            this.xc = xc;
            this.half = half;
            this.res = res;
            int n = res * res, nv = m.nj + 1;
            cell = new int[n];
            vertex = new int[n];
            ft = new float[n];
            fs = new float[n];
            for (int ix = 0; ix < res; ix++) {
                double x = xc + half * (2.0 * (ix + 0.5) / res - 1);
                int i = -1;
                double t = 0;
                if (x >= m.xv[0] && x <= m.xv[m.ni]) {
                    int lo = 0, hi = m.ni;
                    while (hi - lo > 1) {
                        int mid = (lo + hi) >>> 1;
                        if (m.xv[mid] <= x) lo = mid; else hi = mid;
                    }
                    i = lo;
                    t = (x - m.xv[i]) / Math.max(m.xv[i + 1] - m.xv[i], 1e-30);
                }
                for (int iy = 0; iy < res; iy++) {
                    int idx = iy * res + ix;
                    cell[idx] = -1;
                    if (i < 0) continue;
                    double r = Math.abs(half * (2.0 * (iy + 0.5) / res - 1));
                    double rTop = m.rv[i][m.nj] + t * (m.rv[i + 1][m.nj] - m.rv[i][m.nj]);
                    if (r > rTop) continue;
                    int jl = 0, jh = m.nj;
                    while (jh - jl > 1) {
                        int mid = (jl + jh) >>> 1;
                        double rm = m.rv[i][mid] + t * (m.rv[i + 1][mid] - m.rv[i][mid]);
                        if (rm <= r) jl = mid; else jh = mid;
                    }
                    int c = m.id(i, jl);
                    if (solid[c]) {
                        cell[idx] = -2;
                        continue;
                    }
                    double r0 = m.rv[i][jl] + t * (m.rv[i + 1][jl] - m.rv[i][jl]);
                    double r1 = m.rv[i][jl + 1] + t * (m.rv[i + 1][jl + 1] - m.rv[i][jl + 1]);
                    cell[idx] = c;
                    vertex[idx] = i * nv + jl;
                    ft[idx] = (float) t;
                    fs[idx] = (float) (r1 > r0 ? Math.max(0, Math.min(1, (r - r0) / (r1 - r0))) : 0);
                }
            }
        }

        private double value(float[] v, int idx, int nv) {
            int b = vertex[idx];
            float v00 = v[b], v10 = v[b + nv], v01 = v[b + 1], v11 = v[b + nv + 1];
            if (Float.isNaN(v00) || Float.isNaN(v10) || Float.isNaN(v01) || Float.isNaN(v11)) {
                double s = 0;
                int k = 0;
                for (float q : new float[]{v00, v10, v01, v11}) if (!Float.isNaN(q)) { s += q; k++; }
                return k == 0 ? Double.NaN : s / k;
            }
            double t = ft[idx], sv = fs[idx];
            return (1 - t) * (1 - sv) * v00 + t * (1 - sv) * v10 + t * sv * v11 + (1 - t) * sv * v01;
        }

        /** Colours the raster from vertex values a, blended toward b (same mesh) by weight beta. */
        BufferedImage render(float[] a, float[] b, double beta, double lo, double hi, boolean diverging,
                             boolean contours, double freeValue) {
            int n = res * res, nv = mesh.nj + 1;
            int[] lut = new int[512];
            for (int k = 0; k < lut.length; k++) {
                double t = k / (lut.length - 1.0);
                lut[k] = (diverging ? Colormap.diverging(t) : Colormap.turbo(t)).getRGB();
            }
            float[] val = new float[n];
            int[] rgb = new int[n];
            for (int idx = 0; idx < n; idx++) {
                int c = cell[idx];
                double v;
                if (c == -2) {
                    val[idx] = Float.NaN;
                    rgb[idx] = 0;                              // body: transparent, drawn on top
                    continue;
                } else if (c == -1) v = freeValue;
                else {
                    v = value(a, idx, nv);
                    if (b != null && beta > 0) v = (1 - beta) * v + beta * value(b, idx, nv);
                    if (Double.isNaN(v)) v = freeValue;
                }
                val[idx] = c == -1 ? Float.NaN : (float) v;     // no contour along the mesh's outer edge
                double tt = (v - lo) / (hi - lo);
                rgb[idx] = lut[(int) Math.round(Math.max(0, Math.min(1, tt)) * (lut.length - 1))];
            }
            if (contours) {
                double step = FieldView.niceStep((hi - lo) / 12);
                for (int y = 0; y < res - 1; y++) {
                    for (int x = 0; x < res - 1; x++) {
                        int idx = y * res + x;
                        float p = val[idx], q = val[idx + 1], r = val[idx + res];
                        if (Float.isNaN(p)) continue;
                        double l = Math.floor(p / step);
                        if ((!Float.isNaN(q) && Math.floor(q / step) != l) || (!Float.isNaN(r) && Math.floor(r / step) != l))
                            rgb[idx] = darken(rgb[idx]);
                    }
                }
            }
            BufferedImage img = new BufferedImage(res, res, BufferedImage.TYPE_INT_ARGB);
            img.setRGB(0, 0, res, res, rgb, 0, res);
            return img;
        }

        private static int darken(int c) {
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            r = (int) (r + (0x10 - r) * 0.55);
            g = (int) (g + (0x10 - g) * 0.55);
            b = (int) (b + (0x18 - b) * 0.55);
            return 0xff000000 | (r << 16) | (g << 8) | b;
        }
    }

    /** Colour for |U| / U∞: white at freestream, blue slower, red faster, saturating at 0.6 and 1.4. */
    static Color deviationColour(double ratio) {
        return Colormap.diverging(0.5 + (ratio - 1) / 0.8);
    }

    private void drawTracers(Graphics2D g) {
        FlowField f = tracerField;
        if (f == null || n == 0) return;
        double uInf = Math.max(1e-6, f.uInf);
        g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int p = 0; p < n; p++) {
            int hd = head[p];
            double x = tx[p][hd], r = tr[p][hd];
            Color base;
            if (heatmap) base = quantity == FlowField.Quantity.CP ? new Color(30, 30, 40) : new Color(255, 255, 255);
            else {
                int c = f.locate(x, Math.abs(r));
                double sp = c >= 0 ? f.speed(c) / uInf : 1;
                base = deviationColour(sp);
            }
            int prevX = sx(x, r), prevY = sy(x, r);
            int segs = trails ? Math.min(TRAIL - 1, (int) (age[p] / 0.03)) : 1;
            for (int s = 1; s <= segs; s++) {
                int j = (hd - s + TRAIL) % TRAIL;
                int qx = sx(tx[p][j], tr[p][j]), qy = sy(tx[p][j], tr[p][j]);
                int a = (int) ((heatmap ? 150 : 230) * (1 - (s - 1) / (double) TRAIL));
                g.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), Math.max(20, a)));
                g.drawLine(prevX, prevY, qx, qy);
                prevX = qx;
                prevY = qy;
            }
            if (!trails) {
                g.setColor(base);
                g.fillOval(sx(x, r) - 1, sy(x, r) - 1, 3, 3);
            }
        }
    }

    private int sx(double x, double r) {
        return (int) Math.round(cx + scale * ((x - sceneXc) * ax + r * bx));
    }

    private int sy(double x, double r) {
        return (int) Math.round(cy + scale * ((x - sceneXc) * ay + r * by));
    }

    /** The rocket in model coordinates with its nose at x0 and its axis along +x, through transform at. */
    private void drawRocket(Graphics2D g, AffineTransform at, double x0, boolean flame) {
        if (rocket == null) return;
        Path2D body = new Path2D.Double();
        double[] xs = rocket.xs(), rs = rocket.rs();
        body.moveTo(x0 + xs[0], rs[0]);
        for (int i = 1; i < xs.length; i++) body.lineTo(x0 + xs[i], rs[i]);
        for (int i = xs.length - 1; i >= 0; i--) body.lineTo(x0 + xs[i], -rs[i]);
        body.closePath();
        Path2D finShape = new Path2D.Double();
        if (fins != null) {
            for (int side : new int[]{1, -1}) {
                double R = fins.bodyRadius > 0 ? fins.bodyRadius : rocket.radius(fins.rootLeadingEdgeX + 0.5 * fins.rootChord);
                double le = x0 + fins.rootLeadingEdgeX;
                finShape.moveTo(le, side * R);
                finShape.lineTo(le + fins.sweep, side * (R + fins.span));
                finShape.lineTo(le + fins.sweep + fins.tipChord, side * (R + fins.span));
                finShape.lineTo(le + fins.rootChord, side * R);
                finShape.closePath();
            }
        }
        if (flame && state != null && state.thrust > 0.5 && !canopyScene()) {
            double L = rocket.length, rb = Math.max(0.6 * rocket.baseRadius, 0.25 * rocket.maxRadius);
            double len = L * (0.25 + 0.12 * rnd.nextDouble()) * Math.min(1.4, 0.4 + state.thrust / 30);
            Path2D fl = new Path2D.Double();
            fl.moveTo(x0 + L, -rb);
            fl.quadTo(x0 + L + 0.45 * len, -1.3 * rb, x0 + L + len, 0);
            fl.quadTo(x0 + L + 0.45 * len, 1.3 * rb, x0 + L, rb);
            fl.closePath();
            Shape s = at.createTransformedShape(fl);
            double[] p0 = {x0 + L, 0}, p1 = {x0 + L + len, 0};
            at.transform(p0, 0, p0, 0, 1);
            at.transform(p1, 0, p1, 0, 1);
            g.setPaint(new GradientPaint((float) p0[0], (float) p0[1], new Color(255, 250, 210, 240),
                    (float) p1[0], (float) p1[1], new Color(255, 110, 20, 0)));
            g.fill(s);
        }
        Shape sb = at.createTransformedShape(body), sf = at.createTransformedShape(finShape);
        // Light from the upper left across the body.
        double[] q0 = {x0, rocket.maxRadius}, q1 = {x0, -rocket.maxRadius};
        at.transform(q0, 0, q0, 0, 1);
        at.transform(q1, 0, q1, 0, 1);
        GradientPaint shade = new GradientPaint((float) q0[0], (float) q0[1], new Color(0xf4, 0xf4, 0xf6),
                (float) q1[0], (float) q1[1], new Color(0x8c, 0x90, 0x9c));
        g.setPaint(new Color(0x3a, 0x3e, 0x48));
        g.fill(sf);
        g.setPaint(shade);
        g.fill(sb);
        g.setStroke(new BasicStroke(1.2f));
        g.setColor(new Color(0x22, 0x24, 0x2a));
        g.draw(sb);
        g.draw(sf);
    }

    private void drawCanopyScene(Graphics2D g, AffineTransform at) {
        double rp = canopyRadius(), lt = canopyLength();
        BodyProfile shape = frame != null && frame.model == LaunchStudy.Model.CANOPY ? frame.shape : null;
        Path2D can = new Path2D.Double();
        if (shape != null) {
            double[] xs = shape.xs(), rs = shape.rs();
            can.moveTo(xs[0], 0);
            for (int i = 0; i < xs.length; i++) can.lineTo(xs[i], rs[i]);
            can.lineTo(xs[xs.length - 1], -rs[rs.length - 1]);
            for (int i = xs.length - 1; i >= 0; i--) can.lineTo(xs[i], -rs[i]);
            can.closePath();
        } else {
            can.moveTo(0, rp);
            can.quadTo(lt * 1.3, rp, lt, 0);
            can.quadTo(lt * 1.3, -rp, 0, -rp);
            can.closePath();
        }
        // Shroud lines from the skirt to the confluence, then the shock cord to the rocket, which hangs nose up.
        double conf = -lineLength();
        g.setStroke(new BasicStroke(1f));
        g.setColor(new Color(0x30, 0x30, 0x38, 200));
        for (double r : new double[]{-rp, -0.45 * rp, 0.45 * rp, rp}) line(g, at, 0, r, conf, 0);
        line(g, at, conf, 0, conf - 0.08, 0);
        if (shape != null && shape.hollow) {
            // A shell open at the mouth: draw the cloth as a band along the outer surface, top and bottom.
            float wpx = (float) Math.max(2.5, 0.03 * rp * scale);
            g.setStroke(new BasicStroke(wpx, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            double[] xs = shape.xs(), rs = shape.rs();
            for (int side = -1; side <= 1; side += 2) {
                Path2D p = new Path2D.Double();
                p.moveTo(xs[0], side * rs[0]);
                for (int i = 1; i < xs.length; i++) p.lineTo(xs[i], side * rs[i]);
                if (rs[rs.length - 1] < 1e-6) p.lineTo(xs[xs.length - 1], 0);
                g.setColor(new Color(0xe8, 0x62, 0x2a));
                g.draw(at.createTransformedShape(p));
            }
            g.setStroke(new BasicStroke(1f));
            if (rocket != null) {
                AffineTransform hang = new AffineTransform(at);
                hang.translate(conf - 0.08, 0);
                hang.scale(-1, 1);
                drawRocket(g, hang, 0, false);
            }
            return;
        }
        Shape s = at.createTransformedShape(can);
        double[] q0 = {0, rp}, q1 = {0, -rp};
        at.transform(q0, 0, q0, 0, 1);
        at.transform(q1, 0, q1, 0, 1);
        g.setPaint(new GradientPaint((float) q0[0], (float) q0[1], new Color(0xff, 0x8a, 0x4c),
                (float) q1[0], (float) q1[1], new Color(0xb3, 0x3a, 0x12)));
        g.fill(s);
        g.setColor(new Color(0x5a, 0x1c, 0x08));
        g.setStroke(new BasicStroke(1.3f));
        g.draw(s);
        if (rocket != null) {
            // Rocket axis along -x (nose toward the canopy): mirror the axis for drawing.
            AffineTransform hang = new AffineTransform(at);
            hang.translate(conf - 0.08, 0);
            hang.scale(-1, 1);
            drawRocket(g, hang, 0, false);
        }
    }

    private void line(Graphics2D g, AffineTransform at, double x0, double r0, double x1, double r1) {
        double[] p = {x0, r0, x1, r1};
        at.transform(p, 0, p, 0, 2);
        g.drawLine((int) Math.round(p[0]), (int) Math.round(p[1]), (int) Math.round(p[2]), (int) Math.round(p[3]));
    }

    private void drawHud(Graphics2D g, int w, int h, LaunchStudy.Model m) {
        g.setFont(getFont().deriveFont(Font.PLAIN, 12f));
        int lh = g.getFontMetrics().getHeight();
        String l1, l2;
        if (state == null) {
            l1 = "Simulate a launch to see the rocket in flight.";
            l2 = "";
        } else {
            l1 = String.format(Locale.ROOT, "t = %5.2f s   %s   altitude %.1f m   airspeed %.1f m/s", time,
                    frame != null ? frame.phase.label : "", state.altitude, state.airspeed);
            if (m == LaunchStudy.Model.NONE) {
                l2 = frame == null ? "Waiting for the first solved frame." : canopyScene() && frame.model != LaunchStudy.Model.CANOPY
                        ? "Canopy open; its frame is still being solved." : "Still air: no flow solved for this frame.";
            } else {
                String src = next != null
                        ? String.format(Locale.ROOT, "Field blended %.0f%% / %.0f%% between the frames at %.2f s and %.2f s",
                                100 * (1 - blend), 100 * blend, frame.time, next.time)
                        : String.format(Locale.ROOT, "Field from the frame at %.2f s", frame.time);
                l2 = String.format(Locale.ROOT, "%s (%s, %.1f m/s)%s.", src,
                        m == LaunchStudy.Model.CANOPY ? "canopy" : "rocket body", frame.field.uInf,
                        tracers ? String.format(Locale.ROOT, "; tracers slowed %.0f× for display", Double.isFinite(slowdown) ? slowdown : 1) : "");
            }
        }
        hudText(g, l1, 10, 8 + lh);
        hudText(g, l2, 10, 8 + 2 * lh);
        if (m != LaunchStudy.Model.NONE) {
            String l3 = canopyScene()
                    ? "Shroud lines and the hanging rocket are drawn for context; the canopy CFD does not include them."
                    : "Fins drawn from the .ork; the axisymmetric CFD carries the body only (fin drag comes from the fast solver).";
            hudText(g, l3, 10, h - 10 - lh);
            if (tracers) hudText(g, "Tracer jitter: turbulent diffusion with K = νt / 0.7, with the ∇K drift that keeps a dye evenly mixed.", 10, h - 10);
            if (heatmap) {
                double[] range = range();
                int bx0 = w - 34, by0 = 40, bh = Math.max(60, h - 110);
                for (int k = 0; k < bh; k++) {
                    double t = 1 - (double) k / bh;
                    g.setColor(range[2] > 0 ? Colormap.diverging(t) : Colormap.turbo(t));
                    g.drawLine(bx0, by0 + k, bx0 + 14, by0 + k);
                }
                g.setColor(new Color(0, 0, 0, 140));
                g.drawRect(bx0, by0, 14, bh);
                g.setFont(getFont().deriveFont(Font.PLAIN, 10f));
                for (double t : PlotPanel.ticks(range[0], range[1], 6)) {
                    int ty = (int) (by0 + bh - (t - range[0]) / (range[1] - range[0]) * bh);
                    String lab = PlotPanel.fmt(t);
                    hudText(g, lab, bx0 - 6 - g.getFontMetrics().stringWidth(lab), ty + 4);
                }
                g.setFont(getFont().deriveFont(Font.PLAIN, 12f));
                String q = quantity.label;
                hudText(g, q, w - 14 - g.getFontMetrics().stringWidth(q), 26);
            } else {
                int bw = 150, bh = 10, x0 = w - bw - 14, y0 = 14;
                for (int i = 0; i < bw; i++) {
                    g.setColor(Colormap.diverging(i / (double) (bw - 1)));
                    g.drawLine(x0 + i, y0, x0 + i, y0 + bh);
                }
                g.setColor(new Color(0, 0, 0, 120));
                g.drawRect(x0, y0, bw, bh);
                hudText(g, "0.6", x0 - 4, y0 + bh + lh);
                hudText(g, "1", x0 + bw / 2 - 3, y0 + bh + lh);
                hudText(g, "1.4", x0 + bw - 16, y0 + bh + lh);
                hudText(g, "tracer speed |U| / U∞", x0 + 8, y0 + bh + 2 * lh);
            }
        }
    }

    private static void hudText(Graphics2D g, String s, int x, int y) {
        if (s == null || s.isEmpty()) return;
        g.setColor(new Color(0, 0, 0, 150));
        g.drawString(s, x + 1, y + 1);
        g.setColor(Color.WHITE);
        g.drawString(s, x, y);
    }

    private static Color blend(Color a, Color b, float t) {
        return new Color((int) (a.getRed() + (b.getRed() - a.getRed()) * t),
                (int) (a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                (int) (a.getBlue() + (b.getBlue() - a.getBlue()) * t));
    }
}
