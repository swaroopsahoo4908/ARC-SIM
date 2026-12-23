package com.arc.sim;

import com.arc.sim.lib.Json;
import com.arc.sim.lib.MotorLibrary;
import com.arc.sim.lib.RocketOptions;
import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.file.GeneralRocketSaver;
import info.openrocket.core.motor.MotorConfiguration;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.FlightConfigurationId;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.MotorMount;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Picks the parts of a flight that can be changed without printing anything: the motor and its delay, the parachute size
 * and the weight in the nose, together, for the real late-March days ({@link LateMarch}).
 *
 * <p>Every motor, delay (the two nearest the ideal one) and parachute is flown at a few nose weights on days spread evenly over the winds. Height and time
 * change smoothly with weight, so each day is interpolated between those weights and the nose weight with the lowest mean
 * ARC score is read off in 5 g steps (a US nickel is 5.000 g). The best two of each motor then fly every day on file at
 * that weight and 10 g either side. Setups over 645 g at liftoff, or with less than 1.0 cal off the rail, are left out.
 */
public final class SetupSearch {

    /** The rules allow 650 g; 5 g is left for glue and the scale. */
    public static final double MAX_LIFTOFF_KG = SafetyCheck.ARC_MAX_MASS_KG - 0.005;
    /** One US nickel, g. */
    public static final double STEP_G = 5;
    private static final int COARSE_DAYS = 24, WEIGHTS = 4;
    /** Delays up to this far from the ideal are tried; one is dropped if the chute then opens this much faster than with the best. */
    private static final double DELAY_REACH_S = 3, MAX_DEPLOY_RATIO = 1.25;

    private SetupSearch() {
    }

    public static final class Options {
        /** Motor names as {@link MotorLibrary#find} takes them. */
        public List<String> motors = new ArrayList<>();
        public double[] chutesIn = {15, 18, 20, 24};
        public int hour = LateMarch.HOUR;
        public ArcScore.Targets targets = ArcScore.Targets.arc2027();
        /** Mass of each egg, g; NaN = as in the file. */
        public double eggG = Double.NaN;
        public double maxNoseG = 200;
    }

    /** One motor, delay and parachute with its best nose weight. */
    public static final class Setup {
        public String motorSpec, motor;
        public double delayS, chuteIn, noseG, liftoffG, coarseScore;
        /** Mean ARC score against nose weight, from the days flown in the first pass. */
        public double[] curveG, curveScore;
        public LateMarch.Check check;
        public LaunchDay.Prediction typical;
        SimRunner runner;

        public String label() {
            return String.format(Locale.ROOT, "%s-%.0f, %.0f in chute, %.0f g in the nose", motor, delayS, chuteIn, noseG);
        }
    }

    public static final class Result {
        /** Each motor's best, best motor first. */
        public final List<Setup> best = new ArrayList<>();
        public final List<String> notes = new ArrayList<>();
        public int hour;
        public File saved;
        public ArcScore.Targets targets;

        public String text() {
            StringBuilder b = new StringBuilder(LateMarch.label(hour) + String.format(Locale.ROOT, "; target %.0f ft, %.0f to %.0f s.%n",
                    targets.targetFt(), targets.timeMinS(), targets.timeMaxS()));
            int i = 1;
            for (Setup s : best) {
                LateMarch.Check c = s.check;
                b.append(String.format(Locale.ROOT, "%d. %s: %.0f g at liftoff. Median %.0f ft (%.0f to %.0f on 8 days in 10), %.1f s, %.0f%% inside the time window, "
                                + "mean ARC score %.0f (median %.0f). %.1f m/s off the rail, %.2f cal, chute out at up to %.0f m/s on a typical day.%n",
                        i++, s.label(), s.liftoffG, c.apogeeP50M / ArcScore.FT, c.apogeeP10M / ArcScore.FT, c.apogeeP90M / ArcScore.FT, c.timeP50S,
                        100 * c.inWindow, c.scoreMean, c.scoreP50, s.typical.railSpeedMin, c.railMarginCal, s.typical.deploySpeedMax));
            }
            for (String n : notes) b.append(n).append('\n');
            return b.toString();
        }
    }

    /** The motors in the file's flight configurations, as names for {@link Options#motors}. */
    public static List<String> motorsIn(Rocket rocket) {
        Set<String> out = new LinkedHashSet<>();
        for (MotorMount mm : MotorLibrary.mounts(rocket)) {
            for (FlightConfigurationId id : rocket.getIds()) {
                MotorConfiguration mc = mm.getMotorConfig(id);
                if (mc != null && mc.getMotor() instanceof ThrustCurveMotor m) out.add(shortName(m));
            }
        }
        return new ArrayList<>(out);
    }

    /** "AeroTech F20W" */
    static String shortName(ThrustCurveMotor m) {
        String d = m.getDesignation();
        return m.getManufacturer().getSimpleName() + " " + (d.indexOf('/') > 0 ? d.substring(0, d.indexOf('/')) : d);
    }

    /** {@code n} indices into days, evenly spaced from the calmest to the windiest. */
    static int[] spread(List<LateMarch.Afternoon> days, int n) {
        Integer[] byWind = new Integer[days.size()];
        for (int i = 0; i < byWind.length; i++) byWind[i] = i;
        java.util.Arrays.sort(byWind, Comparator.comparingDouble(i -> days.get(i).windMs()));
        n = Math.min(n, byWind.length);
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = byWind[(int) ((i + 0.5) * byWind.length / n)];
        return out;
    }

    /** Height and time of each day at each nose weight; NaN where a flight failed. */
    static final class Grid {
        double[] g;
        double[][] apogeeM, timeS;

        /** {mean score, share inside the window, median height m, median time s} at nose weight {@code x}. */
        double[] at(double x, ArcScore.Targets t) {
            int k = 0;
            while (k + 2 < g.length && x >= g[k + 1]) k++;
            double f = g.length < 2 || g[k + 1] == g[k] ? 0 : (x - g[k]) / (g[k + 1] - g[k]);
            int n = apogeeM[0].length, in = 0, ok = 0;
            double sum = 0;
            double[] a = new double[n], s = new double[n];
            for (int d = 0; d < n; d++) {
                // On a weight that was flown, only that flight counts, so a failure at the next weight doesn't reach it.
                double ap = f <= 0 ? apogeeM[k][d] : f >= 1 ? apogeeM[k + 1][d] : apogeeM[k][d] + f * (apogeeM[k + 1][d] - apogeeM[k][d]);
                double ti = f <= 0 ? timeS[k][d] : f >= 1 ? timeS[k + 1][d] : timeS[k][d] + f * (timeS[k + 1][d] - timeS[k][d]);
                if (Double.isNaN(ap) || Double.isNaN(ti)) {
                    sum += LateMarch.FAILED_SCORE;
                    continue;
                }
                sum += Math.min(LateMarch.FAILED_SCORE, t.score(ap, ti));
                if (ti >= t.timeMinS() && ti <= t.timeMaxS()) in++;
                a[ok] = ap;
                s[ok++] = ti;
            }
            if (ok == 0) return new double[]{LateMarch.FAILED_SCORE, 0, Double.NaN, Double.NaN};
            return new double[]{sum / n, (double) in / n, LateMarch.percentile(java.util.Arrays.copyOf(a, ok), 0.5),
                    LateMarch.percentile(java.util.Arrays.copyOf(s, ok), 0.5)};
        }
    }

    /** Null when cancelled. */
    static Grid fly(SimRunner runner, MassComponent nose, double[] weightsG, int hour, int[] idx, Runnable tick) throws Exception {
        List<LateMarch.Afternoon> days = LateMarch.flyable(hour);
        Grid out = new Grid();
        out.g = weightsG;
        out.apogeeM = new double[weightsG.length][idx.length];
        out.timeS = new double[weightsG.length][idx.length];
        double before = nose.getComponentMass();
        WindsAloft.Profile aloft = runner.windsAloft();
        try {
            boolean done = ParallelRuns.run(runner, weightsG.length * idx.length, (r, i) -> {
                RocketComponents.setMassExactly(RocketComponents.byId(r.getDocument().getRocket(), nose), weightsG[i / idx.length] / 1000);
                return LateMarch.fly(r, hour, days, idx[i % idx.length]);
            }, (i, f) -> {
                out.apogeeM[i / idx.length][i % idx.length] = f.ok ? f.apogeeM : Double.NaN;
                out.timeS[i / idx.length][i % idx.length] = f.ok ? f.flightTimeS : Double.NaN;
                if (tick != null) tick.run();
            });
            return done ? out : null;
        } finally {
            runner.setWindsAloft(aloft);
            RocketComponents.setMassExactly(nose, before);
        }
    }

    private static double liftoffKg(SimRunner r) {
        LateMarch.Afternoon d = LateMarch.typical();
        SimRunner.Details x = r.runDetailed(new EnvironmentPoint(0, 0, 0, d.fromDeg(), d.tempC(), d.pressureMbar(), LaunchSite.SPAAR_LANCASTER), 1);
        if (!x.result.ok) throw new IllegalStateException("The rocket doesn't fly: " + x.result.error);
        return x.launchMassKg;
    }

    /** @param outDir where the winner's .ork goes; null = not saved */
    public static Result run(File ork, Options o, File outDir, ProgressListener progress) throws Exception {
        if (o.motors.isEmpty()) throw new IllegalArgumentException("Name at least one motor.");
        if (o.chutesIn.length == 0) throw new IllegalArgumentException("Give at least one parachute size.");
        SimRunner base = new SimRunner(ork);
        OpenRocketDocument doc = base.getDocument();
        double mostG = Math.min(o.maxNoseG, RocketComponents.noseRoomG(doc.getRocket()));
        if (!Double.isNaN(o.eggG)) LaunchDay.setEggMass(doc.getRocket(), o.eggG / 1000);
        Result res = new Result();
        res.hour = LateMarch.hour(o.hour);
        res.targets = o.targets;
        List<LateMarch.Afternoon> days = LateMarch.flyable(res.hour);
        int[] coarse = spread(days, COARSE_DAYS);
        int perMotor = 2 * o.chutesIn.length * WEIGHTS * coarse.length + 2 * 3 * days.size() + 12, total = perMotor * o.motors.size();
        int[] done = {0};
        Runnable tick = () -> {
            if (progress != null) progress.onProgress(Math.min(++done[0], total), total, Double.NaN);
        };
        System.out.printf(Locale.ROOT, "Setup Finder: %s, %s, chutes %s in, %d days.%n", String.join(", ", o.motors), LateMarch.label(res.hour),
                java.util.Arrays.toString(o.chutesIn), days.size());
        int motorNo = 0;
        for (String name : o.motors) {
            done[0] = perMotor * motorNo++;
            ThrustCurveMotor motor = MotorLibrary.find(name);
            if (motor == null) throw new IllegalArgumentException("No motor called \"" + name + "\" in the library.");
            String spec = motor.getManufacturer().getSimpleName() + "|" + motor.getDesignation();
            double mount = MotorCompare.mountDiameterMm(doc.getRocket(), doc.getSimulation(0).getFlightConfigurationId());
            if (Math.abs(motor.getDiameter() * 1000 - mount) > 1) {
                res.notes.add(String.format(Locale.ROOT, "%s left out: it is %.0f mm and the mount is %.0f mm.", name, motor.getDiameter() * 1000, mount));
                continue;
            }
            List<Setup> tried = new ArrayList<>();
            SimRunner first = with(base, spec, Double.NaN);
            MassComponent nose = RocketComponents.noseBallast(first.getDocument().getRocket());
            RocketComponents.setMassExactly(nose, 0);
            double empty = liftoffKg(first);
            double maxG = STEP_G * Math.floor(Math.min(mostG, 1000 * (MAX_LIFTOFF_KG - empty)) / STEP_G);
            if (maxG < 0) {
                res.notes.add(String.format(Locale.ROOT, "%s left out: %.0f g at liftoff with nothing in the nose, over the %.0f g limit.", name, empty * 1000,
                        MAX_LIFTOFF_KG * 1000));
                continue;
            }
            RocketComponents.setMassExactly(nose, maxG / 2000);
            for (double delay : delays(first, motor)) for (double chute : o.chutesIn) {
                if (Thread.currentThread().isInterrupted()) return null;
                SimRunner r = with(base, spec, delay);
                Rocket rocket = r.getDocument().getRocket();
                setChute(rocket, chute);
                MassComponent n = RocketComponents.noseBallast(rocket);
                double chuteKg = liftoffAt(r, n, 0);
                double top = STEP_G * Math.floor(Math.max(0, Math.min(maxG, 1000 * (MAX_LIFTOFF_KG - chuteKg))) / STEP_G);
                double low = leastForMargin(r, n, top);
                if (Double.isNaN(low)) continue;
                Setup s = new Setup();
                s.motorSpec = spec;
                s.motor = shortName(motor);
                s.delayS = delay;
                s.chuteIn = chute;
                s.runner = r;
                Grid grid = fly(r, n, steps(low, top), res.hour, coarse, tick);
                if (grid == null) return null;
                int k = (int) Math.round((top - low) / STEP_G) + 1;
                s.curveG = new double[k];
                s.curveScore = new double[k];
                s.coarseScore = Double.MAX_VALUE;
                for (int i = 0; i < k; i++) {
                    s.curveG[i] = low + i * STEP_G;
                    s.curveScore[i] = grid.at(s.curveG[i], o.targets)[0];
                    if (s.curveScore[i] < s.coarseScore) {
                        s.coarseScore = s.curveScore[i];
                        s.noseG = s.curveG[i];
                    }
                }
                tried.add(s);
            }
            if (tried.isEmpty()) {
                res.notes.add(name + " left out: no nose weight under the mass limit gives 1.0 cal off the rail.");
                continue;
            }
            // A delay that is off by seconds can score well by wasting height, but then the chute opens fast: hard on the eggs and cord.
            java.util.Map<Double, Double> speed = new java.util.HashMap<>();
            for (Setup s : tried) speed.computeIfAbsent(s.delayS, d -> deploySpeed(tried.stream().filter(x -> x.delayS == d)
                    .min(Comparator.comparingDouble(x -> x.coarseScore)).orElseThrow(), res.hour));
            double slowest = java.util.Collections.min(speed.values());
            tried.removeIf(s -> speed.get(s.delayS) > MAX_DEPLOY_RATIO * slowest);
            tried.sort(Comparator.comparingDouble(s -> s.coarseScore));
            Setup best = null;
            for (Setup s : tried.subList(0, Math.min(2, tried.size()))) {
                MassComponent n = RocketComponents.noseBallast(s.runner.getDocument().getRocket());
                double centre = s.noseG, lo = s.curveG[0], hi = s.curveG[s.curveG.length - 1];
                for (double g : new java.util.TreeSet<>(List.of(Math.max(lo, centre - 10), centre, Math.min(hi, centre + 10)))) {
                    RocketComponents.setMassExactly(n, g / 1000);
                    LateMarch.Check c = LateMarch.check(s.runner, o.targets, res.hour, tick);
                    if (c == null) return null;
                    if (s.check == null || c.scoreMean < s.check.scoreMean) {
                        s.check = c;
                        s.noseG = g;
                    }
                }
                RocketComponents.setMassExactly(n, s.noseG / 1000);
                if (best == null || s.check.scoreMean < best.check.scoreMean) best = s;
            }
            best.liftoffG = 1000 * liftoffKg(best.runner);
            if (best.noseG >= mostG) res.notes.add(String.format(Locale.ROOT, "%s would like more nose weight than there is room for (%.0f g).", name, mostG));
            WindsAloft.Profile aloft = best.runner.windsAloft();
            best.runner.setWindsAloft(LateMarch.profile(res.hour));
            best.typical = LaunchDay.predict(best.runner, LateMarch.typical(res.hour).env(), o.targets, 12, 7919L, tick);
            best.runner.setWindsAloft(aloft);
            res.best.add(best);
            System.out.printf(Locale.ROOT, "%s: best %s, mean ARC score %.0f.%n", name, best.label(), best.check.scoreMean);
        }
        res.best.sort(Comparator.comparingDouble(s -> s.check.scoreMean));
        if (!res.best.isEmpty() && outDir != null) {
            outDir.mkdirs();
            res.saved = OutputNaming.uniqueFile(ork, outDir, "setup", "ork");
            new GeneralRocketSaver().save(res.saved, res.best.get(0).runner.getDocument());
            if (base.calibration() != null) base.calibration().save(res.saved);
            res.notes.add("Saved the winner as " + res.saved.getName() + ".");
        }
        if (progress != null) progress.onProgress(total, total, 0);
        return res;
    }

    private static SimRunner with(SimRunner base, String spec, double delay) {
        OpenRocketDocument work = base.getDocument().copy();
        RocketOptions.fromJson(Json.map("motor", spec, "delayS", Double.isNaN(delay) ? null : delay)).applyTo(work);
        SimRunner r = new SimRunner(work);
        r.setCalibration(base.calibration());
        return r;
    }

    private static double[] steps(double lo, double hi) {
        if (hi - lo < STEP_G) return new double[]{lo};
        double[] g = new double[WEIGHTS];
        for (int i = 0; i < WEIGHTS; i++) g[i] = lo + (hi - lo) * i / (WEIGHTS - 1);
        return g;
    }

    private static double liftoffAt(SimRunner r, MassComponent nose, double g) {
        RocketComponents.setMassExactly(nose, g / 1000);
        return liftoffKg(r);
    }

    /** The least nose weight, in 5 g steps, that keeps the margin off the rail; NaN if {@code topG} doesn't. */
    private static double leastForMargin(SimRunner r, MassComponent nose, double topG) {
        for (double g = 0; g <= topG + 1e-9; g += STEP_G) {
            RocketComponents.setMassExactly(nose, g / 1000);
            if (LateMarch.railMargin(r) >= LateMarch.MIN_MARGIN_CAL) return g;
        }
        return Double.NaN;
    }

    /** The motor's two delays nearest the one that would open the chute at the top, or fewer if it doesn't come in two within reach. */
    private static List<Double> delays(SimRunner r, ThrustCurveMotor motor) {
        double want = r.runDetailed(LateMarch.typical().env(), 1).optimumDelayS;
        List<Double> out = new ArrayList<>();
        for (double x : motor.getStandardDelays()) if (!Double.isNaN(x) && x > 0 && x < 100) out.add(x);
        if (out.isEmpty()) return List.of(4.0);
        out.sort(Comparator.comparingDouble(x -> Math.abs(x - want)));
        double near = Math.abs(out.get(0) - want);
        return new ArrayList<>(out.stream().filter(x -> Math.abs(x - want) <= Math.max(near, DELAY_REACH_S)).limit(2).toList());
    }

    /** Mean speed (m/s) as the chute comes out on the typical day, at the setup's nose weight. */
    private static double deploySpeed(Setup s, int hour) {
        RocketComponents.setMassExactly(RocketComponents.noseBallast(s.runner.getDocument().getRocket()), s.noseG / 1000);
        WindsAloft.Profile aloft = s.runner.windsAloft();
        s.runner.setWindsAloft(LateMarch.profile(hour));
        double sum = 0;
        int n = 0;
        for (int i = 0; i < 12; i++) {
            double v = s.runner.runDetailed(LateMarch.typical(hour).env(), 100 + i).deploySpeed;
            if (Double.isNaN(v)) continue;
            sum += v;
            n++;
        }
        s.runner.setWindsAloft(aloft);
        return n == 0 ? Double.MAX_VALUE : sum / n;
    }

    private static void setChute(Rocket rocket, double inches) {
        Parachute p = RocketComponents.findMainParachute(rocket);
        if (Math.abs(p.getDiameter() - inches * 0.0254) < 5e-4) return;
        RocketComponents.setDiameterExactly(p, inches * 0.0254);
        p.setName(String.format(Locale.ROOT, "Parachute %.0f in", inches));
    }

    // ---------------------------------------------------------------------------------------------- the best hour

    /** One launch time: how the rocket does as it is, and with the nose weight that suits that hour. */
    public static final class Hour {
        public int hour, days;
        public double flyableShare, windMs, windAt240Ms, apogeeM, timeS, inWindow, score, bestNoseG, bestScore, bestInWindow;
    }

    /** @param perHour days flown at each hour, spread over its winds */
    public static List<Hour> hours(SimRunner runner, ArcScore.Targets targets, int perHour, ProgressListener progress) throws Exception {
        MassComponent nose = RocketComponents.noseBallast(runner.getDocument().getRocket());
        double now = nose.getComponentMass() * 1000, room = Math.max(0, 1000 * (MAX_LIFTOFF_KG - liftoffKg(runner)));
        double lo = STEP_G * Math.ceil(Math.max(0, now - 40) / STEP_G), hi = Math.max(now, Math.min(RocketComponents.noseRoomG(runner.getDocument().getRocket()), now + Math.min(40, STEP_G * Math.floor(room / STEP_G))));
        RocketComponents.setMassExactly(nose, lo / 1000);
        while (lo + STEP_G <= now && LateMarch.railMargin(runner) < LateMarch.MIN_MARGIN_CAL) RocketComponents.setMassExactly(nose, (lo += STEP_G) / 1000);
        RocketComponents.setMassExactly(nose, now / 1000);
        double[] w = new java.util.TreeSet<>(List.of(Math.min(lo, now), now, hi)).stream().mapToDouble(Double::doubleValue).toArray();
        int n = LateMarch.LAST_HOUR - LateMarch.FIRST_HOUR + 1, total = 0;
        for (int h = LateMarch.FIRST_HOUR; h <= LateMarch.LAST_HOUR; h++) total += w.length * Math.min(perHour, LateMarch.flyable(h).size());
        int all = total;
        int[] done = {0};
        List<Hour> out = new ArrayList<>(n);
        for (int h = LateMarch.FIRST_HOUR; h <= LateMarch.LAST_HOUR; h++) {
            List<LateMarch.Afternoon> days = LateMarch.flyable(h);
            int[] idx = spread(days, perHour);
            Grid grid = fly(runner, nose, w, h, idx, () -> {
                if (progress != null) progress.onProgress(++done[0], all, Double.NaN);
            });
            if (grid == null) return null;
            Hour r = new Hour();
            r.hour = h;
            r.days = idx.length;
            r.flyableShare = (double) days.size() / LateMarch.all(h).size();
            r.windMs = LateMarch.typical(h).windMs();
            r.windAt240Ms = LateMarch.profile(h).at(240)[0];
            double[] s = grid.at(now, targets);
            r.score = s[0];
            r.inWindow = s[1];
            r.apogeeM = s[2];
            r.timeS = s[3];
            r.bestScore = Double.MAX_VALUE;
            for (double g = w[0]; g <= w[w.length - 1] + 1e-9; g += STEP_G) {
                double[] x = grid.at(g, targets);
                if (x[0] < r.bestScore) {
                    r.bestScore = x[0];
                    r.bestInWindow = x[1];
                    r.bestNoseG = g;
                }
            }
            out.add(r);
        }
        return out;
    }

    public static String text(List<Hour> hours, String rocket, double noseG) {
        StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "%s, late March at SPAAR, by launch time (EDT). %d days an hour; nose weight now %.0f g.%n",
                rocket, hours.get(0).days, noseG));
        b.append("Time   Flyable  Wind mph  at 800 ft |  As it is: height   time   in window  score |  Best nose weight   in window  score\n");
        for (Hour h : hours) {
            b.append(String.format(Locale.ROOT, "%-6s %5.0f%%  %7.0f  %8.0f  | %13.0f ft  %5.1f s  %7.0f%%  %5.0f  | %12.0f g  %11.0f%%  %5.0f%n", LateMarch.clock(h.hour),
                    100 * h.flyableShare, h.windMs / 0.44704, h.windAt240Ms / 0.44704, h.apogeeM / ArcScore.FT, h.timeS, 100 * h.inWindow, h.score, h.bestNoseG,
                    100 * h.bestInWindow, h.bestScore));
        }
        return b.toString();
    }
}
