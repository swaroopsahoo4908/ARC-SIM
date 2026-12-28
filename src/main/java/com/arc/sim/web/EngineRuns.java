package com.arc.sim.web;

import com.arc.sim.*;
import com.arc.sim.lib.Json;

import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The browser's engine jobs as plain functions of (rocket file, request, output folder), so the web server and a
 * worker computer run the very same code. Paths in a result go through {@link Ctx#rel}: on the server that is the
 * path the browser can open, on a worker it is an "@out/..." marker the server maps back into its own output folder.
 */
public final class EngineRuns {

    private EngineRuns() {
    }

    public interface Ctx {
        LeaderboardListener board(String key);

        String rel(File f);

        /** A design came out, before it is cut down to what the page shows. */
        default void solved(File ork, DesignSolver.Result r, ArcScore.Targets t) {
        }
    }

    // ------------------------------------------------------------------ Design Solver

    public static Map<String, Object> design(File ork, Map<String, Object> b, File out, ProgressListener l, Ctx c) throws Exception {
        Map<String, Object> env = Json.obj(b.get("env"));
        Map<String, Object> t = Json.obj(b.get("targets"));
        LaunchSite site = WebServer.parseSite(env.getOrDefault("site", LaunchSite.DEFAULT.id));
        if (!Json.bool(b, "lateMarch", false)) WindsAloft.ensure(site, null);
        DesignSolver.Bounds bd = WebServer.bounds(b);
        SimRunner runner = new SimRunner(ork);
        DesignSolver.ComponentSelection sel = WebServer.selection(b, runner.getDocument().getRocket());
        DesignSolver.Result res = DesignSolver.run(runner, ork, Json.num(t, "apogeeM", 243.84),
                Json.num(t, "timeMinS", 37.5), Json.num(t, "timeMaxS", 39.5), site, Json.num(env, "windAvg", 0),
                Json.num(env, "windStdDev", 0), Json.num(env, "turbulencePct", 0), Json.num(env, "windDir", 0),
                Json.num(env, "tempC", 15), Json.num(env, "pressureMbar", 1013.25), sel, bd, out, l, c.board("main"));
        c.solved(ork, res, ArcScore.Targets.of(Json.num(t, "apogeeM", 243.84), Json.num(t, "timeMinS", 37.5), Json.num(t, "timeMaxS", 39.5)));
        File parts = DesignSolver.exportParts(res, runner, Json.bool(b, "useCad", MeshSource.useCad()));
        Map<String, Object> j = WebServer.designJson(res, c::rel);
        if (j != null && parts != null) j.put("partsDir", c.rel(parts));
        return j;
    }

    // ------------------------------------------------------------------ Weather-Driven Design

    public static final class Weather {
        public Map<String, Object> json;
        public WeatherDrivenDesign.Result res;
        public WeatherClient.Reading reading;
        public double apogeeM, timeMinS, timeMaxS;
    }

    /** {@code withReport}: also write the PDF report into the run folder (a worker does; the server writes it on request). */
    public static Weather weather(File ork, Map<String, Object> b, File out, ProgressListener l, Ctx c, boolean withReport) throws Exception {
        Map<String, Object> w = Json.obj(b.get("weather"));
        Map<String, Object> t = Json.obj(b.get("targets"));
        LaunchSite site = WebServer.parseSite(w.getOrDefault("site", LaunchSite.DEFAULT.id));
        if (!Json.bool(b, "lateMarch", false)) WindsAloft.ensure(site, null);
        WeatherClient.Reading reading = new WeatherClient.Reading(Json.str(w, "location", site.label), Json.num(w, "windAvg", 0),
                Json.num(w, "windGust", Json.num(w, "windAvg", 0)), Json.num(w, "windDir", 0), Json.num(w, "tempC", 15),
                Json.num(w, "pressureMbar", 1013.25), Json.str(w, "condition", "entered in browser mode"), Instant.now());
        DesignSolver.Bounds bd = WebServer.bounds(b);
        int samples = (int) Json.num(b, "localSweepSamples", 1000);
        SimRunner runner = new SimRunner(ork);
        DesignSolver.ComponentSelection sel = WebServer.selection(b, runner.getDocument().getRocket());
        Weather x = new Weather();
        x.apogeeM = Json.num(t, "apogeeM", 243.84);
        x.timeMinS = Json.num(t, "timeMinS", 37.5);
        x.timeMaxS = Json.num(t, "timeMaxS", 39.5);
        x.reading = reading;
        x.res = WeatherDrivenDesign.run(runner, ork, reading, Json.num(w, "windStdDev", 0),
                Json.num(w, "turbulencePct", 0), x.apogeeM, x.timeMinS, x.timeMaxS, site, sel, bd, samples, out, l,
                c.board("main"), c.board("local"));
        if (x.res == null) return null;
        List<Object> margins = new ArrayList<>();
        for (WeatherDrivenDesign.MarginFin mf : x.res.marginFins) {
            margins.add(Json.map("windMs", mf.windSpeedMs, "finHeightMm", mf.finHeightM * 1000,
                    "apogeeM", mf.flightResult == null ? null : mf.flightResult.apogeeM,
                    "stl", mf.stlFile == null ? null : c.rel(mf.stlFile)));
        }
        WeatherDrivenDesign.Result res = x.res;
        x.json = Json.map("runDir", res.runDir == null ? null : c.rel(res.runDir), "main", WebServer.designJson(res.mainSolve, c::rel),
                "margins", margins, "localSweep", res.localSweepXlsx == null ? null : c.rel(res.localSweepXlsx),
                "mainStl", res.mainCadStl == null ? null : c.rel(res.mainCadStl),
                "partsDir", res.mainPartsDir == null ? null : c.rel(res.mainPartsDir));
        if (withReport) {
            try {
                File pdf = new File(res.runDir != null ? res.runDir : out, "weather_design_report.pdf");
                x.json.put("report", c.rel(ReportGenerator.generateWeatherDesignReport(res, reading, x.apogeeM, x.timeMinS, x.timeMaxS, pdf)));
            } catch (Exception e) {
                System.out.println("PDF report skipped: " + e.getMessage());
            }
        }
        return x;
    }

    // ------------------------------------------------------------------ Launch Day

    public static Map<String, Object> launchDay(File ork, Map<String, Object> b, ProgressListener l) throws Exception {
        Map<String, Object> w = Json.obj(b.get("weather"));
        LaunchSite site = WebServer.parseSite(w.getOrDefault("site", LaunchSite.DEFAULT.id));
        WindsAloft.Profile aloft = WindsAloft.ensure(site, null);
        EnvironmentPoint env = launchEnv(b, site);
        double avg = env.windSpeedAvgMs, gust = Math.max(avg, Json.num(w, "windGust", avg)), turb = 100 * env.turbulenceIntensity;
        ArcScore.Targets targets = targets(b);
        double massG = Json.num(b, "massG", Double.NaN);
        boolean solve = Json.bool(b, "solveBallast", true);
        int flights = (int) Math.max(4, Math.min(40, Json.num(b, "flights", 12)));
        // The name of the file picked, not of the prepared copy that carries the motor change.
        String picked = Json.str(b, "path", "");
        String name = (picked.isBlank() ? ork.getName() : new File(picked).getName()).replaceFirst("(?i)\\.ork$", "");
        SimRunner runner = new SimRunner(ork);
        double eggG = Json.num(b, "eggMassG", Double.NaN);
        String eggs = null;
        if (!Double.isNaN(eggG)) {
            eggs = LaunchDay.setEggMass(runner.getDocument().getRocket(), Math.max(50, Math.min(70, eggG)) / 1000);
            if (eggs == null) eggs = "none in the file (name a mass component \"Egg\" to set them)";
        }
        double eggLimit = Json.num(b, "eggLimitN", LaunchDay.EggSpec.DEFAULT_LIMIT_N), padding = Json.num(b, "paddingMm", Double.NaN);
        LaunchDay.Result r = LaunchDay.run(runner, env, targets, Double.isNaN(massG) ? Double.NaN : massG / 1000, solve, flights,
                new LaunchDay.EggSpec(Math.max(1, Math.min(2000, eggLimit)), Double.isNaN(padding) ? Double.NaN : Math.max(0, Math.min(200, padding))), l);
        Map<String, Object> safety = null;
        try {
            safety = WebServer.safetyJson(SafetyCheck.run(runner, env, Double.NaN));
        } catch (Exception e) {
            System.out.println("Safety check skipped: " + e.getMessage());
        }
        List<Object> checks = new ArrayList<>();
        for (LaunchDay.Check c : r.checks) checks.add(Json.map("level", c.level, "text", c.text));
        return Json.map("rocket", name, "motor", runner.motorLabel(), "site", site.label, "windAvg", avg, "windGust", gust, "windDir", env.windDirectionDeg,
                "turbulencePct", turb, "tempC", env.temperatureC, "pressureMbar", env.pressureMbar,
                "targets", Json.map("apogeeFt", targets.targetFt(), "timeMinS", targets.timeMinS(), "timeMaxS", targets.timeMaxS()),
                "modelMassG", r.modelMassKg * 1000, "measuredMassG", Double.isNaN(r.measuredMassKg) ? null : r.measuredMassKg * 1000,
                "hasBallast", r.hasBallast, "ballastFileG", r.ballastFileKg * 1000, "ballastMatchedG", r.ballastMatchedKg * 1000,
                "ballastSolvedG", r.ballastSolvedKg * 1000, "solved", r.solved, "cannotReach", r.cannotReach,
                "asWeighed", WebServer.predictionJson(r.asWeighed), "withBallast", r.withBallast == null ? null : WebServer.predictionJson(r.withBallast),
                "checks", checks, "flights", flights, "eggs", eggs,
                "eggLoads", r.eggCount == 0 ? null : Json.map("count", r.eggCount, "eggG", r.eggKg * 1000, "limitN", r.eggLimitN,
                        "openingN", nan(r.eggOpeningN), "landingStopMm", nan(r.eggLandingStopMm), "dropM", nan(r.landingDropM), "paddingMm", nan(r.paddingMm)),
                "windsAloft", aloft == null ? null : aloft.describe(),
                "calibration", runner.calibration() == null || runner.calibration().isIdentity() ? null : runner.calibration().describe(),
                "safety", safety);
    }

    /** Launch Day's weather card as flying conditions. */
    private static EnvironmentPoint launchEnv(Map<String, Object> b, LaunchSite site) {
        Map<String, Object> w = Json.obj(b.get("weather"));
        double avg = Json.num(w, "windAvg", 0), gust = Math.max(avg, Json.num(w, "windGust", avg));
        // Gusts as a turbulence intensity for the multi-level wind model: a gust is about 2.5 sd above the mean.
        double turbIn = Json.num(w, "turbulencePct", Double.NaN);
        double turb = !Double.isNaN(turbIn) ? turbIn : avg < 0.5 ? 10 : Math.max(5, Math.min(40, 100 * (gust - avg) / (2.5 * avg)));
        return new EnvironmentPoint(avg, Math.max(0, (gust - avg) / 2.5), turb / 100.0, Json.num(w, "windDir", 0),
                Json.num(w, "tempC", 15), Json.num(w, "pressureMbar", 1013.25), Json.num(b, "rodAngleDeg", 0), site);
    }

    private static ArcScore.Targets targets(Map<String, Object> b) {
        Map<String, Object> t = Json.obj(b.get("targets"));
        return new ArcScore.Targets(Json.num(t, "apogeeFt", ArcScore.TARGET_FT_2027),
                Json.num(t, "timeMinS", ArcScore.TIME_MIN_2027), Json.num(t, "timeMaxS", ArcScore.TIME_MAX_2027));
    }

    /** Gusts on the windy-day card: the usual late-March share of the wind, unless today's weather says more. */
    private static final double CARD_TURBULENCE = 0.21;

    public static Map<String, Object> windCard(File ork, Map<String, Object> b, ProgressListener l) throws Exception {
        LaunchSite site = WebServer.parseSite(Json.obj(b.get("weather")).getOrDefault("site", LaunchSite.DEFAULT.id));
        WindsAloft.ensure(site, null);
        EnvironmentPoint e = launchEnv(b, site);
        EnvironmentPoint day = new EnvironmentPoint(e.windSpeedAvgMs, e.windSpeedStdDevMs, Math.max(CARD_TURBULENCE, e.windSpeedAvgMs < 2 ? 0 : e.turbulenceIntensity),
                e.windDirectionDeg, e.temperatureC, e.pressureMbar, e.rodAngleDeg, site);
        SimRunner runner = new SimRunner(ork);
        double eggG = Json.num(b, "eggMassG", Double.NaN), massG = Json.num(b, "massG", Double.NaN);
        if (!Double.isNaN(eggG)) LaunchDay.setEggMass(runner.getDocument().getRocket(), Math.max(50, Math.min(70, eggG)) / 1000);
        WindCard.Result r = WindCard.run(runner, day, targets(b), Double.isNaN(massG) ? Double.NaN : massG / 1000,
                (int) Math.max(6, Math.min(20, Json.num(b, "flights", 12))), l);
        if (r == null) return null;
        List<Object> rows = new ArrayList<>();
        for (WindCard.Row x : r.rows) {
            List<Object> why = new ArrayList<>();
            for (LaunchDay.Check c : x.why) why.add(Json.map("level", c.level, "text", c.text));
            rows.add(Json.map("mph", x.mph, "ballastG", x.ballastG, "changeG", x.changeG, "asIsScore", nan(x.asIsScore), "level", x.level, "why", why,
                    "p", WebServer.predictionJson(x.p)));
        }
        List<Object> always = new ArrayList<>();
        for (LaunchDay.Check c : r.always) always.add(Json.map("level", c.level, "text", c.text));
        String picked = Json.str(b, "path", "");
        return Json.map("always", always, "rocket", (picked.isBlank() ? ork.getName() : new File(picked).getName()).replaceFirst("(?i)\\.ork$", ""), "motor", runner.motorLabel(),
                "ballast", r.ballast, "nowG", r.nowG, "liftoffG", r.liftoffG, "maxG", r.maxG, "tempC", day.temperatureC, "turbulencePct", 100 * day.turbulenceIntensity,
                "rows", rows, "made", java.time.LocalDateTime.now().withNano(0).toString());
    }

    private static Double nan(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? null : v;
    }

    // ------------------------------------------------------------------ Compare Motors

    public static Map<String, Object> motors(File ork, Map<String, Object> b, ProgressListener l) throws Exception {
        EnvironmentPoint env = WebServer.envOf(Json.obj(b.get("env")));
        Map<String, Object> t = Json.obj(b.get("targets"));
        ArcScore.Targets targets = new ArcScore.Targets(Json.num(t, "apogeeFt", ArcScore.TARGET_FT_2027),
                Json.num(t, "timeMinS", ArcScore.TIME_MIN_2027), Json.num(t, "timeMaxS", ArcScore.TIME_MAX_2027));
        int max = (int) Math.max(1, Math.min(60, Json.num(b, "max", 40)));
        SimRunner base = new SimRunner(ork);
        List<MotorCompare.Row> rows = MotorCompare.run(base.getDocument(), base.calibration(), env, targets, max, l);
        List<Object> out = new ArrayList<>();
        for (MotorCompare.Row r : rows) out.add(r.toJson());
        return Json.map("rows", out, "diameterMm", MotorCompare.mountDiameterMm(base.getDocument().getRocket(),
                base.getDocument().getRocket().getSelectedConfiguration().getFlightConfigurationID()),
                "calibration", base.calibration() == null ? null : base.calibration().describe());
    }
}
