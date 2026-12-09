package com.arc.sim;

public class LeaderboardRow {
    public final int rank;
    public final double score;
    public final double apogeeM;
    public final double flightTimeS;
    public final String detail;
    /** ARC score of this row's own flight against the run's targets (NaN when the run has none). */
    public final double arcScore;
    /** Mean and sd of the ARC score over a re-flight spread; NaN until the spread pass reaches this row. */
    public final double arcMean, arcSd;
    public final int arcFlights;

    public LeaderboardRow(int rank, double score, double apogeeM, double flightTimeS, String detail) {
        this(rank, score, apogeeM, flightTimeS, detail, Double.NaN, Double.NaN, Double.NaN, 0);
    }

    public LeaderboardRow(int rank, double score, double apogeeM, double flightTimeS, String detail,
                          double arcScore, double arcMean, double arcSd, int arcFlights) {
        this.rank = rank;
        this.score = score;
        this.apogeeM = apogeeM;
        this.flightTimeS = flightTimeS;
        this.detail = detail;
        this.arcScore = arcScore;
        this.arcMean = arcMean;
        this.arcSd = arcSd;
        this.arcFlights = arcFlights;
    }

    /** "18.2 +/- 6.4" once spread, "18.2" (this flight) before, "" without targets. */
    public String arcText() {
        if (!Double.isNaN(arcMean)) return String.format("%.1f +/- %.1f", arcMean, arcSd);
        return Double.isNaN(arcScore) ? "" : String.format("%.1f", arcScore);
    }
}
