package com.arc.sim;

import java.io.BufferedReader;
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
 * The weather designs are tuned for: the last twelve days of March at the SPAAR field in Lancaster, just before ARC's
 * qualification deadline (4 April 2027), at 2 pm unless another launch time is picked ({@link #HOURS}).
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

    /** Launch times on file, on the 24 h clock (EDT). */
    public static final int FIRST_HOUR = 7, LAST_HOUR = 18, HOUR = 14;
    public static final String LABEL = label(HOUR);

    public static String label(int hour) {
        return "Late March, " + clock(hour) + ", SPAAR Lancaster";
    }

    /** "2 pm" */
    public static String clock(int hour) {
        return (hour == 12 ? 12 : hour % 12) + (hour < 12 ? " am" : " pm");
    }

    /** The hour, or 2 pm when it isn't one on file. */
    public static int hour(double h) {
        return h >= FIRST_HOUR && h <= LAST_HOUR ? (int) h : HOUR;
    }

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

    /**
     * The other hours, from the same forecasts, 7 am to 6 pm: wind at each height = A + B x the 10 m wind. Before about
     * 10 am the ground layer is cut off from the wind above it, so a calm field says little about 800 ft: at 7 am the median
     * is 2 m/s at the ground and 8 m/s at 240 m. B, the part tied to the ground, also scales the gusts.
     */
    private static final double[] HOUR_HEIGHT_M = {10, 80, 240, 455, 675, 895};
    private static final double[][] HOUR_A = {
            {0, 2.96, 6.61, 8.17, 8.85, 9.45}, {0, 0.73, 4.03, 5.84, 7.02, 7.89}, {0, 0.01, 2.44, 4.89, 6.81, 8.22}, {0, -0.36, 0.62, 2.49, 4.32, 5.82},
            {0, -0.32, 0.59, 1.82, 3.50, 5.13}, {0, -0.41, 0.39, 1.39, 2.81, 4.31}, {0, -0.53, 0.19, 1.04, 2.20, 3.85}, {0, -0.58, 0.22, 0.85, 1.69, 3.07},
            {0, -0.62, 0.10, 0.62, 1.16, 2.28}, {0, -0.48, -0.01, 0.75, 1.67, 3.23}, {0, 0.05, 0.81, 1.44, 2.45, 4.00}, {0, 1.18, 2.02, 2.55, 3.64, 5.01}};
    private static final double[][] HOUR_B = {
            {1, 0.98, 0.64, 0.75, 0.92, 1.06}, {1, 1.29, 0.98, 1.00, 1.02, 1.07}, {1, 1.33, 1.09, 0.93, 0.79, 0.71}, {1, 1.36, 1.32, 1.19, 1.07, 0.99},
            {1, 1.33, 1.28, 1.23, 1.09, 0.96}, {1, 1.35, 1.31, 1.28, 1.16, 1.05}, {1, 1.36, 1.31, 1.30, 1.22, 1.08}, {1, 1.38, 1.34, 1.37, 1.33, 1.22},
            {1, 1.41, 1.37, 1.42, 1.43, 1.36}, {1, 1.43, 1.44, 1.45, 1.40, 1.27}, {1, 1.38, 1.35, 1.41, 1.36, 1.23}, {1, 1.39, 1.46, 1.63, 1.58, 1.47}};
    private static final double[][] HOUR_VEER = {
            {0, 3, 15, 23, 28, 36}, {0, 2, 5, 14, 21, 23}, {0, 1, 3, 7, 16, 20}, {0, 1, 3, 6, 10, 16}, {0, 1, 3, 4, 9, 11}, {0, 1, 3, 4, 5, 8},
            {0, 1, 2, 4, 6, 7}, {0, 1, 3, 5, 7, 9}, {0, 1, 3, 4, 6, 9}, {0, 2, 3, 4, 4, 7}, {0, 1, 2, 3, 4, 7}, {0, 2, 3, 5, 8, 10}};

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

    private static java.util.Map<Integer, List<Afternoon>> byHour;

    private LateMarch() {
    }

    /** Every 20 to 31 March on file at 2 pm. */
    public static List<Afternoon> all() {
        return all(HOUR);
    }

    public static synchronized List<Afternoon> all(int hour) {
        if (byHour == null) {
            java.util.Map<Integer, List<Afternoon>> m = new java.util.TreeMap<>();
            try (InputStream in = LateMarch.class.getResourceAsStream("/weather/late_march_lancaster.csv")) {
                if (in == null) throw new IOException("not in the jar");
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                for (String line; (line = r.readLine()) != null; ) {
                    if (line.isBlank() || !Character.isDigit(line.charAt(0))) continue;
                    String[] f = line.split(",");
                    double wind = d(f[4]);
                    double gust = f[5].isEmpty() ? wind + GUST_SD * Math.min(USUAL_TURBULENCE * wind, MAX_SD_NO_GUST_MS) : d(f[5]);
                    m.computeIfAbsent(Integer.parseInt(f[1]), k -> new ArrayList<>())
                            .add(new Afternoon(f[0], d(f[2]), d(f[3]), wind, gust, d(f[6]), f[7].equals("1")));
                }
            } catch (IOException e) {
                throw new IllegalStateException("Could not read the late-March weather: " + e.getMessage(), e);
            }
            m.replaceAll((k, v) -> List.copyOf(v));
            byHour = m;
        }
        return byHour.get(hour(hour));
    }

    private static double d(String s) {
        return Double.parseDouble(s);
    }

    public static List<Afternoon> flyable() {
        return flyable(HOUR);
    }

    public static List<Afternoon> flyable(int hour) {
        return all(hour).stream().filter(Afternoon::flyable).toList();
    }

    public static Afternoon typical() {
        return typical(HOUR);
    }

    /** The median flyable day at this hour, with the wind from its mean direction. */
    public static Afternoon typical(int hour) {
        List<Afternoon> f = flyable(hour);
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

    public static WindsAloft.Profile profile(int hour) {
        return hour(hour) == HOUR ? profile() : profile(hour, typical(hour));
    }

    /** Wind against height at this hour on a day with this surface wind. */
    static WindsAloft.Profile profile(int hour, Afternoon day) {
        int k = hour(hour);
        if (k == HOUR) return profile();
        k -= FIRST_HOUR;
        int n = HOUR_HEIGHT_M.length;
        double[] v = new double[n], from = new double[n];
        for (int i = 0; i < n; i++) {
            v[i] = Math.max(0, HOUR_A[k][i] + HOUR_B[k][i] * day.windMs);
            from[i] = (day.fromDeg + HOUR_VEER[k][i]) % 360;
        }
        return new WindsAloft.Profile(HOUR_HEIGHT_M.clone(), v, from, "late March, " + clock(hour) + ", fit to 2021 to 2026", HOUR_B[k].clone());
    }

    public static WeatherClient.Reading reading() {
        return reading(HOUR);
    }

    /** For Weather-Driven Design, which works from a weather reading. */
    public static WeatherClient.Reading reading(int hour) {
        Afternoon t = typical(hour);
        return new WeatherClient.Reading(label(hour), t.windMs, t.gustMs, t.fromDeg, t.tempC, t.pressureMbar,
                "median of " + flyable(hour).size() + " flyable days, 2007 to 2026", Instant.now());
    }

    /** How one design does over every flyable afternoon. */
    public static final class Check {
        public final int flights, failed;
        /** Static margin (cal) as it leaves the rail in calm air; NaN if it could not be read. */
        public double railMarginCal = Double.NaN;
        public int hour = HOUR;
        /** Mean score, with a failed flight counted as {@link #FAILED_SCORE}: what a flight on a day picked at random costs. */
        public final double scoreMean;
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
            double sum = failed * FAILED_SCORE;
            for (double x : score) sum += Math.min(x, FAILED_SCORE);
            scoreMean = sum / Math.max(1, flights + failed);
            scoreP50 = percentile(score, 0.5);
            scoreP90 = percentile(score, 0.9);
            inWindow = (double) in / flights;
        }

        public String text() {
            String margin = Double.isNaN(railMarginCal) ? "" : String.format(Locale.ROOT, " Static margin off the rail %.2f cal in calm air%s", railMarginCal,
                    railMarginCal < MIN_MARGIN_CAL - 0.02 ? ": under 1.0, so do not fly it without more nose weight or bigger fins." : ".");
            return String.format(Locale.ROOT, "Over %d real late-March days at %s in Lancaster (2007 to 2026): apogee %.0f ft (%.0f to %.0f on "
                            + "the middle 80%%), time %.1f s (%.1f to %.1f), %.0f%% inside the time window, ARC score %.0f (90%% of days under %.0f).",
                    flights, clock(hour), apogeeP50M / ArcScore.FT, apogeeP10M / ArcScore.FT, apogeeP90M / ArcScore.FT, timeP50S, timeP10S, timeP90S,
                    100 * inWindow, scoreP50, scoreP90) + margin;
        }
    }

    /** The score a crash or a failed flight counts as in {@link Check#scoreMean}. */
    public static final double FAILED_SCORE = 400;

    public static Check check(SimRunner runner, ArcScore.Targets targets) throws Exception {
        return check(runner, targets, HOUR, null);
    }

    /** One flight on this day at this hour, in its own wind aloft. */
    static SimRunner.FlightResult fly(SimRunner r, int hour, List<Afternoon> days, int i) {
        r.setWindsAloft(profile(hour, days.get(i)));
        return r.run(days.get(i).env(), 7000L + i);
    }

    /** Flies the runner's rocket on each flyable day at this hour (one gust draw each). Null when cancelled or nothing flew. */
    public static Check check(SimRunner runner, ArcScore.Targets targets, int hour, Runnable tick) throws Exception {
        List<Afternoon> days = flyable(hour);
        double[] apogee = new double[days.size()], time = new double[days.size()];
        int[] n = {0, 0};
        WindsAloft.Profile before = runner.windsAloft();
        try {
            boolean done = ParallelRuns.run(runner, days.size(), (r, i) -> fly(r, hour, days, i), (i, f) -> {
                if (tick != null) tick.run();
                if (f.ok && !Double.isNaN(f.apogeeM) && !Double.isNaN(f.flightTimeS)) {
                    apogee[n[0]] = f.apogeeM;
                    time[n[0]++] = f.flightTimeS;
                } else n[1]++;
            });
            if (!done || n[0] == 0) return null;
            Check c = new Check(Arrays.copyOf(apogee, n[0]), Arrays.copyOf(time, n[0]), n[1], targets);
            c.hour = hour(hour);
            runner.setWindsAloft(profile());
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
}
