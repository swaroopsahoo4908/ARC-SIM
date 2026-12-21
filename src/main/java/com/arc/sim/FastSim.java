package com.arc.sim;

import info.openrocket.core.aerodynamics.BarrowmanCalculator;
import info.openrocket.core.logging.WarningSet;
import info.openrocket.core.masscalc.RigidBody;
import info.openrocket.core.rocketcomponent.BodyTube;
import info.openrocket.core.rocketcomponent.CenteringRing;
import info.openrocket.core.rocketcomponent.FlightConfiguration;
import info.openrocket.core.rocketcomponent.RadiusRingComponent;
import info.openrocket.core.rocketcomponent.RingComponent;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.rocketcomponent.ThicknessRingComponent;
import info.openrocket.core.rocketcomponent.Transition;
import info.openrocket.core.simulation.FlightEvent;
import info.openrocket.core.simulation.SimulationStatus;
import info.openrocket.core.simulation.exception.SimulationException;
import info.openrocket.core.simulation.listeners.AbstractSimulationListener;
import info.openrocket.core.simulation.listeners.system.OptimumCoastListener;
import info.openrocket.core.util.ModID;

/**
 * Takes work out of an OpenRocket flight that doesn't change the flight. Measured on the MOD3C (Dec 2026), about
 * 3/4 of a run's time went to three things OpenRocket redoes for no new answer:
 * <ol>
 *   <li>When the parachute comes out before apogee, OpenRocket flies the whole rocket a second time from the pad
 *   with the parachute held in, only to report the "optimum delay". Engines that read apogee and flight time
 *   don't use that number, so {@link #skipCoast} ends that second flight at once. Launch-day checks, which do
 *   show the optimum delay, keep it.</li>
 *   <li>Every force evaluation (4 per RK4 step) re-checks the airframe for gaps and diameter jumps, formatting
 *   positions as text to compare them, only to raise warnings. The geometry can't change mid-flight, so the
 *   check runs once per configuration and its warnings are replayed.</li>
 *   <li>Parts sized "automatic" (centering rings, bulkheads, couplers, engine blocks, body tubes, transitions,
 *   nose cones) look their radius up through their neighbours' absolute positions on every mass and drag call.
 *   The flight runs on OpenRocket's private copy of the rocket, so on a one-stage rocket those radii are worked
 *   out once on that copy and pinned there; the saved design is never touched. (Staging changes which
 *   neighbours a radius looks at, so multi-stage rockets and pods keep OpenRocket's live lookup.)</li>
 * </ol>
 * Also, the structure's mass, CG and inertia are worked out once per flight instead of on every RK4 sub-step.
 * Each of these returns bit-identical apogee, flight time and trajectory ({@code FastSimTest} checks that).
 */
public final class FastSim extends AbstractSimulationListener {

    private final boolean skipCoast;

    private FastSim(boolean skipCoast) {
        this.skipCoast = skipCoast;
    }

    /** For runs that only read the flight itself (apogee, time, trajectory). */
    public static FastSim run() {
        return new FastSim(true);
    }

    /** For runs whose results include OpenRocket's optimum ejection delay. */
    public static FastSim detailed() {
        return new FastSim(false);
    }

    /** True when this one flies the optimum-delay flight too. */
    boolean keepsCoast() {
        return !skipCoast;
    }

    // Structure mass: OpenRocket asks for it, then for the motor mass, through the same listener hook, on every
    // acceleration evaluation (RK4 and Euler steppers alike). The structure can't change mid-flight, so the first
    // answer is kept and handed back until the configuration or rocket changes.
    private boolean nextIsStructure = true, thisIsStructure;
    private FlightConfiguration massConfig;
    private ModID massConfigMod, massRocketMod;
    private long massStages;
    private RigidBody structure;

    @Override
    public RigidBody preMassCalculation(SimulationStatus status) {
        thisIsStructure = nextIsStructure;
        nextIsStructure = !nextIsStructure;
        if (!thisIsStructure || structure == null) return null;
        FlightConfiguration c = status.getConfiguration();
        if (c != massConfig || c.getModID() != massConfigMod || c.getRocket().getModID() != massRocketMod
                || activeStages(c) != massStages) {
            structure = null;
            return null;
        }
        return structure;
    }

    @Override
    public RigidBody postMassCalculation(SimulationStatus status, RigidBody mass) {
        if (thisIsStructure && mass != null) {
            FlightConfiguration c = status.getConfiguration();
            massConfig = c;
            massConfigMod = c.getModID();
            massRocketMod = c.getRocket().getModID();
            massStages = activeStages(c);
            structure = mass;
        }
        return null;
    }

    @Override
    public void startSimulation(SimulationStatus status) throws SimulationException {
        if (status.getSimulationConditions().getSimulationListenerList().contains(OptimumCoastListener.INSTANCE)) {
            // The optimum-delay flight. Nothing reads it on the fast path.
            if (skipCoast) status.addEvent(new FlightEvent(FlightEvent.Type.SIMULATION_END, 0));
        }
        if (!(status.getSimulationConditions().getAerodynamicCalculator() instanceof CachedBarrowman)) {
            status.getSimulationConditions().setAerodynamicCalculator(new CachedBarrowman());
        }
        Rocket copy = status.getConfiguration().getRocket();
        if (copy != status.getSimulationConditions().getRocket() && singleStack(copy)) pinAutoRadii(copy);
    }

    /**
     * Automatic radii are looked up through the neighbours that are active, and staging changes which those are, so
     * radii are pinned only on a one-stage rocket with no side boosters or pods.
     */
    static boolean singleStack(Rocket r) {
        if (r.getStageCount() != 1) return false;
        for (RocketComponent c : r) {
            if (c instanceof info.openrocket.core.rocketcomponent.ParallelStage
                    || c instanceof info.openrocket.core.rocketcomponent.PodSet) return false;
        }
        return true;
    }

    /**
     * Pins every automatic radius on OpenRocket's flight copy (rings, body tubes, transitions and nose cones) to the
     * value it works out to right now. All values are read first and set after, so no pinned radius feeds another.
     */
    static void pinAutoRadii(Rocket copy) {
        java.util.List<Runnable> pins = new java.util.ArrayList<>();
        for (RocketComponent c : copy) {
            if (c instanceof RingComponent ring && (c instanceof RadiusRingComponent || c instanceof ThicknessRingComponent)) {
                if (ring.isOuterRadiusAutomatic()) {
                    double r = ring.getOuterRadius();
                    pins.add(() -> ring.setOuterRadius(r));
                }
                if (c instanceof CenteringRing cr && cr.isInnerRadiusAutomatic()) {
                    double r = cr.getInnerRadius();
                    pins.add(() -> {
                        cr.getInnerRadius(); // leaves the worked-out value in the field
                        cr.setInnerRadiusAutomatic(false);
                    });
                    pins.add(() -> {
                        if (cr.getInnerRadius() != r) throw new IllegalStateException("inner radius moved");
                    });
                }
            } else if (c instanceof BodyTube t && t.isOuterRadiusAutomatic()) {
                double r = t.getOuterRadius();
                pins.add(() -> t.setOuterRadius(r));
            } else if (c instanceof Transition t) {
                if (t.isForeRadiusAutomatic()) {
                    double r = t.getForeRadius();
                    pins.add(() -> t.setForeRadius(r));
                }
                if (t.isAftRadiusAutomatic()) {
                    double r = t.getAftRadius();
                    pins.add(() -> t.setAftRadius(r));
                }
            }
        }
        pins.forEach(Runnable::run);
    }

    /**
     * Which stages are active, as bits. Staging switches stages on a configuration without a new mod ID, so the
     * caches check this as well (a two-stage flight drops the booster's mass and drag the moment it separates).
     */
    static long activeStages(FlightConfiguration c) {
        long bits = 0;
        for (info.openrocket.core.rocketcomponent.AxialStage st : c.getActiveStages()) {
            int n = st.getStageNumber();
            bits |= n >= 0 && n < 63 ? 1L << n : Long.MIN_VALUE;
        }
        return bits;
    }

    @Override
    public boolean isSystemListener() {
        return true;
    }

    @Override
    public FastSim clone() {
        return new FastSim(skipCoast);
    }

    /** OpenRocket's Barrowman calculator with the airframe check done once per configuration instead of per call. */
    public static final class CachedBarrowman extends BarrowmanCalculator {
        private FlightConfiguration checkedConfig;
        private ModID checkedConfigMod, checkedRocketMod;
        private long checkedStages;
        private WarningSet checkedWarnings;

        @Override
        public void checkGeometry(FlightConfiguration configuration, RocketComponent treeRoot, WarningSet warnings) {
            if (treeRoot != configuration.getRocket()) {
                super.checkGeometry(configuration, treeRoot, warnings);
                return;
            }
            long stages = activeStages(configuration);
            if (configuration != checkedConfig || configuration.getModID() != checkedConfigMod
                    || configuration.getRocket().getModID() != checkedRocketMod || stages != checkedStages) {
                WarningSet w = new WarningSet();
                super.checkGeometry(configuration, treeRoot, w);
                checkedConfig = configuration;
                checkedConfigMod = configuration.getModID();
                checkedRocketMod = configuration.getRocket().getModID();
                checkedStages = stages;
                checkedWarnings = w;
            }
            if (warnings != null) warnings.addAll(checkedWarnings);
        }

        @Override
        public CachedBarrowman newInstance() {
            return new CachedBarrowman();
        }
    }
}
