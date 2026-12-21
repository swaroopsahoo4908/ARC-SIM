package com.arc.sim.web;

import com.arc.sim.ArcScore;
import com.arc.sim.FlightLog;
import com.arc.sim.lib.Json;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Launch Day's model scorecard: each saved prediction, the flight's real apogee and time once entered (typed in or read
 * from an altimeter log), and per rocket how far off the model runs on average (its bias) and how much the miss
 * scatters. A steady bias over a season says the file needs fixing (or a flight-log calibration); a large scatter with
 * no bias is the weather and the motors.
 */
final class Scorecard {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Object LOCK = new Object();

    private final File file;

    Scorecard(File file) {
        this.file = file;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> load() {
        try {
            if (!file.isFile()) return new ArrayList<>();
            Object o = Json.parse(Files.readString(file.toPath(), StandardCharsets.UTF_8));
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object e : (List<Object>) Json.obj(o).getOrDefault("entries", List.of())) out.add(Json.obj(e));
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private void save(List<Map<String, Object>> entries) throws IOException {
        File tmp = new File(file.getPath() + ".tmp");
        Files.writeString(tmp.toPath(), Json.write(Json.map("entries", entries)), StandardCharsets.UTF_8);
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Saves a Launch Day prediction (the request's {@code prediction} map: rocket, motor, site, apogeeFt, apogeeSdFt, timeS, timeSdS...). */
    Map<String, Object> add(Map<String, Object> b) throws IOException {
        Map<String, Object> p = Json.obj(b.get("prediction"));
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("id", UUID.randomUUID().toString().substring(0, 8));
        e.put("when", LocalDateTime.now().format(WHEN));
        for (String k : List.of("rocket", "motor", "site", "conditions", "ballast")) e.put(k, Json.str(p, k, ""));
        for (String k : List.of("apogeeFt", "apogeeSdFt", "timeS", "timeSdS", "score", "targetFt")) e.put(k, num(p, k));
        e.put("actualApogeeFt", null);
        e.put("actualTimeS", null);
        synchronized (LOCK) {
            List<Map<String, Object>> all = load();
            all.add(e);
            while (all.size() > 500) all.remove(0);
            save(all);
        }
        return e;
    }

    /** Enters the flight: {@code apogeeFt}/{@code timeS} typed in, or {@code logName}+{@code logText} from an altimeter. */
    Map<String, Object> actual(Map<String, Object> b) throws IOException {
        String id = Json.str(b, "id", "");
        Double ap = num(b, "apogeeFt"), t = num(b, "timeS");
        String from = "typed in";
        String logText = Json.str(b, "logText", "");
        if (!logText.isBlank()) {
            if (logText.length() > 20_000_000) throw new WebServer.HttpError(400, "That log is over 20 MB.");
            FlightLog log;
            try {
                log = FlightLog.parse(Json.str(b, "logName", "log.csv"), logText);
                log.analyse(log.detected, null);
            } catch (IllegalArgumentException | IllegalStateException ex) {
                throw new WebServer.HttpError(400, "Couldn't read that log: " + ex.getMessage());
            }
            if (Double.isNaN(log.apogeeM)) throw new WebServer.HttpError(400, "No apogee found in that log.");
            ap = log.apogeeM / ArcScore.FT;
            double ft = !Double.isNaN(log.flightTimeS) ? log.flightTimeS : log.flightTimeEstimatedS;
            if (!Double.isNaN(ft)) t = ft;
            from = Json.str(b, "logName", "altimeter log") + (Double.isNaN(log.flightTimeS) && !Double.isNaN(log.flightTimeEstimatedS) ? " (time extrapolated)" : "");
        }
        synchronized (LOCK) {
            List<Map<String, Object>> all = load();
            for (Map<String, Object> e : all) {
                if (id.equals(e.get("id"))) {
                    e.put("actualApogeeFt", ap);
                    e.put("actualTimeS", t);
                    e.put("actualFrom", ap == null && t == null ? null : from);
                    save(all);
                    return e;
                }
            }
        }
        throw new WebServer.HttpError(404, "No scorecard entry " + id);
    }

    void delete(String id) throws IOException {
        synchronized (LOCK) {
            List<Map<String, Object>> all = load();
            if (all.removeIf(e -> id.equals(e.get("id")))) save(all);
        }
    }

    /** Every entry, newest first, and per rocket: flights scored, mean miss (bias) and its spread, apogee and time. */
    Map<String, Object> list() {
        List<Map<String, Object>> all;
        synchronized (LOCK) {
            all = load();
        }
        Map<String, double[][]> per = new LinkedHashMap<>();
        for (Map<String, Object> e : all) {
            Double pa = num(e, "apogeeFt"), aa = num(e, "actualApogeeFt"), pt = num(e, "timeS"), at = num(e, "actualTimeS");
            Double sd = num(e, "apogeeSdFt");
            if (pa != null && aa != null) {
                e.put("apogeeErrFt", aa - pa);
                e.put("apogeeErrPct", 100 * (aa - pa) / pa);
                if (sd != null && sd > 0) e.put("withinSd", Math.abs(aa - pa) <= sd);
            }
            if (pt != null && at != null) e.put("timeErrS", at - pt);
            String rocket = String.valueOf(e.getOrDefault("rocket", ""));
            double[][] s = per.computeIfAbsent(rocket, k -> new double[4][3]);
            Double ea = (Double) e.get("apogeeErrFt"), ep = (Double) e.get("apogeeErrPct"), et = (Double) e.get("timeErrS");
            add(s[0], ea);
            add(s[1], ep);
            add(s[2], et);
            if (e.get("withinSd") instanceof Boolean w) add(s[3], w ? 1.0 : 0.0);
        }
        List<Object> rockets = new ArrayList<>();
        for (Map.Entry<String, double[][]> r : per.entrySet()) {
            double[][] s = r.getValue();
            if (s[0][0] == 0 && s[2][0] == 0) continue;
            rockets.add(Json.map("rocket", r.getKey(), "flights", (int) Math.max(s[0][0], s[2][0]),
                    "apogeeBiasFt", mean(s[0]), "apogeeSpreadFt", sd(s[0]), "apogeeBiasPct", mean(s[1]),
                    "timeBiasS", mean(s[2]), "timeSpreadS", sd(s[2]), "withinSdShare", mean(s[3])));
        }
        List<Object> entries = new ArrayList<>(all);
        java.util.Collections.reverse(entries);
        return Json.map("entries", entries, "rockets", rockets);
    }

    private static void add(double[] s, Double v) {
        if (v == null || v.isNaN()) return;
        s[0]++;
        s[1] += v;
        s[2] += v * v;
    }

    private static Double mean(double[] s) {
        return s[0] == 0 ? null : s[1] / s[0];
    }

    private static Double sd(double[] s) {
        if (s[0] < 2) return null;
        double m = s[1] / s[0];
        return Math.sqrt(Math.max(0, (s[2] - s[0] * m * m) / (s[0] - 1)));
    }

    private static Double num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s && !s.isBlank()) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
