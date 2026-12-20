package com.arc.sim;

import com.arc.sim.lib.MotorLibrary;
import com.arc.sim.lib.RocketOptions;
import com.arc.sim.lib.Json;
import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.motor.Motor;
import info.openrocket.core.motor.MotorConfiguration;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.FlightConfigurationId;
import info.openrocket.core.rocketcomponent.InnerTube;
import info.openrocket.core.rocketcomponent.MotorMount;
import info.openrocket.core.rocketcomponent.Rocket;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Flies one rocket on every ARC-legal motor that fits its mount (in production, F class or lower, 80 N-s at most),
 * each with the standard delay nearest the one that would open the parachute at apogee, and ranks them by ARC score.
 */
public final class MotorCompare {

    private MotorCompare() {
    }

    public static final class Row {
        public String spec, label, impulseClass;
        public double impulseNs, avgThrustN, burnS, launchMassKg, apogeeM, timeS, score, railSpeed, delayUsed, delayBest, thrustToWeight;
        public boolean ok;
        public String error;

        public Map<String, Object> toJson() {
            return Json.map("spec", spec, "label", label, "class", impulseClass, "impulseNs", impulseNs, "avgThrustN", avgThrustN, "burnS", burnS,
                    "launchMassG", n(launchMassKg * 1000), "apogeeFt", n(apogeeM / ArcScore.FT), "timeS", n(timeS), "score", n(score),
                    "railSpeed", n(railSpeed), "delayUsed", n(delayUsed), "delayBest", n(delayBest), "thrustToWeight", n(thrustToWeight),
                    "ok", ok, "error", error);
        }

        private static Double n(double v) {
            return Double.isNaN(v) || Double.isInfinite(v) ? null : v;
        }
    }

    /** The diameter (mm) of the motor the rocket flies now, or of its first motor mount. NaN if it has neither. */
    public static double mountDiameterMm(Rocket rocket, FlightConfigurationId id) {
        for (MotorMount mm : MotorLibrary.mounts(rocket)) {
            MotorConfiguration mc = mm.getMotorConfig(id);
            if (mc != null && mc.getMotor() != null) return mc.getMotor().getDiameter() * 1000;
        }
        for (MotorMount mm : MotorLibrary.mounts(rocket)) if (mm instanceof InnerTube it) return it.getInnerRadius() * 2000;
        return Double.NaN;
    }

    /** ARC-legal motors of this diameter, one per maker and designation. */
    public static List<ThrustCurveMotor> candidates(double diameterMm, int max) {
        MotorLibrary.Query q = new MotorLibrary.Query();
        q.diameterMm = diameterMm;
        q.includeOutOfProduction = false;
        q.limit = 2000;
        Set<String> seen = new LinkedHashSet<>();
        List<ThrustCurveMotor> out = new ArrayList<>();
        for (ThrustCurveMotor m : MotorLibrary.search(q)) {
            if (m.getTotalImpulseEstimate() > SafetyCheck.ARC_MAX_IMPULSE_NS || m.getTotalImpulseEstimate() < 10) continue; // below D is too little for 650 g
            String spec = m.getManufacturer().getSimpleName() + "|" + m.getDesignation();
            // The same motor can be listed under two maker names (Estes / Estes Industries): one row each.
            String same = m.getDesignation().replaceAll("[^A-Za-z0-9]", "").toUpperCase() + "|" + Math.round(m.getTotalImpulseEstimate());
            if (seen.add(same)) out.add(m);
            if (out.size() >= max) break;
        }
        return out;
    }

    public static List<Row> run(OpenRocketDocument base, FlightCal cal, EnvironmentPoint env, ArcScore.Targets t, int max, ProgressListener progress) throws Exception {
        Rocket rocket = base.getRocket();
        FlightConfigurationId id = base.getSimulationCount() > 0 ? base.getSimulation(0).getFlightConfigurationId() : rocket.getSelectedConfiguration().getFlightConfigurationID();
        double dia = mountDiameterMm(rocket, id);
        if (Double.isNaN(dia)) throw new IllegalStateException("The rocket has no motor mount.");
        List<ThrustCurveMotor> motors = candidates(dia, max);
        if (motors.isEmpty()) throw new IllegalStateException(String.format("No ARC-legal motors of %.0f mm in the library.", dia));
        List<Row> rows = new ArrayList<>();
        int i = 0;
        for (ThrustCurveMotor m : motors) {
            if (Thread.currentThread().isInterrupted()) break;
            if (progress != null) progress.onProgress(i++, motors.size(), 0);
            Row r = new Row();
            r.spec = m.getManufacturer().getSimpleName() + "|" + m.getDesignation();
            r.label = m.getManufacturer().getSimpleName() + " " + m.getDesignation();
            r.impulseNs = m.getTotalImpulseEstimate();
            r.impulseClass = MotorLibrary.impulseClass(r.impulseNs);
            r.avgThrustN = m.getAverageThrustEstimate();
            r.burnS = m.getBurnTimeEstimate();
            try {
                OpenRocketDocument work = base.copy();
                RocketOptions.fromJson(Json.map("motor", r.spec)).applyTo(work);
                SimRunner runner = new SimRunner(work);
                runner.setCalibration(cal);
                SimRunner.Details d = runner.runDetailed(env, 3141);
                r.delayBest = d.optimumDelayS;
                double[] delays = m.getStandardDelays();
                r.delayUsed = Double.NaN;
                for (double x : delays) {
                    if (Double.isNaN(x) || x <= 0 || Double.isInfinite(x)) continue;
                    if (Double.isNaN(r.delayUsed) || Math.abs(x - r.delayBest) < Math.abs(r.delayUsed - r.delayBest)) r.delayUsed = x;
                }
                if (!Double.isNaN(r.delayUsed)) {
                    RocketOptions.fromJson(Json.map("motor", r.spec, "delayS", r.delayUsed)).applyTo(work);
                    d = runner.runDetailed(env, 3141);
                }
                r.ok = d.result.ok;
                r.error = d.result.error;
                r.apogeeM = d.result.apogeeM;
                r.timeS = d.result.flightTimeS;
                r.launchMassKg = d.launchMassKg;
                r.railSpeed = d.railExitSpeed;
                r.thrustToWeight = r.avgThrustN / (d.launchMassKg * 9.80665);
                r.score = r.ok ? t.score(r.apogeeM, r.timeS) : Double.NaN;
            } catch (Exception e) {
                r.ok = false;
                r.error = e.getMessage();
            }
            rows.add(r);
        }
        rows.sort((a, b) -> Double.compare(Double.isNaN(a.score) ? 1e9 : a.score, Double.isNaN(b.score) ? 1e9 : b.score));
        return rows;
    }
}
