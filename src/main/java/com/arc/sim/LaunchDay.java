package com.arc.sim;

import info.openrocket.core.rocketcomponent.MassComponent;

import java.util.ArrayList;
import java.util.List;

/**
 * At the field: today's weather and the rocket as weighed, how much ballast to add or take out to hit the altitude
 * target, the ARC score to expect (+/-), and the go/no-go checks.
 *
 * <p>Every prediction is a spread: the rocket is flown several times with different gust draws and the average wind
 * scaled by a normal factor ({@link ArcScore#WIND_SD}), the same as the leaderboards' +/-. The ballast is found by
 * bisection on the mean apogee of a fixed set of those flights (fixed so the mean is a smooth function of ballast).
 */
public final class LaunchDay {

    /** NAR Model Rocket Safety Code: no launches in winds above 20 mph. */
    public static final double MAX_WIND_MS = 20 * 0.44704;
    /** Commonly recommended minimum speed off the rail for a stable model rocket (about 50 ft/s). */
    public static final double MIN_RAIL_SPEED_MS = 15.0;
    public static final double MIN_STABILITY_CAL = 1.0;
    public static final double HIGH_STABILITY_CAL = 3.0;
    /** About 20 ft/s: faster than this at touchdown is hard on raw eggs. */
    public static final double MAX_LANDING_MS = 6.1;

    /** Faster than this at ejection risks zippering the body tube or breaking the shock cord. */
    public static final double MAX_DEPLOY_MS = 12.0;

    private static final double MAX_ADD_KG = 0.5;

    private LaunchDay() {
    }

    public static final class Check {
        /** "go", "caution" or "nogo". */
        public final String level, text;

        Check(String level, String text) {
            this.level = level;
            this.text = text;
        }
    }

    public static final class Prediction {
        public ArcScore.Spread spread;
        public double railSpeedMin = Double.NaN, stabilityRailMean = Double.NaN, stabilityMin = Double.NaN;
        public double driftMeanM = Double.NaN, driftSdM = Double.NaN, driftBearingDeg = Double.NaN;
        public double landingSpeedMean = Double.NaN, deployAltMeanM = Double.NaN, maxSpeedMean = Double.NaN;
        public double deploySpeedMax = Double.NaN, optimumDelayMean = Double.NaN;
        public double openingGMax = Double.NaN, openingGMean = Double.NaN, landingSpeedMax = Double.NaN;
    }

    /**
     * What the eggs can take. The default 49 N is the average force that cracked chicken eggs pressed between flat
     * plates ("Mechanical design principles of avian eggshells for survivability", arXiv 2211.00190):
     * a hard contact. Padding that spreads the load raises it a lot (eggs squeezed along the long axis through rubber
     * cushions took about 100 lb in Hahn et al., J. R. Soc. Interface 2017), so set your own if you have tested your
     * mount. {@code paddingMm}: how far the padding under an egg can crush at landing (NaN = not given).
     */
    public record EggSpec(double limitN, double paddingMm) {
        public static final double DEFAULT_LIMIT_N = 49.0;

        public static EggSpec defaults() {
            return new EggSpec(DEFAULT_LIMIT_N, Double.NaN);
        }
    }

    public static final class Result {
        public double modelMassKg = Double.NaN, measuredMassKg = Double.NaN;
        public double ballastFileKg, ballastMatchedKg, ballastSolvedKg;
        public boolean hasBallast, solved, cannotReach;
        public String ballastNote;
        public Prediction asWeighed, withBallast;
        public final List<Check> checks = new ArrayList<>();
        /** Egg survival: eggs found in the file, their mean mass, the limit used and the worst loads over the spread. */
        public int eggCount;
        public double eggKg = Double.NaN, eggLimitN = Double.NaN, paddingMm = Double.NaN;
        public double eggOpeningN = Double.NaN, eggLandingStopMm = Double.NaN, landingDropM = Double.NaN;
    }

    /**
     * Sets every egg mass component (a MassComponent named "egg...", "Egg 1", "2 eggs") to {@code kgEach} per egg.
     * Returns a short description, or null if the file has no eggs.
     */
    public static String setEggMass(info.openrocket.core.rocketcomponent.Rocket rocket, double kgEach) {
        int eggs = 0;
        for (info.openrocket.core.rocketcomponent.RocketComponent c : rocket) {
            if (c instanceof MassComponent mc && mc.getName() != null && mc.getName().toLowerCase(java.util.Locale.ROOT).contains("egg")) {
                int n = mc.getName().matches("(?i).*\\b(2|two)\\b.*eggs?.*") ? 2 : 1;
                mc.setComponentMass(n * kgEach);
                eggs += n;
            }
        }
        return eggs == 0 ? null : String.format(java.util.Locale.ROOT, "%d at %.1f g each (%.0f g)", eggs, kgEach * 1000, eggs * kgEach * 1000);
    }

    /**
     * @param measuredMassKg the rocket weighed ready to fly (motor in, eggs in), or NaN to trust the file
     * @param flights        flights per spread (12 is a good phone-friendly default)
     */
    public static Result run(SimRunner runner, EnvironmentPoint env, ArcScore.Targets t, double measuredMassKg, boolean solveBallast,
                             int flights, ProgressListener progress) throws Exception {
        return run(runner, env, t, measuredMassKg, solveBallast, flights, EggSpec.defaults(), progress);
    }

    /** The eggs in the file: {count, mean kg per egg}, counted the way {@link #setEggMass} counts them. */
    static double[] eggs(info.openrocket.core.rocketcomponent.Rocket rocket) {
        int n = 0;
        double kg = 0;
        for (info.openrocket.core.rocketcomponent.RocketComponent c : rocket) {
            if (c instanceof MassComponent mc && mc.getName() != null && mc.getName().toLowerCase(java.util.Locale.ROOT).contains("egg")) {
                int k = mc.getName().matches("(?i).*\\b(2|two)\\b.*eggs?.*") ? 2 : 1;
                n += k;
                kg += mc.getComponentMass();
            }
        }
        return new double[]{n, n == 0 ? Double.NaN : kg / n};
    }

    public static Result run(SimRunner runner, EnvironmentPoint env, ArcScore.Targets t, double measuredMassKg, boolean solveBallast,
                             int flights, EggSpec egg, ProgressListener progress) throws Exception {
        Result res = new Result();
        double[] eggs = eggs(runner.getDocument().getRocket());
        res.eggCount = (int) eggs[0];
        res.eggKg = eggs[1];
        res.eggLimitN = egg.limitN() > 0 ? egg.limitN() : EggSpec.DEFAULT_LIMIT_N;
        res.paddingMm = egg.paddingMm();
        List<MassComponent> comps = RocketComponents.findBallastComponents(runner.getDocument().getRocket());
        RocketComponents.BallastControl ballast = comps.isEmpty() ? null : new RocketComponents.BallastControl(comps);
        res.hasBallast = ballast != null;
        res.ballastFileKg = ballast == null ? 0 : ballast.getCurrentTotalKg();
        long base = 7919L;
        int total = flights * 2 + (solveBallast ? 12 * flights : 0) + 1;
        int[] done = {0};
        Runnable tick = () -> {
            done[0]++;
            if (progress != null) progress.onProgress(Math.min(done[0], total), total, 0);
        };

        // 1. The file's launch mass, and the ballast that makes it match the scale.
        SimRunner.Details probe = runner.runDetailed(env, base);
        tick.run();
        if (!probe.result.ok) throw new IllegalStateException("The rocket didn't simulate: " + probe.result.error);
        res.modelMassKg = probe.launchMassKg;
        res.measuredMassKg = measuredMassKg;
        res.ballastMatchedKg = res.ballastFileKg;
        if (!Double.isNaN(measuredMassKg) && measuredMassKg > 0) {
            double delta = measuredMassKg - res.modelMassKg;
            if (ballast == null) {
                res.ballastNote = String.format("The rocket weighs %+.0f g against the file, but it has no ballast component to "
                        + "absorb that, so predictions use the file's mass.", delta * 1000);
            } else {
                res.ballastMatchedKg = Math.max(0, res.ballastFileKg + delta);
                if (res.ballastFileKg + delta < 0) {
                    res.ballastNote = String.format("The rocket is %.0f g lighter than the file even with no ballast; "
                            + "check the file's component masses.", -(res.ballastFileKg + delta) * 1000);
                }
                ballast.setTotalKg(res.ballastMatchedKg);
            }
        }

        // 2. As weighed.
        res.asWeighed = predict(runner, env, t, flights, base, tick);

        // 3. Ballast for the altitude target.
        res.ballastSolvedKg = res.ballastMatchedKg;
        if (solveBallast && ballast != null && !Thread.currentThread().isInterrupted()) {
            double targetM = t.targetFt() * ArcScore.FT;
            double lo = 0, hi = res.ballastMatchedKg + MAX_ADD_KG;
            double aLo = meanApogee(runner, ballast, lo, env, base, flights, tick);
            if (aLo < targetM) {
                res.cannotReach = true;
                res.ballastSolvedKg = 0;
            } else {
                double aHi = meanApogee(runner, ballast, hi, env, base, flights, tick);
                if (aHi > targetM) {
                    res.cannotReach = true;
                    res.ballastSolvedKg = hi;
                } else {
                    for (int i = 0; i < 10 && hi - lo > 0.0005 && !Thread.currentThread().isInterrupted(); i++) {
                        double mid = (lo + hi) / 2;
                        if (meanApogee(runner, ballast, mid, env, base, flights, tick) > targetM) lo = mid;
                        else hi = mid;
                    }
                    res.ballastSolvedKg = (lo + hi) / 2;
                    res.solved = true;
                }
            }
            ballast.setTotalKg(res.ballastSolvedKg);
            res.withBallast = predict(runner, env, t, flights, base, tick);
            ballast.setTotalKg(res.ballastMatchedKg);
        }

        checks(res, env, t);
        if (progress != null) progress.onProgress(total, total, 0);
        return res;
    }

    /**
     * Mean apogee over the same wind draws and seeds the prediction then flies, so the solved ballast puts the
     * prediction's mean on the target. (A smaller set drifted: ejection timing scatter makes apogee skew low.)
     */
    private static double meanApogee(SimRunner runner, RocketComponents.BallastControl ballast, double kg, EnvironmentPoint env,
                                     long base, int flights, Runnable tick) {
        ballast.setTotalKg(kg);
        double[] scales = ArcScore.windScales(flights, base);
        double sum = 0;
        int n = 0;
        for (int i = 0; i < flights; i++) {
            SimRunner.FlightResult r = runner.run(ArcScore.scaled(env, scales[i]), base + 1000L * (i + 1));
            tick.run();
            if (r.ok) {
                sum += r.apogeeM;
                n++;
            }
        }
        return n == 0 ? Double.NaN : sum / n;
    }

    static Prediction predict(SimRunner runner, EnvironmentPoint env, ArcScore.Targets t, int flights, long base, Runnable tick) {
        Prediction p = new Prediction();
        double[] scales = ArcScore.windScales(flights, base);
        List<double[]> scored = new ArrayList<>();
        int failed = 0;
        double railMin = Double.NaN, stabSum = 0, stabMin = Double.NaN, land = 0, deploy = 0, vmax = 0;
        int stabN = 0, landN = 0, deployN = 0, delayN = 0, openN = 0;
        double delaySum = 0, openSum = 0;
        double sx = 0, sy = 0;
        List<Double> drifts = new ArrayList<>();
        for (int i = 0; i < flights; i++) {
            if (Thread.currentThread().isInterrupted()) break;
            SimRunner.Details d = runner.runDetailed(ArcScore.scaled(env, scales[i]), base + 1000L * (i + 1));
            tick.run();
            if (!d.result.ok) {
                failed++;
                continue;
            }
            scored.add(new double[]{d.result.apogeeM, d.result.flightTimeS, t.score(d.result.apogeeM, d.result.flightTimeS)});
            if (!Double.isNaN(d.railExitSpeed)) railMin = Double.isNaN(railMin) ? d.railExitSpeed : Math.min(railMin, d.railExitSpeed);
            if (!Double.isNaN(d.stabilityAtRail)) {
                stabSum += d.stabilityAtRail;
                stabN++;
            }
            if (!Double.isNaN(d.minStability)) stabMin = Double.isNaN(stabMin) ? d.minStability : Math.min(stabMin, d.minStability);
            if (!Double.isNaN(d.landingSpeed)) {
                land += d.landingSpeed;
                landN++;
                p.landingSpeedMax = Double.isNaN(p.landingSpeedMax) ? d.landingSpeed : Math.max(p.landingSpeedMax, d.landingSpeed);
            }
            if (!Double.isNaN(d.openingPeakG)) {
                openSum += d.openingPeakG;
                openN++;
                p.openingGMax = Double.isNaN(p.openingGMax) ? d.openingPeakG : Math.max(p.openingGMax, d.openingPeakG);
            }
            if (!Double.isNaN(d.deployAltitudeM)) {
                deploy += d.deployAltitudeM;
                deployN++;
            }
            vmax += d.maxSpeed;
            if (!Double.isNaN(d.deploySpeed)) p.deploySpeedMax = Double.isNaN(p.deploySpeedMax) ? d.deploySpeed : Math.max(p.deploySpeedMax, d.deploySpeed);
            if (!Double.isNaN(d.optimumDelayS)) {
                delaySum += d.optimumDelayS;
                delayN++;
            }
            if (!Double.isNaN(d.driftM)) {
                drifts.add(d.driftM);
                if (!Double.isNaN(d.driftBearingDeg)) {
                    double b = Math.toRadians(d.driftBearingDeg);
                    sx += d.driftM * Math.sin(b);
                    sy += d.driftM * Math.cos(b);
                }
            }
        }
        p.spread = ArcScore.summarise(scored, failed, t);
        p.railSpeedMin = railMin;
        p.stabilityRailMean = stabN == 0 ? Double.NaN : stabSum / stabN;
        p.stabilityMin = stabMin;
        p.landingSpeedMean = landN == 0 ? Double.NaN : land / landN;
        p.openingGMean = openN == 0 ? Double.NaN : openSum / openN;
        p.deployAltMeanM = deployN == 0 ? Double.NaN : deploy / deployN;
        p.maxSpeedMean = scored.isEmpty() ? Double.NaN : vmax / scored.size();
        p.optimumDelayMean = delayN == 0 ? Double.NaN : delaySum / delayN;
        if (!drifts.isEmpty()) {
            double[] dv = drifts.stream().mapToDouble(Double::doubleValue).toArray();
            p.driftMeanM = ArcScore.mean(dv);
            p.driftSdM = ArcScore.sd(dv);
            p.driftBearingDeg = (sx == 0 && sy == 0) ? Double.NaN : (Math.toDegrees(Math.atan2(sx, sy)) + 360) % 360;
        }
        return p;
    }

    private static void checks(Result r, EnvironmentPoint env, ArcScore.Targets t) {
        Prediction p = r.withBallast != null ? r.withBallast : r.asWeighed;
        double gust = env.windSpeedAvgMs + 2 * env.windSpeedStdDevMs;
        if (env.windSpeedAvgMs > MAX_WIND_MS) {
            r.checks.add(new Check("nogo", String.format("Wind %.1f m/s (%.0f mph) is over the NAR 20 mph limit.", env.windSpeedAvgMs,
                    env.windSpeedAvgMs / 0.44704)));
        } else if (gust > MAX_WIND_MS) {
            r.checks.add(new Check("caution", String.format("Gusts may reach %.0f mph; the NAR limit is 20 mph. Launch in a lull.",
                    gust / 0.44704)));
        } else {
            r.checks.add(new Check("go", String.format("Wind %.1f m/s (%.0f mph) is under the 20 mph limit.", env.windSpeedAvgMs,
                    env.windSpeedAvgMs / 0.44704)));
        }
        if (!Double.isNaN(p.railSpeedMin)) {
            r.checks.add(p.railSpeedMin >= MIN_RAIL_SPEED_MS
                    ? new Check("go", String.format("Off the rail at %.1f m/s or faster.", p.railSpeedMin))
                    : new Check("caution", String.format("Off the rail at only %.1f m/s (want 15+). Use a longer rail or a "
                    + "higher-thrust motor.", p.railSpeedMin)));
        }
        if (!Double.isNaN(p.stabilityRailMean)) {
            if (p.stabilityRailMean < MIN_STABILITY_CAL || (!Double.isNaN(p.stabilityMin) && p.stabilityMin < MIN_STABILITY_CAL * 0.8)) {
                r.checks.add(new Check("nogo", String.format("Stability %.2f cal at the rail (lowest %.2f before apogee); want 1.0+. "
                        + "Move mass forward.", p.stabilityRailMean, p.stabilityMin)));
            } else if (p.stabilityRailMean > HIGH_STABILITY_CAL && env.windSpeedAvgMs > 4) {
                r.checks.add(new Check("caution", String.format("Stability %.2f cal is high for this wind: expect it to weathercock "
                        + "into the wind and lose altitude.", p.stabilityRailMean)));
            } else {
                r.checks.add(new Check("go", String.format("Stability %.2f cal at the rail.", p.stabilityRailMean)));
            }
        }
        ArcScore.Spread s = p.spread;
        if (s != null && !Double.isNaN(s.timeMeanS)) {
            String w = String.format("%.0f-%.0f s", t.timeMinS(), t.timeMaxS());
            if (s.inWindow >= 0.7) r.checks.add(new Check("go", String.format("Flight time %.1f +/- %.1f s, inside %s in %.0f%% of flights.",
                    s.timeMeanS, s.timeSdS, w, s.inWindow * 100)));
            else r.checks.add(new Check("caution", String.format("Flight time %.1f +/- %.1f s, inside %s in only %.0f%% of flights. "
                    + "Ballast barely changes this; the parachute and delay do.", s.timeMeanS, s.timeSdS, w, s.inWindow * 100)));
        }
        if (!Double.isNaN(p.deploySpeedMax)) {
            String delay = Double.isNaN(p.optimumDelayMean) ? "" : String.format(" A %.1f s delay would put it near apogee.", p.optimumDelayMean);
            r.checks.add(p.deploySpeedMax <= MAX_DEPLOY_MS
                    ? new Check("go", String.format("Parachute comes out at %.1f m/s or slower.", p.deploySpeedMax))
                    : new Check("caution", String.format("Parachute comes out at up to %.1f m/s: hard on the shock cord and "
                    + "airframe.%s", p.deploySpeedMax, delay)));
        }
        if (!Double.isNaN(p.landingSpeedMean)) {
            r.checks.add(p.landingSpeedMean <= MAX_LANDING_MS
                    ? new Check("go", String.format("Lands at %.1f m/s (%.0f ft/s).", p.landingSpeedMean, p.landingSpeedMean / ArcScore.FT))
                    : new Check("caution", String.format("Lands at %.1f m/s (%.0f ft/s): hard on the eggs.", p.landingSpeedMean,
                    p.landingSpeedMean / ArcScore.FT)));
        }
        eggChecks(r, p);
        if (r.cannotReach) {
            r.checks.add(new Check("caution", r.ballastSolvedKg == 0
                    ? "Can't reach the altitude target even with all ballast out: a stronger motor or a lighter build is needed."
                    : "Still over the altitude target with the most ballast tried: check the motor and the file."));
        }
        if (r.ballastNote != null) r.checks.add(new Check("caution", r.ballastNote));
    }

    /**
     * Egg survival, from the worst flight of the spread. Opening: an egg of mass m is pushed into its mount with
     * m g0 G, G the peak drag-over-mass after the chute comes out. Landing: stopping from the touchdown speed v at a
     * constant force F over a crush distance d, with gravity still pulling, needs d = v^2 / (2 (F / m - g0)), the least
     * padding that keeps the force under the limit (real foam is not constant-force, so it needs more). The whole rocket is treated as one body: the
     * shock cord's own snatch when it goes taut is not modelled, and neither is canopy overinflation, so read the
     * opening force as a lower bound.
     */
    private static void eggChecks(Result r, Prediction p) {
        if (r.eggCount == 0 || Double.isNaN(r.eggKg) || r.eggKg <= 0) {
            r.checks.add(new Check("info", "No eggs in the file (name a mass component \"Egg\"), so no egg-load check."));
            return;
        }
        double m = r.eggKg, lim = r.eggLimitN;
        if (!Double.isNaN(p.openingGMax)) {
            r.eggOpeningN = m * 9.80665 * p.openingGMax;
            String txt = String.format("Chute opening: up to %.0f g (%.0f g on average), so each %.0f g egg is pushed with %.0f N; "
                    + "limit %.0f N.", p.openingGMax, p.openingGMean, m * 1000, r.eggOpeningN, lim);
            r.checks.add(r.eggOpeningN <= lim ? new Check("go", txt)
                    : new Check("caution", txt + " Open nearer apogee (delay) or pad the eggs so the load spreads."));
        }
        if (!Double.isNaN(p.landingSpeedMax)) {
            double v = p.landingSpeedMax;
            r.landingDropM = v * v / (2 * 9.80665);
            r.eggLandingStopMm = lim / m > 9.80665 ? 1000 * v * v / (2 * (lim / m - 9.80665)) : Double.POSITIVE_INFINITY;
            String base = String.format("Landing at up to %.1f m/s is like dropping the eggs %.1f m. Keeping each egg under %.0f N "
                    + "takes at least %.0f mm of padding crush", v, r.landingDropM, lim, r.eggLandingStopMm);
            if (Double.isNaN(r.paddingMm)) {
                r.checks.add(new Check("info", base + "; enter your padding to check it."));
            } else if (r.paddingMm >= r.eggLandingStopMm) {
                r.checks.add(new Check("go", base + String.format("; you have %.0f mm.", r.paddingMm)));
            } else {
                r.checks.add(new Check("caution", base + String.format("; you have %.0f mm. More padding or a bigger chute.", r.paddingMm)));
            }
        }
    }
}
