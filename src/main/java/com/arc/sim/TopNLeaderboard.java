package com.arc.sim;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

/**
 * The best N results of a run, lowest error first. Each row can carry a key (what's needed to fly that row again), so
 * that at the end of a run {@link #spreadPass} re-flies the top rows and turns their ARC score into a mean +/- sd.
 */
public class TopNLeaderboard {

    private static final class Row {
        final double score, apogeeM, timeS;
        final String detail;
        final Object key;
        ArcScore.Spread spread;

        Row(double score, double apogeeM, double timeS, String detail, Object key) {
            this.score = score;
            this.apogeeM = apogeeM;
            this.timeS = timeS;
            this.detail = detail;
            this.key = key;
        }
    }

    private final int capacity;
    private final List<Row> rows = new ArrayList<>();
    private volatile ArcScore.Targets targets;

    public TopNLeaderboard(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    /** Targets the rows' ARC scores are computed against. */
    public TopNLeaderboard arcTargets(ArcScore.Targets t) {
        this.targets = t;
        return this;
    }

    public synchronized boolean offer(double score, double apogeeM, double flightTimeS, String detail) {
        return offer(score, apogeeM, flightTimeS, detail, null);
    }

    public synchronized boolean offer(double score, double apogeeM, double flightTimeS, String detail, Object key) {
        if (Double.isNaN(score) || Double.isInfinite(score)) return false;
        Row r = new Row(score, apogeeM, flightTimeS, detail, key);
        if (rows.size() < capacity) {
            rows.add(r);
            sort();
            return true;
        }
        if (score < rows.get(rows.size() - 1).score) {
            rows.set(rows.size() - 1, r);
            sort();
            return true;
        }
        return false;
    }

    private void sort() {
        rows.sort((a, b) -> Double.compare(a.score, b.score));
    }

    public synchronized List<LeaderboardRow> snapshot() {
        List<LeaderboardRow> out = new ArrayList<>();
        ArcScore.Targets t = targets;
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            double arc = t == null ? Double.NaN : t.score(r.apogeeM, r.timeS);
            double mean = r.spread == null ? Double.NaN : r.spread.scoreMean;
            double sd = r.spread == null ? Double.NaN : r.spread.scoreSd;
            out.add(new LeaderboardRow(i + 1, r.score, r.apogeeM, r.timeS, r.detail, arc, mean, sd,
                    r.spread == null ? 0 : r.spread.flights - r.spread.failed));
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized boolean isEmpty() {
        return rows.isEmpty();
    }

    /**
     * Re-flies the top {@code topRows} rows that carry a key, {@code flights} times each, and stores the ARC score
     * spread on each. The listener hears about every finished row. Stops quietly when the thread is interrupted.
     *
     * @param flyerFor turns a row key into something that flies that row (may be null to skip a row)
     */
    public void spreadPass(int topRows, int flights, Function<Object, ArcScore.Flyer> flyerFor, LeaderboardListener listener) {
        ArcScore.Targets t = targets;
        if (t == null) return;
        List<Row> todo;
        synchronized (this) {
            todo = new ArrayList<>(rows.subList(0, Math.min(topRows, rows.size())));
        }
        int done = 0;
        for (Row r : todo) {
            if (Thread.currentThread().isInterrupted()) break;
            if (r.key == null) continue;
            try {
                ArcScore.Flyer f = flyerFor.apply(r.key);
                if (f == null) continue;
                ArcScore.Spread s = ArcScore.spread(f, flights, 1L + (r.detail == null ? 0 : r.detail.hashCode()), t);
                synchronized (this) {
                    r.spread = s;
                }
                done++;
                if (listener != null) listener.onUpdate(snapshot());
            } catch (Exception e) {
                System.out.println("ARC score spread skipped for one row: " + e.getMessage());
            }
        }
        if (done > 0) System.out.printf("ARC score +/- from %d re-flights of each of the top %d rows (gust draws, wind +/-%.0f%%).%n",
                flights, done, ArcScore.WIND_SD * 100);
    }
}
