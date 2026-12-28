package com.arc.sim;

import com.arc.sim.lib.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Surface weather at a site for one hour: Open-Meteo's forecast (no key) up to {@link #DAYS} days out, else the usual
 * weather there for that month and hour, from {@code /weather/typical.csv} in the jar, which needs no internet.
 */
public final class Forecast {

    /** How far ahead Open-Meteo's forecast goes. */
    public static final int DAYS = 15;
    private static final long CACHE_MS = 30 * 60 * 1000;
    private static final Map<String, Object[]> CACHE = new ConcurrentHashMap<>();

    /**
     * @param pressureMbar at the pad's own height
     * @param rainPct      chance of rain, NaN if not given
     * @param forecast     false = the usual weather for the month, not a forecast
     * @param note         why it isn't a forecast, or that another site stands in; null = nothing to say
     */
    public record Hour(LaunchSite site, LocalDateTime when, double windMs, double gustMs, double fromDeg, double tempC, double pressureMbar, double rainPct, boolean forecast, String note) {

        double gustSdMs() {
            return Math.max(0, gustMs - windMs) / LateMarch.GUST_SD;
        }

        /** {@code windMs} and {@code tempC} replace the hour's own unless NaN; the gusts keep their share of the wind. */
        public EnvironmentPoint env(double windMs, double tempC) {
            boolean own = Double.isNaN(windMs);
            double v = own ? this.windMs : windMs, share = this.windMs < 0.5 ? LateMarch.USUAL_TURBULENCE : Math.max(0.05, Math.min(LateMarch.MAX_TURBULENCE, gustSdMs() / this.windMs));
            double sd = own ? gustSdMs() : v * share;
            return new EnvironmentPoint(v, sd, share, fromDeg, Double.isNaN(tempC) ? this.tempC : tempC, pressureMbar, site);
        }
    }

    private Forecast() {
    }

    public static Hour at(LaunchSite site, LocalDateTime local) {
        LocalDateTime hour = local.truncatedTo(ChronoUnit.HOURS);
        long days = ChronoUnit.DAYS.between(java.time.LocalDate.now(), hour.toLocalDate());
        if (days < 0) return usual(site, hour, "That date has passed, so this is the usual weather for then.");
        if (days > DAYS) return usual(site, hour, "That is past the " + DAYS + "-day forecast, so this is the usual weather for then.");
        String key = String.format(Locale.ROOT, "%.3f,%.3f,%s", site.latitudeDeg, site.longitudeDeg, hour);
        Object[] hit = CACHE.get(key);
        if (hit != null && System.currentTimeMillis() - (Long) hit[0] < CACHE_MS) return (Hour) hit[1];
        try {
            String t = hour.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));
            String url = String.format(Locale.ROOT, "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&hourly=temperature_2m,surface_pressure,wind_speed_10m,"
                    + "wind_gusts_10m,wind_direction_10m,precipitation_probability&wind_speed_unit=ms&timezone=auto&start_hour=%s&end_hour=%s", site.latitudeDeg, site.longitudeDeg, t, t);
            HttpResponse<String> r = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build()
                    .send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(12)).GET().build(), HttpResponse.BodyHandlers.ofString());
            Hour h = r.statusCode() == 200 ? parse(r.body(), site, hour) : null;
            if (h != null) {
                CACHE.put(key, new Object[]{System.currentTimeMillis(), h});
                return h;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // no internet: the usual weather below
        }
        return usual(site, hour, "I couldn't get the forecast, so this is the usual weather for then.");
    }

    /** The first hour of an Open-Meteo answer, or null when it lacks the wind, temperature or pressure. */
    static Hour parse(String body, LaunchSite site, LocalDateTime when) {
        Map<String, Object> m = Json.obj(Json.obj(Json.parse(body)).get("hourly"));
        double wind = first(m, "wind_speed_10m"), gust = first(m, "wind_gusts_10m"), from = first(m, "wind_direction_10m"), t = first(m, "temperature_2m"), p = first(m, "surface_pressure");
        if (Double.isNaN(wind) || Double.isNaN(t) || Double.isNaN(p)) return null;
        return new Hour(site, when, wind, Double.isNaN(gust) ? wind * 1.5 : Math.max(wind, gust), Double.isNaN(from) ? 0 : from, t, p, first(m, "precipitation_probability"), true, null);
    }

    private static double first(Map<String, Object> m, String key) {
        return m.get(key) instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Number n ? n.doubleValue() : Double.NaN;
    }

    // ------------------------------------------------------------------ the usual weather

    private record Row(String site, int month, int hour, double[] v) {
    }

    private static List<Row> rows;

    private static synchronized List<Row> rows() {
        if (rows == null) {
            List<Row> l = new ArrayList<>();
            try (InputStream in = Forecast.class.getResourceAsStream("/weather/typical.csv")) {
                if (in == null) throw new IOException("not in the jar");
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                for (String line; (line = r.readLine()) != null; ) {
                    if (line.startsWith("#") || line.startsWith("site,") || line.isBlank()) continue;
                    String[] f = line.split(",");
                    double[] v = new double[5];
                    for (int i = 0; i < 5; i++) v[i] = Double.parseDouble(f[3 + i]);
                    l.add(new Row(f[0], Integer.parseInt(f[1]), Integer.parseInt(f[2]), v));
                }
            } catch (IOException e) {
                throw new IllegalStateException("Could not read the usual weather: " + e.getMessage(), e);
            }
            rows = List.copyOf(l);
        }
        return rows;
    }

    /** The median dry hour of that month there, between the two hours on file around it; the nearest site on file stands in for one that isn't. */
    static Hour usual(LaunchSite site, LocalDateTime when, String note) {
        LaunchSite at = null;
        double near = Double.MAX_VALUE;
        for (LaunchSite s : List.of(LaunchSite.SPAAR_LANCASTER, LaunchSite.MDRA_SOD_FARM, LaunchSite.MDRA_HIGGS_FARM)) {
            double d = Math.hypot(s.latitudeDeg - site.latitudeDeg, (s.longitudeDeg - site.longitudeDeg) * Math.cos(Math.toRadians(site.latitudeDeg)));
            if (d < near) {
                near = d;
                at = s;
            }
        }
        String id = at.id;
        List<Row> day = rows().stream().filter(r -> r.site.equals(id) && r.month == when.getMonthValue()).toList();
        Row a = day.get(0), b = a;
        for (Row r : day) {
            if (r.hour <= when.getHour()) a = r;
            b = r;
            if (r.hour >= when.getHour()) break;
        }
        if (when.getHour() < a.hour) b = a;
        double f = a.hour == b.hour ? 0 : (double) (when.getHour() - a.hour) / (b.hour - a.hour);
        double[] v = new double[4];
        for (int i = 0; i < 4; i++) v[i] = a.v[i] + (b.v[i] - a.v[i]) * f;
        // About 1 degree is 111 km: past that the numbers belong to somewhere else.
        String where = near < 1 ? note : (note == null ? "" : note + " ") + "I have none on file for " + site.label + ", so it's " + at.label + "'s.";
        return new Hour(site, when, v[2], v[3], (f < 0.5 ? a : b).v[4], v[0], v[1], Double.NaN, false, where);
    }
}
