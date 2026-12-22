package com.arc.sim;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

/**
 * The weather designs are tuned for: 2 pm in the last twelve days of March at the SPAAR field in Lancaster, just before
 * ARC's qualification deadline (4 April 2027).
 *
 * <p>The wind is what Lancaster Airport's station (KLNS, about 10 miles from the field) measured at 2 pm EDT on 20 to 31
 * March, 2007 to 2026: 240 afternoons, of which the ones that can be flown (dry, mean wind up to the safety code's
 * 20 mph) count. The ERA5 grid used at first ran 15 to 20% under the station and missed nearly every day over 20 mph.
 * {@link #typical} is their median. A gust is taken as 2.5 sd above the mean, as elsewhere in the app; when the station
 * reported none, the sd is the usual share of the mean, but no more than fits under its 10 kt reporting threshold.
 * The wind above 10 m follows the median late-March 2 pm forecast profile of 2021 to 2026.
 *
 * <p>{@link #check} then flies a design on every one of those afternoons, which says how often it would score rather
 * than how it does on one tidy day.
 */
public final class LateMarch {

    public static final String LABEL = "Late March, 2 pm, SPAAR Lancaster";
    /** NAR model rocket safety code: no launches in winds over 20 mph. */
    public static final double MAX_WIND_MS = 20 * 0.44704;
    static final double GUST_SD = 2.5;
    /** Median turbulence intensity on the afternoons with a reported gust. */
    static final double USUAL_TURBULENCE = 0.21;
    /** The station reports a gust when peaks and lulls are 10 kt apart, so without one the sd is under a fifth of that. */
    static final double MAX_SD_NO_GUST_MS = 10 * 0.514444 / (2 * GUST_SD);
    /** Turbulence is capped here: on near-calm afternoons the ratio to the mean wind loses its meaning. */
    static final double MAX_TURBULENCE = 0.50;

    /** Medians of the forecast wind at 2 pm, 20 to 31 March 2021 to 2026, against its 10 m wind (days with 2 m/s or more). */
    private static final double[] HEIGHT_M = {10, 80, 234, 452, 674, 896}, SPEED_RATIO = {1, 1.25, 1.35, 1.43, 1.50, 1.58},
            VEER_DEG = {0, 2, 2, 4, 5, 6};

    public record Afternoon(String date, double tempC, double pressureMbar, double windMs, double gustMs, double fromDeg, boolean wet) {
        public boolean flyable() {
            return !wet && windMs <= MAX_WIND_MS;
        }

        public double windSdMs() {
            return Math.max(0, gustMs - windMs) / GUST_SD;
        }

        public double turbulence() {
            return windMs < 0.1 ? 0 : Math.min(MAX_TURBULENCE, windSdMs() / windMs);
        }

        public EnvironmentPoint env() {
            return new EnvironmentPoint(windMs, windSdMs(), turbulence(), fromDeg, tempC, pressureMbar, LaunchSite.SPAAR_LANCASTER);
        }
    }

    private static List<Afternoon> all;

    private LateMarch() {
    }

    public static synchronized List<Afternoon> all() {
        if (all != null) return all;
        List<Afternoon> l = new ArrayList<>();
        try (InputStream in = LateMarch.class.getResourceAsStream("/weather/late_march_2pm_lancaster.csv")) {
            if (in == null) throw new IOException("not in the jar");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line; (line = r.readLine()) != null; ) {
                if (line.isBlank() || !Character.isDigit(line.charAt(0))) continue;
                String[] f = line.split(",");
                double wind = d(f[3]);
                double gust = f[4].isEmpty() ? wind + GUST_SD * Math.min(USUAL_TURBULENCE * wind, MAX_SD_NO_GUST_MS) : d(f[4]);
                l.add(new Afternoon(f[0], d(f[1]), d(f[2]), wind, gust, d(f[5]), f[6].equals("1")));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the late-March weather: " + e.getMessage(), e);
        }
        return all = List.copyOf(l);
    }

    private static double d(String s) {
        return Double.parseDouble(s);
    }

    public static List<Afternoon> flyable() {
        return all().stream().filter(Afternoon::flyable).toList();
    }

    /** The median flyable afternoon, with the wind from its mean direction. */
    public static Afternoon typical() {
        List<Afternoon> f = flyable();
        double x = 0, y = 0;
        for (Afternoon a : f) {
            x += a.windMs * Math.sin(Math.toRadians(a.fromDeg));
            y += a.windMs * Math.cos(Math.toRadians(a.fromDeg));
        }
        double dir = (Math.toDegrees(Math.atan2(x, y)) + 360) % 360;
        return new Afternoon("typical", round(median(f, Afternoon::tempC), 1), round(median(f, Afternoon::pressureMbar), 1),
                round(median(f, Afternoon::windMs), 1), round(median(f, Afternoon::gustMs), 1), Math.round(dir / 5) * 5, false);
    }

    private static double round(double v, int digits) {
        double k = Math.pow(10, digits);
        return Math.round(v * k) / k;
    }

    private static double median(List<Afternoon> l, ToDoubleFunction<Afternoon> f) {
        return percentile(l.stream().mapToDouble(f).toArray(), 0.5);
    }

    static double percentile(double[] v, double p) {
        double[] s = v.clone();
        Arrays.sort(s);
        double i = p * (s.length - 1);
        int k = (int) i;
        return k + 1 >= s.length ? s[s.length - 1] : s[k] + (s[k + 1] - s[k]) * (i - k);
    }

    /** Wind against height for a typical afternoon; flights scale it to their own surface wind. */
    public static WindsAloft.Profile profile() {
        Afternoon t = typical();
        double[] v = new double[HEIGHT_M.length], from = new double[HEIGHT_M.length];
        for (int i = 0; i < v.length; i++) {
            v[i] = t.windMs * SPEED_RATIO[i];
            from[i] = (t.fromDeg + VEER_DEG[i]) % 360;
        }
        return new WindsAloft.Profile(HEIGHT_M.clone(), v, from, "late March, 2 pm, median of 2021 to 2026");
    }

    /** For Weather-Driven Design, which works from a weather reading. */
    public static WeatherClient.Reading reading() {
        Afternoon t = typical();
        return new WeatherClient.Reading(LABEL, t.windMs, t.gustMs, t.fromDeg, t.tempC, t.pressureMbar,
                "median of " + flyable().size() + " flyable afternoons, 2007 to 2026", Instant.now());
    }

    /** How one design does over every flyable afternoon. */
    public static final class Check {
        public final int flights, failed;
        /** Static margin (cal) as it leaves the rail in calm air; NaN if it could not be read. */
        public double railMarginCal = Double.NaN;
        public final double apogeeP10M, apogeeP50M, apogeeP90M, timeP10S, timeP50S, timeP90S, inWindow, scoreP50, scoreP90;

        Check(double[] apogee, double[] time, int failed, ArcScore.Targets t) {
            this.flights = apogee.length;
            this.failed = failed;
            double[] score = new double[flights];
            int in = 0;
            for (int i = 0; i < flights; i++) {
                score[i] = t.score(apogee[i], time[i]);
                if (time[i] >= t.timeMinS() && time[i] <= t.timeMaxS()) in++;
            }
            apogeeP10M = percentile(apogee, 0.1);
            apogeeP50M = percentile(apogee, 0.5);
            apogeeP90M = percentile(apogee, 0.9);
            timeP10S = percentile(time, 0.1);
            timeP50S = percentile(time, 0.5);
            timeP90S = percentile(time, 0.9);
            scoreP50 = percentile(score, 0.5);
            scoreP90 = percentile(score, 0.9);
            inWindow = (double) in / flights;
        }

        public String text() {
            String margin = Double.isNaN(railMarginCal) ? "" : String.format(Locale.ROOT, " Static margin off the rail %.2f cal in calm air%s", railMarginCal,
                    railMarginCal < MIN_MARGIN_CAL - 0.02 ? ": under 1.0, so do not fly it without more nose weight or bigger fins." : ".");
            return String.format(Locale.ROOT, "Over %d real late-March 2 pm afternoons in Lancaster (2007 to 2026): apogee %.0f ft (%.0f to %.0f on "
                            + "the middle 80%%), time %.1f s (%.1f to %.1f), %.0f%% inside the time window, ARC score %.0f (90%% of days under %.0f).",
                    flights, apogeeP50M / ArcScore.FT, apogeeP10M / ArcScore.FT, apogeeP90M / ArcScore.FT, timeP50S, timeP10S, timeP90S,
                    100 * inWindow, scoreP50, scoreP90) + margin;
        }
    }

    /** Flies the runner's rocket on each flyable afternoon (one gust draw each). Null when cancelled or nothing flew. */
    public static Check check(SimRunner runner, ArcScore.Targets targets) throws Exception {
        List<Afternoon> days = flyable();
        double[] apogee = new double[days.size()], time = new double[days.size()];
        int[] n = {0, 0};
        WindsAloft.Profile before = runner.windsAloft();
        runner.setWindsAloft(profile());
        try {
            boolean done = ParallelRuns.run(runner, days.size(), (r, i) -> r.run(days.get(i).env(), 7000L + i), (i, f) -> {
                if (f.ok && !Double.isNaN(f.apogeeM) && !Double.isNaN(f.flightTimeS)) {
                    apogee[n[0]] = f.apogeeM;
                    time[n[0]++] = f.flightTimeS;
                } else n[1]++;
            });
            if (!done || n[0] == 0) return null;
            Check c = new Check(Arrays.copyOf(apogee, n[0]), Arrays.copyOf(time, n[0]), n[1], targets);
            c.railMarginCal = railMargin(runner);
            return c;
        } finally {
            runner.setWindsAloft(before);
        }
    }

    /** The usual least static margin off the rail. */
    public static final double MIN_MARGIN_CAL = 1.0;

    /** Static margin (cal) off the rail in calm late-March air, which is what the 1-caliber rule is about; NaN if unreadable. */
    static double railMargin(SimRunner runner) {
        try {
            Afternoon day = typical();
            var b = runner.simulateData(new EnvironmentPoint(0, 0, 0, day.fromDeg, day.tempC, day.pressureMbar, LaunchSite.SPAAR_LANCASTER)).getBranch(0);
            double rail = b.getFirstEvent(info.openrocket.core.simulation.FlightEvent.Type.LAUNCHROD).getTime();
            var t = b.get(info.openrocket.core.simulation.FlightDataType.TYPE_TIME);
            var m = b.get(info.openrocket.core.simulation.FlightDataType.TYPE_STABILITY);
            for (int i = 0; i < t.size(); i++) if (t.get(i) > rail && !Double.isNaN(m.get(i))) return m.get(i);
        } catch (Exception | LinkageError e) {
            // the check is still worth having without it
        }
        return Double.NaN;
    }

    /** {@link #check} on a solved .ork, printed to the log; null (and a line in the log) if it can't be flown. */
    public static Check report(File ork, ArcScore.Targets targets) {
        if (ork == null || !ork.isFile() || Thread.currentThread().isInterrupted()) return null;
        try {
            Check c = check(new SimRunner(ork), targets);
            if (c != null) System.out.println(c.text());
            return c;
        } catch (Exception e) {
            System.out.println("Late-March check skipped: " + e.getMessage());
            return null;
        }
    }
}
