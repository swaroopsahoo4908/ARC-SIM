package com.arc.sim;

import info.openrocket.core.masscalc.MassCalculator;
import info.openrocket.core.masscalc.RigidBody;
import info.openrocket.core.rocketcomponent.AxialStage;
import info.openrocket.core.rocketcomponent.FlightConfiguration;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.simulation.MotorClusterState;
import info.openrocket.core.simulation.SimulationStatus;
import info.openrocket.core.simulation.listeners.AbstractSimulationListener;

import java.util.Random;

/**
 * How one flight's rocket differs from the nominal one: the things that change from one real launch to the next
 * besides the weather. Weather-Driven Design's local sweep draws one per sample ({@link #draw}); {@code null} flies the rocket as
 * designed.
 *
 * <p>Default spreads (one standard deviation, each can be set per run):
 * <ul>
 *   <li>Motor total impulse 3%: motor-to-motor scatter of hobby reloads and single-use motors is a few percent;
 *   certification allows more. Thrust scales, burn time stays.</li>
 *   <li>Dry mass 1% (about 6 g on a 600 g ARC rocket: scale error, glue, paint) and CG 3 mm along the body.</li>
 *   <li>Parachute Cd 5% (packing, canopy porosity, shroud length).</li>
 *   <li>Rod tilt 1 deg, into the wind (rails are never quite vertical).</li>
 * </ul>
 */
public final class Variation {

    public double impulse = 1, dryMass = 1, cgShiftM = 0, chuteCd = 1, rodTiltDeg = 0;

    public static final double IMPULSE_SD = 0.03, DRY_MASS_SD = 0.01, CG_SD_M = 0.003, CHUTE_CD_SD = 0.05, ROD_TILT_SD_DEG = 1.0;

    public static Variation draw(Random r, double impulseSd, double massSd, double cgSdM, double chuteSd, double rodSdDeg) {
        Variation v = new Variation();
        v.impulse = Math.max(0.5, 1 + impulseSd * r.nextGaussian());
        v.dryMass = Math.max(0.5, 1 + massSd * r.nextGaussian());
        v.cgShiftM = cgSdM * r.nextGaussian();
        v.chuteCd = Math.max(0.3, 1 + chuteSd * r.nextGaussian());
        v.rodTiltDeg = Math.min(15, Math.abs(rodSdDeg * r.nextGaussian()));
        return v;
    }

    public static Variation draw(Random r) {
        return draw(r, IMPULSE_SD, DRY_MASS_SD, CG_SD_M, CHUTE_CD_SD, ROD_TILT_SD_DEG);
    }

    boolean changesMass() {
        return Math.abs(dryMass - 1) > 1e-12 || Math.abs(cgShiftM) > 1e-12;
    }

    /**
     * Sets the stage's mass and CG to the varied dry values (OpenRocket's override on the stage, for itself and
     * everything in it) and returns how to put them back. One-stage rockets only; others fly unvaried mass.
     */
    FlightCal.Restore applyMass(Rocket rocket, FlightConfiguration config) {
        if (!changesMass() || rocket.getStageCount() != 1) return () -> {
        };
        AxialStage st = (AxialStage) rocket.getChild(0);
        boolean mo = st.isMassOverridden(), co = st.isCGOverridden();
        boolean sm = st.isSubcomponentsOverriddenMass(), sc = st.isSubcomponentsOverriddenCG();
        double m0 = st.getOverrideMass(), x0 = st.getOverrideCGX();
        RigidBody dry = MassCalculator.calculateStructure(config);
        double stageX = st.getComponentLocations()[0].x;
        double mass = dry.getMass() * dryMass;
        double cgLocal = dry.getCM().x - stageX + cgShiftM;
        st.setMassOverridden(true);
        st.setSubcomponentsOverriddenMass(true);
        st.setOverrideMass(mass);
        st.setCGOverridden(true);
        st.setSubcomponentsOverriddenCG(true);
        st.setOverrideCGX(cgLocal);
        return () -> {
            st.setOverrideMass(m0);
            st.setOverrideCGX(x0);
            st.setSubcomponentsOverriddenMass(sm);
            st.setSubcomponentsOverriddenCG(sc);
            st.setMassOverridden(mo);
            st.setCGOverridden(co);
        };
    }

    /**
     * Motor thrust: {@code force} scales the thrust, {@code time} speeds the burn up (above 1) or slows it down.
     * Temperature changes both by the same factor, so the impulse stays; impulse scatter changes the force only.
     * When a cold motor's curve outlasts OpenRocket's burnout time the tail is cut (under 1% of impulse at -15 C).
     */
    static final class ThrustScale extends AbstractSimulationListener {
        final double force, time;

        ThrustScale(double force, double time) {
            this.force = force;
            this.time = time;
        }

        @Override
        public double preSimpleThrustCalculation(SimulationStatus status) {
            if (Math.abs(time - 1) < 1e-12) return Double.NaN;
            double t = status.getSimulationTime(), thrust = 0;
            for (MotorClusterState m : status.getActiveMotors()) {
                double ign = m.getIgnitionTime();
                thrust += m.getThrust(ign + time * (t - ign));
            }
            return thrust * force;
        }

        @Override
        public double postSimpleThrustCalculation(SimulationStatus status, double thrust) {
            return Math.abs(time - 1) < 1e-12 ? thrust * force : thrust;
        }

        @Override
        public boolean isSystemListener() {
            return true;
        }
    }

    /**
     * Grain temperature: chamber pressure, and with it thrust, rises about 0.2% per kelvin for AP/HTPB/Al composite
     * propellant (pressure temperature sensitivity measured at 0.002-0.0025 1/K between 233 and 323 K, Florczak et
     * al., High Energy Materials 11(2), 2019), and the burn shortens in step, keeping the impulse. Reference 20 C,
     * near the certification tests. Black-powder motors are less sensitive; the same factor is used for all.
     */
    public static final double PRESSURE_SENSITIVITY_PER_K = 0.002;
    public static final double REFERENCE_TEMP_C = 20.0;

    static double temperatureFactor(double tempC) {
        double k = 1 + PRESSURE_SENSITIVITY_PER_K * (tempC - REFERENCE_TEMP_C);
        return Math.max(0.8, Math.min(1.2, k));
    }

    public static final String MOTOR_TEMPERATURE = "sim.motorTemperature";

    /** Whether flights correct motor thrust for the launch temperature (Settings, on by default). */
    public static boolean motorTemperature() {
        String sys = System.getProperty("arcsim.motorTemperature");
        if (sys != null) return Boolean.parseBoolean(sys);
        return Boolean.parseBoolean(AppConfig.get().getField(MOTOR_TEMPERATURE, "true"));
    }
}
