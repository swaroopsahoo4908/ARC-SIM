package com.arc.sim.web;

import java.io.File;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Answers of the deterministic web jobs that write no files (Launch Day, Compare Motors), kept in memory so the same
 * question asked again (the same rocket file and calibration, the same settings and weather) is answered at once.
 * Many visitors fly the same ARC designs; the answer is the one the job would compute again. The newest 200 stay.
 */
final class ResultCache {

    private static final int MAX = 200;
    private static final Map<String, Object> ANSWERS = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object> e) {
            return size() > MAX;
        }
    };

    private ResultCache() {
    }

    /** Key of a job: its kind, the rocket file and calibration as flown, the request, the motor-temperature setting. */
    static String key(String kind, File ork, Map<String, Object> request) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(kind.getBytes());
            md.update(Files.readAllBytes(ork.toPath()));
            File cal = new File(ork.getParentFile(), ork.getName().replaceFirst("(?i)\\.ork$", "") + ".flightcal.json");
            if (cal.isFile()) md.update(Files.readAllBytes(cal.toPath()));
            md.update(canonical(request).getBytes());
            md.update(String.valueOf(com.arc.sim.Variation.motorTemperature()).getBytes());
            md.update(("chute=" + com.arc.sim.ChuteOpening.enabled() + com.arc.sim.ChuteOpening.MODEL).getBytes());
            // The winds-aloft forecast is fetched per hour, so a cached answer lasts at most to the top of the hour.
            md.update(("aloft=" + (com.arc.sim.WindsAloft.enabled()
                    ? java.time.LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS) : "off")).getBytes());
            md.update(com.arc.sim.ArcSimGui.APP_VERSION.getBytes());
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            return null;
        }
    }

    private static String canonical(Object o) {
        if (o instanceof Map<?, ?> m) {
            TreeMap<String, String> t = new TreeMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) t.put(String.valueOf(e.getKey()), canonical(e.getValue()));
            return t.toString();
        }
        if (o instanceof Iterable<?> it) {
            StringBuilder sb = new StringBuilder("[");
            for (Object x : it) sb.append(canonical(x)).append(',');
            return sb.append(']').toString();
        }
        return String.valueOf(o);
    }

    static synchronized Object get(String key) {
        if (key == null) return null;
        Object v = ANSWERS.get(key);
        return v instanceof Map<?, ?> m ? new LinkedHashMap<>(m) : v;
    }

    static synchronized void put(String key, Object answer) {
        if (key != null && answer != null) ANSWERS.put(key, answer);
    }
}
