package com.arc.sim;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * American Rocketry Challenge scoring and its spread.
 *
 * <p>Score of one flight (lower is better): |apogee - target| in feet, plus 4 points per second the flight time falls
 * outside the duration window. 2027: 800 ft, 37 to 40 s (qualification), so a 812 ft, 41.5 s flight scores
 * 12 + 4 x 1.5 = 18.
 *
 * <p>The spread re-flies one design several times with different wind-gust draws and the average wind scaled by a
 * normal factor (sd {@link #WIND_SD}, clipped at 2 sd), which is how much a launch-day reading typically misses the
 * wind the rocket actually meets. The +/- is one standard deviation of the score across those flights.
 */
public final class ArcScore {

    public static final double FT = 0.3048;
    /** 2027 qualification targets. */
    public static final double TARGET_FT_2027 = 800, TIME_MIN_2027 = 37, TIME_MAX_2027 = 40;
    /** Relative sd of the average wind between flights of a spread. */
    public static final double WIND_SD = 0.10;
    /** Flights per spread by default. */
    public static final int DEFAULT_FLIGHTS = 12;

    private ArcScore() {
    }

    public static double score(double apogeeM, double timeS, double targetFt, double timeMinS, double timeMaxS) {
        if (Double.isNaN(apogeeM) || Double.isNaN(timeS)) return Double.NaN;
        double alt = Math.abs(apogeeM / FT - targetFt);
        double outside = timeS < timeMinS ? timeMinS - timeS : timeS > timeMaxS ? timeS - timeMaxS : 0;
        return alt + 4 * outside;
    }

    /** Targets to score against; engines pass their own (converted to feet and a window). */
    public record Targets(double targetFt, double timeMinS, double timeMaxS) {
        public static Targets arc2027() {
            return new Targets(TARGET_FT_2027, TIME_MIN_2027, TIME_MAX_2027);
        }

        /** From an apogee target in metres and a time centre +/- half-width. */
        public static Targets of(double apogeeM, double timeMinS, double timeMaxS) {
            return new Targets(apogeeM / FT, Math.min(timeMinS, timeMaxS), Math.max(timeMinS, timeMaxS));
        }

        public double score(double apogeeM, double timeS) {
            return ArcScore.score(apogeeM, timeS, targetFt, timeMinS, timeMaxS);
        }
    }

    /** Flies the design once with this seed and the average wind multiplied by {@code windScale}. */
    @FunctionalInterface
    public interface Flyer {
        SimRunner.FlightResult fly(long seed, double windScale) throws Exception;
    }

    /** Copy of an environment with the average wind (and its stated sd) scaled. */
    public static EnvironmentPoint scaled(EnvironmentPoint e, double windScale) {
        return new EnvironmentPoint(Math.max(0, e.windSpeedAvgMs * windScale), Math.max(0, e.windSpeedStdDevMs * windScale),
                e.turbulenceIntensity, e.windDirectionDeg, e.temperatureC, e.pressureMbar, e.rodAngleDeg, e.site);
    }

    /** Wind factors for a spread: deterministic for a base seed, so the same design gets the same +/- every time. */
    public static double[] windScales(int n, long baseSeed) {
        Random r = new Random(baseSeed * 0x9E3779B97F4A7C15L + 17);
        double[] out = new double[n];
        for (int i = 0; i < n; i++) out[i] = 1 + WIND_SD * Math.max(-2, Math.min(2, r.nextGaussian()));
        return out;
    }

    public static final class Spread {
        public final int flights, failed;
        public final double apogeeMeanM, apogeeSdM, timeMeanS, timeSdS, scoreMean, scoreSd, scoreP10, scoreP90, inWindow;

        Spread(int flights, int failed, double apogeeMeanM, double apogeeSdM, double timeMeanS, double timeSdS,
               double scoreMean, double scoreSd, double scoreP10, double scoreP90, double inWindow) {
            this.flights = flights;
            this.failed = failed;
            this.apogeeMeanM = apogeeMeanM;
            this.apogeeSdM = apogeeSdM;
            this.timeMeanS = timeMeanS;
            this.timeSdS = timeSdS;
            this.scoreMean = scoreMean;
            this.scoreSd = scoreSd;
            this.scoreP10 = scoreP10;
            this.scoreP90 = scoreP90;
            this.inWindow = inWindow;
        }

        /** "18.2 +/- 6.4" */
        public String text() {
            return Double.isNaN(scoreMean) ? "-" : String.format("%.1f +/- %.1f", scoreMean, scoreSd);
        }

        @Override
        public String toString() {
            return String.format("ARC score %s (%d flights, 10-90%%: %.1f-%.1f), apogee %.1f +/- %.1f ft, time %.2f +/- %.2f s, "
                    + "%.0f%% inside the time window", text(), flights - failed, scoreP10, scoreP90, apogeeMeanM / FT,
                    apogeeSdM / FT, timeMeanS, timeSdS, inWindow * 100);
        }
    }

    /** Flies {@code n} times and summarises. Stops early (with what it has) when the thread is interrupted. */
    public static Spread spread(Flyer flyer, int n, long baseSeed, Targets t) throws Exception {
        double[] scales = windScales(n, baseSeed);
        List<double[]> ok = new ArrayList<>();
        int failed = 0;
        for (int i = 0; i < n; i++) {
            if (Thread.currentThread().isInterrupted()) break;
            SimRunner.FlightResult r = flyer.fly(baseSeed + 1000L * (i + 1), scales[i]);
            if (r == null || !r.ok) {
                failed++;
                continue;
            }
            ok.add(new double[]{r.apogeeM, r.flightTimeS, t.score(r.apogeeM, r.flightTimeS)});
        }
        return summarise(ok, failed, t);
    }

    static Spread summarise(List<double[]> flights, int failed, Targets t) {
        int n = flights.size();
        if (n == 0) return new Spread(failed, failed, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                Double.NaN, Double.NaN, Double.NaN);
        double[] a = new double[n], tm = new double[n], s = new double[n];
        int inside = 0;
        for (int i = 0; i < n; i++) {
            a[i] = flights.get(i)[0];
            tm[i] = flights.get(i)[1];
            s[i] = flights.get(i)[2];
            if (tm[i] >= t.timeMinS() && tm[i] <= t.timeMaxS()) inside++;
        }
        double[] sorted = s.clone();
        Arrays.sort(sorted);
        return new Spread(n + failed, failed, mean(a), sd(a), mean(tm), sd(tm), mean(s), sd(s), pct(sorted, 0.1), pct(sorted, 0.9),
                inside / (double) n);
    }

    static double mean(double[] v) {
        double m = 0;
        for (double x : v) m += x;
        return m / v.length;
    }

    static double sd(double[] v) {
        if (v.length < 2) return 0;
        double m = mean(v), ss = 0;
        for (double x : v) ss += (x - m) * (x - m);
        return Math.sqrt(ss / (v.length - 1));
    }

    static double pct(double[] sorted, double p) {
        double idx = p * (sorted.length - 1);
        int lo = (int) Math.floor(idx), hi = (int) Math.ceil(idx);
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (idx - lo);
    }
}
