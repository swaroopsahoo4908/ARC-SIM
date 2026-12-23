package com.arc.sim;

import info.openrocket.core.rocketcomponent.MassComponent;

import java.util.ArrayList;
import java.util.List;

/**
 * The windy-day card: for winds from calm to the 20 mph limit, the nose weight (5 g steps, one US nickel each) with the lowest
 * expected ARC score, what the rocket then does, and go or no-go. Worked out once, the night before if need be; at the
 * pad the phone only looks up the wind measured there.
 */
public final class WindCard {

    /** mph */
    static final int[] WINDS = {0, 5, 10, 15, 20};
    private static final double MPH = 0.44704;
    private static final int WEIGHTS = 4;
    /** Lower than this and it came down early or never flew right. */
    private static final double CRASH_M = 300 * ArcScore.FT;

    private WindCard() {
    }

    public static final class Row {
        public int mph;
        public double ballastG, changeG, asIsScore;
        public LaunchDay.Prediction p;
        /** "go", "caution" or "nogo", with the reasons for the last two. */
        public String level = "go";
        public final List<LaunchDay.Check> why = new ArrayList<>();
    }

    public static final class Result {
        public double nowG, liftoffG, maxG;
        public String ballast;
        public final List<Row> rows = new ArrayList<>();
        /** Cautions that hold in calm air too: about the build, not the wind, so they don't change a row's go/no-go. */
        public final List<LaunchDay.Check> always = new ArrayList<>();
    }

    /**
     * @param day        temperature, pressure, wind direction, site, rod and turbulence; its wind speed is not used
     * @param measuredKg the rocket on the scale, ready to fly, or NaN for the file's mass
     */
    public static Result run(SimRunner runner, EnvironmentPoint day, ArcScore.Targets t, double measuredKg, int flights, ProgressListener progress) throws Exception {
        List<MassComponent> comps = RocketComponents.findBallastComponents(runner.getDocument().getRocket());
        RocketComponents.BallastControl ballast = new RocketComponents.BallastControl(comps);
        Result res = new Result();
        res.ballast = comps.size() == 1 ? comps.get(0).getName() : comps.size() + " ballast components";
        double liftoff = runner.runDetailed(env(day, 0), 1).launchMassKg, now = ballast.getCurrentTotalKg();
        if (Double.isNaN(liftoff)) throw new IllegalStateException("The rocket didn't simulate.");
        if (!Double.isNaN(measuredKg) && measuredKg > 0) {
            now = Math.max(0, now + measuredKg - liftoff);
            liftoff = measuredKg;
        }
        res.nowG = now * 1000;
        res.liftoffG = liftoff * 1000;
        // What is in the nose now plus or minus whole nickels, within the mass limit.
        double lo = res.nowG % SetupSearch.STEP_G, room = Math.min(120, 1000 * (SetupSearch.MAX_LIFTOFF_KG - liftoff));
        double hi = res.nowG + SetupSearch.STEP_G * Math.floor(room / SetupSearch.STEP_G);
        hi = Math.min(hi, Math.max(res.nowG, RocketComponents.noseRoomG(runner.getDocument().getRocket())));
        hi = res.nowG + SetupSearch.STEP_G * Math.floor((hi - res.nowG) / SetupSearch.STEP_G + 1e-9);
        if (hi < lo) hi = lo;
        lo = Math.max(lo, res.nowG - 120);
        res.maxG = hi;
        int nW = hi - lo < SetupSearch.STEP_G ? 1 : WEIGHTS, total = WINDS.length * flights * (nW + 1);
        double[] g = new double[nW];
        for (int i = 0; i < nW; i++) g[i] = nW == 1 ? lo : lo + (hi - lo) * i / (nW - 1);
        double[] scales = ArcScore.windScales(flights, 7919L);
        int[] done = {0};
        for (int mph : WINDS) {
            EnvironmentPoint env = env(day, mph);
            SetupSearch.Grid grid = new SetupSearch.Grid();
            grid.g = g;
            grid.apogeeM = new double[nW][flights];
            grid.timeS = new double[nW][flights];
            boolean ok = ParallelRuns.run(runner, nW * flights, (r, i) -> {
                ballast.on(r.getDocument().getRocket()).setTotalKg(g[i / flights] / 1000);
                return r.run(ArcScore.scaled(env, scales[i % flights]), 7919L + 1000L * (i % flights + 1));
            }, (i, f) -> {
                grid.apogeeM[i / flights][i % flights] = f.ok ? f.apogeeM : Double.NaN;
                grid.timeS[i / flights][i % flights] = f.ok ? f.flightTimeS : Double.NaN;
                if (progress != null) progress.onProgress(++done[0], total, 0);
            });
            if (!ok) return null;
            Row row = new Row();
            row.mph = mph;
            double best = Double.MAX_VALUE;
            for (double x = lo; x <= hi + 1e-6; x += SetupSearch.STEP_G) {
                double s = grid.at(x, t)[0];
                if (s < best) {
                    best = s;
                    row.ballastG = x;
                }
            }
            row.changeG = row.ballastG - res.nowG;
            row.asIsScore = grid.at(res.nowG, t)[0];
            ballast.setTotalKg(row.ballastG / 1000);
            row.p = LaunchDay.predict(runner, env, t, flights, 7919L, () -> {
                if (progress != null) progress.onProgress(++done[0], total, 0);
            });
            if (Thread.currentThread().isInterrupted()) return null;
            judge(row, env, t, res.always);
            res.rows.add(row);
        }
        ballast.setTotalKg(now);
        return res;
    }

    private static EnvironmentPoint env(EnvironmentPoint d, double mph) {
        double w = mph * MPH;
        return new EnvironmentPoint(w, w * d.turbulenceIntensity, d.turbulenceIntensity, d.windDirectionDeg, d.temperatureC, d.pressureMbar, d.rodAngleDeg, d.site);
    }

    /** The subject of a check: its first two words, which don't carry the numbers. */
    private static String subject(LaunchDay.Check c) {
        String[] w = c.text.split(" ", 3);
        return w[0] + " " + w[1];
    }

    private static void judge(Row row, EnvironmentPoint env, ArcScore.Targets t, List<LaunchDay.Check> always) {
        LaunchDay.Result r = new LaunchDay.Result();
        r.asWeighed = row.p;
        LaunchDay.checks(r, env, t);
        ArcScore.Spread s = row.p.spread;
        if (s == null || s.failed > 0 || Double.isNaN(s.apogeeMeanM) || s.apogeeMeanM - 2 * s.apogeeSdM < CRASH_M) {
            r.checks.add(new LaunchDay.Check("nogo", "Some flights in this wind go wrong: it tips over or comes down early."));
        }
        for (LaunchDay.Check c : r.checks) {
            if (!c.level.equals("nogo") && !c.level.equals("caution")) continue;
            if (c.level.equals("caution")) {
                if (row.mph == 0) {
                    always.add(c);
                    continue;
                }
                if (always.stream().anyMatch(a -> subject(a).equals(subject(c)))) continue;
            }
            row.why.add(c);
            if (c.level.equals("nogo") || row.level.equals("go")) row.level = c.level;
        }
    }
}
