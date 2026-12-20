package com.arc.sim;

import com.arc.sim.lib.Json;
import info.openrocket.core.rocketcomponent.RecoveryDevice;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.simulation.FlightData;
import info.openrocket.core.simulation.FlightDataBranch;
import info.openrocket.core.simulation.FlightDataType;
import info.openrocket.core.simulation.FlightEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What a browser needs to fly a rocket by itself: thrust and mass against time, the drag coefficient against Mach
 * (boosting and coasting, read off one OpenRocket flight, so the rocket's shape, finish and any flight-log calibration
 * are in it), the reference area, the parachutes' Cd x area, the deployment delay after burnout, and the launch
 * setup. {@code quick.js}'s 3-DOF solver flies that in a few milliseconds, so ballast, wind and delay can be changed
 * instantly, and Launch Day still answers with no signal at the field.
 */
public final class QuickModel {

    private QuickModel() {
    }

    public static Map<String, Object> build(SimRunner runner, EnvironmentPoint env) throws Exception {
        runner.setSeed(2718);
        // No gusts for the tables: the drag coefficient is a property of the rocket, not of the wind.
        EnvironmentPoint calm = new EnvironmentPoint(env.windSpeedAvgMs, 0, 0, env.windDirectionDeg, env.temperatureC, env.pressureMbar,
                env.rodAngleDeg, env.site);
        FlightData data = runner.simulateData(calm);
        FlightDataBranch b = data.getBranch(0);
        double[] t = arr(b, FlightDataType.TYPE_TIME), thrust = arr(b, FlightDataType.TYPE_THRUST_FORCE), mass = arr(b, FlightDataType.TYPE_MASS);
        double[] mach = arr(b, FlightDataType.TYPE_MACH_NUMBER), cd = arr(b, FlightDataType.TYPE_DRAG_COEFF), area = arr(b, FlightDataType.TYPE_REFERENCE_AREA);
        FlightEvent burn = b.getFirstEvent(FlightEvent.Type.BURNOUT), apo = b.getFirstEvent(FlightEvent.Type.APOGEE), dep = b.getFirstEvent(FlightEvent.Type.RECOVERY_DEVICE_DEPLOYMENT);
        FlightEvent lift = b.getFirstEvent(FlightEvent.Type.LIFTOFF);
        double tBurn = burn == null ? Double.NaN : burn.getTime(), tApo = apo == null ? data.getTimeToApogee() : apo.getTime();
        double tDep = dep == null ? Double.NaN : dep.getTime();

        // Thrust and mass until burnout (+ one sample).
        List<Object> thrustCurve = new ArrayList<>(), massCurve = new ArrayList<>();
        double end = Double.isNaN(tBurn) ? tApo : tBurn + 0.05;
        double lastT = -1;
        for (int i = 0; i < t.length && t[i] <= end; i++) {
            if (t[i] - lastT < 0.009 && i > 0) continue;
            lastT = t[i];
            thrustCurve.add(List.of(round(t[i], 4), round(nz(thrust[i]), 4)));
            massCurve.add(List.of(round(t[i], 4), round(nz(mass[i]), 6)));
        }
        double burnoutMass = mass[Math.min(mass.length - 1, idx(t, end))];

        // Cd against Mach in bins of 0.005, separately with the motor burning and coasting, ascent only.
        List<Object> boost = table(t, mach, cd, thrust, true, tApo), coast = table(t, mach, cd, thrust, false, tApo);
        double refArea = Double.NaN;
        for (double a : area) if (!Double.isNaN(a) && a > 0) {
            refArea = a;
            break;
        }

        double cdA = 0;
        FlightCal cal = runner.calibration();
        for (RocketComponent c : runner.getDocument().getRocket()) {
            if (c instanceof RecoveryDevice rd) cdA += rd.getCD() * rd.getArea() * c.getInstanceCount() * (cal == null ? 1 : cal.chuteFactor);
        }
        // Pitch: normal force slope and centre of pressure from OpenRocket's Barrowman calculator, CG and inertia from
        // the flight, and what OpenRocket's pitch damping needs (body planform and fins), so the page can let the
        // rocket turn into the wind the way OpenRocket does instead of pointing straight into it.
        info.openrocket.core.rocketcomponent.FlightConfiguration cfg = runner.getDocument().getRocket()
                .getFlightConfiguration(runner.getDocument().getSimulation(0).getFlightConfigurationId());
        info.openrocket.core.aerodynamics.FlightConditions fc = new info.openrocket.core.aerodynamics.FlightConditions(cfg);
        fc.setMach(0.2);
        fc.setAOA(Math.toRadians(1));
        info.openrocket.core.aerodynamics.AerodynamicForces af = new info.openrocket.core.aerodynamics.BarrowmanCalculator()
                .getAerodynamicForces(cfg, fc, new info.openrocket.core.logging.WarningSet());
        double cnAlpha = af.getCN() / Math.sin(Math.toRadians(1));
        // Normal force and centre of pressure against angle of attack, as OpenRocket computes them (body lift grows with
        // sin^2 of the angle), for the slow, steep angles a rocket sees in wind just off the rail.
        List<Object> cnTable = new ArrayList<>();
        info.openrocket.core.aerodynamics.BarrowmanCalculator bc = new info.openrocket.core.aerodynamics.BarrowmanCalculator();
        for (int deg = 0; deg <= 90; deg += 2) {
            fc.setAOA(Math.toRadians(Math.max(deg, 0.01)));
            info.openrocket.core.aerodynamics.AerodynamicForces f = bc.getAerodynamicForces(cfg, fc, new info.openrocket.core.logging.WarningSet());
            cnTable.add(List.of(deg, round(f.getCN(), 6), round(f.getCP().x, 5)));
        }
        double[] cgx = arr(b, FlightDataType.TYPE_CG_LOCATION), inertia = arr(b, FlightDataType.TYPE_LONGITUDINAL_INERTIA);
        List<Object> cgCurve = new ArrayList<>(), iCurve = new ArrayList<>();
        lastT = -1;
        for (int i = 0; i < t.length && t[i] <= tApo; i++) {
            if (t[i] - lastT < 0.05 && i > 0) continue;
            lastT = t[i];
            if (!Double.isNaN(cgx[i])) cgCurve.add(List.of(round(t[i], 3), round(cgx[i], 5)));
            if (!Double.isNaN(inertia[i])) iCurve.add(List.of(round(t[i], 3), round(inertia[i], 7)));
        }
        double planform = 0, bodyLen = 0;
        List<Object> fins = new ArrayList<>();
        for (RocketComponent c : cfg.getActiveComponents()) {
            if (c instanceof info.openrocket.core.rocketcomponent.SymmetricComponent sc) {
                planform += sc.getComponentPlanformArea();
                bodyLen += sc.getLength();
            }
            if (c instanceof info.openrocket.core.rocketcomponent.FinSet f) {
                double mid = f.toAbsolute(new info.openrocket.core.util.Coordinate(f.getLength() / 2))[0].x;
                fins.add(Json.map("n", Math.min(f.getFinCount(), 4), "area", f.getPlanformArea(), "xMid", mid));
            }
        }
        double rod = runner.getDocument().getSimulation(0).getOptions().getLaunchRodLength();
        double delay = Double.isNaN(tDep) || Double.isNaN(tBurn) ? Double.NaN : tDep - tBurn;
        return Json.map("version", 1, "refArea", refArea, "thrust", thrustCurve, "mass", massCurve, "burnoutMassKg", burnoutMass,
                "launchMassKg", mass[0], "burnoutS", nanNull(tBurn), "liftoffS", lift == null ? 0 : lift.getTime(), "cdBoost", boost, "cdCoast", coast,
                "chuteCdA", cdA, "deployDelayS", nanNull(delay), "deployAtApogee", !Double.isNaN(tDep) && Math.abs(tDep - tApo) < 0.15 && (Double.isNaN(delay) || delay > 30),
                "rodLengthM", rod, "rodAngleDeg", env.rodAngleDeg, "siteAltM", env.site.altitudeM, "motor", runner.motorLabel(),
                "calibration", cal == null ? null : cal.describe(),
                "cnAlpha", cnAlpha, "cpX", af.getCP().x, "cnTable", cnTable, "refLength", cfg.getReferenceLength(), "cg", cgCurve, "inertia", iCurve,
                "damping", Json.map("bodyDiameter", bodyLen > 0 ? planform / bodyLen : 0, "bodyLength", bodyLen, "fins", fins),
                // OpenRocket's own answer for these conditions, so the page can show how far the quick solver is off.
                "reference", Json.map("apogeeM", data.getMaxAltitude(), "timeS", data.getFlightTime(), "windAvg", env.windSpeedAvgMs,
                        "windDir", env.windDirectionDeg, "tempC", env.temperatureC, "pressureMbar", env.pressureMbar));
    }

    private static List<Object> table(double[] t, double[] mach, double[] cd, double[] thrust, boolean powered, double tApo) {
        java.util.TreeMap<Integer, double[]> bins = new java.util.TreeMap<>();
        for (int i = 0; i < t.length && t[i] <= tApo; i++) {
            if (Double.isNaN(mach[i]) || Double.isNaN(cd[i]) || cd[i] <= 0 || cd[i] > 5) continue;
            boolean on = !Double.isNaN(thrust[i]) && thrust[i] > 1e-3;
            if (on != powered) continue;
            double[] s = bins.computeIfAbsent((int) Math.round(mach[i] / 0.005), k -> new double[2]);
            s[0] += cd[i];
            s[1]++;
        }
        List<Object> out = new ArrayList<>();
        for (Map.Entry<Integer, double[]> e : bins.entrySet()) out.add(List.of(round(e.getKey() * 0.005, 4), round(e.getValue()[0] / e.getValue()[1], 5)));
        return out;
    }

    private static int idx(double[] t, double at) {
        int i = 0;
        while (i < t.length - 1 && t[i] < at) i++;
        return i;
    }

    private static double nz(double v) {
        return Double.isNaN(v) ? 0 : v;
    }

    private static Object nanNull(double v) {
        return Double.isNaN(v) ? null : v;
    }

    private static double round(double v, int d) {
        double p = Math.pow(10, d);
        return Math.round(v * p) / p;
    }

    private static double[] arr(FlightDataBranch b, FlightDataType type) {
        List<Double> l = b.get(type);
        int n = b.getLength();
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            Double d = l == null || i >= l.size() ? null : l.get(i);
            out[i] = d == null ? Double.NaN : d;
        }
        return out;
    }
}
