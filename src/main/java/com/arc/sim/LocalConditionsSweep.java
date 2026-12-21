package com.arc.sim;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import java.util.Random;

public class LocalConditionsSweep {

    private static final double WIND_SPREAD_SIGMA_MULT = 2.0;
    private static final double WIND_DIR_SPREAD_DEG = 20.0;
    private static final double TEMP_SPREAD_C = 3.0;
    private static final double PRESSURE_SPREAD_MBAR = 5.0;
    private static final double APOGEE_TOLERANCE_M = 0.1;
    private static final double TIME_TOLERANCE_S = 0.2;
    /** ARC scores a 3 s duration window (2027: 37-40 s) around the time target. */
    private static final double ARC_HALF_WINDOW_S = 1.5;

    public static File run(SimRunner runner, LaunchSite site,
                            double centerWindAvgMs, double windStdDevMs, double turbulencePct, double centerWindDirDeg,
                            double centerTempC, double centerPressureMbar,
                            double targetApogeeM, double targetTimeCenterS,
                            int sampleCount, File orkFile, File outDir,
                            ProgressListener listener, LeaderboardListener leaderboardListener) throws Exception {
        return run(runner, site, centerWindAvgMs, windStdDevMs, turbulencePct, centerWindDirDeg, centerTempC, centerPressureMbar,
                targetApogeeM, targetTimeCenterS, sampleCount, orkFile, outDir, listener, leaderboardListener, true);
    }

    /** {@code varyBuild}: each sample also draws its own motor, mass, CG, parachute Cd and rod tilt ({@link Variation}). */
    public static File run(SimRunner runner, LaunchSite site,
                            double centerWindAvgMs, double windStdDevMs, double turbulencePct, double centerWindDirDeg,
                            double centerTempC, double centerPressureMbar,
                            double targetApogeeM, double targetTimeCenterS,
                            int sampleCount, File orkFile, File outDir,
                            ProgressListener listener, LeaderboardListener leaderboardListener, boolean varyBuild) throws Exception {
        File outFile = OutputNaming.uniqueFile(orkFile, outDir, "localweather", "xlsx");
        Random rng = new Random();
        EtaTracker eta = new EtaTracker(sampleCount);
        ArcScore.Targets arc = ArcScore.Targets.of(targetApogeeM, targetTimeCenterS - ARC_HALF_WINDOW_S, targetTimeCenterS + ARC_HALF_WINDOW_S);
        TopNLeaderboard leaderboard = new TopNLeaderboard(10).arcTargets(arc);
        List<double[]> scored = new java.util.ArrayList<>();
        int failedSamples = 0;

        double windLo = Math.max(0.0, centerWindAvgMs - WIND_SPREAD_SIGMA_MULT * windStdDevMs);
        double windHi = centerWindAvgMs + WIND_SPREAD_SIGMA_MULT * windStdDevMs;

        try (SXSSFWorkbook wb = new SXSSFWorkbook(100)) {
            SXSSFSheet dataSheet = wb.createSheet("Runs");
            writeHeader(dataSheet);

            double[] apogees = new double[sampleCount];
            double[] times = new double[sampleCount];

            // The weather draws come first, in the order a one-at-a-time loop would make them; the flights then
            // run on every allowed core and come back in that same order.
            double[] wAvg = new double[sampleCount], wDir = new double[sampleCount], tC = new double[sampleCount],
                    pMbar = new double[sampleCount];
            long[] seeds = new long[sampleCount];
            EnvironmentPoint[] envs = new EnvironmentPoint[sampleCount];
            for (int i = 0; i < sampleCount; i++) {
                wAvg[i] = Distributions.gaussianClipped(rng, centerWindAvgMs, windStdDevMs, 0.0, Double.MAX_VALUE);
                wDir[i] = wrap360(Distributions.gaussian(rng, centerWindDirDeg, WIND_DIR_SPREAD_DEG / 2.0));
                tC[i] = Distributions.gaussian(rng, centerTempC, TEMP_SPREAD_C / 2.0);
                pMbar[i] = Distributions.gaussian(rng, centerPressureMbar, PRESSURE_SPREAD_MBAR / 2.0);
                envs[i] = new EnvironmentPoint(wAvg[i], windStdDevMs, turbulencePct / 100.0, wDir[i], tC[i], pMbar[i], site);
                // Each sample gets its own gust realisation; a shared seed would make all samples see the same gusts.
                seeds[i] = rng.nextLong();
            }
            // Build and motor differences come from their own stream, so the weather draws are the same either way.
            Variation[] vars = new Variation[sampleCount];
            if (varyBuild) {
                Random vr = new Random(rng.nextLong());
                for (int i = 0; i < sampleCount; i++) vars[i] = Variation.draw(vr);
            }
            int[] rowNum = {1};
            int[] meetsBothCount = {0};
            int[] failed = {0};
            boolean finished = ParallelRuns.run(runner, sampleCount, (r, i) -> r.run(envs[i], seeds[i], vars[i]), (i, r) -> {
                double windAvg = wAvg[i], windDir = wDir[i], temp = tC[i], pressure = pMbar[i];
                EnvironmentPoint env = envs[i];
                Row row = dataSheet.createRow(rowNum[0]++);
                row.createCell(0).setCellValue(windAvg);
                row.createCell(1).setCellValue(windDir);
                row.createCell(2).setCellValue(temp);
                row.createCell(3).setCellValue(pressure);
                if (vars[i] != null) {
                    row.createCell(9).setCellValue(100 * (vars[i].impulse - 1));
                    row.createCell(10).setCellValue(100 * (vars[i].dryMass - 1));
                    row.createCell(11).setCellValue(1000 * vars[i].cgShiftM);
                    row.createCell(12).setCellValue(100 * (vars[i].chuteCd - 1));
                    row.createCell(13).setCellValue(vars[i].rodTiltDeg);
                }
                if (r.ok) {
                    boolean meetsApogee = Math.abs(r.apogeeM - targetApogeeM) <= APOGEE_TOLERANCE_M;
                    boolean meetsTime = Math.abs(r.flightTimeS - targetTimeCenterS) <= TIME_TOLERANCE_S;
                    row.createCell(4).setCellValue(r.apogeeM);
                    row.createCell(5).setCellValue(r.flightTimeS);
                    row.createCell(6).setCellValue(meetsApogee);
                    row.createCell(7).setCellValue(meetsTime);
                    row.createCell(8).setCellValue(meetsApogee && meetsTime);
                    if (meetsApogee && meetsTime) meetsBothCount[0]++;
                    apogees[i] = r.apogeeM;
                    times[i] = r.flightTimeS;

                    double apogeeErrNorm = Math.abs(r.apogeeM - targetApogeeM) / Math.max(APOGEE_TOLERANCE_M, 1e-9);
                    double timeErrNorm = Math.abs(r.flightTimeS - targetTimeCenterS) / Math.max(TIME_TOLERANCE_S, 1e-9);
                    double combinedErr = apogeeErrNorm + timeErrNorm;
                    String detail = String.format("wind %.2f m/s @%.0f deg, %.1f C, %.0f mbar", windAvg, windDir, temp, pressure);
                    scored.add(new double[]{r.apogeeM, r.flightTimeS, arc.score(r.apogeeM, r.flightTimeS)});
                    if (leaderboard.offer(combinedErr, r.apogeeM, r.flightTimeS, detail, env)) {
                        leaderboardListener.onUpdate(leaderboard.snapshot());
                    }
                } else {
                    row.createCell(4).setCellValue("ERROR");
                    row.createCell(5).setCellValue(r.error == null ? "" : r.error);
                    apogees[i] = Double.NaN;
                    times[i] = Double.NaN;
                    failed[0]++;
                }

                if (i % 100 == 0 || i == sampleCount - 1) {
                    listener.onProgress(i + 1, sampleCount, eta.etaSeconds(i + 1));
                }
            });
            if (!finished) {
                System.out.println("Cancelled during the local-conditions samples -- no output file written.");
                return null;
            }
            failedSamples = failed[0];
            int meetsBothTotal = meetsBothCount[0];

            ArcScore.Spread all = ArcScore.summarise(scored, failedSamples, arc);
            System.out.println("Across today's weather (" + sampleCount + " samples): " + all);
            leaderboard.spreadPass(5, ArcScore.DEFAULT_FLIGHTS, key -> (seed, scale) ->
                    runner.run(ArcScore.scaled((EnvironmentPoint) key, scale), seed), leaderboardListener);

            writeSummarySheet(wb, sampleCount, meetsBothTotal, apogees, times, targetApogeeM, targetTimeCenterS,
                    centerWindAvgMs, windStdDevMs, windLo, windHi);

            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                wb.write(fos);
            }
            wb.dispose();
        } finally {
            // The runner is reused by the caller afterwards, where a repeatable objective matters more than random gusts.
            runner.setSeed(SimRunner.DEFAULT_SEED);
        }

        System.out.println("Wrote " + sampleCount + " local-conditions samples to " + outFile.getAbsolutePath());
        return outFile;
    }

    private static void writeHeader(Sheet sheet) {
        Row header = sheet.createRow(0);
        String[] cols = {"wind_avg_ms", "wind_dir_deg", "temp_c", "pressure_mbar",
                "apogee_m", "flight_time_s", "meets_apogee", "meets_time", "meets_both",
                "motor_impulse_pct", "dry_mass_pct", "cg_shift_mm", "chute_cd_pct", "rod_tilt_deg"};
        for (int i = 0; i < cols.length; i++) header.createCell(i).setCellValue(cols[i]);
    }

    private static void writeSummarySheet(SXSSFWorkbook wb, int n, int meetsBoth, double[] apogees, double[] times,
                                           double targetApogeeM, double targetTimeCenterS,
                                           double centerWindAvgMs, double windStdDevMs, double windLo, double windHi) {
        Sheet summary = wb.createSheet("Summary");
        int r = 0;
        summary.createRow(r++).createCell(0).setCellValue("Build and motor spread (1 sd, when on): impulse 3%, dry mass 1%, CG 3 mm, parachute Cd 5%, rod tilt 1 deg");
        summary.createRow(r++).createCell(0).setCellValue("Center wind speed (m/s, from pulled weather)");
        summary.getRow(r - 1).createCell(1).setCellValue(centerWindAvgMs);
        summary.createRow(r++).createCell(0).setCellValue("Wind std dev used (m/s)");
        summary.getRow(r - 1).createCell(1).setCellValue(windStdDevMs);
        summary.createRow(r++).createCell(0).setCellValue("Sampled wind speed range (m/s)");
        summary.getRow(r - 1).createCell(1).setCellValue(windLo + " - " + windHi);
        summary.createRow(r++).createCell(0).setCellValue("Total samples");
        summary.getRow(r - 1).createCell(1).setCellValue(n);
        summary.createRow(r++).createCell(0).setCellValue("Runs meeting BOTH targets (apogee " + targetApogeeM +
                "m +/- " + APOGEE_TOLERANCE_M + "m, time " + targetTimeCenterS + "s +/- " + TIME_TOLERANCE_S + "s)");
        summary.getRow(r - 1).createCell(1).setCellValue(meetsBoth);
        summary.createRow(r++).createCell(0).setCellValue("Success rate");
        summary.getRow(r - 1).createCell(1).setCellValue((double) meetsBoth / n);
        summary.createRow(r++).createCell(0).setCellValue("Mean apogee (m)");
        summary.getRow(r - 1).createCell(1).setCellValue(mean(apogees));
        summary.createRow(r++).createCell(0).setCellValue("Std dev apogee (m)");
        summary.getRow(r - 1).createCell(1).setCellValue(stddev(apogees));
        summary.createRow(r++).createCell(0).setCellValue("Mean flight time (s)");
        summary.getRow(r - 1).createCell(1).setCellValue(mean(times));
        summary.createRow(r++).createCell(0).setCellValue("Std dev flight time (s)");
        summary.getRow(r - 1).createCell(1).setCellValue(stddev(times));
    }

    private static double wrap360(double deg) {
        double d = deg % 360.0;
        return d < 0 ? d + 360.0 : d;
    }

    private static double mean(double[] vals) {
        double sum = 0; int n = 0;
        for (double v : vals) if (!Double.isNaN(v)) { sum += v; n++; }
        return n == 0 ? Double.NaN : sum / n;
    }

    private static double stddev(double[] vals) {
        double m = mean(vals);
        double sumSq = 0; int n = 0;
        for (double v : vals) if (!Double.isNaN(v)) { sumSq += (v - m) * (v - m); n++; }
        return n < 2 ? Double.NaN : Math.sqrt(sumSq / (n - 1));
    }
}

