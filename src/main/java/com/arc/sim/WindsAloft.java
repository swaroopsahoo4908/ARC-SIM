package com.arc.sim;

import com.arc.sim.lib.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Forecast winds aloft for a launch site and hour, from Open-Meteo's free forecast API (no key; non-commercial use):
 * wind speed and direction at 10, 80, 120 and 180 m above ground, and at the 1000-800 hPa pressure levels placed at
 * their forecast geopotential heights less the site's elevation. Flights then use this profile, scaled to the
 * surface wind they're given, in place of the old power-law guess above 10 m ({@link SimRunner#setWindsAloft}).
 */
public final class WindsAloft {

    public static final String SETTING = "weather.windsAloft";

    private static final String API = "https://api.open-meteo.com/v1/forecast";
    private static final int[] HEIGHTS = {10, 80, 120, 180};
    private static final int[] LEVELS = {1000, 975, 950, 925, 900, 850, 800};
    private static final Map<String, Object[]> CACHE = new ConcurrentHashMap<>();
    private static final long CACHE_MS = 30 * 60 * 1000;

    private WindsAloft() {
    }

    /** Whether flights use forecast winds aloft (on by default; Weather panel). */
    public static boolean enabled() {
        return Boolean.parseBoolean(AppConfig.get().getField(SETTING, "true"));
    }

    /** Wind speed (m/s) and the direction it blows from (deg) against height above ground (m), lowest first. */
    public static final class Profile implements java.io.Serializable {
        public final double[] heightM, speedMs, fromDeg;
        public final String when;
        /**
         * Gust sd at each height over the surface gust sd; null = gusts grow with the wind, which suits a mixed afternoon.
         * On a still morning the wind aloft is fast but smooth, so there it has to be given.
         */
        public final double[] gustRatio;

        public Profile(double[] heightM, double[] speedMs, double[] fromDeg, String when) {
            this(heightM, speedMs, fromDeg, when, null);
        }

        public Profile(double[] heightM, double[] speedMs, double[] fromDeg, String when, double[] gustRatio) {
            this.heightM = heightM;
            this.speedMs = speedMs;
            this.fromDeg = fromDeg;
            this.when = when;
            this.gustRatio = gustRatio;
        }

        double gustRatioAt(double z) {
            int n = heightM.length;
            if (z <= heightM[0]) return gustRatio[0];
            if (z >= heightM[n - 1]) return gustRatio[n - 1];
            int i = 1;
            while (heightM[i] < z) i++;
            return gustRatio[i - 1] + (gustRatio[i] - gustRatio[i - 1]) * (z - heightM[i - 1]) / (heightM[i] - heightM[i - 1]);
        }

        /** Speed and direction at height z, interpolated as a vector between levels (held beyond the ends). */
        public double[] at(double z) {
            int n = heightM.length;
            if (z <= heightM[0]) return new double[]{speedMs[0], fromDeg[0]};
            if (z >= heightM[n - 1]) return new double[]{speedMs[n - 1], fromDeg[n - 1]};
            int i = 1;
            while (heightM[i] < z) i++;
            double f = (z - heightM[i - 1]) / (heightM[i] - heightM[i - 1]);
            double ax = speedMs[i - 1] * Math.sin(Math.toRadians(fromDeg[i - 1])), ay = speedMs[i - 1] * Math.cos(Math.toRadians(fromDeg[i - 1]));
            double bx = speedMs[i] * Math.sin(Math.toRadians(fromDeg[i])), by = speedMs[i] * Math.cos(Math.toRadians(fromDeg[i]));
            double x = ax + (bx - ax) * f, y = ay + (by - ay) * f;
            double dir = Math.toDegrees(Math.atan2(x, y));
            return new double[]{Math.hypot(x, y), dir < 0 ? dir + 360 : dir};
        }

        public double surfaceSpeed() {
            return at(10)[0];
        }

        public double surfaceDir() {
            return at(10)[1];
        }

        public String describe() {
            StringBuilder b = new StringBuilder("Winds aloft (Open-Meteo, " + when + "):");
            for (int i = 0; i < heightM.length; i++) {
                b.append(String.format(Locale.ROOT, " %.0f m %.1f m/s from %.0f;", heightM[i], speedMs[i], fromDeg[i]));
            }
            return b.toString();
        }
    }

    private static final Map<String, Object[]> BY_SITE = new ConcurrentHashMap<>();
    private static final long REMEMBER_MS = 12L * 3600 * 1000;

    private static String siteKey(LaunchSite s) {
        return String.format(Locale.ROOT, "%.2f,%.2f", s.latitudeDeg, s.longitudeDeg);
    }

    /** The last profile fetched for this site (within 12 h), when winds aloft are on; else null (power law). */
    public static Profile forSite(LaunchSite s) {
        if (s == null || !enabled()) return null;
        Object[] v = BY_SITE.get(siteKey(s));
        if (v == null || System.currentTimeMillis() - (Long) v[0] > REMEMBER_MS) return null;
        return (Profile) v[1];
    }

    public static void remember(LaunchSite s, Profile p) {
        if (s != null && p != null) BY_SITE.put(siteKey(s), new Object[]{System.currentTimeMillis(), p});
    }

    /** Fetches (or reuses) the profile for the site and time, remembers it for the site's flights, and returns it. */
    public static Profile ensure(LaunchSite s, LocalDateTime local) {
        if (s == null || !enabled()) return null;
        Profile p = fetch(s.latitudeDeg, s.longitudeDeg, local);
        if (p != null) {
            remember(s, p);
            System.out.println(p.describe());
            return p;
        }
        System.out.println("Winds aloft: no forecast available, using the power-law profile above 10 m.");
        return forSite(s);
    }

    /** The forecast profile at the site for the given local time (null = now), or null if it can't be had. */
    public static Profile fetch(double lat, double lon, LocalDateTime local) {
        LocalDateTime hour = (local == null ? LocalDateTime.now() : local).withMinute(0).withSecond(0).withNano(0);
        String key = String.format(Locale.ROOT, "%.3f,%.3f,%s", lat, lon, hour);
        Object[] hit = CACHE.get(key);
        if (hit != null && System.currentTimeMillis() - (Long) hit[0] < CACHE_MS) return (Profile) hit[1];
        try {
            StringBuilder vars = new StringBuilder();
            for (int h : HEIGHTS) vars.append("wind_speed_").append(h).append("m,wind_direction_").append(h).append("m,");
            for (int p : LEVELS) vars.append("wind_speed_").append(p).append("hPa,wind_direction_").append(p)
                    .append("hPa,geopotential_height_").append(p).append("hPa,");
            String start = hour.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));
            String url = String.format(Locale.ROOT, "%s?latitude=%.4f&longitude=%.4f&hourly=%s&wind_speed_unit=ms&timezone=auto"
                    + "&start_hour=%s&end_hour=%s", API, lat, lon, vars.substring(0, vars.length() - 1), start, start);
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) return null;
            Profile p = parse(r.body(), start);
            if (p != null) CACHE.put(key, new Object[]{System.currentTimeMillis(), p});
            return p;
        } catch (Exception e) {
            return null;
        }
    }

    /** Builds the profile from an Open-Meteo response (first hour in it). */
    static Profile parse(String body, String when) {
        Map<String, Object> m = Json.obj(Json.parse(body));
        double elev = Json.num(m, "elevation", 0);
        Map<String, Object> h = Json.obj(m.get("hourly"));
        List<double[]> rows = new ArrayList<>();
        for (int z : HEIGHTS) {
            double s = first(h, "wind_speed_" + z + "m"), d = first(h, "wind_direction_" + z + "m");
            if (!Double.isNaN(s) && !Double.isNaN(d)) rows.add(new double[]{z, s, d});
        }
        double top = rows.isEmpty() ? 0 : rows.get(rows.size() - 1)[0];
        for (int p : LEVELS) {
            double s = first(h, "wind_speed_" + p + "hPa"), d = first(h, "wind_direction_" + p + "hPa");
            double z = first(h, "geopotential_height_" + p + "hPa") - elev;
            // Pressure levels below ground or under the 180 m level are left out; the near-ground levels cover them.
            if (Double.isNaN(s) || Double.isNaN(d) || Double.isNaN(z) || z <= top + 20) continue;
            rows.add(new double[]{z, s, d});
            top = z;
        }
        if (rows.size() < 2) return null;
        double[] hm = new double[rows.size()], sp = new double[rows.size()], dir = new double[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            hm[i] = rows.get(i)[0];
            sp[i] = rows.get(i)[1];
            dir[i] = rows.get(i)[2];
        }
        return new Profile(hm, sp, dir, when);
    }

    private static double first(Map<String, Object> hourly, String key) {
        Object v = hourly.get(key);
        if (v instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Number n) return n.doubleValue();
        return Double.NaN;
    }
}
