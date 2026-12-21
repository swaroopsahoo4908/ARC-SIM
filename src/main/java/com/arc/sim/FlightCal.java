package com.arc.sim;

import com.arc.sim.lib.Json;
import info.openrocket.core.aerodynamics.AerodynamicForces;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.simulation.SimulationStatus;
import info.openrocket.core.simulation.listeners.AbstractSimulationListener;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A rocket's calibration against a real flight: a factor on OpenRocket's drag during the boost and coast (fitted to
 * the logged apogee) and a factor on the parachutes' drag coefficient (fitted to the logged descent rate).
 *
 * <p>It lives beside the rocket as {@code <name>.flightcal.json}, so every engine that opens the rocket flies it
 * calibrated: {@link SimRunner#SimRunner(File)} picks it up. Copies made by rocket options and the solvers carry it
 * along. Delete the file to fly the rocket as drawn.
 */
public final class FlightCal {

    public static final String SUFFIX = ".flightcal.json";
    /** The drag factor search range. Outside it the mismatch is almost surely not drag (mass, motor, units). */
    public static final double MIN_DRAG = 0.4, MAX_DRAG = 3.0, MIN_CHUTE = 0.25, MAX_CHUTE = 4.0;

    public final double dragFactor, chuteFactor;
    /** Free-form facts about the fit: date, log file, motor, mass, apogees, descent rates. */
    public final Map<String, Object> info;

    public FlightCal(double dragFactor, double chuteFactor, Map<String, Object> info) {
        this.dragFactor = dragFactor;
        this.chuteFactor = chuteFactor;
        this.info = info == null ? new LinkedHashMap<>() : info;
    }

    /**
     * Drag from finite-volume runs (CFD tab, "Use This Drag in Flights"): rows of {Mach, factor = CFD Cd / OpenRocket Cd,
     * CFD Cd, OpenRocket Cd, speed m/s}, sorted by Mach. Flights scale OpenRocket's drag by the factor at their Mach
     * (held flat outside the points). A drag factor fitted to a flight log takes precedence: real flights beat models.
     */
    public final java.util.List<double[]> cfdDrag = new java.util.ArrayList<>();

    /** True when the drag factor came from a flight log fit. */
    public boolean dragFromLog() {
        return info.containsKey("log");
    }

    /** Whether flights use the CFD drag table (there is one, and no flight-log drag fit). */
    public boolean usesCfdDrag() {
        return !cfdDrag.isEmpty() && !dragFromLog();
    }

    public boolean isIdentity() {
        return Math.abs(dragFactor - 1) < 1e-9 && Math.abs(chuteFactor - 1) < 1e-9 && !usesCfdDrag();
    }

    public String describe() {
        String s = String.format("drag x%.3f, parachute Cd x%.3f", dragFactor, chuteFactor);
        if (!cfdDrag.isEmpty()) {
            StringBuilder b = new StringBuilder();
            for (double[] r : cfdDrag) b.append(String.format(java.util.Locale.ROOT, "%s x%.3f at Mach %.3f", b.length() == 0 ? "" : ",", r[1], r[0]));
            s += (usesCfdDrag() ? "; CFD drag " : "; CFD drag (not used: the flight log fit wins) ") + b;
        }
        return s;
    }

    /** Adds or replaces (within 0.01 Mach) a CFD drag point. */
    public void putCfdDrag(double mach, double cdCfd, double cdOpenRocket, double velocity) {
        cfdDrag.removeIf(r -> Math.abs(r[0] - mach) < 0.01);
        cfdDrag.add(new double[]{mach, cdCfd / cdOpenRocket, cdCfd, cdOpenRocket, velocity});
        cfdDrag.sort((a, b) -> Double.compare(a[0], b[0]));
    }

    /** The CFD drag factor at this Mach (interpolated, flat beyond the ends). */
    public double cfdFactorAt(double mach) {
        int n = cfdDrag.size();
        if (n == 0) return 1;
        if (mach <= cfdDrag.get(0)[0]) return cfdDrag.get(0)[1];
        if (mach >= cfdDrag.get(n - 1)[0]) return cfdDrag.get(n - 1)[1];
        for (int i = 1; i < n; i++) {
            double[] a = cfdDrag.get(i - 1), b = cfdDrag.get(i);
            if (mach <= b[0]) return a[1] + (b[1] - a[1]) * (mach - a[0]) / (b[0] - a[0]);
        }
        return cfdDrag.get(n - 1)[1];
    }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dragFactor", dragFactor);
        m.put("chuteFactor", chuteFactor);
        m.put("info", info);
        if (!cfdDrag.isEmpty()) {
            java.util.List<Object> rows = new java.util.ArrayList<>();
            for (double[] r : cfdDrag) rows.add(java.util.List.of(r[0], r[1], r[2], r[3], r[4]));
            m.put("cfdDrag", rows);
        }
        return m;
    }

    public static FlightCal fromJson(Map<String, Object> m) {
        double d = Json.num(m, "dragFactor", 1), c = Json.num(m, "chuteFactor", 1);
        if (!(d > 0) || !(c > 0)) throw new IllegalArgumentException("Bad calibration factors");
        FlightCal cal = new FlightCal(d, c, new LinkedHashMap<>(Json.obj(m.get("info"))));
        if (m.get("cfdDrag") instanceof java.util.List<?> rows) {
            for (Object o : rows) {
                if (!(o instanceof java.util.List<?> r) || r.size() < 5) continue;
                double[] v = new double[5];
                for (int i = 0; i < 5; i++) v[i] = ((Number) r.get(i)).doubleValue();
                if (v[1] > 0) cal.cfdDrag.add(v);
            }
        }
        return cal;
    }

    // ------------------------------------------------------------------ files

    public static File sidecar(File ork) {
        String base = ork.getName().replaceFirst("(?i)\\.ork$", "");
        return new File(ork.getParentFile(), base + SUFFIX);
    }

    /** The calibration saved beside {@code ork}, or null. A broken file is ignored (and said so on the console). */
    public static FlightCal find(File ork) {
        if (ork == null) return null;
        File f = sidecar(ork);
        if (!f.isFile()) return null;
        try {
            return fromJson(Json.obj(Json.parse(Files.readString(f.toPath(), StandardCharsets.UTF_8))));
        } catch (Exception e) {
            System.out.println("Ignoring unreadable flight calibration " + f + ": " + e.getMessage());
            return null;
        }
    }

    public void save(File ork) throws IOException {
        // A new flight-log fit keeps the CFD drag points already saved for this rocket.
        if (cfdDrag.isEmpty()) {
            FlightCal old = find(ork);
            if (old != null) cfdDrag.addAll(old.cfdDrag);
        }
        Files.writeString(sidecar(ork).toPath(), Json.write(toJson()), StandardCharsets.UTF_8);
    }

    /** Carries {@code from}'s calibration over to a copy of it (rocket options, solved designs). */
    public static void copy(File from, File to) {
        FlightCal c = find(from);
        if (c == null || to == null) return;
        try {
            c.save(to);
        } catch (IOException e) {
            System.out.println("Couldn't copy the flight calibration to " + to + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ applying it

    /** Multiplies OpenRocket's drag coefficient while the rocket flies on its own aerodynamics (boost and coast). */
    /** The drag listener for a flight with drag factor {@code k} (null when there's nothing to scale). */
    info.openrocket.core.simulation.listeners.SimulationListener dragListener(double k) {
        if (usesCfdDrag()) return new MachDragScale(this);
        return Math.abs(k - 1) > 1e-12 ? new DragScale(k) : null;
    }

    /** OpenRocket's drag scaled by the CFD factor at the flight's current Mach. */
    static final class MachDragScale extends AbstractSimulationListener {
        final FlightCal cal;

        MachDragScale(FlightCal cal) {
            this.cal = cal;
        }

        @Override
        public AerodynamicForces postAerodynamicCalculation(SimulationStatus status, AerodynamicForces f) {
            double v = status.getRocketVelocity().length();
            double a = status.getSimulationConditions().getAtmosphericModel()
                    .getConditions(status.getRocketPosition().z + status.getSimulationConditions().getLaunchSite().getAltitude()).getMachSpeed();
            double k = cal.cfdFactorAt(a > 0 ? v / a : 0);
            f.setCD(f.getCD() * k);
            f.setCDaxial(f.getCDaxial() * k);
            return f;
        }

        @Override
        public boolean isSystemListener() {
            return true;
        }
    }

    static final class DragScale extends AbstractSimulationListener {
        final double k;

        DragScale(double k) {
            this.k = k;
        }

        @Override
        public AerodynamicForces postAerodynamicCalculation(SimulationStatus status, AerodynamicForces f) {
            f.setCD(f.getCD() * k);
            f.setCDaxial(f.getCDaxial() * k);
            return f;
        }

        @Override
        public boolean isSystemListener() {
            return true; // our own correction, not a user plug-in: no "listeners affected the simulation" warning
        }
    }

    /** Scales every parachute's Cd; {@link Restore#run} puts them back. */
    static Restore scaleChutes(RocketComponent root, double k) {
        List<Object[]> saved = new ArrayList<>();
        if (Math.abs(k - 1) > 1e-12) {
            for (RocketComponent c : root) {
                if (c instanceof Parachute p) {
                    saved.add(new Object[]{p, p.getCD(), p.isCDAutomatic()});
                    double cd = p.getCD();
                    p.setCDAutomatic(false);
                    p.setCD(cd * k);
                }
            }
        }
        return () -> {
            for (Object[] s : saved) {
                Parachute p = (Parachute) s[0];
                p.setCD((Double) s[1]);
                p.setCDAutomatic((Boolean) s[2]);
            }
        };
    }

    interface Restore {
        void run();
    }

    // ------------------------------------------------------------------ fitting it

    public static final class Fit {
        public FlightCal cal;
        public double logApogeeM, logDescentMs, logFlightTimeS, logMaxVelocityMs;
        public double simApogeeBeforeM, simApogeeAfterM, simDescentBeforeMs, simDescentAfterMs, simTimeBeforeS, simTimeAfterS;
        public double rmsBeforeM, rmsAfterM, modelMassKg, flownMassKg;
        public boolean dragAtLimit, chuteAtLimit;
        /** d ln(apogee) / d ln(drag factor) at the fit, and the drag factor's +/- (fraction) for a 1% apogee error. */
        public double apogeeSensitivity = Double.NaN, dragPlusMinus = Double.NaN;
        public String altUnitUsed;
        public SimRunner.Series before, after;
        public final List<String> notes = new ArrayList<>();
    }

    /** Fixed gust draws for the fit, so apogee is a smooth function of the factors. */
    private static final long[] SEEDS = {101L, 202L, 303L};

    /**
     * Fits the two factors to {@code log}. The runner should already carry the motor flown; {@code measuredMassKg} (or
     * NaN) is matched through the ballast components like Launch Day does. {@code log} must be parsed; if its altitude
     * unit was "auto", feet or metres is chosen by which lands closer to the uncalibrated simulation.
     */
    public static Fit fit(SimRunner runner, EnvironmentPoint env, FlightLog log, FlightLog.Mapping mapping, double measuredMassKg,
                          ProgressListener progress) throws Exception {
        // The log's ejection fired when it fired: fit with the charge on its label, not a random draw.
        boolean nominal = runner.nominalDeployment();
        runner.setNominalDeployment(true);
        try {
            return fitNominal(runner, env, log, mapping, measuredMassKg, progress);
        } finally {
            runner.setNominalDeployment(nominal);
        }
    }

    private static Fit fitNominal(SimRunner runner, EnvironmentPoint env, FlightLog log, FlightLog.Mapping mapping, double measuredMassKg,
                                  ProgressListener progress) throws Exception {
        Fit fit = new Fit();
        int total = 26, done[] = {0};
        Runnable tick = () -> {
            done[0]++;
            if (progress != null) progress.onProgress(Math.min(done[0], total - 1), total, 0);
        };
        runner.setCalibration(null);

        // Mass as weighed.
        SimRunner.Details probe = runner.runDetailed(env, SEEDS[0]);
        if (!probe.result.ok) throw new IllegalStateException("The rocket didn't simulate: " + probe.result.error);
        fit.modelMassKg = probe.launchMassKg;
        fit.flownMassKg = probe.launchMassKg;
        if (!Double.isNaN(measuredMassKg) && measuredMassKg > 0) {
            List<MassComponent> comps = RocketComponents.findBallastComponents(runner.getDocument().getRocket());
            double delta = measuredMassKg - probe.launchMassKg;
            if (comps.isEmpty()) {
                fit.notes.add(String.format("Weighed %+.0f g against the file, but the rocket has no ballast component to take it up: "
                        + "the fit uses the file's mass, so the drag factor will absorb the difference.", delta * 1000));
            } else {
                RocketComponents.BallastControl b = new RocketComponents.BallastControl(comps);
                double to = b.getCurrentTotalKg() + delta;
                if (to < 0) fit.notes.add(String.format("The rocket is %.0f g lighter than the file even with no ballast; "
                        + "check the file's masses.", -to * 1000));
                b.setTotalKg(Math.max(0, to));
                fit.flownMassKg = runner.runDetailed(env, SEEDS[0]).launchMassKg;
            }
        }

        SimRunner.Series base = mean(runner, env, tick);
        String unit = mapping == null || "auto".equals(mapping.altUnit) ? null : mapping.altUnit;
        if (unit == null && mapping != null && mapping.altCol < 0) unit = "m"; // from pressure
        if (unit == null) {
            double asFt = reanalyse(log, mapping, "ft").apogeeM, asM = reanalyse(log, mapping, "m").apogeeM;
            unit = Math.abs(Math.log(asFt / base.apogeeM)) <= Math.abs(Math.log(asM / base.apogeeM)) ? "ft" : "m";
            fit.notes.add(String.format("The log's altitude unit isn't in its header: read as %s (apogee %.0f m that way, %.0f m the "
                    + "other; the simulation says %.0f m).", unit.equals("ft") ? "feet" : "metres", unit.equals("ft") ? asFt : asM,
                    unit.equals("ft") ? asM : asFt, base.apogeeM));
        }
        reanalyse(log, mapping, unit);
        fit.altUnitUsed = unit;
        fit.notes.addAll(log.notes);
        fit.logApogeeM = log.apogeeM;
        fit.logDescentMs = log.descentRateMs;
        fit.logFlightTimeS = Double.isNaN(log.flightTimeS) ? log.flightTimeEstimatedS : log.flightTimeS;
        fit.logMaxVelocityMs = log.maxVelocityMs;
        fit.before = base;
        fit.simApogeeBeforeM = base.apogeeM;
        fit.simDescentBeforeMs = base.descentRateMs;
        fit.simTimeBeforeS = base.flightTimeS;
        fit.rmsBeforeM = rms(log, base);

        // Drag: regula falsi (Illinois) on ln(apogee / logged) against ln(k). Apogee falls as drag rises.
        double target = log.apogeeM;
        double xa = Math.log(MIN_DRAG), xb = Math.log(MAX_DRAG);
        double x0 = 0, f0 = Math.log(base.apogeeM / target);
        double k;
        if (Math.abs(f0) < 0.002) {
            k = 1;
        } else {
            double fa, fb;
            // Bracket from k = 1 toward the side that fixes it.
            double lo, hi, flo, fhi;
            if (f0 > 0) { // too high: more drag
                lo = x0;
                flo = f0;
                hi = Math.log(Math.min(MAX_DRAG, Math.pow(base.apogeeM / target, 2.5)));
                if (hi <= lo + 1e-3) hi = Math.min(xb, lo + 0.2);
                fhi = apogeeErr(runner, env, Math.exp(hi), target, tick);
                while (fhi > 0 && hi < xb - 1e-9) {
                    lo = hi;
                    flo = fhi;
                    hi = Math.min(xb, hi + 0.4);
                    fhi = apogeeErr(runner, env, Math.exp(hi), target, tick);
                }
            } else { // too low: less drag
                hi = x0;
                fhi = f0;
                lo = Math.log(Math.max(MIN_DRAG, Math.pow(base.apogeeM / target, 2.5)));
                if (lo >= hi - 1e-3) lo = Math.max(xa, hi - 0.2);
                flo = apogeeErr(runner, env, Math.exp(lo), target, tick);
                while (flo < 0 && lo > xa + 1e-9) {
                    hi = lo;
                    fhi = flo;
                    lo = Math.max(xa, lo - 0.4);
                    flo = apogeeErr(runner, env, Math.exp(lo), target, tick);
                }
            }
            if (flo < 0) {
                k = Math.exp(lo);
                fit.dragAtLimit = true;
            } else if (fhi > 0) {
                k = Math.exp(hi);
                fit.dragAtLimit = true;
            } else {
                fa = flo;
                fb = fhi;
                double a = lo, b = hi, x = a;
                int side = 0;
                for (int i = 0; i < 12; i++) {
                    x = (a * fb - b * fa) / (fb - fa);
                    double fx = apogeeErr(runner, env, Math.exp(x), target, tick);
                    if (Math.abs(fx) < 0.0015) break;
                    if (fx > 0) {
                        a = x;
                        fa = fx;
                        if (side == -1) fb /= 2;
                        side = -1;
                    } else {
                        b = x;
                        fb = fx;
                        if (side == 1) fa /= 2;
                        side = 1;
                    }
                }
                k = Math.exp(x);
            }
        }
        if (fit.dragAtLimit) {
            fit.notes.add(String.format("Drag alone can't match the logged apogee (stopped at x%.2f). Check the weighed mass, the motor "
                    + "and delay flown, the wind, and the log's altitude unit.", k));
        }

        // How well the apogee pins the drag down: a barometric altimeter is good to about 1% of its reading.
        if (!fit.dragAtLimit) {
            double e0 = apogeeErr(runner, env, k, target, tick), e1 = apogeeErr(runner, env, k * 1.05, target, tick);
            double slope = (e1 - e0) / Math.log(1.05); // d ln(apogee) / d ln(k), negative
            if (slope < -1e-4) {
                fit.apogeeSensitivity = slope;
                fit.dragPlusMinus = Math.exp(0.01 / -slope) - 1;
            }
        }

        // Parachute: descent rate goes as 1/sqrt(Cd), so c = (v_sim / v_log)^2, refined twice.
        double c = 1;
        runner.setCalibration(new FlightCal(k, 1, null));
        SimRunner.Series sk = mean(runner, env, tick);
        if (!Double.isNaN(log.descentRateMs) && !Double.isNaN(sk.descentRateMs) && log.descentRateMs > 0.5) {
            double v = sk.descentRateMs;
            for (int i = 0; i < 3; i++) {
                c *= Math.pow(v / log.descentRateMs, 2);
                c = Math.max(MIN_CHUTE, Math.min(MAX_CHUTE, c));
                runner.setCalibration(new FlightCal(k, c, null));
                SimRunner.Series sc = mean(runner, env, tick);
                v = sc.descentRateMs;
                if (Double.isNaN(v) || Math.abs(v / log.descentRateMs - 1) < 0.005) break;
            }
            fit.chuteAtLimit = c <= MIN_CHUTE + 1e-9 || c >= MAX_CHUTE - 1e-9;
            if (fit.chuteAtLimit) fit.notes.add("The parachute factor hit its limit: is the right parachute in the file, and did it open fully?");
        } else {
            fit.notes.add("No steady descent in the log (it needs samples between 60% and 10% of apogee height), so the parachute "
                    + "is left as drawn.");
        }

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("fitted", java.time.LocalDate.now().toString());
        info.put("log", log.name);
        info.put("motor", runner.motorLabel());
        info.put("flownMassG", round1(fit.flownMassKg * 1000));
        info.put("logApogeeFt", round1(log.apogeeM / FlightLog.FT));
        info.put("simApogeeBeforeFt", round1(base.apogeeM / FlightLog.FT));
        info.put("logDescentMs", round2(log.descentRateMs));
        info.put("windMs", round1(env.windSpeedAvgMs));
        if (!Double.isNaN(fit.dragPlusMinus)) info.put("dragPlusMinusPct", round1(fit.dragPlusMinus * 100));
        fit.cal = new FlightCal(round4(k), round4(c), info);
        runner.setCalibration(fit.cal);
        SimRunner.Series after = mean(runner, env, tick);
        fit.after = after;
        fit.simApogeeAfterM = after.apogeeM;
        fit.simDescentAfterMs = after.descentRateMs;
        fit.simTimeAfterS = after.flightTimeS;
        fit.rmsAfterM = rms(log, after);
        if (progress != null) progress.onProgress(total, total, 0);
        return fit;
    }

    private static FlightLog reanalyse(FlightLog log, FlightLog.Mapping mapping, String unit) {
        log.notes.clear();
        FlightLog.Mapping m = mapping == null ? log.detected.copy() : mapping.copy();
        if ("auto".equals(m.altUnit) && m.altCol >= 0) m.altUnit = unit;
        return log.analyse(m, unit);
    }

    private static double apogeeErr(SimRunner runner, EnvironmentPoint env, double k, double target, Runnable tick) {
        runner.setCalibration(new FlightCal(k, 1, null));
        double sum = 0;
        int n = 0;
        for (long s : SEEDS) {
            SimRunner.FlightResult r = runner.run(env, s);
            tick.run();
            if (r.ok) {
                sum += r.apogeeM;
                n++;
            }
        }
        if (n == 0) throw new IllegalStateException("The rocket stopped simulating at drag x" + k);
        return Math.log(sum / n / target);
    }

    /** The first seed's trajectory with apogee, descent rate and flight time averaged over all the seeds. */
    private static SimRunner.Series mean(SimRunner runner, EnvironmentPoint env, Runnable tick) {
        SimRunner.Series first = null;
        double ap = 0, de = 0, ti = 0;
        int n = 0, nd = 0;
        for (long s : SEEDS) {
            SimRunner.Series r = runner.series(env, s);
            tick.run();
            if (r == null) continue;
            if (first == null) first = r;
            ap += r.apogeeM;
            ti += r.flightTimeS;
            if (!Double.isNaN(r.descentRateMs)) {
                de += r.descentRateMs;
                nd++;
            }
            n++;
        }
        if (first == null) throw new IllegalStateException("The rocket didn't simulate.");
        first.apogeeM = ap / n;
        first.flightTimeS = ti / n;
        first.descentRateMs = nd == 0 ? Double.NaN : de / nd;
        return first;
    }

    /** RMS altitude difference over the logged flight, sampled every 0.25 s where both have data. */
    static double rms(FlightLog log, SimRunner.Series s) {
        double end = Math.min(log.t[log.t.length - 1], s.t[s.t.length - 1]);
        double sum = 0;
        int n = 0;
        for (double x = 0; x <= end; x += 0.25) {
            double a = log.altitudeAt(x), b = FlightLog.interp(s.t, s.alt, x);
            if (Double.isNaN(a) || Double.isNaN(b)) continue;
            sum += (a - b) * (a - b);
            n++;
        }
        return n == 0 ? Double.NaN : Math.sqrt(sum / n);
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static double round2(double v) {
        return Double.isNaN(v) ? v : Math.round(v * 100) / 100.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10000) / 10000.0;
    }
}
