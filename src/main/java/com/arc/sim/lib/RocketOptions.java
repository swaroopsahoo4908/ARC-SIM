package com.arc.sim.lib;

import com.arc.sim.AppConfig;
import com.arc.sim.RocketComponents;
import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.document.Simulation;
import info.openrocket.core.file.GeneralRocketLoader;
import info.openrocket.core.file.GeneralRocketSaver;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.*;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Per-run changes to a rocket file: motor and delay, payload preset, parachute, shock cord, ballast and print
 * profile. Every engine (desktop and browser) runs on the original .ork unless one of these is set, in which case
 * {@link #prepare} writes a modified copy and the engine runs on that, so the original file is never touched.
 */
public final class RocketOptions {

    /** Motor spec understood by {@link MotorLibrary#find}; null keeps the file's motor. */
    public String motor;
    /** Ejection delay, s; NaN keeps the file's delay (or the motor's first standard delay when the motor changes). */
    public double delayS = Double.NaN;
    public String payloadPresetId;
    public String parachuteId;
    /**
     * The rocket's parachute (OpenRocket component id) that {@link #parachuteId} replaces: the one the engine holds
     * fixed. Null means the main parachute ({@link RocketComponents#findMainParachute}). Not saved with the options.
     */
    public String parachuteTarget;
    public String cordId;
    public double cordLengthM = Double.NaN;
    /** Total ballast, kg, split over the ballast components in their current ratio; NaN keeps it. */
    public double ballastKg = Double.NaN;
    public String printProfileId;
    /** With a print profile: also clear mass overrides on the printed parts so the profile's density is used. */
    public boolean printReplacesOverrides;

    public boolean isEmpty() {
        return blank(motor) && Double.isNaN(delayS) && blank(payloadPresetId) && blank(parachuteId) && blank(cordId)
                && Double.isNaN(cordLengthM) && Double.isNaN(ballastKg) && blank(printProfileId);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    public String describe() {
        List<String> p = new ArrayList<>();
        if (!blank(motor)) p.add("motor " + motor + (Double.isNaN(delayS) ? "" : "-" + fmt(delayS)));
        else if (!Double.isNaN(delayS)) p.add("delay " + fmt(delayS) + " s");
        if (!blank(payloadPresetId)) p.add("payload " + payloadPresetId);
        if (!blank(parachuteId)) p.add("parachute " + parachuteId);
        if (!blank(cordId)) p.add("cord " + cordId + (Double.isNaN(cordLengthM) ? "" : " " + fmt(cordLengthM) + " m"));
        else if (!Double.isNaN(cordLengthM)) p.add("cord length " + fmt(cordLengthM) + " m");
        if (!Double.isNaN(ballastKg)) p.add(String.format(Locale.ROOT, "ballast %.1f g", ballastKg * 1000));
        if (!blank(printProfileId)) p.add("print " + printProfileId);
        return p.isEmpty() ? "as saved" : String.join(", ", p);
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    public static RocketOptions fromJson(Map<String, Object> m) {
        RocketOptions o = new RocketOptions();
        if (m == null) return o;
        o.motor = emptyToNull(Json.str(m, "motor", null));
        o.delayS = Json.num(m, "delayS", Double.NaN);
        o.payloadPresetId = emptyToNull(Json.str(m, "payload", null));
        o.parachuteId = emptyToNull(Json.str(m, "parachute", null));
        o.cordId = emptyToNull(Json.str(m, "cord", null));
        o.cordLengthM = Json.num(m, "cordLengthM", Double.NaN);
        double bg = Json.num(m, "ballastG", Double.NaN);
        o.ballastKg = Double.isNaN(bg) ? Double.NaN : bg / 1000.0;
        o.printProfileId = emptyToNull(Json.str(m, "printProfile", null));
        o.printReplacesOverrides = Json.bool(m, "printReplacesOverrides", false);
        o.parachuteTarget = emptyToNull(Json.str(m, "parachuteTarget", null));
        return o;
    }

    public Map<String, Object> toJson() {
        return Json.map("motor", motor, "delayS", delayS, "payload", payloadPresetId, "parachute", parachuteId,
                "cord", cordId, "cordLengthM", cordLengthM, "ballastG", Double.isNaN(ballastKg) ? null : ballastKg * 1000,
                "printProfile", printProfileId, "printReplacesOverrides", printReplacesOverrides);
    }

    private static String emptyToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    // ----------------------------------------------------------------------------------------------------------------

    /** What {@link #applyTo} changed, line by line, for the log. */
    public static final class Report {
        public final List<String> lines = new ArrayList<>();

        void add(String s) {
            lines.add(s);
        }

        @Override
        public String toString() {
            return String.join("\n", lines);
        }
    }

    /** Applies the options to simulation 0's flight configuration of {@code doc}. */
    public Report applyTo(OpenRocketDocument doc) {
        Report rep = new Report();
        Rocket rocket = doc.getRocket();
        FlightConfigurationId fcid = doc.getSimulationCount() > 0 ? doc.getSimulation(0).getFlightConfigurationId()
                : rocket.getSelectedConfiguration().getFlightConfigurationID();

        if (!blank(motor)) {
            ThrustCurveMotor m = MotorLibrary.find(motor);
            if (m == null) throw new IllegalArgumentException("No motor matches '" + motor + "' in the motor library.");
            double d = delayS;
            if (Double.isNaN(d)) {
                double[] std = m.getStandardDelays();
                d = std != null && std.length > 0 ? std[0] : 0;
            }
            MotorMount mm = MotorLibrary.assign(rocket, fcid, m, d);
            RocketComponents.fitMotorSpacer(rocket, fcid);
            rep.add(String.format(Locale.ROOT, "Motor: %s %s (%.2f Ns curve), delay %s s, in %s", m.getManufacturer().getSimpleName(),
                    m.getDesignation(), m.getTotalImpulseEstimate(), fmt(d), ((RocketComponent) mm).getName()));
            String note = MotorLibrary.curveNote(m);
            if (note != null) rep.add("  " + note);
        } else if (!Double.isNaN(delayS)) {
            for (MotorMount mm : MotorLibrary.mounts(rocket)) {
                var mc = mm.getMotorConfig(fcid);
                if (mc != null && mc.getMotor() != null) {
                    mc.setEjectionDelay(delayS);
                    rep.add("Delay set to " + fmt(delayS) + " s");
                }
            }
        }

        if (!blank(payloadPresetId)) {
            PayloadPreset p = Library.get().payload(payloadPresetId);
            if (p == null) throw new IllegalArgumentException("No payload preset '" + payloadPresetId + "'.");
            RocketComponent fallback = firstBodyTube(rocket);
            RocketComponent parent = p.applyTo(rocket, fallback, 0.014);
            rep.add(String.format(Locale.ROOT, "Payload: %s, %.1f g total, in %s", p.name, p.totalMassKg() * 1000,
                    parent == null ? "?" : parent.getName()));
        }

        Parachute target = targetParachute(rocket);
        if (!blank(parachuteId)) {
            ParachuteSpec spec = Library.get().parachute(parachuteId);
            if (spec == null) throw new IllegalArgumentException("No parachute '" + parachuteId + "' in the library.");
            if (target == null) throw new IllegalArgumentException("The rocket has no parachute to replace.");
            String was = target.getName();
            spec.applyTo(target);
            rep.add(String.format(Locale.ROOT, "Parachute: %s replaces %s, %.0f mm, Cd %s, %s", spec.label(), was,
                    target.getDiameter() * 1000, Double.isNaN(spec.cd) ? "auto" : spec.cd,
                    spec.hasPublishedMass() ? String.format(Locale.ROOT, "%.1f g (published)", spec.massKg * 1000) : "mass computed"));
        }

        if (!blank(cordId) || !Double.isNaN(cordLengthM)) {
            ShockCordSpec spec = blank(cordId) ? null : Library.get().cord(cordId);
            if (!blank(cordId) && spec == null) throw new IllegalArgumentException("No shock cord '" + cordId + "' in the library.");
            ShockCord cord = RocketComponents.findShockCordFor(rocket, target);
            if (cord == null) {
                if (target == null) throw new IllegalArgumentException("The rocket has no parachute to tie a shock cord to.");
                cord = new ShockCord();
                target.getParent().addChild(cord);
            }
            if (spec != null) {
                spec.applyTo(cord, cordLengthM);
            } else if (cordLengthM > 0) {
                cord.setCordLength(cordLengthM); // a length on its own: the file's cord, longer or shorter
            }
            rep.add(String.format(Locale.ROOT, "Shock cord: %s, %.2f m%s", spec != null ? spec.name : cord.getName(), cord.getCordLength(),
                    target != null && cord.getParent() == target.getParent() ? "" : " (not beside the parachute)"));
        }

        if (!Double.isNaN(ballastKg)) {
            RocketComponents.BallastControl bc = new RocketComponents.BallastControl(RocketComponents.findBallastComponents(rocket));
            bc.setTotalKg(Math.max(0, ballastKg));
            rep.add(String.format(Locale.ROOT, "Ballast: %.1f g over %d component(s)", ballastKg * 1000, bc.count()));
        }

        if (!blank(printProfileId)) {
            PrintProfile prof = Library.get().profile(printProfileId);
            if (prof == null) throw new IllegalArgumentException("No print profile '" + printProfileId + "'.");
            rep.lines.addAll(applyPrintProfile(rocket, prof, printReplacesOverrides));
        }
        return rep;
    }

    /**
     * One line on the recovery the rocket flies with, after any options: the main (or target) parachute and its
     * shock cord. Inspect Rocket shows it so what's set and what's simulated can be compared at a glance.
     */
    public static String recoverySummary(Rocket rocket, Parachute chute) {
        if (chute == null) {
            try {
                chute = RocketComponents.findMainParachute(rocket);
            } catch (IllegalStateException e) {
                return "No parachute in this rocket.";
            }
        }
        ShockCord cord = RocketComponents.findShockCordFor(rocket, chute);
        double cd = chute.getCD();
        return String.format(Locale.ROOT, "Flies with: %s, %.0f mm (%.1f in), Cd %.2f%s, %.1f g; %s", chute.getName(),
                chute.getDiameter() * 1000, chute.getDiameter() / 0.0254, cd, chute.isCDAutomatic() ? " auto" : "",
                chute.getComponentMass() * 1000,
                cord == null ? "no shock cord" : String.format(Locale.ROOT, "%s, %.2f m, %.1f g", cord.getName(), cord.getCordLength(),
                        cord.getComponentMass() * 1000));
    }

    /** The parachute the options act on: {@link #parachuteTarget} if it's in the rocket, else the main one. */
    Parachute targetParachute(Rocket rocket) {
        if (!blank(parachuteTarget)) {
            for (RocketComponent c : rocket) if (c instanceof Parachute p && p.getID().toString().equals(parachuteTarget)) return p;
        }
        try {
            return RocketComponents.findMainParachute(rocket);
        } catch (IllegalStateException e) {
            return null;
        }
    }

    /**
     * Sets every structural part's material to the profile's density for that part's own wall thickness. Parts with a
     * mass override keep it unless {@code replaceOverrides}.
     */
    public static List<String> applyPrintProfile(RocketComponent root, PrintProfile prof, boolean replaceOverrides) {
        List<String> out = new ArrayList<>();
        int changed = 0;
        int kept = 0;
        for (RocketComponent c : root) {
            double t = printedThicknessM(c);
            if (!(t > 0)) continue;
            if (c.isMassOverridden() && !replaceOverrides) {
                kept++;
                continue;
            }
            if (c.isMassOverridden()) c.setMassOverridden(false);
            setMaterial(c, prof.materialFor(t));
            changed++;
        }
        out.add(String.format(Locale.ROOT, "Print profile %s: %d part(s) set%s", prof.name, changed,
                kept > 0 ? ", " + kept + " with a mass override left as is" : ""));
        return out;
    }

    /** The material of a part {@link #printedThicknessM} gives a thickness for. */
    public static info.openrocket.core.material.Material material(RocketComponent c) {
        return c instanceof ExternalComponent e ? e.getMaterial() : ((StructuralComponent) c).getMaterial();
    }

    public static void setMaterial(RocketComponent c, info.openrocket.core.material.Material m) {
        if (c instanceof ExternalComponent e) e.setMaterial(m);
        else ((StructuralComponent) c).setMaterial(m);
    }

    /** Wall thickness that decides a printed part's infill, or NaN for parts that aren't printed shells or plates. */
    public static double printedThicknessM(RocketComponent c) {
        // Tubes, noses and fins are external components, rings and bulkheads structural ones.
        if (!(c instanceof StructuralComponent) && !(c instanceof ExternalComponent)) return Double.NaN;
        if (c instanceof SymmetricComponent s) return s.isFilled() ? s.getForeRadius() : s.getThickness();
        if (c instanceof FinSet f) return f.getThickness();
        if (c instanceof RadiusRingComponent r) return r.getLength();
        if (c instanceof ThicknessRingComponent r) return r.getThickness();
        if (c instanceof LaunchLug l) return l.getThickness();
        return Double.NaN;
    }

    private static RocketComponent firstBodyTube(Rocket rocket) {
        BodyTube bt = findFirst(rocket, BodyTube.class);
        return bt;
    }

    @SuppressWarnings("unchecked")
    private static <T> T findFirst(RocketComponent root, Class<T> type) {
        for (RocketComponent c : root) if (type.isInstance(c)) return (T) c;
        return null;
    }

    /**
     * Returns {@code ork} when there is nothing to change. Otherwise loads it, applies the options, and saves the result
     * as a new file in {@code dir} (default: {@code OpenRocket/Prepared/} next to the app), logging what changed.
     */
    public File prepare(File ork, File dir, StringBuilder log) throws Exception {
        if (isEmpty()) return ork;
        info.openrocket.core.startup.OpenRocketCore.initialize();
        OpenRocketDocument doc = new GeneralRocketLoader(ork).load();
        Report rep = applyTo(doc);
        File outDir = dir != null ? dir : new File(new File(AppConfig.appDir(), "OpenRocket"), "Prepared");
        outDir.mkdirs();
        String base = ork.getName().replaceFirst("(?i)\\.ork$", "");
        String tag = describe().replaceAll("[^A-Za-z0-9.-]+", "_");
        if (tag.length() > 60) tag = tag.substring(0, 60);
        File out = new File(outDir, base + "__" + tag + "__" + com.arc.sim.OutputNaming.timestamp() + ".ork");
        new GeneralRocketSaver().save(out, doc);
        com.arc.sim.FlightCal.copy(ork, out);
        if (log != null) {
            log.append("Rocket options (").append(describe()).append("):\n");
            for (String l : rep.lines) log.append("  ").append(l).append('\n');
            log.append("  Modified copy: ").append(out.getAbsolutePath()).append('\n');
        }
        return out;
    }

    public static Simulation sim0(OpenRocketDocument doc) {
        return doc.getSimulationCount() > 0 ? doc.getSimulation(0) : null;
    }
}
