package com.arc.sim;

import com.arc.sim.AskParser.Slots;
import com.arc.sim.AskParser.Task;
import com.arc.sim.fin.WindTunnel;
import com.arc.sim.lib.Designs;
import com.arc.sim.lib.MotorLibrary;
import info.openrocket.core.file.GeneralRocketSaver;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.Rocket;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Runs the tasks {@link AskParser} read out of a prompt, one after another, with the same code the tabs use. */
final class AskRunner {

    /** Gusts for a wind given as one number: the usual late-March share of it. */
    private static final double TURBULENCE = 0.21, MPH = 0.44704;
    private static final int FLIGHTS = 12;
    private static WeatherClient weather;

    private final File picked;
    private final boolean longRuns;
    private final Consumer<String> say;
    /** The last rocket a task saved, for the tasks after it. */
    private File saved;

    /**
     * @param picked   the rocket in the tab's box
     * @param longRuns allow the Full Factorial Sweep (the app only)
     * @param say      gets each task's answer as it comes
     */
    AskRunner(File picked, boolean longRuns, Consumer<String> say) {
        this.picked = picked;
        this.longRuns = longRuns;
        this.say = say;
    }

    void run(List<Task> tasks, ProgressListener progress) {
        int n = tasks.size();
        for (int i = 0; i < n; i++) {
            if (Thread.currentThread().isInterrupted()) return;
            Task t = tasks.get(i);
            int k = i;
            progress.onProgress(1000L * i, 1000L * n, Double.NaN);
            String head = (n == 1 ? "" : (i + 1) + " of " + n + ": ") + t.text() + "\n";
            try {
                String answer = one(t, (done, total, eta) -> progress.onProgress(1000L * k + (total <= 0 ? 0 : Math.min(999, 1000 * done / total)), 1000L * n, Double.NaN));
                if (answer == null || Thread.currentThread().isInterrupted()) {
                    say.accept(head + "Stopped.");
                    return;
                }
                say.accept(head + answer.strip());
            } catch (Exception | LinkageError e) {
                if (Thread.currentThread().isInterrupted()) return;
                say.accept(head + "That didn't work: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                if (t.savesRocket() && i + 1 < n && tasks.get(i + 1).fromEarlier) {
                    say.accept("The rest needed the rocket from that step, so I stopped here.");
                    return;
                }
            }
        }
        progress.onProgress(1000L * n, 1000L * n, 0);
    }

    private String one(Task t, ProgressListener p) throws Exception {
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
                return r.text();
            }
            case "hours" -> {
                SimRunner r = changed(base, s);
                List<SetupSearch.Hour> h = SetupSearch.hours(r, goal, 60, p);
                if (h == null) return null;
                SetupSearch.Hour best = h.stream().min(java.util.Comparator.comparingDouble(x -> x.bestScore)).orElseThrow();
                return String.format(Locale.ROOT, "Best at %s: score %.0f with %.0f g in the nose.%n", LateMarch.clock(best.hour), best.bestScore, best.bestNoseG)
                        + SetupSearch.text(h, base.getName() + " on the " + r.motorLabel(), 1000 * RocketComponents.noseBallast(r.getDocument().getRocket()).getComponentMass());
            }
            case "days" -> {
                int total = LateMarch.flyable(hour).size();
                int[] n = {0};
                LateMarch.Check c = LateMarch.check(changed(base, s), goal, hour, () -> p.onProgress(++n[0], total, Double.NaN));
                return c == null ? null : c.text();
            }
            case "fly" -> {
                SimRunner r = changed(base, s);
                Air a = air(s, hour, r);
                LaunchDay.Result d = LaunchDay.run(r, a.env, goal, Double.NaN, false, FLIGHTS, p);
                return a.said + r.motorLabel() + String.format(Locale.ROOT, ", %.0f g at liftoff: ", d.modelMassKg * 1000) + flight(d.asWeighed) + "\n" + impulse(s) + warnings(d.checks);
            }
            case "ballast" -> {
                SimRunner r = changed(base, s);
                Air a = air(s, hour, r);
                LaunchDay.Result d = LaunchDay.run(r, a.env, goal, Double.NaN, true, FLIGHTS, p);
                if (Thread.currentThread().isInterrupted()) return null;
                if (!d.hasBallast) throw new IllegalStateException("The rocket has no ballast component to change.");
                double now = d.ballastFileKg * 1000, want = d.ballastSolvedKg * 1000, lift = d.modelMassKg * 1000 + want - now;
                if (d.cannotReach) return a.said + (want <= 0 ? String.format(Locale.ROOT, "It can't reach %.0f ft even with no ballast: ", goal.targetFt()) : "Even a lot more ballast leaves it too high: ") + flight(d.withBallast);
                long coins = Math.round(want / 5) - Math.round(now / 5);
                return a.said + String.format(Locale.ROOT, "%.0f g of ballast (%.0f in the file), about %d nickels: %s. %.0f g at liftoff%s.%n", want, now, Math.round(want / 5),
                        coins == 0 ? "leave it as it is" : coins > 0 ? "add " + coins : "take out " + -coins, lift, lift > 650 ? ", over the 650 g limit" : "") + "Then: " + flight(d.withBallast);
            }
            case "card" -> {
                SimRunner r = changed(base, s);
                LateMarch.Afternoon day = LateMarch.typical(hour);
                r.setWindsAloft(LateMarch.profile(hour));
                WindCard.Result c = WindCard.run(r, new EnvironmentPoint(0, 0, TURBULENCE, day.fromDeg(), s.tempC == null ? day.tempC() : s.tempC, day.pressureMbar(), LaunchSite.SPAAR_LANCASTER), goal, Double.NaN, FLIGHTS, p);
                return c == null ? null : card(c);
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
                return b.append(String.format(Locale.ROOT, "The best %d of %d, one flight each with the ballast as it is. \"Find the best setup\" with motors named tunes the weight too.", shown.size(), rows.size())).toString();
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
                return b.append(good).append(" other checks passed.").toString();
            }
            case "parts" -> {
                File dir = OutputNaming.uniqueDir(base, folder(base, OutputNaming.CAD_FILES_FOLDER), "parts");
                CadParts.export(RocketGeometryExtractor.extract(changed(base, s).getDocument().getRocket()), MeshSource.useCad(), dir, OutputNaming.baseName(base));
                File[] stl = dir.listFiles((d, f) -> f.endsWith(".stl"));
                return (stl == null ? 0 : stl.length) + " parts as STL and OBJ, in " + where(dir) + ".";
            }
            case "design" -> {
                File ork = altered(base, s);
                SimRunner r = new SimRunner(ork);
                DesignSolver.Bounds bd = bounds(s, hour);
                Air a = air(s, hour, null);
                DesignSolver.Result d = DesignSolver.run(r, ork, goal.targetFt() * ArcScore.FT, goal.timeMinS(), goal.timeMaxS(), LaunchSite.DEFAULT, a.env.windSpeedAvgMs, a.env.windSpeedStdDevMs,
                        100 * a.env.turbulenceIntensity, a.env.windDirectionDeg, a.env.temperatureC, a.env.pressureMbar, selection(r), bd, folder(base, OutputNaming.OPENROCKET_SOLVES_FOLDER), p);
                if (d == null) return null;
                saved = d.savedOrkFile;
                return a.said + solved(d);
            }
            case "weather" -> {
                File ork = altered(base, s);
                SimRunner r = new SimRunner(ork);
                Air a = air(s, hour, null);
                EnvironmentPoint e = a.env;
                WeatherClient.Reading w = new WeatherClient.Reading(LaunchSite.DEFAULT.label, e.windSpeedAvgMs, e.windSpeedAvgMs + 2.5 * e.windSpeedStdDevMs, e.windDirectionDeg, e.temperatureC, e.pressureMbar, "from Ask", java.time.Instant.now());
                WeatherDrivenDesign.Result d = WeatherDrivenDesign.run(r, ork, w, e.windSpeedStdDevMs, 100 * e.turbulenceIntensity, goal.targetFt() * ArcScore.FT, goal.timeMinS(), goal.timeMaxS(), LaunchSite.DEFAULT,
                        selection(r), bounds(s, hour), 300, folder(base, OutputNaming.WEATHER_DESIGN_FOLDER), p, LeaderboardListener.NONE, LeaderboardListener.NONE);
                if (d == null || d.mainSolve == null) return null;
                saved = d.mainSolve.savedOrkFile;
                StringBuilder b = new StringBuilder(a.said).append(solved(d.mainSolve)).append('\n');
                for (WeatherDrivenDesign.MarginFin f : d.marginFins) b.append(String.format(Locale.ROOT, "Spare fins for %.0f mph: %.1f mm high.%n", f.windSpeedMs / MPH, f.finHeightM * 1000));
                return b.append("Everything is in ").append(where(d.runDir)).append('.').toString();
            }
            case "sweep" -> {
                if (!longRuns) throw new IllegalStateException("The Full Factorial Sweep runs in the Arc-Sim app, not in the browser.");
                File ork = altered(base, s);
                File out = FullFactorialSweep.run(ork, quickGrid(goal), folder(base, OutputNaming.FULL_FACTORIAL_FOLDER), false, p, LeaderboardListener.NONE);
                return out == null ? null : "Wrote " + where(out) + ". Open it in the Data Viewer.";
            }
            default -> throw new IllegalStateException("I don't know how to run \"" + t.kind + "\".");
        }
    }

    // ------------------------------------------------------------------ the tunnel

    private String tunnel(Task t, ProgressListener p) throws Exception {
        if (t.kind.equals("fins")) {
            WindTunnel.Campaign c = WindTunnel.campaign(1, p);
            return c == null ? null : c.text() + "\n" + write("SIM_all_fins.csv", WindTunnel.csv(c));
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
        StringBuilder b = new StringBuilder();
        for (WindTunnel.Sweep x : sweeps) b.append(x.text()).append('\n');
        if (!speeds) b.append(write("SIM_" + sweeps.get(0).id() + "-P1_s.csv", WindTunnel.csv(sweeps.get(0))));
        return b.toString();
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
        if (!s.chutesIn.isEmpty()) SetupSearch.setChute(rocket, s.chutesIn.get(0));
        if (s.eggG != null) LaunchDay.setEggMass(rocket, egg(s) / 1000);
        if (s.noseG != null) {
            if (s.noseG > 400) throw new IllegalArgumentException("That is more ballast than the rocket can carry.");
            List<MassComponent> parts;
            try {
                parts = RocketComponents.findBallastComponents(rocket);
            } catch (IllegalStateException e) {
                parts = List.of(RocketComponents.noseBallast(rocket));
            }
            if (parts.size() == 1) RocketComponents.setMassExactly(parts.get(0), s.noseG / 1000);
            else new RocketComponents.BallastControl(parts).setTotalKg(s.noseG / 1000);
        }
        return r;
    }

    private static SimRunner delay(SimRunner r, double seconds) {
        var doc = r.getDocument().copy();
        com.arc.sim.lib.RocketOptions o = new com.arc.sim.lib.RocketOptions();
        o.delayS = seconds;
        o.applyTo(doc);
        SimRunner x = new SimRunner(doc);
        x.setCalibration(r.calibration());
        return x;
    }

    /** The file itself, or a copy with the prompt's changes for the engines that read a file. */
    private static File altered(File ork, Slots s) throws Exception {
        if (s.motors.isEmpty() && s.delayS == null && s.chutesIn.isEmpty() && s.eggG == null && s.noseG == null) return ork;
        SimRunner r = changed(ork, s);
        File f = new File(Files.createTempDirectory("arcsim-ask").toFile(), ork.getName());
        new GeneralRocketSaver().save(f, r.getDocument());
        if (r.calibration() != null) r.calibration().save(f);
        f.deleteOnExit();
        return f;
    }

    private record Air(EnvironmentPoint env, String said) {
    }

    /** Conditions to fly in: the wind given, today's weather, or the typical late-March day. {@code r} (may be null) gets the wind aloft. */
    private static Air air(Slots s, int hour, SimRunner r) throws Exception {
        LateMarch.Afternoon day = LateMarch.typical(hour);
        double temp = s.tempC == null ? day.tempC() : s.tempC;
        if (s.live) {
            LaunchSite site = LaunchSite.DEFAULT;
            WeatherClient.Reading w = now(site);
            WindsAloft.Profile aloft = WindsAloft.ensure(site, null);
            if (r != null && aloft != null) r.setWindsAloft(aloft);
            double sd = w.estimatedWindStdDevMs(), turb = w.windAvgMs < 0.5 ? 0.1 : Math.max(0.05, Math.min(0.4, sd / w.windAvgMs));
            return new Air(new EnvironmentPoint(w.windAvgMs, sd, turb, w.windDirDeg, s.tempC == null ? w.tempC : temp, w.pressureMbar, site),
                    String.format(Locale.ROOT, "%s now: %.0f mph gusting %.0f, %.0f F, %s.%n", site.label, w.windAvgMs / MPH, w.windGustMs / MPH, w.tempC * 1.8 + 32, w.conditionText.toLowerCase(Locale.ROOT)));
        }
        if (r != null) r.setWindsAloft(LateMarch.profile(hour));
        if (s.windsMs.isEmpty()) {
            EnvironmentPoint e = day.env();
            return new Air(new EnvironmentPoint(e.windSpeedAvgMs, e.windSpeedStdDevMs, e.turbulenceIntensity, e.windDirectionDeg, temp, e.pressureMbar, e.site), "");
        }
        double v = s.windsMs.get(0);
        return new Air(new EnvironmentPoint(v, v * TURBULENCE, TURBULENCE, day.fromDeg(), temp, day.pressureMbar(), LaunchSite.SPAAR_LANCASTER), "");
    }

    private static synchronized WeatherClient.Reading now(LaunchSite site) throws Exception {
        String key = AppConfig.get().weatherApiKey;
        if (key == null || key.isBlank()) throw new IllegalStateException("Today's weather needs the weather key that Weather-Driven Design uses. Give a wind instead, like 10 mph.");
        if (weather == null) weather = new WeatherClient(key);
        weather.setApiKey(key);
        return weather.getCurrent(site.latitudeDeg, site.longitudeDeg).atPad(site.altitudeM);
    }

    private static DesignSolver.Bounds bounds(Slots s, int hour) {
        DesignSolver.Bounds b = new DesignSolver.Bounds();
        b.lateMarch = s.windsMs.isEmpty() && !s.live;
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
