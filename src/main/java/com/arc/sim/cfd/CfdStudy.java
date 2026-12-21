package com.arc.sim.cfd;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.LaunchSite;
import com.arc.sim.ProgressListener;
import com.arc.sim.RocketGeometryExtractor;
import com.arc.sim.SimRunner;
import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.file.GeneralRocketSaver;
import info.openrocket.core.masscalc.MassCalculator;
import info.openrocket.core.masscalc.RigidBody;
import info.openrocket.core.motor.Motor;
import info.openrocket.core.motor.MotorConfiguration;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.ExternalComponent;
import info.openrocket.core.rocketcomponent.FlightConfiguration;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.rocketcomponent.TrapezoidFinSet;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Everything the CFD tab does with one rocket: geometry, mass properties and motor from the .ork, the fast solver,
 * the finite-volume solver (body plus fin section), a 1-DOF apogee estimate from the CFD drag curve, fin sweeps,
 * and OpenFOAM case export.
 */
public final class CfdStudy {

    public final File orkFile;
    public final OpenRocketDocument doc;
    public final Rocket rocket;
    public final RocketGeometryExtractor.Geometry geometry;
    public final BodyProfile body;
    public final FinSpec fins;
    public final double finishRoughness;
    public final double launchMass, launchCg, burnoutMass, burnoutCg;
    public final String motorName;
    private final ThrustCurveMotor motor;
    private final double finSetMass, finSetCgX;
    public final List<double[]> appendages = new ArrayList<>();

    public CfdStudy(File ork) throws Exception {
        orkFile = ork;
        SimRunner runner = new SimRunner(ork);
        runner.setCalibration(null); // CFD checks OpenRocket's own drag
        doc = runner.getDocument();
        rocket = doc.getRocket();
        geometry = RocketGeometryExtractor.extract(rocket);
        if (geometry.bodies.isEmpty()) throw new IllegalArgumentException("the rocket has no body sections");
        body = BodyProfile.of(geometry);
        fins = geometry.fins.isEmpty() ? null : FinSpec.of(geometry.fins.get(0));
        double ks = 0;
        TrapezoidFinSet finSet = null;
        for (RocketComponent c : rocket) {
            if (c instanceof ExternalComponent) {
                try {
                    ks = Math.max(ks, ((ExternalComponent) c).getFinish().getRoughnessSize());
                } catch (Throwable ignored) {
                }
            }
            if (c instanceof TrapezoidFinSet && finSet == null) finSet = (TrapezoidFinSet) c;
        }
        finishRoughness = ks > 0 ? ks : 60e-6;
        if (fins != null && finSet != null) {
            fins.thickness = finSet.getThickness() > 0 ? finSet.getThickness() : fins.thickness;
            fins.roundedLeadingEdge = finSet.getCrossSection() != info.openrocket.core.rocketcomponent.FinSet.CrossSection.SQUARE;
            finSetMass = finSet.getMass();
            finSetCgX = fins.rootLeadingEdgeX + finCentroid(fins);
        } else {
            finSetMass = 0;
            finSetCgX = 0;
        }
        for (RocketGeometryExtractor.AppendageShape a : geometry.appendages) {
            // Frontal area seen by the flow: a rail button is height x diameter; a launch lug is its tube cross-section.
            double frontal = a.kind == RocketGeometryExtractor.AppendageKind.LAUNCH_LUG
                    ? Math.PI / 4 * a.protrusionHeight * a.protrusionHeight
                    : a.protrusionHeight * a.lengthAlongAxis;
            appendages.add(new double[]{a.xCenter, a.protrusionHeight, frontal});
        }
        FlightConfiguration config = rocket.getSelectedConfiguration();
        RigidBody launch = MassCalculator.calculateLaunch(config);
        RigidBody burnout = MassCalculator.calculateBurnout(config);
        launchMass = launch.getMass();
        launchCg = launch.getCM().x;
        burnoutMass = burnout.getMass();
        burnoutCg = burnout.getCM().x;
        ThrustCurveMotor m = null;
        String name = "none";
        for (MotorConfiguration mc : config.getActiveMotors()) {
            Motor mo = mc.getMotor();
            if (mo instanceof ThrustCurveMotor) {
                m = (ThrustCurveMotor) mo;
                name = mo.getDesignation();
                break;
            }
        }
        motor = m;
        motorName = name;
    }

    public String summary() {
        return String.format(Locale.ROOT, "%s: length %.1f mm, diameter %.1f mm, %s; motor %s; launch mass %.1f g (CG %.1f mm), "
                        + "burnout %.1f g (CG %.1f mm); surface roughness %.0f µm",
                orkFile.getName(), body.length * 1000, 2 * body.maxRadius * 1000, fins == null ? "no fins" : fins.toString(),
                motorName, launchMass * 1000, launchCg * 1000, burnoutMass * 1000, burnoutCg * 1000, finishRoughness * 1e6);
    }

    // --------------------------------------------------------------------------------------------- fast solver

    private FastAero panelCache;

    public synchronized FastAero fast(double roughness, boolean tripped, FinSpec finOverride) {
        FastAero.Options o = new FastAero.Options();
        o.roughness = roughness;
        o.trippedAtNose = tripped;
        if (panelCache == null) panelCache = new FastAero(body, fins, appendages, o);
        return panelCache.with(finOverride != null ? finOverride : fins, o);
    }

    /** Cd versus Mach at the given site conditions: rows of {mach, cd, bodyFriction, base, finFriction, finPressure}. */
    public static List<double[]> dragCurve(FastAero fa, Atmosphere atm, double machMax, int n) {
        List<double[]> rows = new ArrayList<>();
        for (int k = 0; k <= n; k++) {
            double mach = Math.max(0.02, machMax * k / n);
            FastAero.Result r = fa.analyse(mach * atm.speedOfSound, atm);
            rows.add(new double[]{mach, r.cd, r.cdBodyFriction, r.cdBase, r.cdFinFriction, r.cdFinPressure + r.cdAppendages,
                    r.cnAlpha, r.xcp});
        }
        return rows;
    }

    // --------------------------------------------------------------------------------------------- finite volume

    public enum Density {
        COARSE(16, 56, 1.6), MEDIUM(24, 80, 1.0), FINE(32, 108, 0.7);
        final int lower, upper;
        final double spacing;

        Density(int lower, int upper, double spacing) {
            this.lower = lower;
            this.upper = upper;
            this.spacing = spacing;
        }

        @Override
        public String toString() {
            return name().charAt(0) + name().substring(1).toLowerCase(Locale.ROOT);
        }
    }

    /** First cell height for a target y+ from a flat-plate skin-friction estimate. */
    public static double firstCellFor(double velocity, double nu, double length, double yPlus) {
        double re = velocity * length / nu;
        double cf = 0.026 * Math.pow(re, -1 / 7.0);
        double ut = velocity * Math.sqrt(cf / 2);
        return yPlus * nu / ut;
    }

    public AxiMesh bodyMesh(double velocity, double nu, Density d, double yPlus) {
        return bodyMeshFor(body, velocity, nu, d, yPlus);
    }

    /** The rocket-body mesh recipe for any body of revolution (also used by the validation cases). */
    public static AxiMesh bodyMeshFor(BodyProfile body, double velocity, double nu, Density d, double yPlus) {
        AxiMesh.Spec sp = new AxiMesh.Spec();
        sp.profile = body::radius;
        sp.bodyLength = body.length;
        sp.clusterX.addAll(body.joints);
        sp.firstCell = firstCellFor(velocity, nu, body.length, yPlus);
        sp.lowerCells = d.lower;
        sp.upperCells = d.upper;
        sp.tipSpacing *= d.spacing;
        sp.baseSpacing *= d.spacing;
        sp.shoulderSpacing *= d.spacing;
        sp.bodyMaxSpacing *= d.spacing;
        return new AxiMesh(sp);
    }

    /** Planar mesh around the upper half of the fin section at the mean aerodynamic chord. */
    public AxiMesh finSectionMesh(FinSpec f, double velocity, double nu, Density d, double yPlus) {
        return finSectionMeshFor(f, velocity, nu, d, yPlus);
    }

    /** Planar mesh of the fin section at the mean aerodynamic chord (upper half, symmetric about the chord line). */
    public static AxiMesh finSectionMeshFor(FinSpec f, double velocity, double nu, Density d, double yPlus) {
        double c = f.mac();
        AxiMesh.Spec sp = new AxiMesh.Spec();
        sp.axisymmetric = false;
        sp.profile = x -> f.halfThickness(Math.max(0, Math.min(1, x / c)), c);
        sp.bodyLength = c;
        sp.upstream = 1.5;
        sp.wake = 3.0;
        sp.farField = 2.0;
        sp.firstCell = firstCellFor(velocity, nu, c, yPlus);
        sp.lowerCells = Math.max(10, d.lower - 6);
        sp.upperCells = d.upper - 10;
        sp.clusterX.add(f.flatFraction * c);
        // The leading edge is a circle of radius t/2 (1.5 mm on a 3 mm fin): the first columns must be a small fraction
        // of that radius, or the stagnation pressure lands on one near-vertical face and the section carries a
        // spurious pressure drag. Refining from 0.234 mm to 0.004 mm on CSWARCMOD1E's fin took the per-side Cd from
        // 0.0117 to 0.0072 and the peak Cp from 1.35 to 1.02 (it cannot exceed 1); 1.6e-3 radii per spacing unit is the
        // finest of those steps.
        double leRadius = 0.5 * f.thickness / c;
        sp.tipSpacing = Math.min(1.5e-3, 1.6e-3 * leRadius) * d.spacing;
        sp.baseSpacing = 2e-3 * d.spacing;
        sp.bodyMaxSpacing = 1.2e-2 * d.spacing;
        sp.farMaxSpacing = 0.15;
        return new AxiMesh(sp);
    }

    public FvSolver.Settings fvSettings(double velocity, double nu, int maxIterations, boolean turbulent, double refArea,
                                        double refLength) {
        FvSolver.Settings s = new FvSolver.Settings();
        s.velocity = velocity;
        s.nu = nu;
        s.maxIterations = maxIterations;
        s.turbulent = turbulent;
        s.refArea = refArea;
        s.refLength = refLength;
        applyWeb(s);
        return s;
    }

    /** Web runs (Resolution): stop once the last four 300-iteration windows of Cd agree to 0.1%. */
    static void applyWeb(FvSolver.Settings s) {
        if (!com.arc.sim.Resolution.fastCfd()) return;
        s.settledTol = 0.001;
        s.projectedContinuityTol = 1e-4;
    }

    /**
     * Web runs: a quick solve on a coarser mesh of the same body, to start the real one from. It stops once its Cd
     * is projected within 0.5% of its own final value; the fine solve then only has to refine, not grow the wake.
     */
    private FvSolver warmUp(AxiMesh coarse, double velocity, double nu, int maxIterations, boolean secondOrder,
                            double roughness, Consumer<String> log, java.util.function.IntConsumer progress) {
        return warmUp(coarse, null, velocity, nu, maxIterations, secondOrder, roughness, log, progress);
    }

    private FvSolver warmUp(AxiMesh coarse, FvSolver from, double velocity, double nu, int maxIterations, boolean secondOrder,
                            double roughness, Consumer<String> log, java.util.function.IntConsumer progress) {
        FvSolver.Settings cs = fvSettings(velocity, nu, maxIterations, true, body.refArea, body.length);
        cs.secondOrder = secondOrder;
        cs.roughness = roughness;
        applyAlgorithm(cs);
        cs.settledTol = Double.NaN;
        cs.projectedTol = 0.005;
        FvSolver w = new FvSolver(coarse, cs);
        if (from != null) w.startFrom(from);
        long t0 = System.currentTimeMillis();
        w.solve(mon -> {
            if (progress != null) progress.accept(mon.iteration);
        });
        log.accept(String.format(Locale.ROOT, "Warm start: %d x %d mesh, %d iterations (%.0f s), Cd %.4f.%n",
                coarse.ni, coarse.nj, w.history.size(), (System.currentTimeMillis() - t0) / 1000.0, w.cd));
        return w;
    }

    /** OpenRocket's own Cd (Barrowman, zero angle of attack, base drag included as in coast) at this speed and air. */
    public double openRocketCd(double velocity, Atmosphere atm) {
        info.openrocket.core.rocketcomponent.FlightConfiguration cfg = rocket.getSelectedConfiguration();
        info.openrocket.core.aerodynamics.FlightConditions fc = new info.openrocket.core.aerodynamics.FlightConditions(cfg);
        fc.setAtmosphericConditions(new info.openrocket.core.models.atmosphere.AtmosphericConditions(atm.temperature, atm.pressure));
        fc.setVelocity(velocity);
        fc.setAOA(0);
        return new info.openrocket.core.aerodynamics.BarrowmanCalculator()
                .getAerodynamicForces(cfg, fc, new info.openrocket.core.logging.WarningSet()).getCD();
    }

    /**
     * Saves a finite-volume Cd as the rocket's CFD drag at this speed (beside the .ork, with any flight-log fit), so
     * every engine's flights scale OpenRocket's drag by CFD / OpenRocket at their Mach. Returns the factor.
     */
    public double useDragInFlights(double velocity, Atmosphere atm, double cdCfd) throws java.io.IOException {
        double cdOr = openRocketCd(velocity, atm);
        if (!(cdOr > 0) || !(cdCfd > 0)) throw new IllegalStateException("no drag to compare");
        com.arc.sim.FlightCal cal = com.arc.sim.FlightCal.find(orkFile);
        if (cal == null) cal = new com.arc.sim.FlightCal(1, 1, null);
        cal.putCfdDrag(velocity / atm.speedOfSound, cdCfd, cdOr, velocity);
        cal.save(orkFile);
        return cdCfd / cdOr;
    }

    /** Result of a mesh-convergence study: Cd on three meshes, the extrapolated Cd and its error band. */
    public static final class MeshStudy implements java.io.Serializable {
        public double[] cd = new double[3];       // coarse, medium, fine
        public long[] cells = new long[3];        // fluid cells, body mesh
        public double order = Double.NaN, cdExtrapolated = Double.NaN, gciFinePct = Double.NaN;
        public boolean oscillating;

        /** Richardson extrapolation and GCI from cd and cells (Celik et al. 2008: 1 = fine, 2 = medium, 3 = coarse). */
        public void extrapolate() {
            double f1 = cd[2], f2 = cd[1], f3 = cd[0];
            double r21 = Math.sqrt((double) cells[2] / cells[1]), r32 = Math.sqrt((double) cells[1] / cells[0]);
            double e21 = f2 - f1, e32 = f3 - f2;
            if (e21 == 0 || e32 / e21 <= 0) {
                oscillating = true;
                double hi = Math.max(f1, Math.max(f2, f3)), lo = Math.min(f1, Math.min(f2, f3));
                gciFinePct = 100 * (hi - lo) / 2 / Math.abs(f1);
            } else {
                double sgn = Math.signum(e32 / e21), p = 2;
                for (int it = 0; it < 100; it++) {
                    double q = Math.log((Math.pow(r21, p) - sgn) / (Math.pow(r32, p) - sgn));
                    double pn = Math.abs(Math.log(Math.abs(e32 / e21)) + q) / Math.log(r21);
                    if (Math.abs(pn - p) < 1e-8) {
                        p = pn;
                        break;
                    }
                    p = pn;
                }
                order = p;
                double r21p = Math.pow(r21, p);
                cdExtrapolated = (r21p * f1 - f2) / (r21p - 1);
                gciFinePct = 100 * 1.25 * Math.abs((f1 - f2) / f1) / (r21p - 1);
            }
        }

        public String summary() {
            StringBuilder b = new StringBuilder(String.format(Locale.ROOT,
                    "Cd coarse %.4f (%,d cells), medium %.4f (%,d), fine %.4f (%,d). ", cd[0], cells[0], cd[1], cells[1], cd[2], cells[2]));
            if (oscillating) b.append("The three meshes don't converge monotonically, so no extrapolation; take the spread, ")
                    .append(String.format(Locale.ROOT, "+/-%.1f%%, as the mesh error.", gciFinePct));
            else b.append(String.format(Locale.ROOT, "Apparent order %.2f; extrapolated to zero cell size Cd %.4f; fine-mesh Cd "
                    + "%.4f +/- %.1f%% (GCI, safety factor 1.25).", order, cdExtrapolated, cd[2], gciFinePct));
            return b.toString();
        }
    }

    /**
     * Mesh study (2D): the body and fin section on the coarse, medium and fine meshes with the fast solver (each warm
     * started), then Richardson extrapolation and the grid convergence index by Celik et al., "Procedure for
     * Estimation and Reporting of Uncertainty Due to Discretization in CFD Applications", J. Fluids Eng. 130 (2008),
     * with the refinement ratios taken from the fluid cell counts.
     */
    public MeshStudy runMeshStudy2d(double velocity, Atmosphere atm, double yPlus, int maxIterations, boolean secondOrder,
                                    double roughness, Consumer<String> log, ProgressListener progress) throws Exception {
        MeshStudy ms = new MeshStudy();
        Density[] ds = {Density.COARSE, Density.MEDIUM, Density.FINE};
        for (int k = 0; k < 3; k++) {
            final int kk = k;
            log.accept(String.format(Locale.ROOT, "Mesh study: %s mesh.%n", ds[k].name().toLowerCase(Locale.ROOT)));
            ProgressListener pk = progress == null ? null : (p, t, e) -> progress.onProgress(kk * 1000 + (int) (1000.0 * p / Math.max(1, t)), 3000, e);
            FvRun r = com.arc.sim.Resolution.with(true, () -> runFiniteVolume(velocity, atm, ds[kk], yPlus, maxIterations, secondOrder,
                    roughness, null, log, pk, null));
            ms.cd[k] = r.cd;
            ms.cells[k] = r.bodySolver.m.fluidCells();
        }
        ms.extrapolate();
        log.accept("Mesh study: " + ms.summary() + "\n");
        return ms;
    }

    private String orkHashCache;

    /** The rocket file's content hash, for the CFD cache. */
    String orkHash() {
        if (orkHashCache == null) orkHashCache = orkFile == null ? "none" : CfdCache.fileHash(orkFile);
        return orkHashCache;
    }

    /** Starts the 2D body from the nearest stored flow of this rocket and mesh family, if there is one. */
    private boolean startFromStored2d(FvSolver solver, String family, double velocity, Density density, double yPlus,
                                      Consumer<String> log) {
        CfdCache.Field f = CfdCache.nearest(family, velocity, 0);
        if (f == null || f.arrays.length < 5) return false;
        double oldNu = f.arrays[4][0];
        AxiMesh om = bodyMesh(f.velocity, oldNu, density, yPlus);
        if (om.ni != f.ni || om.nj != f.nj) return false;
        FvSolver old = new FvSolver(om, fvSettings(f.velocity, oldNu, 1, true, body.refArea, body.length));
        CfdCache.copy(f.arrays[0], old.u, 1);
        CfdCache.copy(f.arrays[1], old.v, 1);
        CfdCache.copy(f.arrays[2], old.p, 1);
        CfdCache.copy(f.arrays[3], old.nuTilda, 1);
        solver.startFrom(old, velocity / f.velocity);
        log.accept(String.format(Locale.ROOT, "Warm start: the stored body flow at %.1f m/s (same rocket and mesh).%n", f.velocity));
        return true;
    }

    private static Density coarser(Density d) {
        return d == Density.FINE ? Density.MEDIUM : Density.COARSE;
    }

    /** Result of a finite-volume run of body and fin section. */
    public static final class FvRun implements java.io.Serializable {
        /** Not sent back from a worker (the panel only needs the field and the numbers). */
        public transient FvSolver bodySolver, finSolver;
        public FlowField field;
        public double cdBody, cdBodyPressure, cdBodyViscous, cdBodyBase, cdFins, cdAppendages, cd;
        public double finSectionCd;   // per unit span, both sides, referenced to the chord
        public int bodyIterations, finIterations;
        public boolean bodyConverged, finConverged;
        public double maxYPlus;
        public List<double[]> surface;
        public double seconds;
        public File caseDir;
    }

    /**
     * Writes the OpenFOAM case for the body, reads the controls back from it (so edits to the dictionaries are
     * honoured), runs the axisymmetric body and then the planar fin section.
     */
    public FvRun runFiniteVolume(double velocity, Atmosphere atm, Density density, double yPlus, int maxIterations,
                                 boolean secondOrder, double roughness, File caseDir, Consumer<String> log, ProgressListener progress,
                                 Consumer<FvSolver.Monitor> monitor) throws Exception {
        long t0 = System.currentTimeMillis();
        FvRun run = new FvRun();
        double nu = atm.kinematicViscosity;
        AxiMesh mesh = bodyMesh(velocity, nu, density, yPlus);
        FvSolver.Settings s = fvSettings(velocity, nu, maxIterations, true, body.refArea, body.length);
        s.secondOrder = secondOrder;
        s.roughness = roughness;
        applyAlgorithm(s);
        if (caseDir != null) {
            FoamCase fc = new FoamCase(caseDir);
            fc.writeWedgeCase(mesh, s, body);
            FvSolver.Settings back = fc.readSettings();
            back.refArea = body.refArea;   // the case file holds the wedge share of the area
            s = back;
            applyWeb(s);
            run.caseDir = caseDir;
            log.accept("Wrote OpenFOAM case " + caseDir.getAbsolutePath() + " and read the solver controls back from it.\n");
        }
        log.accept(String.format(Locale.ROOT, "Body mesh: %d x %d cells (%d in the fluid), first cell %.2f µm for y+ %.1f.%n",
                mesh.ni, mesh.nj, mesh.fluidCells(), mesh.spec.firstCell * 1e6, yPlus));
        FvSolver solver = new FvSolver(mesh, s);
        run.bodySolver = solver;
        int total = s.maxIterations + (fins != null ? Math.max(1, s.maxIterations * 2 / 3) : 0);
        EtaClock clock = new EtaClock(total);

        // The fin section doesn't depend on the body solution, so with a second core it solves at the same time.
        // Each solver is single-threaded and deterministic: the answers are the ones a back-to-back run gives.
        AxiMesh fm = null;
        FvSolver.Settings fs = null;
        FvSolver fsol = null;
        java.util.concurrent.ExecutorService finPool = null;
        java.util.concurrent.Future<?> finDone = null;
        java.util.concurrent.atomic.AtomicInteger bodyIt = new java.util.concurrent.atomic.AtomicInteger(),
                finIt = new java.util.concurrent.atomic.AtomicInteger();
        if (fins != null) {
            fm = finSectionMesh(fins, velocity, nu, density, yPlus);
            fs = fvSettings(velocity, nu, Math.max(1, s.maxIterations * 2 / 3), true, fins.mac(), fins.mac());
            fs.secondOrder = secondOrder;
            fs.roughness = s.roughness;
            finSectionRelaxation(fs, fins);
            fsol = new FvSolver(fm, fs);
            File ckFin = CfdCache.checkpoint("fin");
            if (ckFin != null && fsol.resume(ckFin)) log.accept(String.format(Locale.ROOT, "Resumed the fin section from its checkpoint at iteration %d.%n", fsol.history.size()));
            fsol.checkpointFile = ckFin;
            if (com.arc.sim.CpuLimit.threads(2) >= 2 && !Boolean.getBoolean("arcsim.serialCfd")) {
                FvSolver f0 = fsol;
                finPool = com.arc.sim.ParallelRuns.pool(1);
                finDone = finPool.submit(() -> f0.solve(mon -> {
                    finIt.set(mon.iteration);
                    if (progress != null) progress.onProgress(Math.min(total - 1, bodyIt.get() + mon.iteration), total, clock.eta(bodyIt.get() + mon.iteration));
                }));
            }
        }
        try {
        boolean fast = com.arc.sim.Resolution.fastCfd();
        String family2d = fast ? CfdCache.hash("2d", String.valueOf(CfdCache.VERSION), orkHash(), density.name(),
                String.valueOf(yPlus), String.valueOf(roughness), String.valueOf(secondOrder)) : null;
        File ckBody = CfdCache.checkpoint("body");
        boolean resumed = ckBody != null && solver.resume(ckBody);
        if (resumed) log.accept(String.format(Locale.ROOT, "Resumed the body from its checkpoint at iteration %d.%n", solver.history.size()));
        solver.checkpointFile = ckBody;
        boolean fromStore = fast && !resumed && startFromStored2d(solver, family2d, velocity, density, yPlus, log);
        boolean webWarm = fast && !resumed && !fromStore && density != Density.COARSE;
        int[] warmEq = {0};
        if (webWarm) {
            AxiMesh cm = bodyMesh(velocity, nu, coarser(density), yPlus);
            double ratio = (double) cm.fluidCells() / Math.max(1, mesh.fluidCells());
            FvSolver warm = warmUp(cm, velocity, nu, s.maxIterations, secondOrder, roughness, log, it -> {
                warmEq[0] = (int) (it * ratio);
                bodyIt.set(warmEq[0]);
                if (progress != null) progress.onProgress(Math.min(total - 1, warmEq[0] + finIt.get()), total, clock.eta(warmEq[0] + finIt.get()));
            });
            if (warm.cancelled) throw new InterruptedException("cancelled");
            solver.startFrom(warm);
        }
        solver.solve(mon -> {
            if (monitor != null) monitor.accept(mon);
            bodyIt.set(Math.min(total - 1, warmEq[0] + mon.iteration));
            int done = Math.min(total - 1, bodyIt.get() + finIt.get());
            if (progress != null) progress.onProgress(done, total, clock.eta(done));
            if (mon.iteration % 250 == 0) {
                log.accept(String.format(Locale.ROOT, "  body it %5d  continuity %.2e  Cd %.4f (pressure %.4f, viscous %.4f)%n",
                        mon.iteration, mon.continuity, mon.cd, mon.cdPressure, mon.cdViscous));
            }
        });
        if (solver.cancelled) throw new InterruptedException("cancelled");
        if (fast) {
            CfdCache.putField(family2d, velocity, 0, mesh.ni, mesh.nj, 0, solver.u, solver.v, solver.p, solver.nuTilda, new double[]{nu});
        }
        run.bodyIterations = solver.history.size();
        run.bodyConverged = solver.converged;
        double[] f = solver.computeForces(null);
        run.cdBody = solver.cd;
        run.cdBodyPressure = solver.cdPressure;
        run.cdBodyViscous = solver.cdViscous;
        run.cdBodyBase = f[3];
        run.maxYPlus = solver.maxYPlus();
        run.field = new FlowField(solver);
        run.surface = solver.surface();
        log.accept(String.format(Locale.ROOT, "Body: Cd %.4f after %d iterations (%s), max y+ %.1f.%n", run.cdBody,
                run.bodyIterations, solver.settledEarly ? "settled: projected within 0.5% of its final value (web runs stop here)"
                        : run.bodyConverged ? "converged" : "iteration limit, forces averaged over the last window",
                run.maxYPlus));

        if (fins != null) {
            log.accept(String.format(Locale.ROOT, "Fin section (mean chord %.1f mm, planar): %d x %d cells.%n",
                    fins.mac() * 1000, fm.ni, fm.nj));
            run.finSolver = fsol;
            if (finDone != null) {
                try {
                    finDone.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    Throwable c = e.getCause();
                    if (c instanceof Exception ex) throw ex;
                    throw new RuntimeException(c);
                }
            } else {
                int offset = s.maxIterations;
                fsol.solve(mon -> {
                    if (progress != null) progress.onProgress(offset + mon.iteration, total, clock.eta(offset + mon.iteration));
                });
            }
            if (fsol.cancelled) throw new InterruptedException("cancelled");
            run.finIterations = fsol.history.size();
            run.finConverged = fsol.converged;
            run.finSectionCd = 2 * fsol.cd;   // the mesh models one side of the symmetric section
            run.cdFins = fins.count * run.finSectionCd * fins.area() / body.refArea;
            log.accept(String.format(Locale.ROOT, "Fin section: Cd %.5f (both sides, per chord); %d fins add %.4f.%n",
                    run.finSectionCd, fins.count, run.cdFins));
        }
        } finally {
            if (fsol != null && finDone != null && !finDone.isDone()) fsol.cancelled = true;
            if (finPool != null) finPool.shutdownNow();
        }
        FastAero.Result ref = fast(finishRoughness, true, null).analyse(velocity, atm);
        run.cdAppendages = ref.cdAppendages;
        run.cd = run.cdBody + run.cdFins + run.cdAppendages;
        run.seconds = (System.currentTimeMillis() - t0) / 1000.0;
        return run;
    }

    /** SIMPLEC (consistent) with its usual relaxation, or plain SIMPLE. */
    /**
     * Relaxation for the fin section: plain SIMPLE at 0.5 / 0.2 with 600 first-order iterations. The finely resolved
     * leading edge makes the SIMPLEC settings diverge; the converged answer does not depend on the relaxation.
     */
    static void finSectionRelaxation(FvSolver.Settings s) {
        finSectionRelaxation(s, null);
    }

    /** As above, and with roughness starting where the fin's leading-edge circle ends (see Settings.roughnessFromX). */
    static void finSectionRelaxation(FvSolver.Settings s, FinSpec f) {
        if (f != null) s.roughnessFromX = 0.5 * f.thickness;
        s.consistent = false;
        s.relaxU = 0.5;
        s.relaxP = 0.2;
        s.firstOrderIterations = Math.max(s.firstOrderIterations, 600);
    }

    static void applyAlgorithm(FvSolver.Settings s) {
        s.consistent = CfdStudyHooks.CONSISTENT.get();
        if (s.consistent) {
            s.relaxP = 0.7;
            s.relaxU = 0.7;
            s.relaxNuTilda = 0.8;
        }
    }

    private static final class EtaClock {
        final long start = System.currentTimeMillis();
        final int total;

        EtaClock(int total) {
            this.total = total;
        }

        double eta(int done) {
            if (done < 5) return Double.NaN;
            double per = (System.currentTimeMillis() - start) / 1000.0 / done;
            return per * (total - done);
        }
    }

    // --------------------------------------------------------------------------------------------- 3D finite volume

    /** Cells around the solved sector outside the fin layers: the one-fin sector, or twice that for the half model. */
    static int gapCells(Density d, boolean halfModel) {
        int g = d == Density.COARSE ? 24 : d == Density.MEDIUM ? 32 : 44;
        return halfModel ? 2 * g : g;
    }

    /** Meridian grid for the 3D mesh: the body mesh with extra x clustering at the fin leading and trailing edges. */
    public AxiMesh meridianMesh3d(double velocity, double nu, Density d, double yPlus) {
        AxiMesh m = bodyMesh(velocity, nu, d, yPlus);
        AxiMesh.Spec sp = m.spec;
        sp.smoothTipRamp = true;
        if (fins == null) return new AxiMesh(sp);
        sp.clusterX.add(fins.rootLeadingEdgeX);
        sp.clusterX.add(Math.min(body.length, fins.rootLeadingEdgeX + fins.rootChord));
        sp.clusterX.add(fins.rootLeadingEdgeX + fins.sweep);
        sp.clusterX.add(Math.min(body.length, fins.rootLeadingEdgeX + fins.sweep + fins.tipChord));
        return new AxiMesh(sp);
    }

    /** Roll offset of the fins from the pitch plane: 0 puts a fin in it, pi/N puts the pitch plane between fins. */
    double rollOffset(boolean between) {
        return between && fins != null ? Math.PI / fins.count : 0;
    }

    public Mesh3D mesh3d(double velocity, double nu, Density d, double yPlus, boolean halfModel, boolean rollBetween) {
        return new Mesh3D(meridianMesh3d(velocity, nu, d, yPlus), fins, halfModel, rollOffset(rollBetween),
                gapCells(d, halfModel), finFirstCell(velocity, nu, d));
    }

    /** First cell off the fins for the wall functions: height at y+ 50, 40 or 30 (centroid at half that). */
    public double finFirstCell(double velocity, double nu, Density d) {
        if (fins == null) return 0;
        double yp = d == Density.COARSE ? 50 : d == Density.MEDIUM ? 40 : 30;
        return firstCellFor(velocity, nu, fins.mac(), yp);
    }

    /** Approximate memory per cell of a 3D run (solver fields, linear-solver work arrays and face geometry), bytes. */
    public static final long BYTES_PER_CELL_3D = 760;

    /** {cells, bytes} of a 3D run without building the mesh. */
    public long[] estimate3d(double velocity, double nu, Density d, double yPlus, boolean halfModel, boolean rollBetween) {
        AxiMesh m = meridianMesh3d(velocity, nu, d, yPlus);
        int nFins = fins == null ? 4 : fins.count;
        double[] angles = new double[fins == null ? 0 : nFins];
        for (int n = 0; n < angles.length; n++) angles[n] = (halfModel ? rollOffset(rollBetween) : 0) + 2 * Math.PI * n / nFins;
        double tMax = halfModel ? Math.PI : Math.PI / nFins;
        double ff = finFirstCell(velocity, nu, d);
        int nk = Mesh3D.Layout.of(fins, angles, tMax, gapCells(d, halfModel), ff > 0 ? ff : m.spec.firstCell).nk;
        long cells = (long) m.ni * m.nj * nk;
        return new long[]{cells, cells * BYTES_PER_CELL_3D};
    }

    /** Result of a 3D finite-volume run with the fins meshed. */
    public static final class Fv3Run implements java.io.Serializable {
        public Field3D field;
        public List<double[]> wall;          // wall faces: 4 corners, Cp, Cf, fin flag (see Fv3Solver.forces)
        public double alphaDeg;
        public boolean halfModel, rollBetween;
        public double cd, ca, cn, xcp, caBody, caFins, cnBody, cnFins, caBase, caPressure, caViscous;
        public double cdAppendages, cdTotal;
        public double cnFast, xcpFast, cdFast;   // fast solver at the same condition, for comparison
        public int cells, iterations;
        public boolean converged;
        public double maxYPlus, seconds;
    }

    /**
     * Full 3D run with the fins in the mesh. At zero angle of attack the domain is one fin's symmetric sector; at an
     * angle of attack it is the half rocket on one side of the pitch plane.
     */
    public Fv3Run runFiniteVolume3d(double velocity, Atmosphere atm, Density density, double yPlus, int maxIterations,
                                    boolean secondOrder, double roughness, double alphaDeg, boolean rollBetween,
                                    Consumer<String> log, ProgressListener progress, Consumer<Fv3Solver.Monitor> monitor)
            throws Exception {
        long t0 = System.currentTimeMillis();
        double nu = atm.kinematicViscosity;
        boolean half = Math.abs(alphaDeg) > 1e-9;
        long[] est = estimate3d(velocity, nu, density, yPlus, half, rollBetween);
        Runtime rt = Runtime.getRuntime();
        long free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
        if (est[1] > 0.92 * free) {
            throw new IllegalStateException(String.format(Locale.ROOT,
                    "the %s 3D mesh needs about %.1f GB and Java has %.1f GB free. Pick a coarser mesh, or start Arc-Sim with "
                            + "more memory (for example java -XX:MaxRAMPercentage=70 -jar ArcSim.jar).",
                    density.toString().toLowerCase(Locale.ROOT), est[1] / 1e9, free / 1e9));
        }
        Mesh3D mesh = mesh3d(velocity, nu, density, yPlus, half, rollBetween);
        log.accept(String.format(Locale.ROOT, "3D mesh: %d x %d x %d = %,d cells (%,d fluid), %s, first cell %.2f µm; "
                        + "%d cores.%n", mesh.ni, mesh.nj, mesh.nk, mesh.nc, mesh.fluidCells(),
                half ? "half rocket (pitch-plane symmetry)" : "one-fin sector (" + Math.round(Math.toDegrees(mesh.thetaMax))
                        + "°, symmetry both sides)", mesh.meridian.spec.firstCell * 1e6, com.arc.sim.CpuLimit.cores()));
        FvSolver.Settings s = fvSettings(velocity, nu, maxIterations, true, body.refArea, body.length);
        s.secondOrder = secondOrder;
        s.roughness = roughness;
        applyAlgorithm(s);
        s.pressureMaxIter = 150;
        s.pressureRelTol = 0.05;
        Fv3Solver solver = new Fv3Solver(mesh, s, alphaDeg);
        boolean fast3 = com.arc.sim.Resolution.fastCfd();
        String family3d = fast3 ? CfdCache.hash("3d", String.valueOf(CfdCache.VERSION), orkHash(), density.name(),
                String.valueOf(yPlus), String.valueOf(roughness), String.valueOf(half), String.valueOf(rollBetween),
                String.valueOf(secondOrder)) : null;
        File ck3 = CfdCache.checkpoint("3d");
        boolean resumed3 = ck3 != null && solver.resume(ck3);
        if (resumed3) log.accept(String.format(Locale.ROOT, "Resumed from the checkpoint at iteration %d.%n", solver.history.size()));
        solver.checkpointFile = ck3;
        CfdCache.Field stored = fast3 && !resumed3 ? CfdCache.nearest(family3d, velocity, alphaDeg) : null;
        if (stored != null && stored.ni == mesh.ni && stored.nj == mesh.nj && stored.nk == mesh.nk && stored.arrays.length >= 5) {
            double sc = velocity / stored.velocity;
            solver.startFrom(stored.arrays[0], stored.arrays[1], stored.arrays[2], stored.arrays[3], stored.arrays[4], sc,
                    stored.velocity * Math.sin(Math.toRadians(stored.alphaDeg)));
            log.accept(String.format(Locale.ROOT, "Warm start: the stored 3D flow at %.1f m/s, %.1f deg (same rocket and mesh).%n",
                    stored.velocity, stored.alphaDeg));
        } else if (fast3 && !resumed3) {
            // Web runs: the axisymmetric flow on the 3D mesh's own meridian first (minutes), so the 3D solver starts
            // with the wake in place instead of growing it from free stream over thousands of 3D iterations.
            FvSolver pre = density == Density.COARSE ? null
                    : warmUp(bodyMesh(velocity, nu, coarser(density), yPlus), velocity, nu, 8000, secondOrder, roughness, log, null);
            FvSolver axi = warmUp(mesh.meridian, pre, velocity, nu, 8000, secondOrder, roughness, log, null);
            if (Thread.currentThread().isInterrupted() || axi.cancelled) throw new InterruptedException("cancelled");
            solver.startFrom(axi);
        }
        EtaClock clock = new EtaClock(s.maxIterations);
        final String fam3 = family3d;
        solver.solve(mon -> {
            if (monitor != null) monitor.accept(mon);
            if (progress != null) progress.onProgress(mon.iteration, s.maxIterations, clock.eta(mon.iteration));
            if (mon.iteration % 100 == 0) {
                log.accept(String.format(Locale.ROOT, "  3D it %5d  continuity %.2e  Cd %.4f%s%n", mon.iteration,
                        mon.continuity, mon.cd, half ? String.format(Locale.ROOT, "  CN %.4f  Xcp %.1f mm", mon.cn,
                                mon.xcp * 1000) : ""));
            }
        });
        if (solver.cancelled) throw new InterruptedException("cancelled");
        if (fast3) {
            CfdCache.putField(fam3, velocity, alphaDeg, mesh.ni, mesh.nj, mesh.nk, solver.u, solver.v, solver.w, solver.p, solver.nt);
        }
        Fv3Run run = new Fv3Run();
        run.alphaDeg = alphaDeg;
        run.halfModel = half;
        run.rollBetween = rollBetween;
        run.cd = solver.cd;
        run.ca = solver.ca;
        run.cn = solver.cn;
        run.xcp = solver.xcp;
        run.caBody = solver.caBody;
        run.caFins = solver.caFins;
        run.cnBody = solver.cnBody;
        run.cnFins = solver.cnFins;
        run.caBase = solver.caBase;
        run.caPressure = solver.caPressure;
        run.caViscous = solver.caViscous;
        run.cells = mesh.nc;
        run.iterations = solver.history.size();
        run.converged = solver.converged;
        run.maxYPlus = solver.maxYPlus();
        run.wall = solver.wallFaces();
        run.field = solver.snapshot();
        FastAero fa = fast(finishRoughness, true, null);
        FastAero.Result ref = fa.analyse(velocity, atm);
        run.cdAppendages = ref.cdAppendages;
        run.cdTotal = run.cd + run.cdAppendages;
        run.cdFast = ref.cd;
        double[] nf = fa.normalForce(ref, Math.toRadians(alphaDeg));
        run.cnFast = nf[0];
        run.xcpFast = nf[1];
        run.seconds = (System.currentTimeMillis() - t0) / 1000.0;
        log.accept(String.format(Locale.ROOT, "3D: Cd %.4f (body %.4f incl. base %.4f, fins %.4f) + rail buttons %.4f = %.4f "
                        + "after %d iterations (%s), max y+ %.1f, %.0f s.%n", run.cd, run.caBody, run.caBase, run.caFins,
                run.cdAppendages, run.cdTotal, run.iterations, solver.settledEarly ? "settled within 0.5%, web" : run.converged ? "converged" : "iteration limit, forces averaged",
                run.maxYPlus, run.seconds));
        if (half) {
            log.accept(String.format(Locale.ROOT, "3D at %.1f°: CN %.4f (body %.4f, fins %.4f), Xcp %.1f mm; fast solver CN %.4f, "
                    + "Xcp %.1f mm.%n", alphaDeg, run.cn, run.cnBody, run.cnFins, run.xcp * 1000, run.cnFast, run.xcpFast * 1000));
        }
        return run;
    }

    // --------------------------------------------------------------------------------------------- export

    public void exportWedgeCase(File dir, double velocity, Atmosphere atm, Density density, double yPlus, int maxIterations)
            throws Exception {
        AxiMesh mesh = bodyMesh(velocity, atm.kinematicViscosity, density, yPlus);
        FvSolver.Settings s = fvSettings(velocity, atm.kinematicViscosity, maxIterations, true, body.refArea, body.length);
        new FoamCase(dir).writeWedgeCase(mesh, s, body);
    }

    public void export3dCase(File dir, double velocity, Atmosphere atm, double aoaDeg, int refinement, int maxIterations)
            throws Exception {
        // A watertight outer mould line, not the printed CAD shells (those are hollow and open at the base).
        byte[] stl = OuterMouldLine.stl(body, fins, 96, 160);
        FvSolver.Settings s = fvSettings(velocity, atm.kinematicViscosity, maxIterations, true, body.refArea, body.length);
        new FoamCase(dir).write3dCase(stl, body, s, aoaDeg, refinement);
    }

    // --------------------------------------------------------------------------------------------- flight estimate

    /** Apogee and peak values from a vertical 1-DOF flight with the given Cd(Mach) table. */
    public static final class Flight {
        public double apogee, maxVelocity, maxMach, timeToApogee, burnoutVelocity;
    }

    public Flight flight(List<double[]> cdTable, double massDelta, double siteAltitude, double temperatureOffset) {
        Flight out = new Flight();
        if (motor == null) return out;
        double[] tp = motor.getTimePoints();
        double burn = tp[tp.length - 1];
        double totalImpulse = 0;
        for (int k = 1; k < tp.length; k++) totalImpulse += 0.5 * (motor.getThrust(tp[k]) + motor.getThrust(tp[k - 1])) * (tp[k] - tp[k - 1]);
        double m0 = launchMass + massDelta, mb = burnoutMass + massDelta;
        double h = 0, v = 0, t = 0, dt = 0.002, impulse = 0;
        double aRef = body.refArea;
        while (t < 120) {
            double[] k1 = derivs(h, v, t, burn, totalImpulse, impulse, m0, mb, cdTable, aRef, siteAltitude, temperatureOffset);
            double[] k2 = derivs(h + 0.5 * dt * k1[0], v + 0.5 * dt * k1[1], t + 0.5 * dt, burn, totalImpulse, impulse, m0, mb, cdTable, aRef, siteAltitude, temperatureOffset);
            double[] k3 = derivs(h + 0.5 * dt * k2[0], v + 0.5 * dt * k2[1], t + 0.5 * dt, burn, totalImpulse, impulse, m0, mb, cdTable, aRef, siteAltitude, temperatureOffset);
            double[] k4 = derivs(h + dt * k3[0], v + dt * k3[1], t + dt, burn, totalImpulse, impulse, m0, mb, cdTable, aRef, siteAltitude, temperatureOffset);
            if (t < burn) impulse += 0.5 * (motor.getThrust(t) + motor.getThrust(Math.min(burn, t + dt))) * dt;
            h += dt / 6 * (k1[0] + 2 * k2[0] + 2 * k3[0] + k4[0]);
            v += dt / 6 * (k1[1] + 2 * k2[1] + 2 * k3[1] + k4[1]);
            t += dt;
            if (h < 0 && t > burn) break;
            if (h < 0) {
                h = 0;
                v = Math.max(v, 0);
            }
            out.maxVelocity = Math.max(out.maxVelocity, v);
            double a = new Atmosphere(siteAltitude + h, temperatureOffset).speedOfSound;
            out.maxMach = Math.max(out.maxMach, v / a);
            if (t <= burn) out.burnoutVelocity = v;
            if (t > burn && v <= 0) {
                out.apogee = h;
                out.timeToApogee = t;
                break;
            }
        }
        return out;
    }

    private double[] derivs(double h, double v, double t, double burn, double totalImpulse, double impulse, double m0,
                            double mb, List<double[]> cd, double aRef, double alt, double dT) {
        double thrust = t < burn ? motor.getThrust(t) : 0;
        double frac = totalImpulse > 0 ? Math.min(1, impulse / totalImpulse) : 1;
        double m = m0 - (m0 - mb) * frac;
        Atmosphere atm = new Atmosphere(alt + Math.max(h, 0), dT);
        double mach = Math.abs(v) / atm.speedOfSound;
        double c = interpCd(cd, mach);
        double drag = 0.5 * atm.density * v * Math.abs(v) * c * aRef;
        double acc = (thrust - drag) / m - 9.80665;
        if (h <= 0 && acc < 0 && t < burn) acc = 0; // sitting on the pad until thrust exceeds weight
        return new double[]{v, acc};
    }

    static double interpCd(List<double[]> table, double mach) {
        if (mach <= table.get(0)[0]) return table.get(0)[1];
        for (int k = 1; k < table.size(); k++) {
            double[] a = table.get(k - 1), b = table.get(k);
            if (mach <= b[0]) return a[1] + (b[1] - a[1]) * (mach - a[0]) / (b[0] - a[0]);
        }
        return table.get(table.size() - 1)[1];
    }

    /** OpenRocket's own apogee for the loaded design in still air at the site (its Barrowman drag). */
    public double openRocketApogee(double temperatureC, double pressureMbar) {
        try {
            SimRunner r = new SimRunner(orkFile);
            r.setCalibration(null); // CFD checks OpenRocket's own drag
            r.setNominalDeployment(true);
            SimRunner.FlightResult fr = r.run(new EnvironmentPoint(0, 0, 0, 0, temperatureC, pressureMbar, 0, LaunchSite.MDRA_SOD_FARM));
            return fr.ok ? fr.apogeeM : Double.NaN;
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    // --------------------------------------------------------------------------------------------- fin sweep

    public static final class FinDesign {
        public FinSpec fins;
        public double cd, cnAlpha, xcp, marginLaunch, marginBurnout, apogee, maxMach, finMass;
        public int rank;
    }

    /** Mass of a fin design, scaled from the loaded fin set by volume (same material, same print settings). */
    public double finMass(FinSpec f) {
        if (fins == null || fins.area() <= 0) return 0;
        double v0 = fins.count * fins.area() * fins.thickness;
        double v1 = f.count * f.area() * f.thickness;
        return finSetMass * v1 / v0;
    }

    public FinDesign evaluate(FinSpec f, Atmosphere atm, double velocity, double roughness, boolean tripped, double siteAltitude,
                              double temperatureOffset, double machMax) {
        FinDesign d = new FinDesign();
        d.fins = f;
        FastAero fa = fast(roughness, tripped, f);
        List<double[]> table = dragCurve(fa, atm, machMax, 8);
        FastAero.Result r = fa.analyse(velocity, atm);
        d.cd = r.cd;
        d.cnAlpha = r.cnAlpha;
        d.xcp = r.xcp;
        d.finMass = finMass(f);
        double dm = d.finMass - finSetMass;
        double newCgX = f.rootLeadingEdgeX + finCentroid(f);
        double cgL = (launchMass * launchCg + d.finMass * newCgX - finSetMass * finSetCgX) / (launchMass + dm);
        double cgB = (burnoutMass * burnoutCg + d.finMass * newCgX - finSetMass * finSetCgX) / (burnoutMass + dm);
        double cal = 2 * body.maxRadius;
        d.marginLaunch = (d.xcp - cgL) / cal;
        d.marginBurnout = (d.xcp - cgB) / cal;
        Flight fl = flight(table, dm, siteAltitude, temperatureOffset);
        d.apogee = fl.apogee;
        d.maxMach = fl.maxMach;
        return d;
    }

    static double finCentroid(FinSpec f) {
        int n = 200;
        double a = 0, m = 0;
        for (int k = 0; k < n; k++) {
            double eta = (k + 0.5) / n;
            double c = f.chordAt(eta);
            a += c;
            m += c * (f.leadingEdgeAt(eta) + 0.5 * c);
        }
        return m / a;
    }

    /** Saves a copy of the rocket with the first trapezoidal fin set changed to the design. */
    public File saveWithFins(FinSpec f, File out) throws Exception {
        SimRunner r = new SimRunner(orkFile);
        r.setCalibration(null); // CFD checks OpenRocket's own drag
        OpenRocketDocument d = r.getDocument();
        for (RocketComponent c : d.getRocket()) {
            if (c instanceof TrapezoidFinSet) {
                TrapezoidFinSet fs = (TrapezoidFinSet) c;
                fs.setRootChord(f.rootChord);
                fs.setTipChord(f.tipChord);
                fs.setSweep(f.sweep);
                fs.setHeight(f.span);
                fs.setFinCount(f.count);
                fs.setThickness(f.thickness);
                if (fs.isMassOverridden()) fs.setOverrideMass(finMass(f));
                break;
            }
        }
        new GeneralRocketSaver().save(out, d);
        return out;
    }
}
