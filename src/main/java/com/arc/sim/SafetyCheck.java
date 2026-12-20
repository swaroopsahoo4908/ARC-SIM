package com.arc.sim;

import com.arc.sim.lib.Library;
import com.arc.sim.lib.ShockCordSpec;
import info.openrocket.core.motor.Motor;
import info.openrocket.core.motor.MotorConfiguration;
import info.openrocket.core.rocketcomponent.BodyTube;
import info.openrocket.core.rocketcomponent.FinSet;
import info.openrocket.core.rocketcomponent.FlightConfiguration;
import info.openrocket.core.rocketcomponent.FlightConfigurationId;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.MotorMount;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.rocketcomponent.ShockCord;
import info.openrocket.core.rocketcomponent.Streamer;
import info.openrocket.core.rocketcomponent.TrapezoidFinSet;
import info.openrocket.core.simulation.FlightData;
import info.openrocket.core.simulation.FlightDataBranch;
import info.openrocket.core.simulation.FlightDataType;
import info.openrocket.core.simulation.FlightEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Safety and structure checks on one simulated flight: the ARC 2027 rocket rules, thrust-to-weight, rail exit,
 * stability through the flight, fin flutter (NACA TN 4197 boundary, as simplified in Apogee Peak of Flight #291),
 * loads at boost, deployment and landing, and the shock cord.
 *
 * <p>ARC 2027 limits are from the 2027 rules (rev. 7/15/26): 650 g at liftoff, 650 mm long, F class or lower and
 * 80 N-s in total, parachute recovery with every part tethered, two eggs of 55-63 g, one body section at least
 * 66 mm OD and 300 mm long with any other section at least 9 mm different in OD, 6 ft of rigid launch guidance.
 */
public final class SafetyCheck {

    public static final double ARC_MAX_MASS_KG = 0.650, ARC_MIN_LENGTH_M = 0.650, ARC_MAX_IMPULSE_NS = 80.0;
    public static final double ARC_MIN_BIG_OD_M = 0.066, ARC_MIN_BIG_LEN_M = 0.300, ARC_MIN_OD_STEP_M = 0.009;
    public static final double ARC_MIN_GUIDE_M = 6 * 0.3048, EGG_MIN_KG = 0.055, EGG_MAX_KG = 0.063;
    private static final double G0 = 9.80665;

    /** go, caution, nogo or info. */
    public record Item(String group, String level, String title, String text) {
    }

    public static final class Result {
        public final List<Item> items = new ArrayList<>();
        public double massKg, lengthM, impulseNs, maxThrustN, avgThrustN, thrustToWeight, railSpeed, maxSpeed, maxMach;
        public double maxAccelG, stabilityRail, stabilityMin, flutterSpeedMin = Double.NaN, flutterMargin = Double.NaN;
        public double deploySpeed, deployLoadN = Double.NaN, landingSpeed, finShearGPa = Double.NaN;
        public String finShearSource = "";

        void add(String group, String level, String title, String text) {
            items.add(new Item(group, level, title, text));
        }

        public String worst() {
            String w = "go";
            for (Item i : items) {
                if (i.level.equals("nogo")) return "nogo";
                if (i.level.equals("caution")) w = "caution";
            }
            return w;
        }
    }

    // ------------------------------------------------------------------ materials

    /**
     * Shear modulus (Pa) of a fin material, solid. Printed PLA: Young's modulus from the Bambu Lab technical data
     * sheets (PLA Basic 2580 MPa X-Y, PLA Tough 2330, PLA Aero's bending modulus 1690), with G = E / (2 (1 + nu)),
     * nu = 0.36. That treats a print as isotropic, which it isn't; layer lines lower torsional stiffness, so the
     * flutter margin wants headroom. Aluminium 6061: 26 GPa. Anything else: NaN (enter it).
     */
    static double solidShearPa(String material) {
        String m = material == null ? "" : material.toLowerCase(Locale.ROOT);
        double nu = 0.36;
        if (m.contains("aero")) return 1.69e9 / (2 * (1 + nu));
        if (m.contains("tough")) return 2.33e9 / (2 * (1 + nu));
        if (m.contains("pla")) return 2.58e9 / (2 * (1 + nu));
        if (m.contains("alumin")) return 26e9;
        return Double.NaN;
    }

    /** Solid PLA is about 1240 kg/m3 (Bambu PLA Basic data sheet 1.26, generic 1.24); a lighter "PLA" material is infill. */
    static final double PLA_SOLID_DENSITY = 1240;

    // ------------------------------------------------------------------ the checks

    /**
     * @param finShearGPa shear modulus of the fins as printed, or NaN to work it out from the material
     */
    public static Result run(SimRunner runner, EnvironmentPoint env, double finShearGPa) throws Exception {
        Result r = new Result();
        Rocket rocket = runner.getDocument().getRocket();
        FlightConfigurationId cfgId = runner.getDocument().getSimulationCount() > 0
                ? runner.getDocument().getSimulation(0).getFlightConfigurationId() : rocket.getSelectedConfiguration().getFlightConfigurationID();
        FlightConfiguration cfg = rocket.getFlightConfiguration(cfgId);
        if (cfg == null) cfg = rocket.getSelectedConfiguration();

        runner.setSeed(4242);
        FlightData data = runner.simulateData(env);
        FlightDataBranch b = data.getBranch(0);
        double[] t = arr(b, FlightDataType.TYPE_TIME), v = arr(b, FlightDataType.TYPE_VELOCITY_TOTAL), alt = arr(b, FlightDataType.TYPE_ALTITUDE);
        double[] acc = arr(b, FlightDataType.TYPE_ACCELERATION_TOTAL), sos = arr(b, FlightDataType.TYPE_SPEED_OF_SOUND);
        double[] press = arr(b, FlightDataType.TYPE_AIR_PRESSURE), rho = arr(b, FlightDataType.TYPE_AIR_DENSITY), stab = arr(b, FlightDataType.TYPE_STABILITY);
        double[] thrust = arr(b, FlightDataType.TYPE_THRUST_FORCE), mass = arr(b, FlightDataType.TYPE_MASS), aoa = arr(b, FlightDataType.TYPE_AOA);
        double[] mach = arr(b, FlightDataType.TYPE_MACH_NUMBER);
        FlightEvent railEv = b.getFirstEvent(FlightEvent.Type.LAUNCHROD), apEv = b.getFirstEvent(FlightEvent.Type.APOGEE);
        FlightEvent depEv = b.getFirstEvent(FlightEvent.Type.RECOVERY_DEVICE_DEPLOYMENT), burnEv = b.getFirstEvent(FlightEvent.Type.BURNOUT);
        double tRail = railEv == null ? 0 : railEv.getTime(), tAp = apEv == null ? data.getTimeToApogee() : apEv.getTime();
        double tDep = depEv == null ? Double.NaN : depEv.getTime(), tBurn = burnEv == null ? Double.NaN : burnEv.getTime();
        double tEnd = Math.min(tAp, Double.isNaN(tDep) ? Double.MAX_VALUE : tDep);

        // ---------------- ARC 2027 rules
        String rules = "ARC 2027 rules";
        r.massKg = mass.length > 0 ? mass[0] : Double.NaN;
        r.add(rules, r.massKg <= ARC_MAX_MASS_KG ? "go" : "nogo", "Liftoff mass",
                String.format("%.1f g in the file (limit 650 g with motor and eggs). Weigh it: the scale decides.", r.massKg * 1000));
        r.lengthM = cfg.getLength();
        r.add(rules, r.lengthM >= ARC_MIN_LENGTH_M ? "go" : "nogo", "Length",
                String.format("%.0f mm (at least 650 mm, nose tip to the lowest point including fins).", r.lengthM * 1000));
        bodyTubes(r, rocket, rules);

        double impulse = 0, maxClass = 0;
        List<String> motors = new ArrayList<>();
        for (MotorMount mm : com.arc.sim.lib.MotorLibrary.mounts(rocket)) {
            MotorConfiguration mc = mm.getMotorConfig(cfgId);
            if (mc == null || mc.getMotor() == null) continue;
            Motor m = mc.getMotor();
            impulse += m.getTotalImpulseEstimate();
            maxClass = Math.max(maxClass, m.getTotalImpulseEstimate());
            r.maxThrustN = Math.max(r.maxThrustN, m.getMaxThrustEstimate());
            r.avgThrustN += m.getAverageThrustEstimate();
            motors.add(m.getDesignation());
        }
        r.impulseNs = impulse;
        if (motors.isEmpty()) {
            r.add(rules, "nogo", "Motor", "No motor in the flight configuration.");
        } else {
            boolean ok = impulse <= ARC_MAX_IMPULSE_NS + 1e-6 && maxClass <= 80 + 1e-6;
            r.add(rules, ok ? "go" : "nogo", "Motor impulse", String.format("%s: %.1f N-s in total (F or lower, 80 N-s at most). It must also be "
                    + "on the ARC certified motor list.", String.join(" + ", motors), impulse));
        }
        int chutes = 0, streamers = 0, cords = 0;
        List<Double> eggs = new ArrayList<>();
        for (RocketComponent c : rocket) {
            if (c instanceof Parachute) chutes++;
            if (c instanceof Streamer) streamers++;
            if (c instanceof ShockCord) cords++;
            if (c instanceof MassComponent mc && mc.getName().toLowerCase(Locale.ROOT).contains("egg")) {
                int n = mc.getName().matches("(?i).*\\b(2|two)\\b.*eggs?.*") ? 2 : 1;
                for (int i = 0; i < n; i++) eggs.add(mc.getComponentMass() / n);
            }
        }
        if (chutes == 0) r.add(rules, "nogo", "Recovery", streamers > 0 ? "Streamer only: ARC requires a parachute." : "No parachute in the file.");
        else r.add(rules, cords > 0 ? "go" : "caution", "Recovery", chutes + (chutes == 1 ? " parachute" : " parachutes")
                + (cords > 0 ? ", tethered with a shock cord." : ". No shock cord in the file: every part must come down tethered together."));
        if (eggs.isEmpty()) {
            r.add(rules, "info", "Eggs", "No mass component named \"egg\" found; two raw eggs of 55-63 g each, at most 45 mm in diameter, must fly.");
        } else {
            double tot = eggs.stream().mapToDouble(Double::doubleValue).sum();
            boolean ok = eggs.size() == 2 && eggs.stream().allMatch(x -> x >= EGG_MIN_KG - 1e-6 && x <= EGG_MAX_KG + 1e-6);
            StringBuilder each = new StringBuilder();
            for (double e : eggs) each.append(each.length() == 0 ? "" : ", ").append(String.format("%.0f g", e * 1000));
            r.add(rules, ok ? "go" : "caution", "Eggs", String.format("%d egg mass%s (%s, %.0f g in total). ARC eggs are 55-63 g each%s.",
                    eggs.size(), eggs.size() == 1 ? "" : "es", each, tot * 1000,
                    ok ? "" : eggs.size() == 2 ? "; if these include padding or a capsule that's fine, otherwise weigh the real eggs" : "; two must fly"));
        }
        double rod = runner.getDocument().getSimulationCount() > 0 ? runner.getDocument().getSimulation(0).getOptions().getLaunchRodLength() : Double.NaN;
        if (!Double.isNaN(rod)) r.add(rules, rod >= ARC_MIN_GUIDE_M - 0.01 ? "go" : "caution", "Launch guide",
                String.format("The simulation uses %.2f m (%.1f ft) of rail; ARC asks for at least 6 ft. Rail exit speed below uses this length.", rod, rod / 0.3048));

        // ---------------- Flight
        String fl = "Flight";
        r.thrustToWeight = r.massKg > 0 ? r.avgThrustN / (r.massKg * G0) : Double.NaN;
        double tw0 = Double.NaN;
        // Average thrust while on the rail, the number that sets rail exit speed.
        double sum = 0;
        int n = 0;
        for (int i = 0; i < t.length && t[i] <= tRail; i++) if (!Double.isNaN(thrust[i])) {
            sum += thrust[i];
            n++;
        }
        if (n > 0 && r.massKg > 0) tw0 = sum / n / (r.massKg * G0);
        r.add(fl, r.thrustToWeight >= 5 ? "go" : "caution", "Thrust to weight", String.format("%.1f : 1 on the motor's average thrust (%.1f N)%s; "
                + "5 : 1 or more is the usual rule of thumb.", r.thrustToWeight, r.avgThrustN, Double.isNaN(tw0) ? "" : String.format(", %.1f : 1 on the rail", tw0)));
        r.railSpeed = data.getLaunchRodVelocity();
        r.add(fl, r.railSpeed >= LaunchDay.MIN_RAIL_SPEED_MS ? "go" : "caution", "Rail exit", String.format("%.1f m/s (%.0f ft/s) off the rail; want 15 m/s.",
                r.railSpeed, r.railSpeed / 0.3048));
        r.stabilityRail = Double.NaN;
        r.stabilityMin = Double.NaN;
        double tMinStab = Double.NaN;
        for (int i = 0; i < t.length && t[i] <= tEnd; i++) {
            if (t[i] < tRail || Double.isNaN(stab[i]) || Double.isInfinite(stab[i]) || Double.isNaN(aoa[i])) continue;
            if (Double.isNaN(r.stabilityRail)) r.stabilityRail = stab[i];
            if (v[i] >= 15 && (Double.isNaN(r.stabilityMin) || stab[i] < r.stabilityMin)) {
                r.stabilityMin = stab[i];
                tMinStab = t[i];
            }
        }
        if (!Double.isNaN(r.stabilityRail)) {
            String lvl = r.stabilityRail < 1 || r.stabilityMin < 0.8 ? "nogo" : r.stabilityRail > LaunchDay.HIGH_STABILITY_CAL ? "caution" : "go";
            r.add(fl, lvl, "Stability", String.format("%.2f cal at rail exit, lowest %.2f cal at %.1f s while above 15 m/s. Want 1.0 or more; "
                    + "above 3 it weathercocks into the wind.", r.stabilityRail, r.stabilityMin, tMinStab));
        }
        r.maxSpeed = data.getMaxVelocity();
        r.maxMach = data.getMaxMachNumber();
        r.maxAccelG = data.getMaxAcceleration() / G0;
        double maxQ = 0;
        for (int i = 0; i < t.length && t[i] <= tAp; i++) if (!Double.isNaN(rho[i])) maxQ = Math.max(maxQ, 0.5 * rho[i] * v[i] * v[i]);
        r.add(fl, r.maxMach < 0.5 ? "go" : "caution", "Top speed", String.format("%.0f m/s (%.0f ft/s), Mach %.2f; peak dynamic pressure %.1f kPa; "
                + "peak acceleration %.1f g.", r.maxSpeed, r.maxSpeed / 0.3048, r.maxMach, maxQ / 1000, r.maxAccelG));

        // ---------------- Structure: fin flutter
        String st = "Structure";
        for (RocketComponent c : rocket) {
            if (!(c instanceof FinSet fs)) continue;
            flutter(r, fs, t, v, alt, sos, press, tAp, finShearGPa, st);
        }

        // ---------------- Recovery loads
        r.deploySpeed = data.getDeploymentVelocity();
        r.landingSpeed = data.getGroundHitVelocity();
        if (!Double.isNaN(tDep) && !Double.isNaN(r.deploySpeed)) {
            int i = idx(t, tDep);
            double cdA = 0;
            for (RocketComponent c : rocket) if (c instanceof Parachute p) cdA += p.getCD() * p.getArea();
            double q = 0.5 * (Double.isNaN(rho[i]) ? 1.2 : rho[i]) * r.deploySpeed * r.deploySpeed;
            // Opening shock: steady drag at that speed times an opening-load factor of 1.5 (a common estimate for small
            // flat or hemispherical canopies; it varies with canopy and packing).
            r.deployLoadN = q * cdA * 1.5;
            double m = Double.isNaN(mass[i]) ? r.massKg : mass[i];
            String delay = Double.isNaN(data.getOptimumDelay()) ? "" : String.format(" A %.1f s delay would open it near apogee.", data.getOptimumDelay());
            String when = Math.abs(tDep - tAp) < 0.05 ? "at apogee" : String.format("%.1f s %s apogee", Math.abs(tDep - tAp), tDep < tAp ? "before" : "after");
            r.add(st, r.deploySpeed <= LaunchDay.MAX_DEPLOY_MS ? "go" : "caution", "Deployment", String.format("Opens at %.1f m/s, %s: "
                    + "an opening shock of about %.0f N (%.0f lbf), %.0f g on the %.0f-gram rocket.%s", r.deploySpeed, when, r.deployLoadN,
                    r.deployLoadN / 4.448, r.deployLoadN / (m * G0), m * 1000, delay));
            shockCord(r, rocket, st);
        } else if (chutes > 0) {
            r.add(st, "caution", "Deployment", "The parachute never opened in the simulation: check the ejection delay and the deployment event.");
        }
        if (!Double.isNaN(r.landingSpeed)) {
            r.add(st, r.landingSpeed <= LaunchDay.MAX_LANDING_MS ? "go" : "caution", "Landing", String.format("%.1f m/s (%.0f ft/s) at touchdown; "
                    + "about 6 m/s (20 ft/s) or less keeps raw eggs whole.", r.landingSpeed, r.landingSpeed / 0.3048));
        }
        return r;
    }

    private static void bodyTubes(Result r, Rocket rocket, String group) {
        List<double[]> tubes = new ArrayList<>();
        for (RocketComponent c : rocket) if (c instanceof BodyTube bt) tubes.add(new double[]{bt.getOuterRadius() * 2, bt.getLength()});
        if (tubes.isEmpty()) {
            r.add(group, "nogo", "Body tubes", "No body tube found.");
            return;
        }
        double[] big = null;
        for (double[] tb : tubes) if (tb[0] >= ARC_MIN_BIG_OD_M - 5e-4 && tb[1] >= ARC_MIN_BIG_LEN_M - 5e-4 && (big == null || tb[1] > big[1])) big = tb;
        StringBuilder s = new StringBuilder();
        for (double[] tb : tubes) s.append(String.format("%s%.1f mm OD x %.0f mm", s.length() == 0 ? "" : ", ", tb[0] * 1000, tb[1] * 1000));
        if (big == null) {
            r.add(group, "nogo", "Body tubes", s + ". One section must be at least 66 mm OD and 300 mm long.");
            return;
        }
        boolean step = false, tooClose = false;
        for (double[] tb : tubes) {
            if (tb == big) continue;
            double d = Math.abs(tb[0] - big[0]);
            if (d >= ARC_MIN_OD_STEP_M - 5e-4) step = true;
            else if (d > 1e-4) tooClose = true;
        }
        String lvl = step && !tooClose ? "go" : step ? "caution" : "nogo";
        r.add(group, lvl, "Body tubes", s + String.format(". The %.1f mm section qualifies as the large one; ARC needs at least two diameters, "
                + "the others at least 9 mm different%s.", big[0] * 1000, tooClose ? " (one isn't)" : step ? "" : " (none is)"));
    }

    /**
     * Flutter boundary (NACA TN 4197 via Apogee Peak of Flight #291):
     * V_f = a sqrt( G / ( 1.337 AR^3 P (lambda + 1) / (2 (AR + 2) (t / c)^3) ) ), AR = b^2 / S for one fin.
     */
    static double flutterSpeed(double a, double pressure, double shear, double semiSpan, double area, double rootChord, double taper, double thick) {
        double ar = semiSpan * semiSpan / area;
        double denom = 1.337 * Math.pow(ar, 3) * pressure * (taper + 1) / (2 * (ar + 2) * Math.pow(thick / rootChord, 3));
        return a * Math.sqrt(shear / denom);
    }

    private static void flutter(Result r, FinSet fs, double[] t, double[] v, double[] alt, double[] sos, double[] press, double tAp,
                                double finShearGPa, String group) {
        double span = fs.getSpan(), area = fs.getPlanformArea(), root = fs.getLength(), thick = fs.getThickness();
        double taper = fs instanceof TrapezoidFinSet tf && tf.getRootChord() > 0 ? tf.getTipChord() / tf.getRootChord()
                : Math.max(0, Math.min(1, 2 * area / (span * root) - 1));
        if (fs instanceof TrapezoidFinSet tf) root = tf.getRootChord();
        double shear;
        String src;
        if (!Double.isNaN(finShearGPa) && finShearGPa > 0) {
            shear = finShearGPa * 1e9;
            src = String.format("G = %.2f GPa as entered", finShearGPa);
        } else {
            String mat = fs.getMaterial() == null ? "" : fs.getMaterial().getName();
            double solid = solidShearPa(mat);
            if (Double.isNaN(solid)) {
                r.add(group, "info", "Fin flutter: " + fs.getName(), "Material \"" + mat + "\" has no shear modulus here; enter the fins' shear modulus to check flutter.");
                return;
            }
            double dens = fs.getMaterial().getDensity();
            boolean pla = mat.toLowerCase(Locale.ROOT).contains("pla");
            double fill = pla && dens > 0 && dens < PLA_SOLID_DENSITY * 0.95 ? dens / PLA_SOLID_DENSITY : 1;
            shear = solid * fill;
            src = String.format(Locale.ROOT, "G = %.2f GPa for \"%s\"%s", shear / 1e9, mat,
                    fill < 1 ? String.format(" (solid %.2f GPa scaled by its density, %.0f%% of solid PLA)", solid / 1e9, fill * 100) : "");
        }
        r.finShearGPa = shear / 1e9;
        r.finShearSource = src;
        double minMargin = Double.NaN, vfAt = Double.NaN, vAt = Double.NaN, tAt = Double.NaN;
        for (int i = 0; i < t.length && t[i] <= tAp; i++) {
            if (v[i] < 5 || Double.isNaN(sos[i]) || Double.isNaN(press[i])) continue;
            double vf = flutterSpeed(sos[i], press[i], shear, span, area, root, taper, thick);
            double m = vf / v[i];
            if (Double.isNaN(minMargin) || m < minMargin) {
                minMargin = m;
                vfAt = vf;
                vAt = v[i];
                tAt = t[i];
            }
        }
        if (Double.isNaN(minMargin)) return;
        if (Double.isNaN(r.flutterMargin) || minMargin < r.flutterMargin) {
            r.flutterMargin = minMargin;
            r.flutterSpeedMin = vfAt;
        }
        String lvl = minMargin >= 1.5 ? "go" : minMargin >= 1.0 ? "caution" : "nogo";
        r.add(group, lvl, "Fin flutter: " + fs.getName(), String.format("Flutter speed %.0f m/s against %.0f m/s at %.1f s: margin %.2f (want 1.5+). "
                        + "%d fins, %.1f mm thick, span %.0f mm, root %.0f mm, taper %.2f; %s. A print is weaker across its layers than this assumes.",
                vfAt, vAt, tAt, minMargin, fs.getFinCount(), thick * 1000, span * 1000, root * 1000, taper, src));
    }

    private static void shockCord(Result r, Rocket rocket, String group) {
        double len = 0;
        ShockCord cord = null;
        for (RocketComponent c : rocket) if (c instanceof ShockCord sc) {
            cord = sc;
            len = Math.max(len, sc.getCordLength());
        }
        if (cord == null) return;
        double rocketLen = rocket.getSelectedConfiguration().getLength();
        String lenText = String.format("Cord %.2f m, %.1fx the rocket's length (2-3x is the usual advice, so the parts don't slam together).", len,
                len / rocketLen);
        ShockCordSpec spec = null;
        String mat = cord.getMaterial() == null ? "" : cord.getMaterial().getName();
        for (ShockCordSpec s : Library.get().cords()) if (s.name.equalsIgnoreCase(mat) || cord.getName().endsWith(s.name)) spec = s;
        if (spec != null && !Double.isNaN(spec.ratedLb) && !Double.isNaN(r.deployLoadN)) {
            double sf = spec.ratedLb * 4.448 / r.deployLoadN;
            r.add(group, sf >= 4 && len >= 2 * rocketLen ? "go" : "caution", "Shock cord", String.format("%s rated %.0f lb: %.0fx the opening shock. %s",
                    spec.name, spec.ratedLb, sf, lenText));
        } else {
            r.add(group, len >= 2 * rocketLen ? "go" : "caution", "Shock cord", lenText + " No strength rating for \"" + mat + "\" in the library.");
        }
    }

    private static int idx(double[] t, double at) {
        int best = 0;
        for (int i = 0; i < t.length; i++) if (Math.abs(t[i] - at) < Math.abs(t[best] - at)) best = i;
        return best;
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
