package com.arc.sim;

import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.document.Simulation;
import info.openrocket.core.file.GeneralRocketLoader;
import info.openrocket.core.models.wind.MultiLevelPinkNoiseWindModel;
import info.openrocket.core.models.wind.WindModel;
import info.openrocket.core.models.wind.WindModelType;
import info.openrocket.core.simulation.FlightData;
import info.openrocket.core.simulation.FlightDataBranch;
import info.openrocket.core.simulation.FlightDataType;
import info.openrocket.core.simulation.FlightEvent;
import info.openrocket.core.simulation.SimulationOptions;
import info.openrocket.core.startup.OpenRocketCore;
import info.openrocket.core.util.GeodeticComputationStrategy;

import java.io.File;

public class SimRunner {

    private static final double HIGH_FIDELITY_TIME_STEP_S = 0.01;
    private static final double MAX_STEP_ANGLE_RAD = Math.toRadians(1.0);
    private static final double WIND_SHEAR_REFERENCE_HEIGHT_M = 10.0;
    private static final double WIND_SHEAR_EXPONENT = 0.14;
    private static final double[] WIND_SHEAR_LEVELS_M = {0.0, 10.0, 25.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0};

    /** Seed used unless the caller overrides it. A fixed default keeps repeated runs of one environment identical. */
    public static final long DEFAULT_SEED = 1L;

    private final OpenRocketDocument document;
    private Long seed = DEFAULT_SEED;

    public SimRunner(File orkFile) throws Exception {
        OpenRocketCore.initialize();
        GeneralRocketLoader loader = new GeneralRocketLoader(orkFile);
        this.document = loader.load();
        this.calibration = FlightCal.find(orkFile);
        if (calibration != null && !calibration.isIdentity()) {
            System.out.println("Flight-log calibration for " + orkFile.getName() + ": " + calibration.describe()
                    + " (" + FlightCal.sidecar(orkFile).getName() + "; delete it to fly the file as drawn).");
        }
    }

    private FlightCal calibration;

    /** The flight-log calibration this runner flies with (from {@code <name>.flightcal.json} beside the file), or null. */
    public FlightCal calibration() {
        return calibration;
    }

    /** Null flies the rocket as drawn. CFD comparisons do that, since they are checking OpenRocket's own drag. */
    public void setCalibration(FlightCal c) {
        this.calibration = c;
    }

    /** Runs on an already-loaded document (browser mode edits rockets in memory). */
    public SimRunner(OpenRocketDocument document) {
        OpenRocketCore.initialize();
        this.document = document;
    }

    public OpenRocketDocument getDocument() {
        return document;
    }

    /**
     * An independent runner flying the same rocket as this one is right now (in-memory edits included), with the
     * same calibration and seed. The rocket is copied the way OpenRocket copies it for every flight, so a copy flies
     * bit-identically; it lets one design be flown on several threads at once. Call it from the thread that owns
     * this runner.
     */
    public SimRunner copy() {
        info.openrocket.core.rocketcomponent.Rocket rocket = document.getRocket().copyWithOriginalID();
        OpenRocketDocument doc = info.openrocket.core.document.OpenRocketDocumentFactory.createDocumentFromRocket(rocket);
        for (int i = 0; i < document.getSimulationCount(); i++) {
            doc.addSimulation(document.getSimulation(i).duplicateSimulation(rocket));
        }
        SimRunner c = new SimRunner(doc);
        c.calibration = calibration;
        c.seed = seed;
        c.windsAloft = windsAloft;
        c.nominalDeployment = nominalDeployment;
        c.powerLawOnly = powerLawOnly;
        return c;
    }

    /**
     * Fix the wind-noise realisation for subsequent runs. The same seed and the same environment give a
     * bit-identical flight; different seeds give independent gust sequences. A runner is not thread-safe, so
     * seed it from the thread that owns it.
     */
    public void setSeed(long seed) {
        this.seed = seed;
    }

    /** The motor(s) the first simulation flies, like "AeroTech F42T-4", or "" when none is set. */
    public String motorLabel() {
        try {
            info.openrocket.core.rocketcomponent.Rocket rocket = document.getRocket();
            info.openrocket.core.rocketcomponent.FlightConfigurationId id = document.getSimulationCount() > 0
                    ? document.getSimulation(0).getFlightConfigurationId() : rocket.getSelectedConfiguration().getFlightConfigurationID();
            java.util.List<String> out = new java.util.ArrayList<>();
            for (info.openrocket.core.rocketcomponent.MotorMount mm : com.arc.sim.lib.MotorLibrary.mounts(rocket)) {
                info.openrocket.core.motor.MotorConfiguration mc = mm.getMotorConfig(id);
                if (mc == null || mc.getMotor() == null) continue;
                info.openrocket.core.motor.Motor m = mc.getMotor();
                String maker = m instanceof info.openrocket.core.motor.ThrustCurveMotor t ? t.getManufacturer().getSimpleName() + " " : "";
                double d = mc.getEjectionDelay();
                out.add(maker + m.getDesignation() + (Double.isNaN(d) ? "" : "-" + (d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d))));
            }
            return String.join(" + ", out);
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** The current wind-noise seed, or null when every run draws fresh gusts. */
    public Long seed() {
        return seed;
    }

    /** Go back to OpenRocket's behaviour: every run draws fresh random gusts. */
    public void clearSeed() {
        this.seed = null;
    }

    public FlightResult run(EnvironmentPoint env, long seed) {
        setSeed(seed);
        return run(0, env);
    }

    public FlightResult run(EnvironmentPoint env) {
        return run(0, env);
    }

    public FlightResult run(int simulationIndex, EnvironmentPoint env) {
        try {
            FlightData data = simulate(simulationIndex, env, FastSim.run());
            return FlightResult.success(data.getMaxAltitude(), data.getFlightTime());
        } catch (Exception e) {
            return FlightResult.failure(e.getMessage());
        }
    }

    /** What launch-day checks need beyond apogee and flight time. Lengths in m, speeds in m/s, angles in degrees. */
    public static final class Details {
        public final FlightResult result;
        public final double railExitSpeed, stabilityAtRail, minStability, launchMassKg, maxSpeed, landingSpeed,
                driftM, driftBearingDeg, deployAltitudeM;
        /** Speed when the parachute comes out, and the motor delay that would put it at apogee. */
        public double deploySpeed = Double.NaN, optimumDelayS = Double.NaN;
        /** Largest drag-over-mass after the parachute comes out, in g: what the payload feels as the canopy opens. */
        public double openingPeakG = Double.NaN;

        Details(FlightResult result, double railExitSpeed, double stabilityAtRail, double minStability, double launchMassKg,
                double maxSpeed, double landingSpeed, double driftM, double driftBearingDeg, double deployAltitudeM) {
            this.result = result;
            this.railExitSpeed = railExitSpeed;
            this.stabilityAtRail = stabilityAtRail;
            this.minStability = minStability;
            this.launchMassKg = launchMassKg;
            this.maxSpeed = maxSpeed;
            this.landingSpeed = landingSpeed;
            this.driftM = driftM;
            this.driftBearingDeg = driftBearingDeg;
            this.deployAltitudeM = deployAltitudeM;
        }
    }

    /** Below this airspeed the stability margin isn't counted toward the minimum. */
    private static final double MIN_SPEED_FOR_STABILITY = 15.0;

    /** One flight with the launch-day numbers read off OpenRocket's flight data (main branch). */
    public Details runDetailed(EnvironmentPoint env, long seed) {
        setSeed(seed);
        FlightData data;
        try {
            data = simulate(0, env, FastSim.detailed());
        } catch (Exception e) {
            return new Details(FlightResult.failure(e.getMessage()), Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
        }
        FlightDataBranch b = data.getBranch(0);
        FlightEvent rail = b.getFirstEvent(FlightEvent.Type.LAUNCHROD);
        FlightEvent apogee = b.getFirstEvent(FlightEvent.Type.APOGEE);
        FlightEvent deploy = b.getFirstEvent(FlightEvent.Type.RECOVERY_DEVICE_DEPLOYMENT);
        java.util.List<Double> stab = b.get(FlightDataType.TYPE_STABILITY);
        java.util.List<Double> time = b.get(FlightDataType.TYPE_TIME);
        java.util.List<Double> alt = b.get(FlightDataType.TYPE_ALTITUDE);
        java.util.List<Double> speed = b.get(FlightDataType.TYPE_VELOCITY_TOTAL);
        java.util.List<Double> aoa = b.get(FlightDataType.TYPE_AOA);
        int railIdx = rail == null ? 0 : Math.max(0, b.getDataIndexOfTime(rail.getTime()));
        // Stability counts from the rail to apogee or the parachute, whichever comes first.
        double tEnd = Math.min(apogee != null ? apogee.getTime() : Double.MAX_VALUE, deploy != null ? deploy.getTime() : Double.MAX_VALUE);
        double atRail = Double.NaN, min = Double.NaN;
        if (stab != null && time != null) {
            for (int i = railIdx; i < stab.size() && i < time.size() && time.get(i) <= tEnd; i++) {
                Double v = stab.get(i);
                if (v == null || v.isNaN() || v.isInfinite()) continue;
                // No angle of attack means the airframe isn't flying nose-first (under the parachute): stability is stale.
                Double a = aoa == null || i >= aoa.size() ? null : aoa.get(i);
                if (aoa != null && (a == null || a.isNaN())) continue;
                if (Double.isNaN(atRail)) atRail = v;
                // Near apogee the rocket is too slow for a stability margin to mean anything; count only real flight.
                Double sp = speed == null || i >= speed.size() ? null : speed.get(i);
                if (sp != null && sp >= MIN_SPEED_FOR_STABILITY) min = Double.isNaN(min) ? v : Math.min(min, v);
            }
        }
        double deployAlt = Double.NaN;
        if (deploy != null && alt != null) {
            int i = b.getDataIndexOfTime(deploy.getTime());
            if (i >= 0 && i < alt.size()) deployAlt = alt.get(i);
        }
        double mass = b.getLength() > 0 ? nz(b.getByIndex(FlightDataType.TYPE_MASS, 0)) : Double.NaN;
        double bearing = Math.toDegrees(b.getLast(FlightDataType.TYPE_POSITION_DIRECTION));
        if (!Double.isNaN(bearing)) bearing = (bearing % 360 + 360) % 360; // OpenRocket gives it as a compass bearing (0 = north)
        Details d = new Details(FlightResult.success(data.getMaxAltitude(), data.getFlightTime()), data.getLaunchRodVelocity(), atRail, min,
                mass, data.getMaxVelocity(), data.getGroundHitVelocity(), b.getLast(FlightDataType.TYPE_POSITION_XY), bearing, deployAlt);
        d.deploySpeed = data.getDeploymentVelocity();
        d.optimumDelayS = data.getOptimumDelay();
        d.openingPeakG = openingPeakG(b, deploy);
        return d;
    }

    /**
     * Peak deceleration from the moment the parachute comes out until touchdown, as drag / mass in g (gravity is
     * felt the same before and after, so this is the jerk the canopy adds). With canopy fill on ({@link ChuteOpening})
     * the drag area grows over the fill time; with it off the full canopy appears at once and the peak is higher.
     */
    static double openingPeakG(FlightDataBranch b, FlightEvent deploy) {
        if (deploy == null) return Double.NaN;
        java.util.List<Double> drag = b.get(FlightDataType.TYPE_DRAG_FORCE), m = b.get(FlightDataType.TYPE_MASS),
                time = b.get(FlightDataType.TYPE_TIME);
        if (drag == null || m == null || time == null) return Double.NaN;
        FlightEvent ground = b.getFirstEvent(FlightEvent.Type.GROUND_HIT);
        double tEnd = ground != null ? ground.getTime() : Double.MAX_VALUE;
        double peak = Double.NaN;
        for (int i = Math.max(0, b.getDataIndexOfTime(deploy.getTime())); i < drag.size() && i < m.size() && i < time.size(); i++) {
            if (time.get(i) >= tEnd) break;
            Double f = drag.get(i), mass = m.get(i);
            if (f == null || mass == null || f.isNaN() || mass.isNaN() || mass <= 0) continue;
            double g = f / mass / 9.80665;
            peak = Double.isNaN(peak) ? g : Math.max(peak, g);
        }
        return peak;
    }

    /** OpenRocket's whole flight record for one run (with the current seed), for checks that need more than {@link Details}. */
    public FlightData simulateData(EnvironmentPoint env) throws Exception {
        return simulate(0, env, FastSim.detailed());
    }

    /** For tests: one flight's record through the given path (null = OpenRocket's own bookkeeping). */
    FlightData simulateWith(EnvironmentPoint env, FastSim fast) throws Exception {
        boolean was = exact;
        try {
            if (fast == null) exact = true;
            return simulate(0, env, fast);
        } finally {
            exact = was;
        }
    }

    /** One flight as altitude against time (main branch), for overlaying on a flight log. */
    public static final class Series {
        public double[] t, alt;
        public double apogeeM, flightTimeS, descentRateMs, maxSpeed;
    }

    /** One flight's trajectory, or null if it didn't simulate. */
    public Series series(EnvironmentPoint env, long seed) {
        setSeed(seed);
        FlightData data;
        try {
            data = simulate(0, env, FastSim.run());
        } catch (Exception e) {
            return null;
        }
        FlightDataBranch b = data.getBranch(0);
        java.util.List<Double> time = b.get(FlightDataType.TYPE_TIME), alt = b.get(FlightDataType.TYPE_ALTITUDE);
        if (time == null || alt == null || time.isEmpty()) return null;
        int n = Math.min(time.size(), alt.size());
        Series s = new Series();
        s.t = new double[n];
        s.alt = new double[n];
        int ap = 0;
        for (int i = 0; i < n; i++) {
            s.t[i] = nz(time.get(i));
            s.alt[i] = nz(alt.get(i));
            if (s.alt[i] > s.alt[ap]) ap = i;
        }
        s.apogeeM = data.getMaxAltitude();
        s.flightTimeS = data.getFlightTime();
        s.maxSpeed = data.getMaxVelocity();
        s.descentRateMs = FlightLog.descentRate(s.t, s.alt, ap, s.alt[ap]);
        return s;
    }

    private static double nz(Double d) {
        return d == null ? Double.NaN : d;
    }

    private FlightData simulate(int simulationIndex, EnvironmentPoint env, FastSim fast) throws Exception {
        Simulation sim = document.getSimulation(simulationIndex);
        SimulationOptions opt = sim.getOptions();

        opt.setWindSpeedAverage(env.windSpeedAvgMs);
        opt.setWindSpeedDeviation(env.windSpeedStdDevMs);
        opt.setWindTurbulenceIntensity(env.turbulenceIntensity);
        opt.setWindDirection(Math.toRadians(env.windDirectionDeg));

        opt.setISAAtmosphere(false);
        opt.setLaunchTemperature(env.temperatureC + 273.15);
        opt.setLaunchPressure(env.pressureMbar * 100.0);

        opt.setLaunchRodAngle(Math.toRadians(env.rodAngleDeg));
        opt.setLaunchIntoWind(true);

        opt.setLaunchLatitude(env.site.latitudeDeg);
        opt.setLaunchLongitude(env.site.longitudeDeg);
        opt.setLaunchAltitude(env.site.altitudeM);

        opt.setGeodeticComputation(GeodeticComputationStrategy.WGS84);
        opt.setTimeStep(HIGH_FIDELITY_TIME_STEP_S);
        opt.setMaximumStepAngle(MAX_STEP_ANGLE_RAD);
        if (seed != null) {
            opt.setRandomSeed(WindSeeder.mix(seed, 0));
        }
        applyWindShearProfile(opt, env, seed, powerLawOnly ? null : windsAloft != null ? windsAloft : WindsAloft.forSite(env.site));

        FlightCal cal = calibration;
        Variation v = variation;
        if (v != null && v.rodTiltDeg > 0) opt.setLaunchRodAngle(Math.toRadians(env.rodAngleDeg + v.rodTiltDeg));
        java.util.List<info.openrocket.core.simulation.listeners.SimulationListener> extra = new java.util.ArrayList<>();
        double chuteK = 1, dragK = 1;
        if (cal != null && !cal.isIdentity()) {
            chuteK = cal.chuteFactor;
            dragK = cal.dragFactor;
        }
        if (v != null) chuteK *= v.chuteCd;
        info.openrocket.core.simulation.listeners.SimulationListener drag = cal == null ? null : cal.dragListener(dragK);
        if (drag != null) extra.add(drag);
        double kTemp = Variation.motorTemperature() ? Variation.temperatureFactor(env.temperatureC) : 1;
        double kForce = kTemp * (v != null ? v.impulse : 1);
        if (Math.abs(kForce - 1) > 1e-12 || Math.abs(kTemp - 1) > 1e-12) extra.add(new Variation.ThrustScale(kForce, kTemp));
        if (ChuteOpening.enabled()) extra.add(new ChuteOpening(seed != null ? seed : 0L, !nominalDeployment));
        if (extra.isEmpty() && Math.abs(chuteK - 1) <= 1e-12 && (v == null || !v.changesMass())) {
            simulateWith(sim, fast);
            return sim.getSimulatedData();
        }
        FlightCal.Restore undo = FlightCal.scaleChutes(document.getRocket(), chuteK);
        FlightCal.Restore undoMass = v != null ? v.applyMass(document.getRocket(), sim.getActiveConfiguration()) : () -> {
        };
        try {
            simulateWith(sim, fast, extra.toArray(new info.openrocket.core.simulation.listeners.SimulationListener[0]));
        } finally {
            undoMass.run();
            undo.run();
        }
        return sim.getSimulatedData();
    }

    private volatile Variation variation;

    /** The build and motor differences for the next flights (null = as designed). Weather-Driven Design's sweep sets one per sample. */
    public void setVariation(Variation v) {
        variation = v;
    }

    public Variation variation() {
        return variation;
    }

    /** One flight of this rocket as varied by {@code v}, with gust seed {@code seed}. */
    public FlightResult run(EnvironmentPoint env, long seed, Variation v) {
        Variation before = variation;
        variation = v;
        try {
            return run(env, seed);
        } finally {
            variation = before;
        }
    }

    /** Exact mode (-Darcsim.exactSim=true) flies with OpenRocket's own bookkeeping, for comparing against FastSim. */
    static volatile boolean exact = Boolean.getBoolean("arcsim.exactSim");

    private static void simulateWith(Simulation sim, FastSim fast, info.openrocket.core.simulation.listeners.SimulationListener... more)
            throws Exception {
        if (exact || fast == null) {
            sim.simulate(more);
            return;
        }
        info.openrocket.core.simulation.listeners.SimulationListener[] all = java.util.Arrays.copyOf(more, more.length + 1);
        all[more.length] = fast;
        sim.simulate(all);
    }

    private volatile WindsAloft.Profile windsAloft;

    private volatile boolean nominalDeployment;

    private volatile boolean powerLawOnly;

    /** Winds above 10 m from the 1/7 power law even when a winds-aloft forecast is remembered for the site. */
    public void setPowerLawOnly(boolean on) {
        powerLawOnly = on;
    }

    /**
     * Ejection charges fire on the label's delay (canopies still fill). For fitting a flight log, whose own ejection
     * happened when it happened, and for comparisons against OpenRocket's own flight.
     */
    public void setNominalDeployment(boolean on) {
        nominalDeployment = on;
    }

    public boolean nominalDeployment() {
        return nominalDeployment;
    }

    /**
     * Forecast winds aloft for this runner's flights (null = the power-law profile). The profile's shape and turning
     * with height are kept; it is scaled to each flight's surface wind and turned to its surface direction, so weather
     * sweeps still vary the wind around the forecast.
     */
    public void setWindsAloft(WindsAloft.Profile p) {
        windsAloft = p;
    }

    public WindsAloft.Profile windsAloft() {
        return windsAloft;
    }

    private static void applyWindShearProfile(SimulationOptions opt, EnvironmentPoint env, Long seed, WindsAloft.Profile aloft) {
        MultiLevelPinkNoiseWindModel shear = opt.getMultiLevelWindModel();
        shear.clearLevels();
        shear.setAltitudeReference(WindModel.AltitudeReference.AGL);
        double directionRad = Math.toRadians(env.windDirectionDeg);
        java.util.TreeSet<Double> levels = new java.util.TreeSet<>();
        for (double a : WIND_SHEAR_LEVELS_M) levels.add(a);
        if (aloft != null) for (double h : aloft.heightM) if (h > 0 && h <= WIND_SHEAR_LEVELS_M[WIND_SHEAR_LEVELS_M.length - 1]) levels.add(h);
        double surf = aloft == null ? 0 : aloft.surfaceSpeed(), surfDir = aloft == null ? 0 : aloft.surfaceDir();
        for (double altitude : levels) {
            double speed, dirRad = directionRad;
            if (altitude <= 0.0) speed = 0.0;
            else if (aloft == null) speed = env.windSpeedAvgMs * Math.pow(altitude / WIND_SHEAR_REFERENCE_HEIGHT_M, WIND_SHEAR_EXPONENT);
            else {
                double[] w = aloft.at(altitude);
                speed = surf >= 1.0 ? w[0] * env.windSpeedAvgMs / surf : Math.max(0, w[0] + env.windSpeedAvgMs - surf);
                dirRad = Math.toRadians(w[1] + env.windDirectionDeg - surfDir);
            }
            double stddev = altitude > 0 && aloft != null && aloft.gustRatio != null
                    ? env.windSpeedAvgMs * env.turbulenceIntensity * aloft.gustRatioAt(altitude) : speed * env.turbulenceIntensity;
            // OpenRocket's signature is addWindLevel(altitude, speed, direction, stddev).
            shear.addWindLevel(altitude, speed, dirRad, stddev);
        }
        if (seed != null) {
            WindSeeder.seedLevels(shear, seed);
        }
        opt.setWindModelType(WindModelType.MULTI_LEVEL);
    }

    public static class FlightResult {
        public final boolean ok;
        public final double apogeeM;
        public final double flightTimeS;
        public final String error;

        private FlightResult(boolean ok, double apogeeM, double flightTimeS, String error) {
            this.ok = ok;
            this.apogeeM = apogeeM;
            this.flightTimeS = flightTimeS;
            this.error = error;
        }

        static FlightResult success(double apogeeM, double flightTimeS) {
            return new FlightResult(true, apogeeM, flightTimeS, null);
        }

        static FlightResult failure(String error) {
            return new FlightResult(false, Double.NaN, Double.NaN, error);
        }
    }
}

