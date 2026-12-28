package com.arc.sim;

import com.arc.sim.AskParser.Slots;
import com.arc.sim.AskParser.Task;
import com.arc.sim.fin.WindTunnel;
import com.arc.sim.lib.Designs;
import com.arc.sim.lib.Library;
import com.arc.sim.lib.MotorLibrary;
import com.arc.sim.lib.PrintProfile;
import com.arc.sim.lib.RocketOptions;
import info.openrocket.core.file.GeneralRocketSaver;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Runs the tasks {@link AskParser} read out of a prompt, one after another, with the same code the tabs use. */
final class AskRunner {

    /** Gusts for a wind given as one number: the usual late-March share of it. */
    private static final double TURBULENCE = 0.21, MPH = 0.44704;
    private static final int FLIGHTS = 12;

    /** What a task found: all of it to read, and the short version to hear. */
    /** @param mood what the remark after it is about; null = the kind of job, empty = no remark, because something is wrong */
    private record Answer(String text, String spoken, String mood) {
    }

    interface Say {
        /** @param mood how a flight went (great, okay, high, low, windy) or what kind of job it was, for a remark; null = nothing to remark on */
        void say(String text, String spoken, String mood);
    }

    /** One flight's result, to pick the best of several. */
    private record Flown(String what, double ft, double timeS, double score) {
    }

    /** Where a result leaves what it means, for "what does that tell us". */
    Findings findings = Findings.loose();
    private final File picked;
    private final boolean longRuns;
    private final Say say;
    /** The last rocket a task saved, for the tasks after it. */
    private File saved;
    /**
     * How the last flights went, for talking about them: feet over the target, seconds outside the window (negative =
     * short), the score, whether taking every nickel out still leaves it low, what stops it from
     * flying at all, the share of flights inside the time window (0 to 1) and the seconds away from its middle.
     */
    record Outcome(double missFt, double offS, double score, double ft, double timeS, boolean tooWeak, String nogo, String motor, double inWindow, double midS) {
    }

    private Outcome outcome;

    /** The last flight or set of flights; null = none this time. */
    Outcome outcome() {
        return outcome;
    }

    private static double outside(ArcScore.Targets t, double s) {
        return s < t.timeMinS() ? s - t.timeMinS() : Math.max(0, s - t.timeMaxS());
    }

    private final List<Flown> flown = new ArrayList<>();
    /** More than one task: each spoken answer gets shorter. */
    private boolean several;

    /**
     * @param picked   the rocket in the tab's box
     * @param longRuns allow the Full Factorial Sweep (the app only)
     * @param saved    the rocket an earlier prompt's search saved, or null
     * @param say      gets each task's answer as it comes
     */
    AskRunner(File picked, boolean longRuns, File saved, Say say) {
        this.saved = saved;
        this.picked = picked;
        this.longRuns = longRuns;
        this.say = say;
    }

    /** The rocket the last search saved. */
    File saved() {
        return saved;
    }

    void run(List<Task> tasks, ProgressListener progress) {
        int n = tasks.size();
        several = n > 1;
        for (int i = 0; i < n; i++) {
            if (Thread.currentThread().isInterrupted()) return;
            Task t = tasks.get(i);
            int k = i;
            progress.onProgress(1000L * i, 1000L * n, Double.NaN);
            String head = n == 1 ? "" : (i + 1) + " of " + n + ": " + t.text() + "\n";
            try {
                Answer answer = one(t, (done, total, eta) -> progress.onProgress(1000L * k + (total <= 0 ? 0 : Math.min(999, 1000 * done / total)), 1000L * n, Double.NaN));
                if (answer == null || Thread.currentThread().isInterrupted()) {
                    say.say(head + "Stopped.", "Okay, I stopped it there.", null);
                    return;
                }
                say.say(head + answer.text.strip(), answer.spoken, answer.mood == null ? t.kind : answer.mood.isEmpty() ? null : answer.mood);
            } catch (Exception | LinkageError e) {
                if (Thread.currentThread().isInterrupted()) return;
                String why = e.getMessage() == null ? e.toString() : e.getMessage();
                say.say(head + "That didn't work: " + why, "That didn't work. " + why, null);
                if (t.savesRocket() && i + 1 < n && tasks.get(i + 1).fromEarlier) {
                    say.say("The rest needed the rocket from that step, so I stopped here.", "The rest needed that rocket, so I stopped there.", null);
                    return;
                }
            }
        }
        if (flown.size() > 1) {
            Flown best = flown.stream().min(java.util.Comparator.comparingDouble(Flown::score)).orElseThrow();
            String line = String.format(Locale.ROOT, "Closest to the target: %s, %.0f ft and %.1f s, score %.0f.", best.what, best.ft, best.timeS, best.score);
            say.say(line, line, null);
        }
        progress.onProgress(1000L * n, 1000L * n, 0);
    }

    private static Answer answer(String text, String spoken) {
        return text == null ? null : new Answer(text, spoken, null);
    }

    private Answer one(Task t, ProgressListener p) throws Exception {
        Slots s = t.s;
        switch (t.kind) {
            case "tunnel", "speeds", "fins" -> {
                return tunnel(t, p);
            }
            default -> {
            }
        }
        File base = rocket(t);
        ArcScore.Targets goal = s.targets();
        int hour = LateMarch.hour(s.hour == null ? LateMarch.HOUR : s.hour);
        switch (t.kind) {
            case "setup" -> {
                SetupSearch.Options o = new SetupSearch.Options();
                o.motors.addAll(s.motors.isEmpty() ? SetupSearch.motorsIn(new SimRunner(base).getDocument().getRocket()) : s.motors);
                if (!s.chutesIn.isEmpty()) o.chutesIn = s.chutesIn.stream().mapToDouble(Double::doubleValue).toArray();
                if (s.eggG != null) o.eggG = egg(s);
                o.targets = goal;
                o.hour = hour;
                SetupSearch.Result r = SetupSearch.run(base, o, folder(base, OutputNaming.OPENROCKET_SOLVES_FOLDER), p);
                if (r == null) return null;
                if (r.saved == null) throw new IllegalStateException("No setup worked. " + String.join(" ", r.notes));
                saved = r.saved;
                findings.add(() -> Interpret.setup(base, r));
                SetupSearch.Setup b = r.best.get(0);
                return answer(r.text(), String.format(Locale.ROOT, "The best one is the %s. It has a median of %.0f feet and %.0f seconds, it's inside the window on %.0f percent of days, and the average score is %.0f.",
                        b.label(), b.check.apogeeP50M / ArcScore.FT, b.check.timeP50S, 100 * b.check.inWindow, b.check.scoreMean));
            }
            case "hours" -> {
                SimRunner r = changed(base, s);
                List<SetupSearch.Hour> h = SetupSearch.hours(r, goal, 60, p);
                if (h == null) return null;
                findings.add(() -> Interpret.hours(base.getName(), h));
                SetupSearch.Hour best = h.stream().min(java.util.Comparator.comparingDouble(x -> x.bestScore)).orElseThrow();
                return answer(String.format(Locale.ROOT, "Best at %s: score %.0f with %.0f g in the nose.%n", LateMarch.clock(best.hour), best.bestScore, best.bestNoseG)
                                + SetupSearch.text(h, base.getName() + " on the " + r.motorLabel(), 1000 * RocketComponents.noseBallast(r.getDocument().getRocket()).getComponentMass()),
                        String.format(Locale.ROOT, "Fly at %s. The average score there is %.0f, with %d nickels in the nose.", LateMarch.clock(best.hour), best.bestScore, Math.round(best.bestNoseG / 5)));
            }
            case "days" -> {
                int total = LateMarch.flyable(hour).size();
                int[] n = {0};
                SimRunner r0 = changed(base, s);
                LateMarch.Check c = LateMarch.check(r0, goal, hour, () -> p.onProgress(++n[0], total, Double.NaN));
                if (c != null) outcome = new Outcome(c.apogeeP50M / ArcScore.FT - goal.targetFt(), outside(goal, c.timeP50S), c.scoreP50, c.apogeeP50M / ArcScore.FT, c.timeP50S, false, null, r0.motorLabel(), c.inWindow, c.timeP50S - 0.5 * (goal.timeMinS() + goal.timeMaxS()));
                return c == null ? null : answer(c.text(), String.format(Locale.ROOT, "Over %d real March days it has a median of %.0f feet and %.0f seconds. It's inside the time window on %.0f percent of them, and the median score is %.0f.",
                        c.flights, c.apogeeP50M / ArcScore.FT, c.timeP50S, 100 * c.inWindow, c.scoreP50));
            }
            case "fly" -> {
                return fly(t, changed(base, s), goal, hour, p);
            }
            case "standing" -> {
                return standing(t, changed(base, s), goal, hour, p);
            }
            case "wx" -> {
                Air a = air(s, hour, null);
                return answer(a.said + verdict(a), a.spoken + verdict(a));
            }
            case "air" -> {
                SimRunner r = changed(base, s);
                Air a = air(s, hour, r);
                double[] f = {35, 55, 75}, ft = new double[3];
                StringBuilder b = new StringBuilder(a.said);
                for (int i = 0; i < 3; i++) {
                    EnvironmentPoint e = a.env;
                    double c = (f[i] - 32) / 1.8;
                    int k = i;
                    LaunchDay.Result d = LaunchDay.run(r, new EnvironmentPoint(e.windSpeedAvgMs, e.windSpeedStdDevMs, e.turbulenceIntensity, e.windDirectionDeg, c, e.pressureMbar, e.site), goal, Double.NaN, false, FLIGHTS,
                            (n, m, eta) -> p.onProgress(100L * k + (m <= 0 ? 0 : 100 * n / m), 300, 0));
                    ft[i] = d.asWeighed.spread.apogeeMeanM / ArcScore.FT;
                    b.append(String.format(Locale.ROOT, "%.0f F: %.0f ft, %.1f s, score %.0f%n", f[i], ft[i], d.asWeighed.spread.timeMeanS, d.asWeighed.spread.scoreMean));
                }
                String line = String.format(Locale.ROOT, "It goes %.0f ft %s at 75 F than at 35 F. That's only the air: a cold motor can burn a little weaker too.", Math.abs(ft[2] - ft[0]), ft[2] >= ft[0] ? "higher" : "lower");
                return answer(b + line, line);
            }
            case "info" -> {
                return info(base, changed(base, s));
            }
            case "drag" -> {
                SimRunner r = changed(base, s);
                double v = r.runDetailed(LateMarch.typical(hour).env(), 1).maxSpeed;
                var x = new com.arc.sim.cfd.CfdStudy(altered(base, s)).fast(150e-6, false, null).analyse(v, com.arc.sim.cfd.Atmosphere.at(120));
                double fins = x.cdFinFriction + x.cdFinPressure;
                findings.add(() -> Interpret.cfd(base, x, Double.NaN, Double.NaN));
                return answer(String.format(Locale.ROOT, "Cd %.3f at %.0f m/s, its top speed (Mach %.2f, 150 um surface). Body friction %.3f, base %.3f, fins %.3f, lugs and buttons %.3f.%nCentre of pressure %.0f mm from the tip. The CFD tab has the rest.",
                        x.cd, v, x.mach, x.cdBodyFriction, x.cdBase, fins, x.cdAppendages, x.xcp * 1000),
                        String.format(Locale.ROOT, "The drag coefficient is %.2f at top speed. The biggest piece is %s.", x.cd,
                                x.cdBodyFriction >= fins && x.cdBodyFriction >= x.cdBase ? "friction on the body" : fins >= x.cdBase ? "the fins" : "the base"));
            }
            case "loads", "wobble" -> {
                SimRunner r = changed(base, s);
                Air a = air(s, hour, r);
                var x = com.arc.sim.loads.AirframeAnalysis.run(r, a.env, new com.arc.sim.loads.AirframeAnalysis.Options());
                findings.add(() -> t.kind.equals("wobble") ? Interpret.stability(base, x) : Interpret.loads(base, x));
                if (t.kind.equals("wobble")) {
                    return answer(a.said + com.arc.sim.loads.AirframePanel.stabilityText(x, base.getName()), String.format(Locale.ROOT,
                            "The damping ratio is %.2f off the rail, so a wobble %s. It swings about %.1f times a second.", x.zetaRail,
                            x.zetaRail < 0.05 ? "takes a while to die out" : x.zetaRail < 0.15 ? "dies out in a few swings" : "settles quickly", x.fnRail));
                }
                double m = x.weakest == null ? Double.NaN : Math.min(Double.isNaN(x.weakest.tensionMargin) ? 1e9 : x.weakest.tensionMargin, Double.isNaN(x.weakest.bucklingMargin) ? 1e9 : x.weakest.bucklingMargin);
                for (var f : x.fins) m = Math.min(m, f.margin);
                return new Answer(a.said + com.arc.sim.loads.AirframePanel.loadsText(x, base.getName()),
                        Double.isNaN(m) ? "The numbers are on the screen." : m < 0 ? "It isn't strong enough: the weakest spot is over its limit. The numbers are on the screen."
                                : String.format(Locale.ROOT, "It's strong enough in flight: the weakest spot takes about %.0f times the load, with a safety factor in there already. Joints and threads aren't in that number.", m + 1),
                        m >= 0 ? null : "");
            }
            case "ballast" -> {
                SimRunner r = changed(base, s);
                Air a = air(s, hour, r);
                LaunchDay.Result d = LaunchDay.run(r, a.env, goal, Double.NaN, true, FLIGHTS, p);
                if (Thread.currentThread().isInterrupted()) return null;
                if (!d.hasBallast) throw new IllegalStateException("The rocket has no ballast component to change.");
                double now = d.ballastFileKg * 1000, want = d.ballastSolvedKg * 1000, lift = d.modelMassKg * 1000 + want - now;
                if (d.cannotReach) return new Answer(a.said + (want <= 0 ? String.format(Locale.ROOT, "It can't reach %.0f ft even with no ballast: ", goal.targetFt()) : "Even a lot more ballast leaves it too high: ") + flight(d.withBallast),
                        a.spoken + nickels(d, goal), "");
                long coins = Math.round(want / 5) - Math.round(now / 5);
                return answer(a.said + String.format(Locale.ROOT, "%.0f g of ballast (%.0f in the file), about %d nickels: %s. %.0f g at liftoff%s.%n", want, now, Math.round(want / 5),
                        coins == 0 ? "leave it as it is" : coins > 0 ? "add " + coins : "take out " + -coins, lift, lift > 650 ? ", over the 650 g limit" : "") + "Then: " + flight(d.withBallast),
                        a.spoken + nickels(d, goal));
            }
            case "card" -> {
                SimRunner r = changed(base, s);
                Air a = air(s, hour, r);
                EnvironmentPoint e = a.env;
                WindCard.Result c = WindCard.run(r, new EnvironmentPoint(0, 0, TURBULENCE, e.windDirectionDeg, e.temperatureC, e.pressureMbar, e.site), goal, Double.NaN, FLIGHTS, p);
                if (c == null) return null;
                WindCard.Row ten = c.rows.stream().filter(x -> x.mph == 10).findFirst().orElse(c.rows.get(0));
                long go = c.rows.stream().filter(x -> x.level.equals("go")).count();
                return answer(card(c), String.format(Locale.ROOT, "The card is on the screen. At %d miles an hour, %s. %d of the %d winds are a go.", ten.mph, coins(ten.changeG), go, c.rows.size()));
            }
            case "motors" -> {
                SimRunner r = changed(base, s);
                Air a = air(s, hour, r);
                List<MotorCompare.Row> rows = MotorCompare.run(r.getDocument(), r.calibration(), a.env, goal, 40, p);
                StringBuilder b = new StringBuilder(a.said).append(String.format(Locale.ROOT, "%-32s %6s %8s %7s %7s %7s%n", "Motor", "Delay", "Height", "Time", "Score", "Rail"));
                java.util.Set<String> shown = new java.util.HashSet<>();
                for (MotorCompare.Row m : rows) {
                    if (m.ok && shown.size() < 12 && shown.add(m.label)) b.append(String.format(Locale.ROOT, "%-32s %4.0f s %5.0f ft %5.1f s %7.0f %4.0f m/s%n", m.label, m.delayUsed, m.apogeeM / ArcScore.FT, m.timeS, m.score, m.railSpeed));
                }
                findings.add(() -> Interpret.motors(base, rows, goal));
                MotorCompare.Row top = rows.stream().filter(x -> x.ok).min(java.util.Comparator.comparingDouble(x -> x.score)).orElse(null);
                return answer(b.append(String.format(Locale.ROOT, "The best %d of %d, one flight each with the ballast as it is. \"Find the best setup\" with motors named tunes the weight too.", shown.size(), rows.size())).toString(),
                        top == null ? "None of the motors that fit gave a good flight." : String.format(Locale.ROOT, "As it's weighted now, the closest is the %s: %.0f feet and %.0f seconds.", top.label, top.apogeeM / ArcScore.FT, top.timeS));
            }
            case "safety" -> {
                SimRunner r = changed(base, s);
                Air a = air(s, hour, r);
                SafetyCheck.Result c = SafetyCheck.run(r, a.env, Double.NaN);
                StringBuilder b = new StringBuilder(a.said);
                int good = 0;
                for (SafetyCheck.Item i : c.items) {
                    if (i.level().equals("nogo") || i.level().equals("caution")) b.append(i.level().equals("nogo") ? "NO-GO: " : "Caution: ").append(i.title()).append(". ").append(i.text()).append('\n');
                    else if (i.level().equals("go")) good++;
                }
                List<SafetyCheck.Item> bad = c.items.stream().filter(i -> i.level().equals("nogo")).toList(), care = c.items.stream().filter(i -> i.level().equals("caution")).toList();
                String spoken = !bad.isEmpty() ? "No go. The problem is " + titles(bad) + (care.isEmpty() ? "." : ", and watch " + titles(care) + ".") : !care.isEmpty() ? "It passes, with a caution on " + titles(care) + "." : "It passes every check.";
                return new Answer(b.append(good).append(" other checks passed.").toString(), a.spoken + spoken, !bad.isEmpty() ? "" : care.isEmpty() ? "safety pass" : "safety caution");
            }
            case "parts" -> {
                File dir = OutputNaming.uniqueDir(base, folder(base, OutputNaming.CAD_FILES_FOLDER), "parts");
                CadParts.export(RocketGeometryExtractor.extract(changed(base, s).getDocument().getRocket()), MeshSource.useCad(), dir, OutputNaming.baseName(base));
                File[] stl = dir.listFiles((d, f) -> f.endsWith(".stl"));
                int n = stl == null ? 0 : stl.length;
                return answer(n + " parts as STL and OBJ, in " + where(dir) + ".", "Done. " + n + " parts, ready to slice. The folder is on the screen.");
            }
            case "design" -> {
                File ork = altered(base, s);
                SimRunner r = new SimRunner(ork);
                DesignSolver.Bounds bd = bounds(s, hour);
                Air a = air(s, hour, null);
                DesignSolver.Result d = DesignSolver.run(r, ork, goal.targetFt() * ArcScore.FT, goal.timeMinS(), goal.timeMaxS(), a.env.site, a.env.windSpeedAvgMs, a.env.windSpeedStdDevMs,
                        100 * a.env.turbulenceIntensity, a.env.windDirectionDeg, a.env.temperatureC, a.env.pressureMbar, selection(r), bd, folder(base, OutputNaming.OPENROCKET_SOLVES_FOLDER), p);
                if (d == null) return null;
                saved = d.savedOrkFile;
                findings.add(() -> Interpret.solver(base, d, goal));
                return answer(a.said + solved(d), a.spoken + solvedSpoken(d));
            }
            case "weather" -> {
                File ork = altered(base, s);
                SimRunner r = new SimRunner(ork);
                Air a = air(s, hour, null);
                EnvironmentPoint e = a.env;
                WeatherClient.Reading w = new WeatherClient.Reading(e.site.label, e.windSpeedAvgMs, e.windSpeedAvgMs + 2.5 * e.windSpeedStdDevMs, e.windDirectionDeg, e.temperatureC, e.pressureMbar, "from Ask", java.time.Instant.now());
                WeatherDrivenDesign.Result d = WeatherDrivenDesign.run(r, ork, w, e.windSpeedStdDevMs, 100 * e.turbulenceIntensity, goal.targetFt() * ArcScore.FT, goal.timeMinS(), goal.timeMaxS(), e.site,
                        selection(r), bounds(s, hour), 300, folder(base, OutputNaming.WEATHER_DESIGN_FOLDER), p, LeaderboardListener.NONE, LeaderboardListener.NONE);
                if (d == null || d.mainSolve == null) return null;
                saved = d.mainSolve.savedOrkFile;
                findings.add(() -> Interpret.weather(base, d, goal));
                StringBuilder b = new StringBuilder(a.said).append(solved(d.mainSolve)).append('\n');
                for (WeatherDrivenDesign.MarginFin f : d.marginFins) b.append(String.format(Locale.ROOT, "Spare fins for %.0f mph: %.1f mm high.%n", f.windSpeedMs / MPH, f.finHeightM * 1000));
                return answer(b.append("Everything is in ").append(where(d.runDir)).append('.').toString(), a.spoken + solvedSpoken(d.mainSolve) + " There are " + d.marginFins.size() + " spare fin sets too.");
            }
            case "sweep" -> {
                if (!longRuns) throw new IllegalStateException("The Full Factorial Sweep runs in the Arc-Sim app, not in the browser.");
                File ork = altered(base, s);
                File out = FullFactorialSweep.run(ork, quickGrid(goal), folder(base, OutputNaming.FULL_FACTORIAL_FOLDER), false, p, LeaderboardListener.NONE);
                if (out == null) return null;
                Finding f = Interpret.sweep(base, FullFactorialSweep.summaryOf(out));
                findings.put(f);
                return new Answer("Wrote " + where(out) + ". Open it in the Data Viewer.\n" + f.text(), "The sweep is done. " + f.spoken(), "");
            }
            default -> throw new IllegalStateException("I don't know how to run \"" + t.kind + "\".");
        }
    }

    // ------------------------------------------------------------------ the tunnel

    private Answer tunnel(Task t, ProgressListener p) throws Exception {
        if (t.kind.equals("fins")) {
            WindTunnel.Campaign c = WindTunnel.campaign(1, p);
            if (c == null) return null;
            WindTunnel.Row top = c.rows.get(0);
            findings.add(() -> Interpret.campaign(c));
            return answer(c.text() + "\n" + write("SIM_all_fins.csv", WindTunnel.csv(c)), String.format(Locale.ROOT, "Out of %d simulated fins, the strongest is the %s at %.0f millimeters, with a control authority of %.1f per radian.",
                    c.rows.size(), top.section.label, top.heightMm, top.cnd));
        }
        WindTunnel.Section sec = t.s.sections.isEmpty() ? WindTunnel.Section.DOUBLE_WEDGE : t.s.sections.get(0);
        double h = t.s.finMm.isEmpty() ? 30 : t.s.finMm.get(0);
        WindTunnel.Rig rig = new WindTunnel.Rig(1, t.s.perfect);
        List<WindTunnel.Sweep> sweeps = new ArrayList<>();
        boolean speeds = t.kind.equals("speeds");
        int n = speeds ? WindTunnel.FANS.length : 2;
        for (int i = 0; i < n; i++) {
            WindTunnel.Sweep x = WindTunnel.sweep(rig, sec, h, 1, speeds ? WindTunnel.FANS[i] : t.fan(), speeds || i == 0, null);
            if (x == null) return null;
            sweeps.add(x);
            p.onProgress(i + 1, n, 0);
        }
        findings.add(() -> Interpret.tunnel(sweeps));
        StringBuilder b = new StringBuilder();
        for (WindTunnel.Sweep x : sweeps) b.append(x.text()).append('\n');
        if (!speeds) b.append(write("SIM_" + sweeps.get(0).id() + "-P1_s.csv", WindTunnel.csv(sweeps.get(0))));
        double mean = sweeps.stream().mapToDouble(x -> x.cnd).average().orElse(Double.NaN);
        return answer(b.toString(), speeds ? String.format(Locale.ROOT, "From %.0f to %.0f percent fan, the control authority goes from %.2f to %.2f per radian.", sweeps.get(0).fanPct, sweeps.get(n - 1).fanPct, sweeps.get(0).cnd, sweeps.get(n - 1).cnd)
                : String.format(Locale.ROOT, "The %s at %.0f millimeters makes %.2f per radian in the simulated tunnel.%s", sec.label, h, mean,
                Double.isNaN(sweeps.get(0).cndModel) ? "" : String.format(Locale.ROOT, " The prediction was %.2f.", sweeps.get(0).cndModel)));
    }

    private static String write(String name, String text) throws Exception {
        File dir = new File(new File(AppConfig.appDir(), OutputNaming.OPENROCKET_ROOT_FOLDER), "Wind Tunnel");
        dir.mkdirs();
        File f = new File(dir, name);
        Files.writeString(f.toPath(), text, StandardCharsets.UTF_8);
        return "Saved " + where(f) + ".";
    }

    // ------------------------------------------------------------------ rocket and weather

    private File rocket(Task t) throws Exception {
        if (t.fromEarlier && saved != null) return saved;
        if (t.s.rocket != null) {
            Designs.Design d = Designs.byId(t.s.rocket);
            if (d != null) return Designs.extract(d);
        }
        if (picked == null || !picked.isFile()) throw new IllegalStateException("Pick a rocket file first.");
        return picked;
    }

    private static double egg(Slots s) {
        if (s.eggG < 30 || s.eggG > 150) throw new IllegalArgumentException("An egg with its padding is somewhere between 30 and 150 g.");
        return s.eggG;
    }

    /** The rocket with the prompt's motor, delay, chute, eggs and ballast, in memory. */
    private static SimRunner changed(File ork, Slots s) throws Exception {
        SimRunner r = new SimRunner(ork);
        if (!s.motors.isEmpty()) {
            ThrustCurveMotor m = MotorLibrary.find(s.motors.get(0));
            if (m == null) throw new IllegalArgumentException("There is no motor called \"" + s.motors.get(0) + "\" in the library.");
            double mount = MotorCompare.mountDiameterMm(r.getDocument().getRocket(), r.getDocument().getSimulation(0).getFlightConfigurationId());
            if (m.getDiameter() * 1000 > mount + 1) throw new IllegalArgumentException(String.format(Locale.ROOT, "The %s is %.0f mm and the mount is %.0f mm.", s.motors.get(0), m.getDiameter() * 1000, mount));
            String spec = m.getManufacturer().getSimpleName() + "|" + m.getDesignation();
            SimRunner x = SetupSearch.with(r, spec, s.delayS == null ? Double.NaN : s.delayS);
            r = s.delayS == null ? SetupSearch.with(r, spec, SetupSearch.delays(x, m).get(0)) : x;
        } else if (s.delayS != null) {
            r = delay(r, s.delayS);
        }
        Rocket rocket = r.getDocument().getRocket();
        if (s.print != null) print(rocket, s.print);
        if (!s.chutesIn.isEmpty()) SetupSearch.setChute(rocket, s.chutesIn.get(0));
        if (s.eggG != null) LaunchDay.setEggMass(rocket, egg(s) / 1000);
        if (s.noseG != null || s.moreG != null) {
            if (s.noseG != null && s.noseG > 400) throw new IllegalArgumentException("That is more ballast than the rocket can carry.");
            List<MassComponent> parts;
            try {
                parts = RocketComponents.findBallastComponents(rocket);
            } catch (IllegalStateException e) {
                parts = List.of(RocketComponents.noseBallast(rocket));
            }
            double kg = s.noseG != null ? s.noseG / 1000 : Math.max(0, parts.stream().mapToDouble(MassComponent::getComponentMass).sum() + s.moreG / 1000);
            if (parts.size() == 1) RocketComponents.setMassExactly(parts.get(0), kg);
            else new RocketComponents.BallastControl(parts).setTotalKg(kg);
        }
        return r;
    }

    private static SimRunner delay(SimRunner r, double seconds) {
        var doc = r.getDocument().copy();
        RocketOptions o = new RocketOptions();
        o.delayS = seconds;
        o.applyTo(doc);
        SimRunner x = new SimRunner(doc);
        x.setCalibration(r.calibration());
        return x;
    }

    /** The file itself, or a copy with the prompt's changes for the engines that read a file. */
    private static File altered(File ork, Slots s) throws Exception {
        if (s.motors.isEmpty() && s.delayS == null && s.chutesIn.isEmpty() && s.eggG == null && s.noseG == null && s.moreG == null && s.print == null) return ork;
        SimRunner r = changed(ork, s);
        File f = new File(Files.createTempDirectory("arcsim-ask").toFile(), ork.getName());
        new GeneralRocketSaver().save(f, r.getDocument());
        if (r.calibration() != null) r.calibration().save(f);
        f.deleteOnExit();
        return f;
    }

    /**
     * Prints the rocket another way. Weighed or CAD masses in the file are for PLA Basic with two walls and 15% infill,
     * so those are scaled by how much heavier or lighter the same wall comes out; parts in another plastic keep theirs.
     */
    static void print(Rocket rocket, PrintProfile p) {
        PrintProfile std = PrintProfile.of(Library.get().filament("pla-basic"), 2, 0.42, 0.15);
        for (RocketComponent c : rocket) {
            double t = RocketOptions.printedThicknessM(c);
            if (!(t > 0)) continue;
            String made = RocketOptions.material(c).getName().toUpperCase(Locale.ROOT);
            if (made.contains("PETG") || made.contains("CARDBOARD") || made.contains("BALSA") || made.contains("PLYWOOD") || made.contains("FIBERGLASS")) continue;
            if (c.isMassOverridden()) c.setOverrideMass(c.getOverrideMass() * p.effectiveDensityKgM3(t) / std.effectiveDensityKgM3(t));
            else RocketOptions.setMaterial(c, p.materialFor(t));
        }
    }

    /** Conditions to fly in, with a line about them to read and one to hear (both empty for the usual March day). */
    private record Air(EnvironmentPoint env, String said, String spoken, Forecast.Hour hour) {
    }

    /** The wind given, the weather of the day asked about, or the typical late-March day. {@code r} (may be null) gets the wind aloft. */
    private static Air air(Slots s, int hour, SimRunner r) {
        LaunchSite site = s.site == null ? LaunchSite.DEFAULT : s.site;
        double wind = s.windsMs.isEmpty() ? Double.NaN : s.windsMs.get(0), temp = s.tempC == null ? Double.NaN : s.tempC;
        if (s.live || s.date != null || site != LaunchSite.SPAAR_LANCASTER) {
            java.time.LocalDateTime when = s.live ? java.time.LocalDateTime.now(AskParser.clock) : (s.date == null ? java.time.LocalDate.of(java.time.LocalDate.now(AskParser.clock).getYear(), 3, 25) : s.date)
                    .atTime(s.hour == null ? LateMarch.HOUR : s.hour, 0);
            Forecast.Hour h = s.live || s.date != null ? Forecast.at(site, when) : Forecast.usual(site, when, null);
            WindsAloft.Profile aloft = h.forecast() ? WindsAloft.ensure(site, when) : null;
            if (r != null) r.setWindsAloft(aloft != null ? aloft : LateMarch.profile(hour));
            EnvironmentPoint e = h.env(wind, temp);
            String day = s.live ? "right now" : s.date == null ? "on a usual late-March day" : AskParser.day(s.date) + " at " + LateMarch.clock(when.getHour());
            String rain = Double.isNaN(h.rainPct()) ? "" : String.format(Locale.ROOT, ", %.0f%% chance of rain", h.rainPct());
            String gust = Double.isNaN(wind) ? String.format(Locale.ROOT, "wind %.0f mph gusting %.0f from %s", h.windMs() / MPH, h.gustMs() / MPH, compass(h.fromDeg())) : String.format(Locale.ROOT, "wind %.0f mph as you asked", wind / MPH);
            String text = String.format(Locale.ROOT, "%s, %s: %s, %.0f F%s (%s).%n", site.label, day, gust, e.temperatureC * 1.8 + 32, rain, h.forecast() ? "Open-Meteo forecast" : "usual weather, not a forecast") + (h.note() == null ? "" : h.note() + "\n");
            String spoken = String.format(Locale.ROOT, "%s%s, it's %.0f degrees with %s.%s ", h.note() == null || s.date == null ? "" : "This isn't a forecast, it's the usual weather. ", place(site) + (s.live || s.date == null ? " " + day : " on " + s.date.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.ENGLISH)) + ", " + LateMarch.clock(when.getHour())), e.temperatureC * 1.8 + 32,
                    Double.isNaN(wind) ? h.windMs() / MPH < 2 ? "almost no wind" : String.format(Locale.ROOT, "%.0f mph of wind, gusting to %.0f", h.windMs() / MPH, h.gustMs() / MPH) : String.format(Locale.ROOT, "the %.0f mph of wind you gave", wind / MPH),
                    h.rainPct() >= 30 ? String.format(Locale.ROOT, " There's a %.0f percent chance of rain.", h.rainPct()) : "");
            return new Air(e, text, spoken, h);
        }
        LateMarch.Afternoon day = LateMarch.typical(hour);
        if (r != null) r.setWindsAloft(LateMarch.profile(hour));
        double c = Double.isNaN(temp) ? day.tempC() : temp;
        if (Double.isNaN(wind)) {
            EnvironmentPoint e = day.env();
            return new Air(new EnvironmentPoint(e.windSpeedAvgMs, e.windSpeedStdDevMs, e.turbulenceIntensity, e.windDirectionDeg, c, e.pressureMbar, e.site), "", "", null);
        }
        return new Air(new EnvironmentPoint(wind, wind * TURBULENCE, TURBULENCE, day.fromDeg(), c, day.pressureMbar(), LaunchSite.SPAAR_LANCASTER), "", "", null);
    }

    private static String place(LaunchSite s) {
        return s == LaunchSite.SPAAR_LANCASTER ? "At SPAAR" : s == LaunchSite.MDRA_HIGGS_FARM ? "At Higgs Farm" : s == LaunchSite.MDRA_SOD_FARM ? "At the MDRA sod farm" : "At " + s.label.replaceAll("^[A-Z]{2} - | \\(NAR.*$", "");
    }

    private static String compass(double deg) {
        return new String[]{"the north", "the northeast", "the east", "the southeast", "the south", "the southwest", "the west", "the northwest"}[(int) Math.round(deg / 45) % 8];
    }

    /** Whether that weather is one to fly in. */
    private static String verdict(Air a) {
        double mph = a.env.windSpeedAvgMs / MPH, gust = a.hour == null ? mph : a.hour.gustMs() / MPH;
        String s = mph > 20 ? "Too windy to launch: the NAR limit is 20 mph." : gust > 20 ? "Flyable in the lulls: the gusts go over the 20 mph limit." : mph > 13 ? "Flyable, but windy. Take nickels out." : "Good for flying.";
        return a.hour != null && a.hour.rainPct() >= 50 && mph <= 20 ? s + " Rain looks likely, though." : s;
    }

    private static DesignSolver.Bounds bounds(Slots s, int hour) {
        DesignSolver.Bounds b = new DesignSolver.Bounds();
        b.lateMarch = s.windsMs.isEmpty() && !s.live && s.date == null && (s.site == null || s.site == LaunchSite.SPAAR_LANCASTER);
        b.hour = hour;
        return b;
    }

    private static DesignSolver.ComponentSelection selection(SimRunner r) {
        Rocket rocket = r.getDocument().getRocket();
        DesignSolver.ComponentSelection c = new DesignSolver.ComponentSelection();
        MassComponent m = RocketInspector.suggestBallastDefault(rocket);
        if (m != null) c.ballastComponents = List.of(m);
        c.parachute = RocketInspector.suggestMainParachuteDefault(RocketInspector.listParachutes(rocket));
        c.finSet = RocketInspector.suggestFinSetDefault(RocketInspector.listTrapezoidFinSets(rocket));
        return c;
    }

    /** The Quick preset of the Full Factorial Sweep tab at SPAAR. */
    static GridAxis.SweepConfig quickGrid(ArcScore.Targets goal) {
        GridAxis.SweepConfig c = new GridAxis.SweepConfig();
        c.windAvg = GridAxis.fromRangeAndCount(0, 22, 5);
        c.windStdDev = GridAxis.fromRangeAndCount(0, 6, 1);
        c.turbulencePct = GridAxis.fromRangeAndCount(0, 60, 3);
        c.windDir = GridAxis.fromRangeAndCount(0, 350, 1);
        c.temp = GridAxis.fromRangeAndCount(-10, 40, 5);
        c.pressure = GridAxis.fromRangeAndCount(970, 1030, 3);
        c.rodAngle = GridAxis.fromRangeAndCount(0, 6, 3);
        c.sites = List.of(LaunchSite.DEFAULT);
        c.maxCombosSafety = 5000;
        c.threads = CpuLimit.TOTAL;
        c.targetApogeeM = goal.targetFt() * ArcScore.FT;
        c.targetTimeS = 0.5 * (goal.timeMinS() + goal.timeMaxS());
        c.timeToleranceS = 0.5 * (goal.timeMaxS() - goal.timeMinS());
        return c;
    }

    // ------------------------------------------------------------------ answers

    private Answer fly(Task t, SimRunner r, ArcScore.Targets goal, int hour, ProgressListener p) throws Exception {
        Slots s = t.s;
        Air a = air(s, hour, r);
        LaunchDay.Result d = LaunchDay.run(r, a.env, goal, Double.NaN, t.rundown(), FLIGHTS, p);
        ArcScore.Spread x = d.asWeighed == null ? null : d.asWeighed.spread;
        StringBuilder b = new StringBuilder(a.said).append(r.motorLabel()).append(String.format(Locale.ROOT, ", %.0f g at liftoff: ", d.modelMassKg * 1000)).append(flight(d.asWeighed)).append('\n');
        if (s.print != null) b.append("Printed in ").append(s.print.name).append(".\n");
        if (x == null || Double.isNaN(x.apogeeMeanM)) return answer(b.toString(), "None of the flights got through.");
        double ft = x.apogeeMeanM / ArcScore.FT, off = ft - goal.targetFt(), short_ = goal.timeMinS() - x.timeMeanS, over = x.timeMeanS - goal.timeMaxS();
        String what = (s.rocket != null && s.rockets.size() == 1 && several ? s.rocket + " on the " : "") + r.motorLabel() + (s.windsMs.isEmpty() ? "" : " at " + AskParser.numbers(List.of(s.windsMs.get(0)), MPH) + " mph")
                + (s.chutesIn.isEmpty() ? "" : " with the " + AskParser.numbers(List.of(s.chutesIn.get(0)), 1) + " in chute");
        String stop = d.checks.stream().filter(c -> c.level.equals("nogo")).map(c -> c.text).findFirst().orElse(null);
        outcome = new Outcome(off, outside(goal, x.timeMeanS), x.scoreMean, ft, x.timeMeanS, off < 0 && d.hasBallast && (t.rundown() ? d.cannotReach && d.ballastSolvedKg <= 0 : d.ballastFileKg < 0.005), stop, r.motorLabel(), x.inWindow, x.timeMeanS - 0.5 * (goal.timeMinS() + goal.timeMaxS()));
        flown.add(new Flown(what, ft, x.timeMeanS, x.scoreMean));
        String spoken;
        if (several) {
            spoken = String.format(Locale.ROOT, "%s: %.0f feet and %.0f seconds.", what, ft, x.timeMeanS);
        } else {
            String height = Math.abs(off) < 8 ? "right on target" : String.format(Locale.ROOT, "%.0f feet %s", Math.abs(off), off > 0 ? "high" : "low");
            String time = short_ > 0.5 ? String.format(Locale.ROOT, "%.0f seconds short", Math.max(1, short_)) : over > 0.5 ? String.format(Locale.ROOT, "%.0f seconds long", Math.max(1, over)) : "in the time window";
            String first = first(s.focus, d.asWeighed, ft, off, x, goal);
            String usual = switch (turn++ % 3) {
                case 0 -> String.format(Locale.ROOT, "It goes %.0f feet and stays up %.0f seconds. That's %s and %s, for a score around %.0f.", ft, x.timeMeanS, height, time, x.scoreMean);
                case 1 -> String.format(Locale.ROOT, "%.0f feet, %.0f seconds. So %s and %s, which scores about %.0f.", ft, x.timeMeanS, height, time, x.scoreMean);
                default -> String.format(Locale.ROOT, "You get %.0f feet and %.0f seconds. It's %s, and %s. Call it a score of %.0f.", ft, x.timeMeanS, height, time, x.scoreMean);
            };
            spoken = a.spoken + (first.isEmpty() ? usual : first + String.format(Locale.ROOT, " The whole flight is %.0f feet and %.0f seconds, a score around %.0f.", ft, x.timeMeanS, x.scoreMean));
        }
        if (t.rundown() && d.hasBallast && d.withBallast != null) {
            double want = d.ballastSolvedKg * 1000, now = d.ballastFileKg * 1000;
            b.append(d.cannotReach && want <= 0 ? String.format(Locale.ROOT, "It can't reach %.0f ft: with every nickel out it gets ", goal.targetFt()) : String.format(Locale.ROOT, "For %.0f ft, %s (%.0f g): ", goal.targetFt(), coins(want - now), want))
                    .append(flight(d.withBallast)).append('\n');
            if (!several) spoken += " " + nickels(d, goal);
        }
        b.append(impulse(s)).append(warnings(d.checks));
        long bad = d.checks.stream().filter(c -> c.level.equals("nogo")).count();
        if (bad > 0 && !several) spoken += " It's a no go: " + d.checks.stream().filter(c -> c.level.equals("nogo")).findFirst().orElseThrow().text;
        String mood = bad > 0 ? "" : a.env.windSpeedAvgMs / MPH > 13 ? "windy" : x.scoreMean < 20 ? "great" : off > 60 ? "high" : off < -60 ? "low" : x.scoreMean < 50 ? "okay" : "bad";
        return new Answer(b.toString(), spoken, mood);
    }

    private static int turn;

    /** The part of a flight that was asked about, said first; empty when it wasn't about one part. */
    private static String first(String focus, LaunchDay.Prediction p, double ft, double off, ArcScore.Spread x, ArcScore.Targets goal) {
        if (focus == null) return "";
        double sd = x.apogeeSdM / ArcScore.FT;
        return switch (focus) {
            case "reach" -> off > sd ? String.format(Locale.ROOT, "Yes, with %.0f feet to spare.", off) : off > -sd ? "Just about. It's a coin flip with the gusts." : String.format(Locale.ROOT, "No, it comes up %.0f feet short.", -off);
            case "window" -> x.inWindow > 0.75 ? String.format(Locale.ROOT, "Mostly, %.0f percent of the time.", 100 * x.inWindow) : x.inWindow > 0.4 ? String.format(Locale.ROOT, "Sometimes. %.0f percent of the flights make it.", 100 * x.inWindow) : String.format(Locale.ROOT, "Not really. Only %.0f percent of the flights do.", 100 * x.inWindow);
            case "drift" -> String.format(Locale.ROOT, "It drifts about %.0f meters.", p.driftMeanM);
            case "land" -> String.format(Locale.ROOT, "It lands at %.1f meters a second%s.", p.landingSpeedMean, p.landingSpeedMean > 7.5 ? ", which is rough" : p.landingSpeedMean > 6.1 ? ", a bit firm" : ", nice and soft");
            case "eggs" -> p.landingSpeedMean > 6.1 ? String.format(Locale.ROOT, "That's up to your padding. It lands at %.1f meters a second, and raw eggs like about 6 or less.", p.landingSpeedMean) : String.format(Locale.ROOT, "They should. It lands at %.1f meters a second, slow enough for most mounts.", p.landingSpeedMean);
            case "time" -> String.format(Locale.ROOT, "%.0f seconds, and the window is %.0f to %.0f.", x.timeMeanS, goal.timeMinS(), goal.timeMaxS());
            case "speed" -> String.format(Locale.ROOT, "It tops out at %.0f meters a second, about %.0f miles an hour.", p.maxSpeedMean, p.maxSpeedMean / MPH);
            case "rail" -> String.format(Locale.ROOT, "It leaves the rail at %.1f meters a second%s.", p.railSpeedMin, p.railSpeedMin < 15 ? ", and you want 15" : ", which is plenty");
            default -> "";
        };
    }

    /** "Are we cooked?": every March day on file and the safety check, with the verdict first. */
    private Answer standing(Task t, SimRunner r, ArcScore.Targets goal, int hour, ProgressListener p) throws Exception {
        int total = LateMarch.flyable(hour).size();
        int[] n = {0};
        LateMarch.Check c = LateMarch.check(r, goal, hour, () -> p.onProgress(++n[0], total + 5, Double.NaN));
        if (c == null) return null;
        SafetyCheck.Result safe = SafetyCheck.run(r, LateMarch.typical(hour).env(), Double.NaN);
        List<SafetyCheck.Item> bad = safe.items.stream().filter(i -> i.level().equals("nogo")).toList(), care = safe.items.stream().filter(i -> i.level().equals("caution")).toList();
        double ft = c.apogeeP50M / ArcScore.FT, off = ft - goal.targetFt(), lo = c.apogeeP10M / ArcScore.FT, hi = c.apogeeP90M / ArcScore.FT;
        outcome = new Outcome(off, outside(goal, c.timeP50S), c.scoreP50, ft, c.timeP50S, false, bad.isEmpty() ? null : bad.get(0).title(), r.motorLabel(), c.inWindow, c.timeP50S - 0.5 * (goal.timeMinS() + goal.timeMaxS()));
        boolean crash = c.failed > c.flights / 50 || c.railMarginCal < LateMarch.MIN_MARGIN_CAL - 0.02;
        String verdict = !bad.isEmpty() ? "As it sits, they won't let you fly it: " + titles(bad) + "."
                : crash ? AskText.reply("standing crash")
                : AskText.reply(c.scoreP50 < 25 ? "standing good" : c.scoreP50 < 50 ? "standing okay" : "standing bad");
        String numbers = String.format(Locale.ROOT, "On the %s, over %d real March days, the usual flight is %.0f feet and %.0f seconds, a score of %.0f.", r.motorLabel(), c.flights, ft, c.timeP50S, c.scoreP50);
        String weak = Math.abs(off) > 25 ? String.format(Locale.ROOT, "The big miss is height, %.0f feet %s.", Math.abs(off), off > 0 ? "high" : "low")
                : c.inWindow < 0.7 ? String.format(Locale.ROOT, "The weak spot is time: only %.0f percent of the days land inside the window.", 100 * c.inWindow)
                : String.format(Locale.ROOT, "Nothing's badly off. The wind still moves it from %.0f to %.0f feet, so set the nickels on the day.", lo, hi);
        StringBuilder b = new StringBuilder(verdict).append('\n').append(c.text()).append('\n').append(weak).append('\n');
        for (SafetyCheck.Item i : bad) b.append("NO-GO: ").append(i.title()).append(". ").append(i.text()).append('\n');
        for (SafetyCheck.Item i : care) b.append("Caution: ").append(i.title()).append(". ").append(i.text()).append('\n');
        b.append("I don't know this year's cutoff for finals, only that lower is better.");
        return answer(b.toString(), verdict + " " + numbers + " " + weak + (care.isEmpty() ? "" : " The safety check has a caution on " + titles(care.subList(0, Math.min(2, care.size()))) + "."));
    }

    private static String coins(double changeG) {
        long n = Math.round(changeG / 5);
        return n == 0 ? "leave the nickels as they are" : (n > 0 ? "add " : "take out ") + Math.abs(n) + (Math.abs(n) == 1 ? " nickel" : " nickels");
    }

    private static String nickels(LaunchDay.Result d, ArcScore.Targets goal) {
        double want = d.ballastSolvedKg * 1000, now = d.ballastFileKg * 1000;
        ArcScore.Spread x = d.withBallast.spread;
        if (d.cannotReach) return want <= 0 ? String.format(Locale.ROOT, "It can't make %.0f feet. With every nickel out it gets to %.0f.", goal.targetFt(), x.apogeeMeanM / ArcScore.FT)
                : "Even a lot more weight leaves it too high.";
        String c = coins(want - now);
        return String.format(Locale.ROOT, "For %.0f feet, %s, so there are %d in the nose. That scores about %.0f.", goal.targetFt(), c, Math.round(want / 5), x.scoreMean);
    }

    private static String titles(List<SafetyCheck.Item> l) {
        List<String> t = l.stream().map(i -> i.title().toLowerCase(Locale.ROOT)).toList();
        return t.size() == 1 ? t.get(0) : String.join(", ", t.subList(0, t.size() - 1)) + " and " + t.get(t.size() - 1);
    }

    private static Answer info(File ork, SimRunner r) throws Exception {
        Rocket rocket = r.getDocument().getRocket();
        var id = r.getDocument().getSimulation(0).getFlightConfigurationId();
        SimRunner.Details d = r.runDetailed(LateMarch.typical(LateMarch.HOUR).env(), 1);
        double mm = rocket.getFlightConfiguration(id).getLength() * 1000, wide = 0;
        for (RocketComponent c : rocket) if (c instanceof info.openrocket.core.rocketcomponent.BodyTube b) wide = Math.max(wide, 2000 * b.getOuterRadius());
        StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "%s: %.0f g at liftoff on the %s, %.0f mm long, %.1f mm at the widest tube.%n", ork.getName(), d.launchMassKg * 1000, r.motorLabel(), mm, wide));
        String chute = "";
        var main = RocketInspector.suggestMainParachuteDefault(RocketInspector.listParachutes(rocket));
        if (main != null) {
            chute = String.format(Locale.ROOT, "%.0f in chute", main.getDiameter() / 0.0254);
            b.append(RocketOptions.recoverySummary(rocket, main)).append('\n');
        }
        var fin = RocketInspector.suggestFinSetDefault(RocketInspector.listTrapezoidFinSets(rocket));
        if (fin != null) b.append(String.format(Locale.ROOT, "%d fins: %.0f mm high, root %.0f mm, tip %.0f mm, %.1f mm thick.%n", fin.getFinCount(), fin.getHeight() * 1000, fin.getRootChord() * 1000, fin.getTipChord() * 1000, fin.getThickness() * 1000));
        double nose = 0;
        for (MassComponent m : RocketComponents.findBallastComponents(rocket)) nose += m.getComponentMass() * 1000;
        b.append(String.format(Locale.ROOT, "Ballast: %.0f g (%d nickels). Eggs: %s.%n", nose, Math.round(nose / 5), eggs(rocket)));
        b.append("Motors in the file: ").append(String.join(", ", SetupSearch.motorsIn(rocket))).append('.');
        return answer(b.toString(), String.format(Locale.ROOT, "It weighs %.0f grams on the %s and it's %.0f millimeters long, with %s%d nickels in the nose.", d.launchMassKg * 1000, r.motorLabel(), mm, chute.isEmpty() ? "" : "an ".concat(chute).replaceFirst("^an (?!8|11|18)", "a ") + " and ", Math.round(nose / 5)));
    }

    private static String eggs(Rocket rocket) {
        double[] e = LaunchDay.eggs(rocket);
        return e[0] == 0 ? "none" : String.format(Locale.ROOT, "%.0f at %.0f g", e[0], e[1] * 1000);
    }

    private static String solvedSpoken(DesignSolver.Result d) {
        return String.format(Locale.ROOT, "It wants %d nickels and fins %.0f millimeters high%s.%s", Math.round(d.ballastKg * 200), d.finHeightM * 1000, d.holeRadiusM < 1e-4 ? "" : String.format(Locale.ROOT, ", with a %.1f inch hole in the chute", 2 * d.holeRadiusM / 0.0254),
                d.lateMarch == null ? "" : String.format(Locale.ROOT, " Over the March days that's a median of %.0f feet and a score of %.0f.", d.lateMarch.apogeeP50M / ArcScore.FT, d.lateMarch.scoreP50));
    }

    private static File folder(File ork, String name) {
        // Rockets an earlier step saved sit in such a folder already.
        File parent = ork.getAbsoluteFile().getParentFile();
        return parent != null && parent.getName().equals(name) ? parent : OutputNaming.namedSubfolder(ork, name);
    }

    /** A path as the person knows it: from the Arc-Sim folder on, so a shared page doesn't show the rest. */
    private static String where(File f) {
        if (f == null) return "the output folder";
        String base = AppConfig.appDir().getAbsolutePath() + File.separator, p = f.getAbsolutePath();
        return p.startsWith(base) ? p.substring(base.length()) : f.getName();
    }

    private static String flight(LaunchDay.Prediction p) {
        ArcScore.Spread s = p == null ? null : p.spread;
        if (s == null || Double.isNaN(s.apogeeMeanM)) return "no flight got through.";
        return String.format(Locale.ROOT, "%.0f ft +/- %.0f, %.1f s +/- %.1f, %.0f%% inside the time window, ARC score %.0f. %.1f m/s off the rail, lands at %.1f m/s, drifts %.0f m%s.",
                s.apogeeMeanM / ArcScore.FT, s.apogeeSdM / ArcScore.FT, s.timeMeanS, s.timeSdS, 100 * s.inWindow, s.scoreMean, p.railSpeedMin, p.landingSpeedMean, p.driftMeanM,
                s.failed > 0 ? "; " + s.failed + " of " + s.flights + " flights failed" : "");
    }

    private static String impulse(Slots s) {
        ThrustCurveMotor m = s.motors.isEmpty() ? null : MotorLibrary.find(s.motors.get(0));
        double ns = m == null ? 0 : m.getTotalImpulseEstimate();
        return ns <= SafetyCheck.ARC_MAX_IMPULSE_NS ? "" : String.format(Locale.ROOT, "NO-GO: %.0f N-s is over ARC's %.0f.%n", ns, SafetyCheck.ARC_MAX_IMPULSE_NS);
    }

    private static String warnings(List<LaunchDay.Check> checks) {
        StringBuilder b = new StringBuilder();
        for (LaunchDay.Check c : checks) if (c.level.equals("nogo") || c.level.equals("caution")) b.append(c.level.equals("nogo") ? "NO-GO: " : "Caution: ").append(c.text).append('\n');
        return b.toString();
    }

    private static String solved(DesignSolver.Result d) {
        String s = String.format(Locale.ROOT, "%.0f g ballast, fins %.1f mm high, %s", d.ballastKg * 1000, d.finHeightM * 1000,
                d.holeRadiusM < 1e-4 ? "no hole in the chute" : String.format(Locale.ROOT, "a %.2f in hole in the chute", 2 * d.holeRadiusM / 0.0254));
        // Solved for late March, its single flight is aimed off on purpose; the days below are the answer.
        s += d.lateMarch != null ? "." : String.format(Locale.ROOT, ": %.0f ft and %.1f s%s.", d.flightResult.apogeeM / ArcScore.FT, d.flightResult.flightTimeS,
                d.apogeeOk && d.timeOk ? "" : ", which misses the target: the ballast, fins and chute hole can't get it there");
        if (d.lateMarch != null) s += "\n" + d.lateMarch.text();
        return s + (d.savedOrkFile == null ? "" : "\nSaved as " + where(d.savedOrkFile) + ".");
    }

    private static String card(WindCard.Result c) {
        StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "%.0f g in %s now, %.0f g at liftoff.%n%6s %9s %8s %9s %8s %6s  %s%n", c.nowG, c.ballast, c.liftoffG, "Wind", "Ballast", "Nickels", "Height", "Time", "Score", "Go?"));
        for (WindCard.Row r : c.rows) {
            ArcScore.Spread s = r.p.spread;
            b.append(String.format(Locale.ROOT, "%2d mph %7.0f g %+8d %6.0f ft %6.1f s %6.0f  %s%n", r.mph, r.ballastG, Math.round(r.changeG / 5), s.apogeeMeanM / ArcScore.FT, s.timeMeanS, s.scoreMean,
                    r.level.equals("go") ? "go" : (r.level.equals("nogo") ? "NO-GO: " : "caution: ") + r.why.get(0).text));
        }
        for (LaunchDay.Check k : c.always) b.append("At any wind: ").append(k.text).append('\n');
        return b.append("Nickels are how many to add (+) or take out (-). For the field, make the card on Launch Day: that one works with no signal.").toString();
    }
}
