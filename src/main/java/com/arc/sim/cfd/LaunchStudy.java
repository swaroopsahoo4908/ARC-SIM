package com.arc.sim.cfd;

import com.arc.sim.ProgressListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Live-launch CFD: a quasi-steady RANS solution at every frame of an OpenRocket flight.
 *
 * <p>Frames fall every {@code interval} seconds, at each flight event, and through the canopy opening. Up to parachute
 * deployment the frame solves the axisymmetric body (the CFD tab's finite-volume solver and mesh, with the .ork
 * finish as wall roughness) at that instant's airspeed along the axis and the local air properties, plus the planar
 * fin section, with lugs and buttons from the fast model; under the parachute it solves the inflated canopy at the
 * descent airspeed. Each frame starts from the previous frame of the same model, scaled to the new speed (velocity and
 * pressure by the speed ratio and its square, eddy viscosity by the ratio), and iterates until Cd has settled.
 * Once every frame is solved, the flight is re-flown in 3-DOF with the CFD drag ({@link CfdTrajectory}).
 *
 * <p>Canopy model: the inflated canopy as a thin shell of revolution, open at the mouth, with the relative wind blowing
 * into it, so the air inside the canopy is part of the solution. The crown is a half ellipsoid of depth
 * {@code domeDepth} times the inflated radius, with an optional spill hole at the apex ({@code ventRatio}, its
 * diameter over the flat diameter). The inflated diameter is {@code inflatedRatio} times OpenRocket's (flat) canopy
 * diameter: 0.67 to 0.70 for a flat circular canopy (Knacke, Parachute Recovery Systems Design Manual, NWC TP 6575).
 * The earlier solid-body model (a closed mouth) stays available with {@code canopyShell = false}.
 */
public final class LaunchStudy {

    public enum Phase {
        PAD("On the pad"), RAIL("On the rail"), BOOST("Boost"), COAST("Coast"), DESCENT("Under parachute"),
        FREEFALL("Descent, no canopy"), LANDED("Landing");
        public final String label;

        Phase(String l) {
            label = l;
        }
    }

    public enum Model { NONE, BODY, CANOPY }

    public static final class Config {
        /** Base frame spacing, s. */
        public double interval = 0.25;
        /**
         * Extra frames wherever the airspeed moves fast: between two consecutive frames of the same model the airspeed
         * may change by at most this fraction of the larger one, so a boost that triples the speed in a second gets a
         * frame every few hundredths. 0 turns the rule off.
         */
        public double maxSpeedStep = 0.08;
        /** Points through the canopy fill, as fractions of the fill time (the drag area there is the fraction^j). */
        public double[] openingFractions = {0.5, 0.6, 0.7, 0.8, 0.85, 0.9, 0.95, 1.0};
        /**
         * Solver threads: the rocket body, its fin section and the canopy each run their own warm-started chain, and the
         * canopy frames are split across the threads left over. 0 for every core the app's CPU limit allows.
         */
        public int threads = 0;
        public CfdStudy.Density density = CfdStudy.Density.COARSE;
        public double yPlus = 1.0;
        /**
         * Iteration limits. Every frame stops early once Cd has settled: the mean over the last window differs from
         * the window before by less than the force tolerance, with the continuity residual below its tolerance.
         */
        public int coldIterations = 8000, warmIterations = 2500, canopyWarmIterations = 3000;
        /** Iteration limit for the one cold canopy solution (its wake needs about 21,000 on the coarse mesh). */
        public int canopyColdIterations = 25000;
        public int warmWindow = 100;
        public double warmForceTol = 5e-4, warmContinuityTol = 1e-4;
        /**
         * Every frame must also bring its total x-momentum imbalance below this fraction of its drag. On the canopy the
         * wall Cd settles at 5,000 iterations while the wake still holds 27% of the momentum; the converged C_D0 is
         * 0.779 against 0.786 at that point.
         */
        public double momentumTol = 0.05;
        /** Body wall roughness from the .ork finish (Aupoix-Spalart rough-wall SA); false for a smooth wall. */
        public boolean roughWalls = true;
        /**
         * Scale the body's base drag by {@link #baseAnchor}, the ratio of measured to computed base pressure on a
         * blunt-based body of revolution (see {@link #BASE_MEASURED_CP}). Steady axisymmetric RANS cannot shed the wake's
         * unsteady vortices, which over-predicts the suction on a blunt base. The raw CFD value is kept in each frame.
         */
        public boolean anchorBase = true;
        /** Fin drag from the planar fin-section CFD at every frame (true) or from the fast model (false). */
        public boolean finCfd = true;
        /**
         * Canopy inflation after deployment (Knacke; NSWC TR 86-142): fill time t_f = n D0 / V_s, drag area growing
         * as (t / t_f)^j. n = 8 and j = 6 for a solid-cloth flat circular canopy. Set n = 0 for instant opening.
         */
        public double fillConstant = 8, fillExponent = 6;
        public double inflatedRatio = 0.70, domeDepth = 0.6;
        /** Canopy as a hollow shell open at the mouth (true) or as a closed body of revolution (false). */
        public boolean canopyShell = true;
        /** Spill-hole diameter over the flat (nominal) diameter; 0 for none. */
        public double ventRatio = 0.0;
        /** Below this airspeed a frame shows still air instead of solving. */
        public double minAirspeed = 2.0;
    }

    /**
     * Measured base pressure on a blunt-based body of revolution with a turbulent boundary layer at separation: Rigas,
     * Oxlade, Morgans and Morrison, "Low-dimensional dynamics of a turbulent axisymmetric wake" (J. Fluid Mech. 2014,
     * Imperial College), D = 196.5 mm, L/D = 6.48, Re_D = 1.88e5: a nearly uniform base Cp of about -0.11 to -0.12.
     */
    public static final double BASE_MEASURED_CP = -0.117;

    /**
     * This solver's base Cp on the same body (elliptical 1 D nose, cylinder to L/D = 6.48, Re_D = 1.88e5), meshed with
     * the rocket recipe at each density: -0.240 coarse (converged, 1698 iterations), -0.221 medium (6000 iterations,
     * still drifting under 1%). Fine uses the medium value. The rocket at 4.5 s flies at Re_D = 1.85e5.
     */
    public static double baseCfdCp(CfdStudy.Density d) {
        return d == CfdStudy.Density.COARSE ? -0.240 : -0.221;
    }

    /** Factor on the CFD base drag that anchors it to the measured base pressure. */
    public static double baseAnchor(CfdStudy.Density d) {
        return BASE_MEASURED_CP / baseCfdCp(d);
    }

    public static final class Frame {
        public double time;
        public Phase phase;
        public Model model = Model.NONE;
        /** Flight events that fall on this frame, joined. */
        public String events = "";
        public LaunchTrajectory.State state;
        public FlowField field;
        public BodyProfile shape;
        /** CFD velocity (m/s) and Reynolds number on the body length or canopy diameter. */
        public double velocity, reynolds;
        /** Drag coefficient on OpenRocket's reference: rocket frames, body CFD plus fins and appendages from the fast model. */
        public double cdCfd = Double.NaN, cdBody = Double.NaN, cdFins = Double.NaN;
        /** Canopy frames: drag coefficient on the projected inflated area and on the flat (nominal) area. */
        public double cdProjected = Double.NaN, cdNominal = Double.NaN, cdNominalOpenRocket = Double.NaN;
        public double cdOpenRocket = Double.NaN, dragCfd = Double.NaN, dragOpenRocket = Double.NaN;
        /** Canopy frames: descent rate the CFD canopy drag alone would give at this mass and air density. */
        public double descentRateCfd = Double.NaN;
        /** Canopy frames: inflated fraction of the full drag area (1 once the fill time has passed). */
        public double inflation = 1;
        /**
         * Drag at this time on the 3-DOF re-flight with the CFD drag, N. Through the canopy opening this is the
         * opening load: OpenRocket opens the canopy instantly, so its own airspeed collapses before the fill ends.
         */
        public double dragReflown = Double.NaN, airspeedReflown = Double.NaN;
        /** Total x-momentum imbalance of the body or canopy solution at the end, as a fraction of its drag. */
        public double momentum = Double.NaN;
        /** Rocket frames: body drag split from the wall forces (pressure includes the base), and the raw CFD body Cd. */
        public double cdBodyPressure = Double.NaN, cdBodyViscous = Double.NaN, cdBodyBase = Double.NaN, cdBodyRaw = Double.NaN;
        /** Rocket frames: base drag as the CFD computed it, before any anchoring. */
        public double cdBodyBaseRaw = Double.NaN;
        /** Rocket frames: fin drag from the fin-section CFD (NaN when the fast model is used) and from the fast model. */
        public double cdFinsCfd = Double.NaN, cdFinsFast = Double.NaN, cdAppendages = Double.NaN;
        public int iterations;
        public boolean converged, cold;
        int bodyIterations, finIterations;
        boolean bodyConverged, finConverged;
        /** Change of Cd over the last 100 iterations, relative: how settled the frame is. */
        public double drift = Double.NaN;
        public double seconds;
        public String note = "";
    }

    public interface Listener {
        /**
         * Called as each frame finishes, on whichever solver thread finished it, so frames can arrive out of time
         * order and from several threads at once; index counts finished frames.
         */
        void frame(Frame f, int index, int total);
    }

    public final Config cfg;
    public final LaunchTrajectory tr;
    public final CfdStudy study;
    public final List<Frame> frames = new ArrayList<>();

    public LaunchStudy(Config cfg, LaunchTrajectory tr, CfdStudy study) {
        this.cfg = cfg;
        this.tr = tr;
        this.study = study;
        List<Double> times = new ArrayList<>(schedule(tr, cfg.interval));
        // Extra frames through the canopy opening, which is over in a fraction of a second.
        double td = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.NaN), tf = fillTime();
        if (Double.isFinite(td) && tf > 0.02)
            for (double u : cfg.openingFractions) {
                double t = td + u * tf;
                boolean near = false;
                for (double x : times) near |= Math.abs(x - t) < 0.004;
                if (!near && t < tr.flightTime) times.add(t);
            }
        times.sort(Double::compare);
        refineBySpeed(times);
        for (double t : times) frames.add(plan(t));
        // Each event belongs to the one frame nearest to it (the opening frames all sit close to deployment and apogee).
        for (Frame f : frames) f.events = "";
        double merge = Math.min(0.15, 0.3 * cfg.interval);
        for (LaunchTrajectory.Event e : tr.events) {
            if (e.kind == LaunchTrajectory.Kind.LAUNCH) continue;
            Frame best = null;
            for (Frame f : frames) if (best == null || Math.abs(f.time - e.time) < Math.abs(best.time - e.time)) best = f;
            if (best != null && Math.abs(best.time - e.time) < merge + 1e-9)
                best.events = best.events.isEmpty() ? e.label() : best.events + ", " + e.label();
        }
    }

    /**
     * Splits every gap between two frames of the same model whose airspeeds differ by more than
     * {@link Config#maxSpeedStep} of the larger (or of a quarter of that model's peak airspeed, whichever is more),
     * until none does or the gap is down to 10 ms.
     */
    void refineBySpeed(List<Double> times) {
        if (cfg.maxSpeedStep <= 0) return;
        // The step is relative to the airspeed, but never to less than a quarter of the model's peak: near lift-off
        // the dynamic pressure is a few pascals, and slicing 2 to 10 m/s into 8% steps would spend a dozen solves on it.
        java.util.Map<Model, Double> peak = new java.util.EnumMap<>(Model.class);
        for (double t : times) {
            Frame f = plan(t);
            peak.merge(f.model, f.velocity, Math::max);
        }
        for (int pass = 0; pass < 12; pass++) {
            List<Double> add = new ArrayList<>();
            for (int k = 1; k < times.size(); k++) {
                double a = times.get(k - 1), b = times.get(k);
                if (b - a < 0.02) continue;
                Frame fa = plan(a), fb = plan(b);
                if (fa.model == Model.NONE || fa.model != fb.model) continue;
                double va = fa.velocity, vb = fb.velocity;
                double ref = Math.max(Math.max(va, vb), 0.25 * peak.getOrDefault(fa.model, 0.0));
                if (Math.abs(vb - va) > cfg.maxSpeedStep * ref) add.add(0.5 * (a + b));
            }
            if (add.isEmpty()) return;
            times.addAll(add);
            times.sort(Double::compare);
        }
    }

    // ------------------------------------------------------------------------------------------------ schedule

    /** Frame times: every interval from 0 to touchdown, plus every event; near-duplicates merged into the event. */
    public static List<Double> schedule(LaunchTrajectory tr, double interval) {
        List<double[]> raw = new ArrayList<>();          // {time, isEvent}
        for (double t = 0; t < tr.flightTime - 1e-6; t += interval) raw.add(new double[]{t, 0});
        for (LaunchTrajectory.Event e : tr.events) {
            if (e.kind == LaunchTrajectory.Kind.LAUNCH || e.kind == LaunchTrajectory.Kind.LIFTOFF) continue;
            raw.add(new double[]{e.time, 1});
        }
        raw.add(new double[]{tr.flightTime, 1});
        raw.sort((a, b) -> Double.compare(a[0], b[0]));
        List<Double> out = new ArrayList<>();
        double merge = Math.min(0.15, 0.3 * interval);
        for (int k = 0; k < raw.size(); k++) {
            double[] r = raw.get(k);
            if (!out.isEmpty() && r[0] - out.get(out.size() - 1) < merge) {
                // Keep the event time when a regular tick lands on top of an event.
                if (r[1] > 0) out.set(out.size() - 1, r[0]);
                continue;
            }
            out.add(r[0]);
        }
        return out;
    }

    private Frame plan(double t) {
        Frame f = new Frame();
        f.time = t;
        f.state = tr.state(t);
        double liftoff = tr.timeOf(LaunchTrajectory.Kind.LIFTOFF, 0);
        double rail = tr.timeOf(LaunchTrajectory.Kind.RAIL_CLEAR, liftoff);
        double burnout = tr.timeOf(LaunchTrajectory.Kind.BURNOUT, rail);
        double deploy = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.POSITIVE_INFINITY);
        LaunchTrajectory.Chute chute = tr.chuteAt(t);
        if (t >= tr.flightTime - 1e-6) f.phase = Phase.LANDED;
        else if (t < liftoff - 1e-6) f.phase = Phase.PAD;
        else if (t < rail - 1e-6) f.phase = Phase.RAIL;
        else if (t < burnout - 1e-6) f.phase = Phase.BOOST;
        else if (t < deploy - 1e-6) f.phase = Phase.COAST;
        else f.phase = chute != null ? Phase.DESCENT : Phase.FREEFALL;
        StringBuilder ev = new StringBuilder();
        for (LaunchTrajectory.Event e : tr.events) {
            if (e.kind == LaunchTrajectory.Kind.LAUNCH) continue;
            if (Math.abs(e.time - t) < Math.min(0.15, 0.3 * cfg.interval) + 1e-9) {
                if (ev.length() > 0) ev.append(", ");
                ev.append(e.label());
            }
        }
        f.events = ev.toString();
        double air = Double.isFinite(f.state.airspeed) ? f.state.airspeed : 0;
        double aoa = Double.isFinite(f.state.aoa) ? f.state.aoa : 0;
        switch (f.phase) {
            case PAD -> f.note = "Motor lit, rocket held on the pad: still air.";
            case RAIL, BOOST, COAST -> {
                f.velocity = air * Math.cos(aoa);
                if (f.velocity >= cfg.minAirspeed) f.model = Model.BODY;
                else f.note = "Airspeed below " + cfg.minAirspeed + " m/s: still air.";
                if (f.phase != Phase.COAST && f.model == Model.BODY)
                    f.note = "Motor burning: the CFD has no exhaust plume, so the base carries power-off base drag.";
            }
            case DESCENT, LANDED -> {
                LaunchTrajectory.Chute c = chute != null ? chute : tr.chuteAt(tr.flightTime);
                if (c != null) {
                    f.model = Model.CANOPY;
                    f.velocity = f.phase == Phase.LANDED ? Math.max(air, Math.abs(f.state.vz)) : air;
                } else f.note = "No parachute deployed: no canopy to solve.";
            }
            case FREEFALL -> f.note = "No parachute deployed: no canopy to solve.";
        }
        if (f.model == Model.CANOPY) {
            f.inflation = inflation(t);
            if (f.inflation < 1)
                f.note = String.format(Locale.ROOT, "Canopy opening: %.0f%% of the full drag area (Knacke fill time %.2f s, "
                        + "drag area growing as (t / t_f)^%.0f). The field is the fully open canopy's.", 100 * f.inflation,
                        fillTime(), cfg.fillExponent);
        }
        if (f.model == Model.CANOPY && f.velocity < cfg.minAirspeed) {
            f.model = Model.NONE;
            f.note = "Airspeed below " + cfg.minAirspeed + " m/s: still air.";
        }
        return f;
    }

    // ------------------------------------------------------------------------------------------------ solving

    private AxiMesh bodyMesh, canopyMesh, finMesh;
    private BodyProfile canopyShape;
    private double canopyRp, canopyD0, canopyCd0;

    /** Kinematic viscosity from the state's temperature (Sutherland) and density. */
    static double nu(LaunchTrajectory.State s) {
        double T = Double.isFinite(s.temperature) ? s.temperature : 288.15;
        double rho = Double.isFinite(s.density) && s.density > 0 ? s.density : 1.225;
        double mu = 1.458e-6 * Math.pow(T, 1.5) / (T + 110.4);      // Sutherland, the constant Atmosphere uses
        return mu / rho;
    }

    public void run(Listener listener, ProgressListener progress, Consumer<String> log) throws InterruptedException {
        // Meshes are built once, for the fastest frame of each model, so y+ never exceeds the target.
        double vBody = 0, vCanopy = 0, nuMin = Double.MAX_VALUE;
        for (Frame f : frames) {
            if (f.model == Model.BODY) vBody = Math.max(vBody, f.velocity);
            if (f.model == Model.CANOPY) vCanopy = Math.max(vCanopy, f.velocity);
            if (f.model != Model.NONE) nuMin = Math.min(nuMin, nu(f.state));
        }
        if (vBody > 0) {
            bodyMesh = study.bodyMesh(vBody, nuMin, cfg.density, cfg.yPlus);
            log.accept(String.format(Locale.ROOT, "Body mesh %d x %d cells, first cell for y+ %.1f at %.1f m/s; wall %s.%n",
                    bodyMesh.ni, bodyMesh.nj, cfg.yPlus, vBody, cfg.roughWalls
                            ? String.format(Locale.ROOT, "rough, k_s %.0f µm from the .ork finish", study.finishRoughness * 1e6) : "smooth"));
            if (cfg.finCfd && study.fins != null) {
                finMesh = study.finSectionMesh(study.fins, vBody, nuMin, cfg.density, cfg.yPlus);
                log.accept(String.format(Locale.ROOT, "Fin section mesh %d x %d cells (mean chord %.1f mm, planar).%n",
                        finMesh.ni, finMesh.nj, study.fins.mac() * 1000));
            }
        }
        LaunchTrajectory.Chute chute = tr.chuteAt(tr.flightTime);
        if (vCanopy > 0 && chute != null) {
            buildCanopy(chute, vCanopy, nuMin);
            log.accept(String.format(Locale.ROOT, "Canopy: %s, flat diameter %.0f mm, inflated %.0f mm (ratio %.2f), dome depth "
                            + "%.2f R; mesh %d x %d cells.%n", chute.name, chute.diameter * 1000, 2 * canopyRp * 1000,
                    cfg.inflatedRatio, cfg.domeDepth, canopyMesh.ni, canopyMesh.nj));
        }
        solveAll(listener, progress, log);
        flyTrajectories(log);
    }

    /**
     * Solves the frames on parallel warm-start chains: the rocket body in time order, its fin section in time order,
     * and the canopy as one cold reference solution followed by contiguous blocks of descent frames, each block
     * warm-started from that reference and then from its own previous frame. A rocket frame is finished when both its
     * body and fin solutions are in. With one thread this is the plain sequential order.
     */
    private void solveAll(Listener listener, ProgressListener progress, Consumer<String> log) throws InterruptedException {
        List<Frame> body = new ArrayList<>(), canopy = new ArrayList<>();
        for (Frame f : frames) {
            f.cdOpenRocket = f.state.cd;
            f.dragOpenRocket = f.state.drag;
            if (f.model == Model.BODY) body.add(f);
            else if (f.model == Model.CANOPY) canopy.add(f);
        }
        int n = cfg.threads > 0 ? cfg.threads : com.arc.sim.CpuLimit.threads(Runtime.getRuntime().availableProcessors());
        n = Math.max(1, n);
        int chains = (body.isEmpty() ? 0 : finMesh != null ? 2 : 1) + (canopy.isEmpty() ? 0 : 1);
        int blocks = canopy.size() <= 1 ? 1 : Math.max(1, Math.min(canopy.size() - 1, n - (chains - 1)));
        long total = 0;
        for (int k = 0; k < body.size(); k++) total += (k == 0 ? cfg.coldIterations : cfg.warmIterations) * (finMesh != null ? 3L : 2L) / 2;
        for (int k = 0; k < canopy.size(); k++) total += k == 0 ? cfg.canopyColdIterations : cfg.canopyWarmIterations;
        log.accept(String.format(Locale.ROOT, "%d frames to solve (%d rocket, %d canopy) on %d thread%s%s.%n", body.size() + canopy.size(),
                body.size(), canopy.size(), n, n == 1 ? "" : "s",
                canopy.size() > 1 ? String.format(Locale.ROOT, "; canopy descent in %d block%s after one cold start", blocks, blocks == 1 ? "" : "s") : ""));
        final long tot = Math.max(1, total);
        java.util.concurrent.atomic.AtomicLong itersDone = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicInteger finished = new java.util.concurrent.atomic.AtomicInteger();
        long t0 = System.currentTimeMillis();
        int nFrames = frames.size();
        // Frames without a flow are finished at once.
        for (Frame f : frames)
            if (f.model == Model.NONE) {
                log.accept(describe(f));
                if (listener != null) listener.frame(f, finished.getAndIncrement(), nFrames);
            }
        Object lock = new Object();
        java.util.function.Function<long[], Consumer<FvSolver.Monitor>> monitor = last -> m -> {
            long d = itersDone.addAndGet(Math.max(0, m.iteration - last[0]));
            last[0] = m.iteration;
            if (progress != null) synchronized (lock) {
                double el = (System.currentTimeMillis() - t0) / 1000.0;
                long dd = Math.min(d, tot);
                progress.onProgress(dd, tot, dd > 0 ? el * (tot - dd) / dd : -1);
            }
        };
        java.util.Map<Frame, Integer> parts = new java.util.concurrent.ConcurrentHashMap<>();
        int needed = finMesh != null ? 2 : 1;
        Consumer<Frame> rocketPartDone = f -> {
            if (parts.merge(f, 1, Integer::sum) == needed) {
                finishRocket(f);
                log.accept(describe(f));
                if (listener != null) listener.frame(f, finished.getAndIncrement(), nFrames);
            }
        };
        Consumer<Frame> canopyDone = f -> {
            log.accept(describe(f));
            if (listener != null) listener.frame(f, finished.getAndIncrement(), nFrames);
        };

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(n, r -> {
            Thread t = new Thread(r, "live-launch-solver");
            t.setDaemon(true);
            return t;
        });
        List<java.util.concurrent.Future<?>> futures = java.util.Collections.synchronizedList(new ArrayList<>());
        try {
            if (!body.isEmpty()) futures.add(pool.submit(() -> {
                FvSolver prev = null;
                long[] last = {0};
                for (Frame f : body) {
                    long st = System.currentTimeMillis();
                    last[0] = 0;
                    prev = solveBodyPart(f, prev, monitor.apply(last));
                    f.seconds += (System.currentTimeMillis() - st) / 1000.0;
                    rocketPartDone.accept(f);
                }
                return null;
            }));
            // The rocket chains first: they are the longest, and with few cores the frames then finish in flight order.
            if (finMesh != null && !body.isEmpty()) futures.add(pool.submit(() -> {
                FvSolver prev = null;
                long[] last = {0};
                for (Frame f : body) {
                    long st = System.currentTimeMillis();
                    last[0] = 0;
                    prev = solveFinPart(f, prev, monitor.apply(last));
                    synchronized (f) {
                        f.seconds += (System.currentTimeMillis() - st) / 1000.0;
                    }
                    rocketPartDone.accept(f);
                }
                return null;
            }));
            if (!canopy.isEmpty()) futures.add(pool.submit(() -> {
                long[] last = {0};
                Frame ref = canopy.get(0);
                long st = System.currentTimeMillis();
                FvSolver reference = solveCanopy(ref, null, monitor.apply(last));
                ref.seconds = (System.currentTimeMillis() - st) / 1000.0;
                canopyDone.accept(ref);
                List<Frame> rest = canopy.subList(1, canopy.size());
                for (int bk = 0; bk < blocks; bk++) {
                    int from = rest.size() * bk / blocks, to = rest.size() * (bk + 1) / blocks;
                    if (from >= to) continue;
                    List<Frame> block = rest.subList(from, to);
                    futures.add(pool.submit(() -> {
                        FvSolver prev = reference;
                        long[] lb = {0};
                        for (Frame f : block) {
                            long s0 = System.currentTimeMillis();
                            lb[0] = 0;
                            prev = solveCanopy(f, prev, monitor.apply(lb));
                            f.seconds = (System.currentTimeMillis() - s0) / 1000.0;
                            canopyDone.accept(f);
                        }
                        return null;
                    }));
                }
                return null;
            }));
            // Wait for every chain, including the canopy blocks the reference task adds as it finishes.
            for (int i = 0; ; i++) {
                java.util.concurrent.Future<?> fu;
                synchronized (futures) {
                    if (i >= futures.size()) break;
                    fu = futures.get(i);
                }
                try {
                    fu.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    Throwable c = e.getCause();
                    if (c instanceof InterruptedException ie) throw ie;
                    if (c instanceof RuntimeException re) throw re;
                    throw new RuntimeException(c);
                }
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            throw e;
        } finally {
            pool.shutdownNow();
        }
        log.accept(String.format(Locale.ROOT, "All frames solved in %.1f min.%n", (System.currentTimeMillis() - t0) / 60000.0));
    }

    /** The axisymmetric body solve of a rocket frame, warm-started from {@code prev} (null for a cold start). */
    private FvSolver solveBodyPart(Frame f, FvSolver prev, Consumer<FvSolver.Monitor> mon) throws InterruptedException {
        double nu = nu(f.state);
        boolean cold = prev == null;
        FvSolver.Settings s = study.fvSettings(f.velocity, nu, cold ? cfg.coldIterations : cfg.warmIterations, true,
                study.body.refArea, study.body.length);
        CfdStudy.applyAlgorithm(s);
        if (cfg.roughWalls) s.roughness = study.finishRoughness;
        settle(s, cold);
        FvSolver sol = new FvSolver(bodyMesh, s);
        if (!cold) warm(sol, prev, s);
        sol.solve(mon);
        if (sol.cancelled) throw new InterruptedException("cancelled");
        double[] forces = sol.computeForces(null);
        FastAero.Result r = study.fast(cfg.roughWalls ? study.finishRoughness : 0, true, null).analyse(f.velocity, atmosphere(f.state));
        FlowField field = new FlowField(sol);
        synchronized (f) {
            f.cold = cold;
            f.bodyIterations = sol.history.size();
            f.bodyConverged = sol.converged;
            f.drift = drift(sol);
            f.momentum = sol.momentumImbalanceCd() / Math.max(1e-12, Math.abs(sol.cd));
            f.cdBodyRaw = sol.cd;
            f.cdBodyViscous = sol.cdViscous;
            f.cdBodyBaseRaw = forces[3];
            double k = cfg.anchorBase ? baseAnchor(cfg.density) : 1;
            f.cdBodyBase = k * f.cdBodyBaseRaw;
            f.cdBody = sol.cd - (1 - k) * f.cdBodyBaseRaw;
            f.cdBodyPressure = sol.cdPressure - (1 - k) * f.cdBodyBaseRaw;
            f.cdFinsFast = r.cdFinFriction + r.cdFinPressure;
            f.cdAppendages = r.cdAppendages;
            f.reynolds = f.velocity * study.body.length / nu;
            f.field = field;
            f.shape = study.body;
        }
        return sol;
    }

    /** The planar fin-section solve of a rocket frame, on its own warm-start chain. */
    private FvSolver solveFinPart(Frame f, FvSolver prev, Consumer<FvSolver.Monitor> mon) throws InterruptedException {
        FinSpec fs = study.fins;
        double nu = nu(f.state);
        boolean cold = prev == null;
        FvSolver.Settings sf = study.fvSettings(f.velocity, nu, cold ? cfg.coldIterations * 2 / 3 : cfg.warmIterations / 2,
                true, fs.mac(), fs.mac());
        CfdStudy.finSectionRelaxation(sf, fs);
        if (cfg.roughWalls) sf.roughness = study.finishRoughness;
        settle(sf, cold);
        FvSolver fin = new FvSolver(finMesh, sf);
        if (!cold) warm(fin, prev, sf);
        fin.solve(mon);
        if (fin.cancelled) throw new InterruptedException("cancelled");
        synchronized (f) {
            // Both sides of the section (the mesh models one), per chord; times fin count and planform area.
            f.cdFinsCfd = fs.count * 2 * fin.cd * fs.area() / study.body.refArea;
            f.finIterations = fin.history.size();
            f.finConverged = fin.converged;
        }
        return fin;
    }

    /** Puts a rocket frame together once its body (and fin section, if solved) are in. */
    private void finishRocket(Frame f) {
        synchronized (f) {
            f.iterations = f.bodyIterations + f.finIterations;
            f.converged = f.bodyConverged && (finMesh == null || f.finConverged);
            f.cdFins = (Double.isFinite(f.cdFinsCfd) ? f.cdFinsCfd : f.cdFinsFast) + f.cdAppendages;
            f.cdCfd = f.cdBody + f.cdFins;
            // The CFD flow is the axial component V cos(alpha), and its Cd is on that dynamic pressure.
            double q = 0.5 * f.state.density * f.velocity * f.velocity;
            f.dragCfd = q * f.cdCfd * study.body.refArea;
        }
    }

    /** Convergence controls: the cold frame uses the solver defaults; warm frames a shorter window and looser residual. */
    private void settle(FvSolver.Settings s, boolean cold) {
        s.momentumTol = cfg.momentumTol;
        if (cold) return;
        s.firstOrderIterations = 0;
        s.averageWindow = cfg.warmWindow;
        s.forceTol = cfg.warmForceTol;
        s.continuityTol = cfg.warmContinuityTol;
    }

    private void buildCanopy(LaunchTrajectory.Chute chute, double vMax, double nu) {
        canopyD0 = chute.diameter;
        canopyCd0 = chute.cd;
        double rp = cfg.inflatedRatio * chute.diameter / 2, depth = cfg.domeDepth * rp;
        canopyRp = rp;
        double vent = Math.min(0.9 * rp, cfg.ventRatio * chute.diameter / 2);
        canopyMesh = canopyMesh(rp, depth, vent, cfg.canopyShell, vMax, nu, cfg.density, cfg.yPlus);
        canopyShape = canopyProfile(rp, depth, vent, cfg.canopyShell);
    }

    /** Outer surface of the canopy for drawing: the crown down to the vent edge, or to the axis with no vent. */
    static BodyProfile canopyProfile(double rp, double depth, double vent, boolean shell) {
        double lt = shell ? depth * Math.sqrt(1 - Math.pow(vent / rp, 2)) : depth * Math.sqrt(1 - 0.0625);
        int n = 80;
        double[] xs = new double[n + 1], rs = new double[n + 1];
        for (int i = 0; i <= n; i++) {
            // Cluster points toward the apex, where the crown turns fastest.
            double u = 1 - Math.pow(1 - (double) i / n, 1.6);
            xs[i] = lt * u;
            rs[i] = rp * Math.sqrt(Math.max(0, 1 - (xs[i] / depth) * (xs[i] / depth)));
        }
        BodyProfile b = new BodyProfile(xs, rs);
        b.hollow = shell;
        return b;
    }

    /**
     * Mesh for a canopy of inflated radius rp and crown depth, with the domain and spacings in canopy radii (the
     * mesh spec counts in body lengths, and a canopy is short for its width). With {@code shell} the crown is a thin
     * solid band, at least two percent of the radius and never thinner than about 1.6 cells across its normal, so it
     * is watertight on any mesh; the mouth is open and the air inside is solved. The mesh's body line still follows
     * the outer crown, so the cells hug both faces of the shell.
     */
    static AxiMesh canopyMesh(double rp, double depth, double vent, boolean shell, double vMax, double nu,
                              CfdStudy.Density density, double yPlus) {
        double lt = depth * Math.sqrt(1 - 0.0625);
        AxiMesh.Spec sp = new AxiMesh.Spec();
        sp.profile = x -> rp * Math.sqrt(Math.max(0, 1 - (x / depth) * (x / depth)));
        sp.bodyLength = lt;
        double k = rp / lt;
        sp.upstream = 8 * k;
        sp.wake = 24 * k;
        sp.farField = 10 * k;
        sp.farMaxSpacing = 0.6 * k;
        sp.tipSpacing = 0.004 * k * density.spacing;
        sp.baseSpacing = 0.006 * k * density.spacing;
        sp.shoulderSpacing = 0.004 * k * density.spacing;
        sp.bodyMaxSpacing = 0.03 * k * density.spacing;
        sp.firstCell = CfdStudy.firstCellFor(vMax, nu, 2 * rp, yPlus);
        sp.lowerCells = Math.max(14, density.lower + 4) + (shell ? 12 : 0);
        sp.upperCells = density.upper + 8;
        if (shell) {
            double t = 0.02 * rp;
            sp.solidRule = (x, r, dx, dr, below) -> {
                if (x < 0 || x > depth * 1.001 || r < vent) return false;
                double ex = x / depth, er = r / rp;
                double rho = Math.sqrt(ex * ex + er * er);
                if (rho > 1.0005) return false;
                double gx = x / (depth * depth), gr = r / (rp * rp);
                double g = Math.hypot(gx, gr);
                if (g < 1e-12) return false;
                double inward = (1 - rho) * rho / g;              // distance in from the outer surface
                double need = Math.max(t, 1.6 * (Math.abs(gx / g) * dx + Math.abs(gr / g) * dr));
                return inward <= need;
            };
        }
        return new AxiMesh(sp);
    }

    private FvSolver solveCanopy(Frame f, FvSolver prev, Consumer<FvSolver.Monitor> mon) throws InterruptedException {
        double nu = nu(f.state);
        boolean cold = prev == null;
        FvSolver.Settings s = new FvSolver.Settings();
        s.velocity = f.velocity;
        s.nu = nu;
        s.maxIterations = cold ? cfg.canopyColdIterations : cfg.canopyWarmIterations;
        s.refArea = Math.PI * canopyRp * canopyRp;
        s.refLength = 2 * canopyRp;
        // A blunt face square to the flow needs softer relaxation than the rocket's pointed nose.
        s.relaxU = 0.5;
        s.relaxP = 0.2;
        s.firstOrderIterations = cold ? 600 : 0;
        s.momentumTol = cfg.momentumTol;
        if (!cold) {
            s.averageWindow = cfg.warmWindow;
            s.forceTol = cfg.warmForceTol;
            s.continuityTol = cfg.warmContinuityTol;
        }
        FvSolver sol = new FvSolver(canopyMesh, s);
        if (!cold) warm(sol, prev, s);
        sol.solve(mon);
        if (sol.cancelled) throw new InterruptedException("cancelled");
        f.cold = cold;
        f.iterations = sol.history.size();
        f.converged = sol.converged;
        f.drift = drift(sol);
        f.momentum = sol.momentumImbalanceCd() / Math.max(1e-12, Math.abs(sol.cd));
        f.cdProjected = sol.cd;
        double ratio = canopyRp / (canopyD0 / 2);
        f.cdNominal = sol.cd * ratio * ratio;
        f.cdNominalOpenRocket = canopyCd0;
        double q = 0.5 * f.state.density * f.velocity * f.velocity;
        f.inflation = inflation(f.time);
        f.dragCfd = q * sol.cd * Math.PI * canopyRp * canopyRp * f.inflation;
        double s0 = Math.PI * canopyD0 * canopyD0 / 4;
        double m = Double.isFinite(f.state.mass) ? f.state.mass : 0;
        f.descentRateCfd = m > 0 ? Math.sqrt(2 * m * 9.80665 / (f.state.density * f.cdNominal * s0)) : Double.NaN;
        f.reynolds = f.velocity * 2 * canopyRp / nu;
        f.field = new FlowField(sol);
        f.shape = canopyShape;
        if (f.note.isEmpty())
            f.note = "Relative wind left to right, into the canopy mouth (the rocket is descending; up is to the right).";
        return sol;
    }

    /** OpenRocket's drag flown through the 3-DOF model (checks the model) and the CFD drag flown through it. */
    public CfdTrajectory replay, coupled;

    /**
     * Drag area from the solved frames: before deployment the rocket's CFD Cd interpolated in airspeed across the body
     * frames; from deployment the canopy's CFD Cd on the flat area (interpolated in airspeed across the canopy frames)
     * times the inflated fraction, never below the rocket's own drag area while the canopy fills. Falls back to
     * OpenRocket's Cd where no frame of the right kind was solved.
     */
    public CfdTrajectory.Drag cfdDrag() {
        List<double[]> body = new ArrayList<>(), canopy = new ArrayList<>();
        for (Frame f : frames) {
            if (f.model == Model.BODY && Double.isFinite(f.cdCfd)) body.add(new double[]{f.velocity, f.cdCfd});
            if (f.model == Model.CANOPY && Double.isFinite(f.cdNominal)) canopy.add(new double[]{f.velocity, f.cdNominal});
        }
        double[][] b = table(body), c = table(canopy);
        double td = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.POSITIVE_INFINITY);
        LaunchTrajectory.Chute chute = tr.chuteAt(tr.flightTime);
        double s0 = chute != null ? Math.PI * chute.diameter * chute.diameter / 4 : 0;
        CfdTrajectory.Drag or = CfdTrajectory.openRocket(tr);
        return (t, v) -> {
            double bodyA = b.length > 0 ? interp(b, v) * study.body.refArea : or.cdA(Math.min(t, td - 1e-6), v);
            if (t < td) return bodyA;
            if (c.length == 0 || s0 <= 0) return or.cdA(t, v);
            return Math.max(bodyA * (1 - inflation(t)), interp(c, v) * s0 * inflation(t));
        };
    }

    private static double[][] table(List<double[]> pts) {
        pts.sort((p, q) -> Double.compare(p[0], q[0]));
        return pts.toArray(new double[0][]);
    }

    private static double interp(double[][] tab, double v) {
        if (v <= tab[0][0]) return tab[0][1];
        if (v >= tab[tab.length - 1][0]) return tab[tab.length - 1][1];
        for (int i = 1; i < tab.length; i++)
            if (v <= tab[i][0]) {
                double u = (v - tab[i - 1][0]) / Math.max(1e-9, tab[i][0] - tab[i - 1][0]);
                return tab[i - 1][1] + u * (tab[i][1] - tab[i - 1][1]);
            }
        return tab[tab.length - 1][1];
    }

    /** Flies both 3-DOF trajectories once the frames are solved and logs them against OpenRocket. */
    public void flyTrajectories(Consumer<String> log) {
        replay = CfdTrajectory.fly("OpenRocket Cd, 3-DOF", tr, CfdTrajectory.openRocket(tr));
        coupled = CfdTrajectory.fly("CFD drag, 3-DOF", tr, cfdDrag());
        for (Frame f : frames) {
            double[] p = coupled.at(f.time);
            if (p == null) continue;
            f.airspeedReflown = p[3];
            f.dragReflown = p[4];
        }
        double td = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.NaN), tf = fillTime();
        if (Double.isFinite(td) && tf > 0) {
            StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                    "%nCanopy opening on the re-flight (Knacke fill %.3f s):%n", tf));
            for (Frame f : frames)
                if (f.model == Model.CANOPY && f.time >= td - 1e-9 && f.time <= td + tf + 1e-9)
                    sb.append(String.format(Locale.ROOT, "  t = %6.3f s  %3.0f%% of full drag area  airspeed %5.2f m/s  load %5.1f N%n",
                            f.time, 100 * f.inflation, f.airspeedReflown, f.dragReflown));
            sb.append(String.format(Locale.ROOT, "  peak %.1f N%n", coupled.peakOpeningForce));
            log.accept(sb.toString());
        }
        double orDescent = Double.NaN;
        {
            double from = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, tr.timeOf(LaunchTrajectory.Kind.APOGEE, 0)) + 2;
            from += 0.7 * Math.max(0, tr.flightTime - from);
            double sum = 0;
            int n = 0;
            for (int k = 0; k < tr.t.length; k++) if (tr.t[k] >= from && tr.t[k] < tr.flightTime) {
                sum += -tr.vz[k];
                n++;
            }
            if (n > 0) orDescent = sum / n;
        }
        double orApogeeT = tr.timeOf(LaunchTrajectory.Kind.APOGEE, Double.NaN);
        log.accept(String.format(Locale.ROOT, "%nTrajectory, re-flown in 3-DOF (thrust and mass from OpenRocket):%n"
                        + "                          apogee     at       max airspeed  descent    flight     peak opening%n"
                        + "  OpenRocket (6-DOF)      %6.1f m  %5.2f s   %5.1f m/s     %4.2f m/s  %5.1f s%n"
                        + "  %-22s  %6.1f m  %5.2f s   %5.1f m/s     %4.2f m/s  %5.1f s    %5.1f N%n"
                        + "  %-22s  %6.1f m  %5.2f s   %5.1f m/s     %4.2f m/s  %5.1f s    %5.1f N%n",
                tr.apogee, orApogeeT, max(tr.mach, tr.sos), orDescent, tr.flightTime,
                replay.name, replay.apogee, replay.apogeeTime, replay.maxAirspeed, replay.descentRate, replay.flightTime, replay.peakOpeningForce,
                coupled.name, coupled.apogee, coupled.apogeeTime, coupled.maxAirspeed, coupled.descentRate, coupled.flightTime, coupled.peakOpeningForce));
    }

    private static double max(double[] mach, double[] sos) {
        double m = 0;
        for (int k = 0; k < mach.length; k++) if (Double.isFinite(mach[k] * sos[k])) m = Math.max(m, mach[k] * sos[k]);
        return m;
    }

    /** Knacke fill time for the canopy opening at deployment, s (0 for instant opening). */
    public double fillTime() {
        double td = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.NaN);
        LaunchTrajectory.Chute c = tr.chuteAt(tr.flightTime);
        if (!Double.isFinite(td) || c == null || c.diameter <= 0 || cfg.fillConstant <= 0) return 0;
        double vs = Math.max(1, tr.state(td).airspeed);
        return cfg.fillConstant * c.diameter / vs;
    }

    /** Fraction of the full canopy drag area at time t: (t - t_deploy)^j / t_f^j through the fill, then 1. */
    public double inflation(double t) {
        double td = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.NaN);
        double tf = fillTime();
        if (!Double.isFinite(td) || tf <= 0) return 1;
        double u = (t - td) / tf;
        return u <= 0 ? 0 : u >= 1 ? 1 : Math.pow(u, cfg.fillExponent);
    }

    /** Starts sol from prev's converged fields, scaled to the new freestream. */
    static void warm(FvSolver sol, FvSolver prev, FvSolver.Settings s) {
        double r = s.velocity / prev.s.velocity;
        double ntFloor = s.turbulent ? s.nuTildaInlet * s.nu : 0;
        int n = sol.m.nc;
        for (int c = 0; c < n; c++) {
            if (sol.m.solid[c]) continue;
            sol.u[c] = prev.u[c] * r;
            sol.v[c] = prev.v[c] * r;
            sol.p[c] = prev.p[c] * r * r;
            sol.nuTilda[c] = Math.max(prev.nuTilda[c] * r, ntFloor);
            sol.nut[c] = prev.nut[c] * r;
        }
        for (int f = 0; f < sol.m.nf; f++) sol.flux[f] = prev.flux[f] * r;
    }

    private static double drift(FvSolver s) {
        int n = s.history.size();
        if (n < 120) return Double.NaN;
        double a = s.history.get(n - 1).cd, b = s.history.get(n - 101).cd;
        return Math.abs(a - b) / Math.max(Math.abs(a), 1e-9);
    }

    /**
     * The air OpenRocket flew through at this instant (its temperature and pressure, so the site elevation and the
     * launch-day pressure are in it); ISA at the height above ground if OpenRocket logged neither.
     */
    static Atmosphere atmosphere(LaunchTrajectory.State s) {
        if (Double.isFinite(s.temperature) && Double.isFinite(s.pressure) && s.temperature > 0 && s.pressure > 0)
            return new Atmosphere(s.temperature, s.pressure, true);
        return new Atmosphere(s.altitude, 0);
    }

    public static String describe(Frame f) {
        String head = String.format(Locale.ROOT, "  t = %6.2f s  %-15s %6.1f m  %5.1f m/s", f.time, f.phase.label,
                f.state.altitude, f.state.airspeed);
        String ev = f.events.isEmpty() ? "" : "  [" + f.events + "]";
        return switch (f.model) {
            case BODY -> String.format(Locale.ROOT, "%s  rocket CFD: Cd %.3f (body %.3f: viscous %.3f, base %.3f%s; fins %.3f%s), "
                            + "OpenRocket %.3f; %d it%s%s, momentum imbalance %.1f%% of drag, %.1f s%s%n",
                    head, f.cdCfd, f.cdBody, f.cdBodyViscous, f.cdBodyBase,
                    Math.abs(f.cdBodyBase - f.cdBodyBaseRaw) > 1e-9 ? String.format(Locale.ROOT, " anchored, raw %.3f", f.cdBodyBaseRaw) : "",
                    f.cdFins, Double.isFinite(f.cdFinsCfd) ? " with fin-section CFD" : " fast model", f.cdOpenRocket, f.iterations,
                    f.cold ? " (cold start)" : "", f.converged ? ", converged" : ", at the limit", 100 * f.momentum, f.seconds, ev);
            case CANOPY -> String.format(Locale.ROOT, "%s  canopy CFD: Cd %.3f on the flat area (OpenRocket %.2f), %.2f projected; "
                            + "%scanopy-only descent %.1f m/s; %d it%s, momentum imbalance %.1f%% of drag, %.1f s%s%n", head, f.cdNominal, f.cdNominalOpenRocket,
                    f.cdProjected, f.inflation < 1 ? String.format(Locale.ROOT, "opening, %.0f%% of full drag area, %.1f N; ",
                            100 * f.inflation, f.dragCfd) : "",
                    f.descentRateCfd, f.iterations, f.converged ? ", converged" : ", at the limit", 100 * f.momentum, f.seconds, ev);
            default -> String.format(Locale.ROOT, "%s  %s%s%n", head, f.note, ev);
        };
    }

    // ------------------------------------------------------------------------------------------------ CSV

    public String csv() {
        StringBuilder sb = new StringBuilder();
        sb.append("# ARC-SIM live launch CFD: ").append(study.orkFile.getName()).append(String.format(Locale.ROOT,
                ", apogee %.1f m, flight %.1f s, touchdown %.2f m/s%n", tr.apogee, tr.flightTime, tr.groundSpeed));
        sb.append("time_s,phase,events,altitude_m,downrange_m,airspeed_m_s,mach,aoa_deg,model,cfd_velocity_m_s,reynolds,"
                + "cd_cfd,cd_body,cd_fins,cd_openrocket,drag_cfd_N,drag_openrocket_N,canopy_cd_projected,canopy_cd_nominal,"
                + "canopy_cd_openrocket,descent_rate_cfd_m_s,iterations,converged,drift,cd_body_viscous,cd_body_base,"
                + "cd_body_base_raw,cd_fins_cfd,cd_fins_fast,cd_appendages,canopy_inflation\n");
        for (Frame f : frames) {
            LaunchTrajectory.State s = f.state;
            sb.append(String.format(Locale.ROOT, "%.3f,%s,\"%s\",%.2f,%.2f,%.3f,%.4f,%.2f,%s,%.3f,%.0f,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%d,%d,%s,%s,%s,%s,%s,%s,%s,%s%n",
                    f.time, f.phase.name(), f.events, s.altitude, s.downrange, s.airspeed, s.mach,
                    Double.isFinite(s.aoa) ? Math.toDegrees(s.aoa) : Double.NaN, f.model.name(), f.velocity, f.reynolds,
                    n(f.cdCfd), n(f.cdBody), n(f.cdFins), n(f.cdOpenRocket), n(f.dragCfd), n(f.dragOpenRocket),
                    n(f.cdProjected), n(f.cdNominal), n(f.cdNominalOpenRocket), n(f.descentRateCfd), f.iterations,
                    f.converged ? 1 : 0, n(f.drift), n(f.cdBodyViscous), n(f.cdBodyBase), n(f.cdBodyBaseRaw), n(f.cdFinsCfd),
                    n(f.cdFinsFast), n(f.cdAppendages), f.model == Model.CANOPY ? n(f.inflation) : ""));
        }
        if (coupled != null) {
            sb.append("\n# 3-DOF re-flight with the CFD drag: time_s,altitude_m,downrange_m,airspeed_m_s,drag_N,vz_m_s\n");
            for (double[] p : coupled.samples)
                sb.append(String.format(Locale.ROOT, "%.3f,%.3f,%.3f,%.3f,%.4f,%.3f%n", p[0], p[1], p[2], p[3], p[4], p[5]));
        }
        return sb.toString();
    }

    private static String n(double v) {
        return Double.isFinite(v) ? String.format(Locale.ROOT, "%.5f", v) : "";
    }
}
