package com.arc.sim;

import com.arc.sim.atmo.AtmosphereStudy;
import com.arc.sim.cfd.CfdStudy;
import com.arc.sim.cfd.FastAero;
import com.arc.sim.cfd.LaunchStudy;
import com.arc.sim.cfd.LaunchTrajectory;
import com.arc.sim.fin.AerofoilStudy;
import com.arc.sim.fin.FinStudy3D;
import com.arc.sim.fin.WindTunnel;
import com.arc.sim.loads.AirframeAnalysis;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Turns results into {@link Finding}s with fixed rules: every number said comes from the run, every limit is the one
 * the Safety Check and Launch Day use or is named here, and nothing is guessed.
 */
public final class Interpret {

    private static final double FT = ArcScore.FT;
    /** Fins taller than this on an ARC airframe come from a solver, not from anybody who has to print and land them. */
    private static final double MAX_FIN_M = 0.10;

    private Interpret() {
    }

    private static String f(String format, Object... args) {
        return String.format(Locale.ROOT, format, args);
    }

    private static String name(File ork) {
        return ork == null ? "" : ", " + ork.getName();
    }

    private static String mood(double score) {
        return score < 25 ? "good" : score < 60 ? "okay" : "bad";
    }

    /** "6 ft high", "right on 800 ft". */
    private static String height(double apogeeM, double targetFt) {
        double off = apogeeM / FT - targetFt;
        return Math.abs(off) < 5 ? f("right on %.0f ft", targetFt) : f("%.0f ft %s", Math.abs(off), off > 0 ? "high" : "low");
    }

    /** What a check over the March days says, for a rocket that came out of a search. */
    private static void days(Finding g, LateMarch.Check c, ArcScore.Targets t, boolean saidHeight) {
        double lo = c.apogeeP10M / FT, hi = c.apogeeP90M / FT, mid = 0.5 * (t.timeMinS() + t.timeMaxS());
        if (c.failed > 0) g.point(f("%d of the %d March flights went wrong in the simulator. Find out why before anything else.", c.failed, c.flights));
        if (c.inWindow < 0.7) {
            g.point(Math.abs(c.timeP50S - mid) > 0.4 ? f("Time is the weak spot: %.0f%% of days land in the window, and the usual flight is %.1f s, on the %s side. A slightly %s chute centers it.", 100 * c.inWindow,
                    c.timeP50S, c.timeP50S < mid ? "short" : "long", c.timeP50S < mid ? "bigger" : "smaller")
                    : f("Only %.0f%% of days land in the time window, although the usual flight is in the middle of it. That's the weather moving the time around, not the chute.", 100 * c.inWindow));
        } else {
            g.point(f("The time is solid: %.0f%% of days land in the window.", 100 * c.inWindow));
        }
        g.point((saidHeight ? "" : f("The usual height is %s. ", height(c.apogeeP50M, t.targetFt()))) + f("8 days in 10 end up between %.0f and %.0f ft. That spread is weather; only the nickels you set on the day take it out.", lo, hi));
        if (!Double.isNaN(c.railMarginCal)) margin(g, c.railMarginCal);
    }

    private static void margin(Finding g, double cal) {
        if (cal < 1) g.point(f("Static margin off the rail is %.2f calibers. That's under 1, so it isn't safe to fly until there's more weight up front or more fin.", cal));
        else if (cal > LaunchDay.HIGH_STABILITY_CAL) g.point(f("Static margin off the rail is %.2f calibers. Over 3 it swings hard into the wind and loses height on breezy days.", cal));
    }

    private static void rail(Finding g, double ms) {
        if (ms < LaunchDay.MIN_RAIL_SPEED_MS) g.point(f("It leaves the rail at %.1f m/s and wants 15. A longer rail or a punchier motor fixes that.", ms));
    }

    // ------------------------------------------------------------------ searches

    public static Finding setup(File ork, SetupSearch.Result r) {
        Finding g = new Finding("setup", "Setup Finder" + name(ork));
        if (r.best.isEmpty()) return g.say("bad", "No setup in that search worked. " + String.join(" ", r.notes));
        SetupSearch.Setup s = r.best.get(0);
        LateMarch.Check c = s.check;
        SetupSearch.Setup other = r.best.stream().skip(1).findFirst().orElse(null);
        double gap = other == null ? Double.NaN : other.check.scoreMean - c.scoreMean;
        g.say(mood(c.scoreMean), f("Go with the %s. It scores %.0f on an average March day, and lower is better%s.", s.label(), c.scoreMean,
                c.scoreMean > 60 ? ", so it's the best of a bad bunch" : ""));
        if (s.typical.deploySpeedMax > LaunchDay.MAX_DEPLOY_MS) g.point(f("The chute opens at up to %.0f m/s, over the 12 m/s limit. That's a hard yank, so check the ejection delay and the shock cord.", s.typical.deploySpeedMax));
        rail(g, s.typical.railSpeedMin);
        if (gap < 5) g.point(f("The %s is only %.0f points behind. That's too close to call, so pick whichever you can buy and pack more easily.", other.label(), gap));
        else if (gap >= 30) g.point(f("It isn't close. The %s, in second, is %.0f points worse.", other.label(), gap));
        else if (other != null) g.point(f("Second is the %s, %.0f points behind.", other.label(), gap));
        days(g, c, r.targets, false);
        if (s.noseG < 1) g.point("Every nickel is already out, so on a cold or windy day there's nothing left to take off.");
        g.next = c.inWindow < 0.7 ? "Fix the time first, then make the wind card for the field." : "Make the wind card, then fly it once for real before you buy a box of motors.";
        g.doubt = "The ranking is firmer than the scores, since every setup flew the same days through the same simulator. A real flight with an altimeter is what pins the scores down.";
        return g;
    }

    public static Finding hours(String rocket, List<SetupSearch.Hour> h) {
        Finding g = new Finding("hours", "Best hour, " + rocket);
        SetupSearch.Hour best = h.stream().min(Comparator.comparingDouble(x -> x.bestScore)).orElse(null), worst = h.stream().max(Comparator.comparingDouble(x -> x.bestScore)).orElse(null);
        if (best == null) return null;
        double gap = worst.bestScore - best.bestScore;
        g.say(mood(best.bestScore), gap < 4 ? f("The hour barely matters. Best is %s, and the worst is only %.0f points behind.", LateMarch.clock(best.hour), gap)
                : f("Fly at %s. The worst hour, %s, costs %.0f points more.", LateMarch.clock(best.hour), LateMarch.clock(worst.hour), gap));
        SetupSearch.Hour calm = h.stream().min(Comparator.comparingDouble(x -> x.windMs)).orElseThrow(), often = h.stream().max(Comparator.comparingDouble(x -> x.flyableShare)).orElseThrow();
        g.point(f("The wind is lowest at %s, around %.0f mph at the pad.", LateMarch.clock(calm.hour), calm.windMs / 0.44704));
        double asIs = best.score - best.bestScore;
        if (asIs > 5) g.point(f("Weight matters more than the clock here: setting the nose to %.0f g at that hour is worth %.0f points over leaving it alone.", best.bestNoseG, asIs));
        if (often.flyableShare - best.flyableShare > 0.08) g.point(f("%s is flyable more often, %.0f%% of days against %.0f%%, so keep it as the backup.", LateMarch.clock(often.hour), 100 * often.flyableShare, 100 * best.flyableShare));
        g.next = "Plan the first flight around that hour, and check the real forecast the day before.";
        g.doubt = f("It's an average over %d days an hour. Any one day can do the opposite.", best.days);
        return g;
    }

    /** @param targetFt what it was asked for */
    public static Finding solver(File ork, DesignSolver.Result r, ArcScore.Targets t) {
        if (r == null || r.flightResult == null) return null;
        Finding g = new Finding("solver", "Design Solver" + name(ork));
        SimRunner.FlightResult x = r.flightResult;
        if (!x.ok) return g.say("bad", "The solver ended on a design that doesn't fly: " + x.error + ".");
        double ft = x.apogeeM / FT;
        LateMarch.Check c = r.lateMarch;
        boolean solved = r.apogeeOk && r.timeOk, tall = r.finHeightM > MAX_FIN_M;
        String build = f("%.0f g of ballast and fins %.0f mm tall", r.ballastKg * 1000, r.finHeightM * 1000);
        // Over the March days the solver aims off on purpose, so its own calm target says nothing; the days do.
        if (c != null) g.say(tall && c.scoreMean < 25 ? "okay" : mood(c.scoreMean), f("On the usual March day it goes to %.0f ft in %.1f s, with %s. That's %s, and usually scores around %.0f.", c.apogeeP50M / FT, c.timeP50S, build,
                height(c.apogeeP50M, t.targetFt()), c.scoreP50));
        else g.say(solved ? tall ? "okay" : "good" : "bad", solved ? f("It solved. The design goes to %.0f ft in %.1f s, with %s.", ft, x.flightTimeS, build)
                : r.apogeeOk ? f("Half solved. The height works at %.0f ft, but %.1f s is outside the time window, so the chute is what's wrong.", ft, x.flightTimeS)
                : r.timeOk ? f("Half solved. The time works, but it tops out at %.0f ft against a target of %.0f.", ft, t.targetFt())
                : f("It didn't solve. The closest it got is %.0f ft and %.1f s.", ft, x.flightTimeS));
        if (tall) g.point(f("Fins %.0f mm tall are an air brake. They burn the extra height, snap on landing and turn the rocket into the wind.", r.finHeightM * 1000));
        if (c == null && !r.apogeeOk) g.point(ft < t.targetFt() ? "It's short on height. Allow less ballast or smaller fins, and if those are at their limits already, it needs a stronger motor." : "It's too high. Allow more ballast or taller fins.");
        if (c == null && !r.timeOk) g.point(x.flightTimeS < t.timeMinS() ? "It comes down too fast. A bigger chute, or a smaller vent hole, buys time." : "It hangs too long. A smaller chute, or a bigger vent hole, brings it down.");
        if (c != null) days(g, c, t, true);
        else g.point("That's for one set of conditions. On another day the same design lands somewhere else, so check it over March before you print.");
        if (r.ballastKg < 0.005) g.point("It uses next to no ballast. If the real build comes out heavier than the file, you can't take anything off to fix it.");
        if (r.holeRadiusM > 0.001) g.point(f("It wants a vent hole %.0f mm across in the chute.", 2000 * r.holeRadiusM));
        g.next = tall ? "Cap the fin height around 80 mm and solve again, so the ballast does that job." : c != null || solved ? "Weigh the printed parts before trusting it. The solver believes the masses in the file." : "Loosen the limit it ran into, then solve again.";
        g.doubt = "The solver hits its target exactly in the simulator, which is the easy part. A gram or two of glue moves the height by a few feet.";
        return g;
    }

    public static Finding weather(File ork, WeatherDrivenDesign.Result r, ArcScore.Targets t) {
        if (r == null || r.mainSolve == null) return null;
        Finding s = solver(ork, r.mainSolve, t);
        if (s == null) return null;
        Finding g = new Finding("weather", "Weather-Driven Design" + name(ork)).say(s.mood, s.verdict);
        List<WeatherDrivenDesign.MarginFin> m = r.marginFins.stream().filter(x -> x.finHeightM > 0).sorted(Comparator.comparingDouble(x -> x.windSpeedMs)).toList();
        if (m.size() > 1) {
            WeatherDrivenDesign.MarginFin a = m.get(0), b = m.get(m.size() - 1);
            double mm = 1000 * (b.finHeightM - a.finHeightM), mph = (b.windSpeedMs - a.windSpeedMs) / 0.44704;
            if (mph > 0.5) g.point(Math.abs(mm) < 1.5 ? f("The fin height hardly cares about the wind: %.0f to %.0f mph moves it by %.1f mm, so print one set.", a.windSpeedMs / 0.44704, b.windSpeedMs / 0.44704, Math.abs(mm))
                    : f("From %.0f to %.0f mph the best fin goes from %.0f to %.0f mm. %s", a.windSpeedMs / 0.44704, b.windSpeedMs / 0.44704, 1000 * a.finHeightM, 1000 * b.finHeightM,
                    Math.max(a.finHeightM, b.finHeightM) > MAX_FIN_M ? "Nobody prints that. Keep one set and trim with nickels." : "Print both ends and pick on the day, or keep one set and trim with nickels."));
        }
        g.points.addAll(r.mainSolve.finHeightM > MAX_FIN_M ? 0 : g.points.size(), s.points);
        if (r.mainSolveWidenAttempts > 0) g.point(f("It had to widen your limits %s to get there, so check the sizes still fit the airframe.", r.mainSolveWidenAttempts == 1 ? "once" : r.mainSolveWidenAttempts + " times"));
        g.next = s.next;
        g.doubt = "It's only as good as the reading it started from. Weather an hour later is different weather.";
        return g;
    }

    /** @param summary the sweep's _summary.csv */
    public static Finding sweep(File ork, File summary) throws Exception {
        Map<String, String> v = new TreeMap<>();
        for (List<String> row : CsvUtil.read(summary).rows) if (row.size() > 1) v.put(row.get(0), row.get(1));
        Finding g = new Finding("sweep", "Full Factorial Sweep" + (ork == null ? ", " + summary.getName().replaceFirst("_summary\\.csv$", "") : name(ork)));
        double done = number(v.get("Combinations completed")), rate = number(v.get("Success rate")), apo = number(v.get("Mean apogee (m)")), sdA = number(v.get("Std dev apogee (m)")),
                time = number(v.get("Mean flight time (s)")), sdT = number(v.get("Std dev flight time (s)"));
        if (!(done > 0)) return g.say("bad", "That sweep finished without a single flight, so there's nothing to read.");
        // "Combinations meeting BOTH targets (apogee 243.84m +/- 0.25m, time 38.5s +/- 1.5s)"
        double target = 820, tol = Double.NaN, tMin = 37, tMax = 40;
        for (String k : v.keySet()) {
            var m = java.util.regex.Pattern.compile("apogee ([\\d.]+)m \\+/- ([\\d.]+)m, time ([\\d.]+)s \\+/- ([\\d.]+)s").matcher(k);
            if (!m.find()) continue;
            target = number(m.group(1)) / FT;
            tol = number(m.group(2));
            tMin = number(m.group(3)) - number(m.group(4));
            tMax = number(m.group(3)) + number(m.group(4));
        }
        double offT = time < tMin ? time - tMin : time > tMax ? time - tMax : 0, offH = apo / FT - target, cost = Math.abs(offH) + 4 * Math.abs(offT);
        g.say(mood(cost), f("On average it goes to %.0f ft in %.1f s. That's %s%s.", apo / FT, time, height(apo, target),
                offT == 0 ? " and inside the time window" : f(", and %.1f s too %s", Math.abs(offT), offT < 0 ? "short" : "long")));
        List<String[]> drivers = new ArrayList<>(List.of(new String[]{"wind_avg", "wind"}, new String[]{"temp", "temperature"}, new String[]{"pressure", "air pressure"}, new String[]{"rod_angle", "rail angle"}));
        String[][] top = new String[2][];
        double[] most = new double[2];
        String[] on = {"apogee", "flight_time"}, called = {"height", "flight time"};
        for (int k = 0; k < 2; k++) {
            for (String[] d : drivers) {
                double c = number(v.get("Correlation " + d[0] + " vs " + on[k]));
                if (Math.abs(c) > Math.abs(most[k])) {
                    most[k] = c;
                    top[k] = d;
                }
            }
        }
        boolean both = top[0] != null && top[0] == top[1] && Math.min(Math.abs(most[0]), Math.abs(most[1])) >= 0.7 && most[0] * most[1] > 0;
        if (both) g.point(f("The %s runs the show. More of it means %s.", top[0][1], most[0] > 0 ? "higher and longer flights" : "lower and shorter flights"));
        for (int k = 0; k < 2 && !both; k++) {
            if (top[k] == null) continue;
            double c = Math.abs(most[k]);
            g.point(c >= 0.7 ? f("The %s decides the %s: more of it means %s.", top[k][1], called[k], most[k] > 0 ? "more" : "less")
                    : c >= 0.35 ? f("The %s matters most for the %s, but it isn't the whole story.", top[k][1], called[k])
                    : f("Nothing you swept explains the %s much. What's left is mostly gusts.", called[k]));
        }
        g.point(f("Across the grid the height swings by about %.0f ft either way and the time by %.1f s.", sdA / FT, sdT));
        if (tol < 3) g.point(f("%.0f of the %,.0f conditions hit both targets. It only counts a height within %.0f inches, so a tiny number is normal.", rate * done, done, tol / 0.0254));
        else g.point(f("%.0f%% of the %,.0f conditions hit both targets.", 100 * rate, done));
        if (String.valueOf(v.get("Run status")).startsWith("INCOMPLETE")) g.points.add(0, "It stopped early, so this covers only part of the grid, and the part it did isn't a fair sample.");
        boolean windy = both && top[0][0].equals("wind_avg");
        g.next = offH < -25 ? "Take weight out of the nose, or go up a motor." + (windy ? " If it's only the windy end that's low, the wind card covers it." : "")
                : offH > 25 ? "It has height to spare, so add nickels. The wind card says how many for each wind." : offT != 0 ? f("The height is right, so go after the time with a %s chute.", offT < 0 ? "bigger" : "smaller")
                : "Make the wind card and trim for it on the day.";
        g.doubt = "A grid counts a rare day as much as a common one. So that percentage isn't your chance in March; ask me if we're cooked for that.";
        return g;
    }

    private static double number(String s) {
        try {
            return s == null ? Double.NaN : Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** A real flight against the simulator. */
    public static Finding log(File ork, FlightCal.Fit r) {
        Finding g = new Finding("log", "Flight log" + name(ork));
        double off = (r.simApogeeBeforeM - r.logApogeeM) / FT, pct = 100 * (r.simApogeeBeforeM / r.logApogeeM - 1);
        g.say(Math.abs(pct) < 3 ? "good" : Math.abs(pct) < 10 ? "okay" : "bad", Math.abs(pct) < 3 ? f("The simulator called it. It said %.0f ft and you flew %.0f.", r.simApogeeBeforeM / FT, r.logApogeeM / FT)
                : f("The simulator was %.0f ft too %s. It said %.0f ft and you flew %.0f.", Math.abs(off), off > 0 ? "hopeful" : "gloomy", r.simApogeeBeforeM / FT, r.logApogeeM / FT));
        double drag = r.cal.dragFactor, chute = r.cal.chuteFactor;
        if (r.dragAtLimit) g.point("No sensible amount of drag explains that. Suspect the mass, the motor or the altimeter's units before the aerodynamics.");
        else if (Math.abs(drag - 1) > 0.05) g.point(f("It takes %.0f%% %s drag than the model to match. %s", 100 * Math.abs(drag - 1), drag > 1 ? "more" : "less",
                drag > 1 ? "Rough paint, crooked fins, a tilted flight or extra weight all look like that." : "A smoother build than the file says, or a strong motor, looks like that."));
        else g.point("The drag in the model is about right.");
        if (Math.abs(chute - 1) > 0.08) g.point(f("Under the chute it came down at %.1f m/s and the model said %.1f, so the real chute is %s.", r.logDescentMs, r.simDescentBeforeMs, chute > 1 ? "better than its number" : "worse than its number, or didn't open all the way"));
        g.next = Math.abs(pct) < 3 ? "Trust the next prediction, and keep logging." : "Fly the calibrated rocket from now on. The next prediction already includes this flight.";
        g.doubt = "It's one flight. Two that agree are worth far more than one that fits.";
        return g;
    }

    /** One flight on each motor, as the rocket is weighted now. */
    public static Finding motors(File ork, List<MotorCompare.Row> rows, ArcScore.Targets t) {
        List<MotorCompare.Row> l = rows.stream().filter(x -> x.ok).sorted(Comparator.comparingDouble(x -> x.score)).toList();
        if (l.isEmpty()) return null;
        Finding g = new Finding("motors", "Motor comparison" + name(ork));
        MotorCompare.Row a = l.get(0);
        long high = l.stream().filter(x -> x.apogeeM / FT > t.targetFt() + 25).count();
        g.say(mood(a.score), f("The closest is the %s, at %.0f ft and %.1f s, for a score of %.0f.", a.label, a.apogeeM / FT, a.timeS, a.score));
        g.point(high == 0 ? "Nothing on the list overshoots, so there's no motor in here with height to trade for ballast." : f("%d of the %d motors overshoot. That's a good thing: nickels turn extra height into accuracy, and nothing turns nickels into height.", high, l.size()));
        g.next = "Run the setup search on the ones you can buy. It tunes the weight and the chute for each, which this doesn't.";
        g.doubt = "It's one flight each, with the ballast left alone. Good for a shortlist, and that's all.";
        return g;
    }

    // ------------------------------------------------------------------ air

    public static Finding cfd(File ork, FastAero.Result r, double apogeeM, double openRocketM) {
        Finding g = new Finding("cfd", "CFD fast analysis" + name(ork));
        double pct = 100 * (apogeeM / openRocketM - 1);
        boolean both = apogeeM > 0 && openRocketM > 0;
        g.say(!both || Math.abs(pct) < 5 ? "good" : Math.abs(pct) < 12 ? "okay" : "bad", f("The drag coefficient is %.3f at %.0f m/s.", r.cd, r.velocity) + (!both ? "" : Math.abs(pct) < 5
                ? f(" Flown with it, the rocket gets to %.0f ft and OpenRocket says %.0f, so the two agree.", apogeeM / FT, openRocketM / FT)
                : f(" Flown with it, the rocket gets to %.0f ft where OpenRocket says %.0f. That's %.0f%% apart, so don't take either as gospel.", apogeeM / FT, openRocketM / FT, Math.abs(pct))));
        String[] part = {"skin friction on the body", "the blunt tail", "skin friction on the fins", "the fins' edges and thickness", "rail buttons and lugs"};
        String[] cure = {"A smoother finish on the tubes is where the height is.", "A longer boattail is where the height is.", "Smaller fins, or smoother ones, are where the height is.", "Thinner fins with a rounded front edge are where the height is.",
                "Smaller buttons are where the height is."};
        double[] c = {r.cdBodyFriction, r.cdBase, r.cdFinFriction, r.cdFinPressure, r.cdAppendages};
        int top = 0;
        for (int i = 1; i < c.length; i++) if (c[i] > c[top]) top = i;
        if (r.cd > 0) g.point(f("The biggest piece, %.0f%% of it, is %s. %s", 100 * c[top] / r.cd, part[top], cure[top]));
        if (!Double.isNaN(r.separationX)) g.point(f("The flow lets go of the body %.0f mm from the nose. Behind that point the drag is less certain.", 1000 * r.separationX));
        g.point(f("The center of pressure is %.0f mm from the tip.", 1000 * r.xcp));
        g.next = "If this number decides something, run the finite volume solver on it too.";
        g.doubt = "Base drag, behind a blunt tail, is the least certain part of any of these methods.";
        return g;
    }

    /** @param residuals iteration, continuity, momentum, turbulence, Cd */
    public static Finding cfd(File ork, CfdStudy.FvRun r, List<double[]> residuals, double cdFast) {
        Finding g = new Finding("cfd", "CFD finite volume" + name(ork));
        solved(g, r.cd, cdFast, r.bodyConverged && r.finConverged, r.maxYPlus, residuals, "");
        if (g.mood.equals("bad")) return g;
        if (r.cd > 0 && r.cdBodyBase > 0) g.point(f("%.0f%% of the drag is the low pressure behind the tail, and %.0f%% is the fins.", 100 * r.cdBodyBase / r.cd, 100 * r.cdFins / r.cd));
        return g;
    }

    public static Finding cfd(File ork, CfdStudy.Fv3Run r, List<double[]> residuals) {
        Finding g = new Finding("cfd", "CFD 3D finite volume" + name(ork));
        boolean tilted = Math.abs(r.alphaDeg) > 1e-9;
        solved(g, r.cd, r.cdFast, r.converged, r.maxYPlus, residuals, tilted ? f(" at %.0f degrees to the wind", r.alphaDeg) : "");
        if (!g.mood.equals("bad") && tilted && !Double.isNaN(r.xcp) && !Double.isNaN(r.xcpFast)) {
            double mm = 1000 * (r.xcp - r.xcpFast);
            g.point(Math.abs(mm) < 10 ? f("The center of pressure lands within %.0f mm of the quick method, so your stability numbers hold.", Math.max(1, Math.abs(mm)))
                    : f("The center of pressure is %.0f mm further %s than the quick method says, so the rocket is %s stable than the file claims.", Math.abs(mm), mm > 0 ? "back" : "forward", mm > 0 ? "more" : "less"));
        }
        return g;
    }

    private static void solved(Finding g, double cd, double cdFast, boolean converged, double yPlus, List<double[]> residuals, String at) {
        double drift = drift(residuals), pct = 100 * (cd / cdFast - 1);
        boolean steady = converged || drift < 0.005, compare = cdFast > 0;
        g.say(!steady ? "bad" : compare && Math.abs(pct) > 12 ? "okay" : "good", !steady ? f("Don't use this one yet. It gives a drag coefficient of %.3f%s, but it hadn't settled when it stopped.", cd, at)
                : f("The drag coefficient is %.3f%s, and the solution settled.", cd, at));
        if (!steady) g.point(Double.isNaN(drift) ? "It ran out of iterations." : drift > 0.5 ? "The drag was still all over the place at the end." : f("The drag was still moving by %.1f%% over the last stretch.", 100 * drift));
        if (compare && steady) g.point(Math.abs(pct) < 6 ? f("The fast method said %.3f. Two different methods agreeing is the best sign you get without a wind tunnel.", cdFast)
                : f("That's %.0f%% %s the fast method's %.3f. When two methods argue, believe the mesh study, not me.", Math.abs(pct), pct > 0 ? "above" : "below", cdFast));
        if (yPlus > 5) g.point(f("The first cells off the wall are too thick, at y plus %.0f where it wants about 1, so the skin friction is a guess.", yPlus));
        g.next = !steady ? "Give it more iterations and run it again." : yPlus > 5 ? "Lower the y plus setting and run it again." : "Run the mesh study once. If the drag holds still, use it in flights.";
        g.doubt = steady ? "One mesh can be confidently wrong. Only a mesh study says how much of the answer is the grid." : "Not at all, until it settles.";
    }

    /** How much the drag still moved over the last fifth of the iterations, as a fraction of it. */
    static double drift(List<double[]> residuals) {
        if (residuals == null || residuals.size() < 10) return Double.NaN;
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (double[] r : residuals.subList(residuals.size() * 4 / 5, residuals.size())) {
            if (r.length < 5 || !Double.isFinite(r[4])) return Double.NaN;
            lo = Math.min(lo, r[4]);
            hi = Math.max(hi, r[4]);
        }
        return (hi - lo) / Math.max(1e-9, Math.abs(hi));
    }

    public static Finding mesh(File ork, CfdStudy.MeshStudy r) {
        Finding g = new Finding("cfd", "CFD mesh study" + name(ork));
        double e = Math.abs(r.gciFinePct);
        g.say(e < 3 ? "good" : e < 8 ? "okay" : "bad", e < 3 ? f("The grid is fine enough. The drag coefficient is %.3f, give or take %.1f%%.", r.cd[2], e)
                : e < 8 ? f("Usable, with an asterisk. The drag coefficient is %.3f, give or take %.1f%% from the grid alone.", r.cd[2], e)
                : f("The grid is still deciding the answer. The finest mesh says %.3f, but it could be %.0f%% off.", r.cd[2], e));
        g.point(f("From coarse to fine it went %.3f, %.3f, %.3f.", r.cd[0], r.cd[1], r.cd[2]));
        if (r.oscillating) g.point("It bounced instead of closing in on a value, so that error bar is just the size of the bounce.");
        else if (!Double.isNaN(r.cdExtrapolated)) g.point(f("Following the trend to an infinitely fine grid gives %.3f.", r.cdExtrapolated));
        g.next = e < 8 ? "Use the finest number, and quote it with its error bar." : "Go finer before you compare designs with it.";
        g.doubt = "It covers the grid, not the physics. The turbulence model can still be wrong by more than that.";
        return g;
    }

    /** @param rows best first */
    public static Finding finSweep(File ork, List<CfdStudy.FinDesign> rows) {
        if (rows.isEmpty()) return null;
        Finding g = new Finding("finsweep", "CFD fin sweep" + name(ork));
        CfdStudy.FinDesign d = rows.get(0);
        double loM = Double.MAX_VALUE, hiM = -Double.MAX_VALUE, lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (int i = 0; i < rows.size(); i++) {
            CfdStudy.FinDesign x = rows.get(i);
            if (i < 5) {
                lo = Math.min(lo, x.apogee);
                hi = Math.max(hi, x.apogee);
            }
            loM = Math.min(loM, x.marginLaunch);
            hiM = Math.max(hiM, x.marginLaunch);
        }
        g.say(d.marginLaunch < 1 ? "bad" : "good", f("Top of %d designs: %d fins, %.0f mm root, %.0f mm tip, %.0f mm tall. It goes to %.0f ft with %.1f calibers at launch.", rows.size(), d.fins.count,
                1000 * d.fins.rootChord, 1000 * d.fins.tipChord, 1000 * d.fins.span, d.apogee / FT, d.marginLaunch));
        if (d.marginLaunch < 1) g.point("It wins by being unstable, which doesn't count. Raise the minimum margin and sweep again.");
        if (rows.size() >= 5) g.point((hi - lo) / FT < 10 ? f("The top five are within %.0f ft of each other, so the shape barely matters up there. Take the one that prints and glues best.", Math.max(1, (hi - lo) / FT))
                : f("The top five spread over %.0f ft, so the shape is worth getting right.", (hi - lo) / FT));
        g.point(f("Across the sweep the margin runs from %.1f to %.1f calibers.", loM, hiM));
        g.next = "Put the winner in the rocket file and fly it in wind. This sweep flies straight up in still air.";
        g.doubt = "Good for ranking shapes. The heights themselves come from a simple vertical flight.";
        return g;
    }

    public static Finding launch(File ork, LaunchTrajectory t, List<LaunchStudy.Frame> frames) {
        Finding g = new Finding("launch", "Live Launch" + name(ork));
        double cfd = 0, or = 0, peak = Double.NaN, peakT = 0, sink = Double.NaN;
        for (LaunchStudy.Frame x : frames) {
            boolean canopy = !Double.isNaN(x.cdProjected);
            if (!canopy && x.dragCfd > 0 && x.dragOpenRocket > 0 && x.time <= t.timeOf(LaunchTrajectory.Kind.APOGEE, Double.MAX_VALUE)) {
                cfd += x.dragCfd;
                or += x.dragOpenRocket;
            }
            if (canopy && x.dragReflown > 0 && !(x.dragReflown < peak)) {
                peak = x.dragReflown;
                peakT = x.time;
            }
            if (canopy && x.inflation >= 0.999 && x.descentRateCfd > 0) sink = x.descentRateCfd;
        }
        if (or <= 0 && Double.isNaN(peak)) return null;
        double pct = or > 0 ? 100 * (cfd / or - 1) : 0;
        g.say(Math.abs(pct) < 8 ? "good" : Math.abs(pct) < 35 ? "okay" : "bad", or <= 0 ? "There were no solved frames on the way up, so this is about the chute." : Math.abs(pct) < 8
                ? f("On the way up the CFD and OpenRocket agree on drag to within %.0f%%, so the predicted height stands.", Math.max(1, Math.abs(pct)))
                : f("On the way up the CFD sees %.0f%% %s drag than OpenRocket, so expect the real height to come in %s than %.0f ft.", Math.abs(pct), pct > 0 ? "more" : "less", pct > 0 ? "lower" : "higher", t.apogee / FT));
        if (!Double.isNaN(peak)) g.point(f("The hardest pull is the chute opening, about %.0f N at %.1f s. The shock cord and its knots have to survive that, with room to spare.", peak, peakT));
        if (!Double.isNaN(sink)) g.point(Math.abs(sink / t.groundSpeed - 1) < 0.1 ? f("The canopy gives %.1f m/s coming down, and OpenRocket says %.1f. Same story.", sink, t.groundSpeed)
                : f("The canopy gives %.1f m/s coming down against OpenRocket's %.1f, so the flight could run %s than the simulator says.", sink, t.groundSpeed, sink < t.groundSpeed ? "longer" : "shorter"));
        if (t.groundSpeed > LaunchDay.MAX_LANDING_MS) g.point(f("It lands at %.1f m/s. Over about 6, the eggs depend on your padding.", t.groundSpeed));
        g.next = "Time the descent on your next real flight. It settles the chute question for the price of a stopwatch.";
        g.doubt = "The drag on the way up is the better half. The canopy is a rigid dome in there, and a real one breathes and swings.";
        return g;
    }

    // ------------------------------------------------------------------ fins

    /** The first angle where the force falls a tenth short of the straight line near zero; NaN if it never does. */
    static double stall(List<double[]> angleAndForce, double slope) {
        for (double[] p : angleAndForce) if (p[0] >= 3 && p[1] < 0.9 * slope * Math.toRadians(p[0])) return p[0];
        return Double.NaN;
    }

    public static Finding fin(AerofoilStudy.StaticResult r) {
        double unsteady = r.points.stream().filter(p -> p.unsteady && p.deltaDeg > 0).mapToDouble(p -> p.deltaDeg).min().orElse(Double.NaN);
        return fin("2D sweep, " + r.cfg.section().name, r.cnDelta, r.panelCnDelta, "what theory gives without friction", r.points.stream().map(p -> new double[]{p.deltaDeg, p.cn}).toList(), unsteady, r.chDelta,
                f("That's an endless fin. The real %.0f mm one gives about %.1f per radian, because air leaks around the tip.", r.cfg.heightMm, r.cnDelta3D));
    }

    public static Finding fin(FinStudy3D.StaticResult r) {
        double unsteady = r.points.stream().filter(p -> p.unsteady && p.deltaDeg > 0).mapToDouble(p -> p.deltaDeg).min().orElse(Double.NaN);
        return fin("3D sweep, " + r.cfg.planform().sectionName(), r.cnDelta, r.vlm.cnAlpha, "the vortex lattice", r.points.stream().map(p -> new double[]{p.deltaDeg, p.cn}).toList(), unsteady, r.chDelta, null);
    }

    private static Finding fin(String what, double slope, double theory, String whose, List<double[]> points, double unsteady, double hinge, String extra) {
        Finding g = new Finding("finlab", "Fin Lab " + what);
        double pct = 100 * (slope / theory - 1), stall = stall(points, slope), most = points.stream().mapToDouble(p -> p[0]).max().orElse(0);
        g.say(Math.abs(pct) < 12 ? "good" : Math.abs(pct) < 25 ? "okay" : "bad", Double.isNaN(stall) ? f("The fin keeps working all the way to %.0f degrees, the end of the sweep. It makes %.2f of force coefficient per radian.", most, slope)
                : f("The fin works up to about %.0f degrees, then it starts to stall. Below that it makes %.2f of force coefficient per radian.", stall, slope));
        if (!Double.isNaN(stall)) g.point(f("Past %.0f degrees, turning it further buys little force and a lot of drag. Limit the servo there.", stall));
        g.point(Math.abs(pct) < 12 ? f("That's within %.0f%% of %s, so nothing odd is going on.", Math.max(1, Math.abs(pct)), whose)
                : f("That's %.0f%% %s %s. %s", Math.abs(pct), pct > 0 ? "above" : "below", whose, pct < 0 ? "A fin this small and slow loses about that much to friction." : "I'd rerun it on a finer mesh before believing in free lift."));
        g.point(extra);
        if (!Double.isNaN(unsteady)) g.point(f("From %.0f degrees the flow won't sit still, so those points are averages of something shaking.", unsteady));
        g.point(hinge < 0 ? "The hinge moment pushes the fin back to center. The servo has to fight it, but nothing runs away." : "The hinge moment pushes the fin further over, so the servo has to hold it back. Move the shaft forward if you can.");
        g.next = "Compare it with the same fin in the Wind Tunnel tab, or a real sweep if you have one.";
        g.doubt = "Good below stall. Past it, a turbulence model like this one is a decent guess at best.";
        return g;
    }

    /** @param staticSlope force per radian held still; @param frequency cycles a second, 0 for a step */
    public static Finding finMotion(String what, boolean sine, double amplitude, double reference, double phaseDeg, double riseS, double overshoot) {
        Finding g = new Finding("finlab", "Fin Lab " + what);
        if (sine) {
            double lag = -phaseDeg, pct = 100 * (amplitude / reference - 1);
            g.say(Math.abs(lag) < 12 ? "good" : Math.abs(lag) < 30 ? "okay" : "bad", Math.abs(lag) < 12 ? f("The force keeps up with the fin. It's only %.0f degrees of the cycle %s.", Math.abs(lag), lag > 0 ? "behind" : "ahead")
                    : f("The force runs %.0f degrees of the cycle %s the fin. A controller has to know that, or it chases its own tail.", Math.abs(lag), lag > 0 ? "behind" : "ahead of"));
            g.point(f("It makes %.2f per radian, %s the textbook answer.", amplitude, Math.abs(pct) < 10 ? "right by" : f("%.0f%% %s", Math.abs(pct), pct > 0 ? "above" : "below")));
            g.next = "Move the fin slower, or put the lag in the controller.";
        } else {
            g.say(overshoot < 0.1 ? "good" : overshoot < 0.25 ? "okay" : "bad", f("After a step the force gets there in %.0f ms and overshoots by %.0f%%.", 1000 * riseS, 100 * overshoot));
            g.point(riseS < 0.03 ? "That's quicker than a hobby servo moves, so the servo is your limit and the air isn't." : "That's slow enough that the air itself limits the controller, not just the servo.");
            if (overshoot >= 0.1) g.point("The overshoot is a vortex rolling off the edge. Move the fin less abruptly and it shrinks.");
            g.next = "Tune the controller for the servo's speed first.";
        }
        g.doubt = "It's one fin in clean air. On the rocket the body's wake makes it messier.";
        return g;
    }

    public static Finding tunnel(List<WindTunnel.Sweep> l) {
        WindTunnel.Sweep s = l.get(0);
        if (Double.isNaN(s.cnd)) return null;
        String fin = s.section == null ? s.label : s.section.label + ", " + Math.round(s.heightMm) + " mm";
        Finding g = new Finding("tunnel", (s.fromLog ? "Wind tunnel log, " : "Wind Tunnel, simulated bench, ") + fin);
        double cnd = l.stream().mapToDouble(x -> x.cnd).average().orElse(s.cnd), se = s.cndSe / Math.sqrt(l.size()), off = cnd - s.cndModel, pct = 100 * off / s.cndModel;
        if (Double.isNaN(s.cndModel)) return g.say("okay", f("Control authority is %.2f per radian, give or take %.2f. I don't know which fin it is, so I can't say if that's right.", cnd, 2 * se));
        boolean inside = Math.abs(off) <= 2 * se || Math.abs(pct) < 3;
        g.say(inside || Math.abs(pct) < 5 ? "good" : Math.abs(pct) < 15 ? "okay" : "bad", inside ? f("It matches the prediction. The bench gives %.2f per radian and theory says %.2f, %s.", cnd, s.cndModel, Math.abs(off) <= 2 * se ? "which is inside the error bar" : f("%.0f%% apart", Math.max(1, Math.abs(pct))))
                : f("The bench gives %.2f per radian and theory says %.2f. That's %.0f%% %s, more than the scatter explains.", cnd, s.cndModel, Math.abs(pct), pct > 0 ? "high" : "low"));
        if (!inside) g.point("A gap bigger than the error bar is a bench problem until proven otherwise. Check the zero, the load cell calibration and the air speed, in that order.");
        g.point(f("The error bar is %.1f%%. %s", 100 * 2 * se / cnd, 2 * se / cnd < 0.05 ? "That's tight enough to tell fins 10% apart from each other." : "Fins closer than that can't be told apart with this run; average more sweeps."));
        if (s.r2 < 0.98) g.point("The points don't sit on a straight line very well, so look at the plot before you quote the slope.");
        if (Math.abs(s.cn0) > 0.03) g.point("The force isn't zero at zero degrees, so the fin was mounted a touch crooked.");
        g.next = inside ? "Do the next fin the same way." : "Repeat the sweep in the other direction before you change anything.";
        g.doubt = s.fromLog ? "It's one real sweep. Repeat it on another day and see if it agrees." : "This is the simulated bench. It shows what your rig could resolve, and it isn't a measurement.";
        return g;
    }

    public static Finding campaign(WindTunnel.Campaign c) {
        if (c.rows.size() < 2) return null;
        Finding g = new Finding("tunnel", "Wind Tunnel, all " + c.rows.size() + " fins, simulated bench");
        WindTunnel.Row a = c.rows.get(0), b = c.rows.get(1), z = c.rows.get(c.rows.size() - 1);
        g.say(c.rank > 0.9 ? "good" : c.rank > 0.7 ? "okay" : "bad", f("The strongest fin is the %s at %.0f mm, with %.2f per radian. The weakest, the %s at %.0f mm, has %.2f.", a.section.label, a.heightMm, a.cnd, z.section.label, z.heightMm, z.cnd));
        long tied = c.rows.stream().skip(1).filter(r -> a.cnd - r.cnd < Math.hypot(a.ci95, r.ci95)).count();
        g.point(tied > 0 ? f("%s too close to the winner to call, so \"best fin\" is a group, not one fin.", tied == 1 ? "One other is" : tied + " others are") : f("The win is real: the runner-up, the %s at %.0f mm, is outside the error bar.", b.section.label, b.heightMm));
        double hTop = c.rows.stream().limit(5).mapToDouble(r -> r.heightMm).average().orElse(0), hLow = c.rows.stream().skip(c.rows.size() - 5L).mapToDouble(r -> r.heightMm).average().orElse(0);
        if (hTop - hLow > 5) g.point(f("Height beats section. The top five average %.0f mm tall and the bottom five %.0f.", hTop, hLow));
        else if (hLow - hTop > 5) g.point(f("Shorter fins come out ahead: the top five average %.0f mm tall and the bottom five %.0f.", hTop, hLow));
        g.point(f("Theory puts them in %s order, and misses by %.0f%% on average.", c.rank > 0.9 ? "nearly the same" : c.rank > 0.7 ? "roughly the same" : "a different", c.meanErrorPct));
        double drift = c.checkPct.stream().mapToDouble(Math::abs).max().orElse(0);
        if (drift > 3) g.point(f("The check fin moved by up to %.0f%% between sessions. That's the bench drifting, so don't argue about differences smaller than that.", drift));
        g.next = tied > 0 ? "Run the top few again to split the ties." : "Put the winner first in line for the real tunnel.";
        g.doubt = "Every number here is simulated. Use it to plan the real campaign, never as its data.";
        return g;
    }

    // ------------------------------------------------------------------ airframe

    public static Finding loads(File ork, AirframeAnalysis.Result r) {
        Finding g = new Finding("loads", "Structural Loads" + name(ork));
        AirframeAnalysis.Station w = r.weakest;
        double body = w == null ? Double.NaN : Math.min(nan(w.tensionMargin), nan(w.bucklingMargin));
        AirframeAnalysis.FinLoad fin = r.fins.stream().min(Comparator.comparingDouble(x -> nan(x.margin))).orElse(null);
        double fins = fin == null ? Double.MAX_VALUE : nan(fin.margin), least = Math.min(nan(body), fins);
        if (least == Double.MAX_VALUE) return null;
        boolean finFirst = fins < nan(body);
        String where = finFirst ? "the root of the fins" : f("the %s, %.0f mm from the tip", w.part.toLowerCase(Locale.ROOT), 1000 * w.x);
        g.say(least >= 0.5 ? "good" : least >= 0 ? "okay" : "bad", least < 0 ? f("Something breaks on paper: %s sees more than it's allowed to.", where)
                : least < 0.5 ? f("It holds, but not by much. The weak spot is %s, with %.0f%% to spare on top of the safety factor.", where, 100 * least)
                : least > 20 ? f("It holds easily. Even the weakest spot, %s, could take more than 20 times the load.", where)
                : f("It holds. Even the weakest spot, %s, could take %.1f times the load.", where, least + 1));
        if (least < 0) g.point(finFirst ? "Thicker fins, a longer root or a bigger fillet fix that." : "A thicker wall there, or a coupler inside it, fixes that.");
        g.point(f("The worst moment is at %.1f s%s.", finFirst ? fin.t : w.tWorst, !Double.isNaN(r.burnoutT) && Math.abs((finFirst ? fin.t : w.tWorst) - r.burnoutT) < 0.4 ? ", around burnout, when it's fastest" : ""));
        if (least < 5 && !finFirst && w.bucklingMargin < w.tensionMargin) g.point("It would fail by crumpling, not by pulling apart, so stiffness matters more than strength.");
        g.next = least < 0.5 ? "Reinforce that spot and run it again." : "Stop worrying about the tube in flight, and look at the landing and the glue joints.";
        g.doubt = "It covers the air's loads in flight. Joints, threads, print layers and the ground aren't in there, and that's where rockets really break.";
        return g;
    }

    private static double nan(double v) {
        return Double.isNaN(v) ? Double.MAX_VALUE : v;
    }

    public static Finding stability(File ork, AirframeAnalysis.Result r) {
        Finding g = new Finding("stability", "Dynamic Stability" + name(ork));
        double z = r.zetaRail, cal = r.samples.stream().filter(s -> !Double.isNaN(s.marginCal) && s.t >= r.railExitT).mapToDouble(s -> s.marginCal).findFirst().orElse(Double.NaN);
        if (Double.isNaN(z)) return null;
        String mood = cal < 1 ? "bad" : z < 0.04 || r.railExitAlphaDeg > 15 || r.railExitV < LaunchDay.MIN_RAIL_SPEED_MS ? "okay" : "good";
        double half = Math.log(2) / (2 * Math.PI * Math.max(1e-6, z) / Math.sqrt(Math.max(1e-6, 1 - z * z)));
        g.say(mood, cal < 1 ? f("It isn't stable enough. The margin off the rail is %.2f calibers and it wants at least 1.", cal)
                : z < 0.04 ? f("It's stable but it wobbles. A knock takes %.1f swings to die down by half.", half) : f("It's stable, and a knock dies down by half in %.1f swings.", half));
        if (r.railExitAlphaDeg > 10) g.point(f("It leaves the rail %.0f degrees across the wind, which is a lot. More speed off the rail, or less wind, brings that down.", r.railExitAlphaDeg));
        rail(g, r.railExitV);
        if (cal >= 1) g.point(cal > LaunchDay.HIGH_STABILITY_CAL ? f("At %.1f calibers it's overstable, so it leans into the wind and trades height for it.", cal) : f("The margin off the rail is %.1f calibers, right where you want it.", cal));
        if (!Double.isNaN(r.windTurnDeg)) g.point(f("It tips %.0f degrees into the wind in the first 2 seconds. %s", r.windTurnDeg, r.windTurnDeg > 12 ? "That costs height, so expect less than on a calm day." : "Not enough to worry about."));
        g.next = cal < 1 ? "Add nose weight or fin before it goes anywhere near a rail." : z < 0.04 ? "Bigger fins, or fins further back, damp it faster." : r.railExitV < LaunchDay.MIN_RAIL_SPEED_MS ? "Leave the fins alone and work on the speed off the rail." : "Leave the fins alone.";
        g.doubt = "It uses small-angle theory. For a rocket that's behaving, that's fine.";
        return g;
    }

    public static Finding atmosphere(File ork, AtmosphereStudy.Result r) {
        Finding g = new Finding("atmosphere", "Atmosphere" + name(ork));
        double da = (r.densityAltitudeM - r.site.altitudeM) / FT, air = 100 * (r.moistDensity / r.isaDensityAtSite - 1);
        double prev = Double.NaN, most = 0, sd = 0, last = Double.NaN;
        String what = "";
        for (AtmosphereStudy.Step s : r.steps) {
            if (s.name.startsWith("Forecast")) continue;
            if (!Double.isNaN(prev) && Math.abs(s.apogeeM - prev) > Math.abs(most)) {
                most = s.apogeeM - prev;
                what = s.name.toLowerCase(Locale.ROOT).replaceFirst("^\\+ ?", "");
            }
            sd = s.apogeeSdM;
            prev = last = s.apogeeM;
        }
        double all = r.steps.isEmpty() ? 0 : last - r.steps.get(0).apogeeM;
        g.say(Math.abs(all / FT) < 15 ? "good" : "okay", Math.abs(all / FT) < 10 ? "The weather barely matters here. It moves the height by less than 10 ft."
                : f("This weather %s %.0f ft against a calm standard day%s.", all > 0 ? "adds" : "costs", Math.abs(all / FT), !what.isEmpty() && most * all > 0 && Math.abs(most) > 0.7 * Math.abs(all) ? ", and nearly all of that is the " + what : ""));
        g.point(f("The air is %.1f%% %s than standard, like flying from a field %.0f ft %s.", Math.abs(air), air > 0 ? "thicker" : "thinner", Math.abs(da), da > 0 ? "higher up" : "lower down"));
        if (!what.isEmpty() && Math.abs(most / FT) >= 3 && Math.abs(most) <= 0.7 * Math.abs(all)) g.point(f("The biggest single piece is the %s, at %+.0f ft.", what, most / FT));
        if (Math.abs(most) < sd) g.point(f("Gusts alone scatter it by %.0f ft, so differences smaller than that are noise.", sd / FT));
        g.next = Math.abs(all / FT) >= 10 ? "Set the nickels for today's air, not for the last launch." : "Spend your worrying on the wind.";
        g.doubt = "The density is solid. The wind up high comes from a forecast model, and those miss gusts.";
        return g;
    }
}
