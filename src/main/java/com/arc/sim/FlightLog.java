package com.arc.sim;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * An altimeter's flight log read from CSV or text: Jolly Logic, Eggtimer, PerfectFlite, Featherweight, Altus Metrum,
 * a homemade logger. The delimiter, header, columns and units are worked out from the file; whatever can't be is
 * left as {@code auto} for the caller to settle (the altitude unit can be settled against a simulation).
 *
 * <p>After {@link #analyse}, times start at launch and altitudes are above the pad, both in SI units, and the log
 * knows its apogee, the time it took, the descent rate under the parachute and, if it reaches the ground, the
 * flight time.
 */
public final class FlightLog {

    public static final double FT = 0.3048;

    /** How to read the columns. Indices are into {@link #headers}; -1 means none. Units: s/ms/us, m/ft, Pa/mbar/inHg/psi. */
    public static final class Mapping {
        public int timeCol = -1, altCol = -1, pressureCol = -1, velocityCol = -1;
        public String timeUnit = "auto", altUnit = "auto", pressureUnit = "auto";

        public Mapping copy() {
            Mapping m = new Mapping();
            m.timeCol = timeCol;
            m.altCol = altCol;
            m.pressureCol = pressureCol;
            m.velocityCol = velocityCol;
            m.timeUnit = timeUnit;
            m.altUnit = altUnit;
            m.pressureUnit = pressureUnit;
            return m;
        }
    }

    public final String name;
    public final List<String> headers;
    /** Numeric rows (NaN where a cell isn't a number). */
    public final List<double[]> rows;
    public final Mapping detected;
    public final List<String> notes = new ArrayList<>();

    // Filled by analyse().
    public Mapping used;
    public double[] t = new double[0], alt = new double[0], vel;
    public double padAltitudeM = Double.NaN, apogeeM = Double.NaN, apogeeTimeS = Double.NaN;
    /** Steady descent rate (m/s, positive down) between 60% and 10% of apogee height. */
    public double descentRateMs = Double.NaN;
    /** Launch to touchdown; NaN if the log stops in the air ({@link #flightTimeEstimatedS} then extrapolates). */
    public double flightTimeS = Double.NaN, flightTimeEstimatedS = Double.NaN;
    public double maxVelocityMs = Double.NaN;

    private FlightLog(String name, List<String> headers, List<double[]> rows, Mapping detected) {
        this.name = name;
        this.headers = headers;
        this.rows = rows;
        this.detected = detected;
    }

    private static final Pattern NUM = Pattern.compile("[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?");

    /** Reads the text of a log file. Throws if no block of numeric rows with a time-like and an altitude-like column is found. */
    public static FlightLog parse(String name, String text) {
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        String delim = delimiter(lines);
        List<String[]> split = new ArrayList<>();
        for (String l : lines) split.add(splitLine(l, delim));

        // The longest run of numeric rows with the same number of cells is the data.
        int bestStart = -1, bestLen = 0, bestCols = 0;
        for (int i = 0; i < split.size(); ) {
            int cols = numericCells(split.get(i));
            if (cols < 2 || cols < split.get(i).length * 0.6) {
                i++;
                continue;
            }
            int n = split.get(i).length, j = i;
            while (j < split.size() && split.get(j).length == n && numericCells(split.get(j)) >= Math.max(2, n * 0.6)) j++;
            if (j - i > bestLen) {
                bestStart = i;
                bestLen = j - i;
                bestCols = n;
            }
            i = Math.max(j, i + 1);
        }
        if (bestLen < 10) throw new IllegalArgumentException("No table of numbers found in " + name + " (need 10+ rows of numbers).");

        // Header: the nearest line above with the same number of cells and some letters.
        List<String> headers = null;
        for (int k = bestStart - 1; k >= 0 && k >= bestStart - 15; k--) {
            String[] h = split.get(k);
            if (h.length == bestCols && String.join("", h).matches("(?s).*[A-Za-z].*")) {
                headers = new ArrayList<>();
                for (String s : h) headers.add(s.trim().replaceAll("^\"|\"$", ""));
                break;
            }
        }
        if (headers == null) {
            headers = new ArrayList<>();
            for (int c = 0; c < bestCols; c++) headers.add("Column " + (c + 1));
        }
        List<double[]> rows = new ArrayList<>();
        for (int k = bestStart; k < bestStart + bestLen; k++) {
            String[] r = split.get(k);
            double[] v = new double[bestCols];
            for (int c = 0; c < bestCols; c++) v[c] = num(r[c]);
            rows.add(v);
        }
        Mapping m = detect(headers, rows);
        FlightLog log = new FlightLog(name, headers, rows, m);
        if (m.timeCol < 0) throw new IllegalArgumentException("No time column found in " + name + ". Columns: " + headers);
        if (m.altCol < 0 && m.pressureCol < 0)
            throw new IllegalArgumentException("No altitude or pressure column found in " + name + ". Columns: " + headers);
        return log;
    }

    private static String delimiter(String[] lines) {
        int[] score = new int[4];
        String[] cands = {",", "\t", ";", " "};
        int seen = 0;
        for (String l : lines) {
            if (l.isBlank() || !NUM.matcher(l).find()) continue;
            for (int i = 0; i < cands.length; i++) if (l.contains(cands[i])) score[i] += i == 3 ? 0 : count(l, cands[i].charAt(0));
            if (++seen > 50) break;
        }
        int best = 3;
        for (int i = 0; i < 3; i++) if (score[i] > 0 && (best == 3 || score[i] > score[best])) best = i;
        return cands[best];
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++;
        return n;
    }

    private static String[] splitLine(String l, String delim) {
        String s = l.trim();
        if (s.isEmpty() || s.startsWith("#")) return new String[0];
        String[] parts = " ".equals(delim) ? s.split("\\s+") : s.split(Pattern.quote(delim), -1);
        for (int i = 0; i < parts.length; i++) parts[i] = parts[i].trim();
        return parts;
    }

    private static int numericCells(String[] r) {
        int n = 0;
        for (String s : r) if (!Double.isNaN(num(s))) n++;
        return n;
    }

    private static double num(String s) {
        if (s == null) return Double.NaN;
        s = s.trim().replaceAll("^\"|\"$", "");
        if (s.isEmpty() || !NUM.matcher(s).matches()) return Double.NaN;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    static Mapping detect(List<String> headers, List<double[]> rows) {
        Mapping m = new Mapping();
        for (int c = 0; c < headers.size(); c++) {
            String h = headers.get(c).toLowerCase(Locale.ROOT);
            if (m.timeCol < 0 && h.matches(".*\\b(time|t|timestamp|elapsed|millis|ms|sec|seconds|secs)\\b.*") && !h.contains("max")) m.timeCol = c;
            else if (m.altCol < 0 && h.matches(".*(alt|height|agl|elev).*") && !h.matches(".*(max|gps|msl|asl|ground).*")) m.altCol = c;
            else if (m.pressureCol < 0 && h.matches(".*(press|baro|\\bpa\\b|mbar|hpa).*") && !h.contains("alt")) m.pressureCol = c;
            else if (m.velocityCol < 0 && h.matches(".*(vel|speed|\\bvz\\b|v_z).*") && !h.matches(".*(max|wind|horiz).*")) m.velocityCol = c;
        }
        // A file with no header names: first column that only ever rises is time, the next is altitude.
        if (m.timeCol < 0) {
            for (int c = 0; c < headers.size() && m.timeCol < 0; c++) if (rising(rows, c)) m.timeCol = c;
        }
        if (m.altCol < 0 && m.pressureCol < 0) {
            for (int c = 0; c < headers.size(); c++) if (c != m.timeCol && !allNaN(rows, c)) {
                m.altCol = c;
                break;
            }
        }
        if (m.timeCol >= 0) m.timeUnit = unitOfTime(headers.get(m.timeCol), rows, m.timeCol);
        if (m.altCol >= 0) m.altUnit = unitOfLength(headers.get(m.altCol));
        if (m.pressureCol >= 0) m.pressureUnit = unitOfPressure(headers.get(m.pressureCol), rows, m.pressureCol);
        return m;
    }

    private static boolean rising(List<double[]> rows, int c) {
        double prev = Double.NEGATIVE_INFINITY;
        int n = 0;
        for (double[] r : rows) {
            if (Double.isNaN(r[c]) || r[c] < prev) return false;
            prev = r[c];
            n++;
        }
        return n > 10;
    }

    private static boolean allNaN(List<double[]> rows, int c) {
        for (double[] r : rows) if (!Double.isNaN(r[c])) return false;
        return true;
    }

    static String unitOfTime(String header, List<double[]> rows, int c) {
        String h = header.toLowerCase(Locale.ROOT);
        if (h.matches(".*(\\bms\\b|millis|msec|\\(ms\\)|\\[ms\\]|_ms).*")) return "ms";
        if (h.matches(".*(\\bus\\b|micros|\\(us\\)|_us).*")) return "us";
        if (h.matches(".*(\\bs\\b|sec|\\(s\\)|\\[s\\]|_s\\b).*")) return "s";
        // No unit: look at the step between samples. Loggers sample at 10-1000 Hz.
        double[] dts = new double[Math.min(rows.size() - 1, 200)];
        for (int i = 0; i < dts.length; i++) dts[i] = rows.get(i + 1)[c] - rows.get(i)[c];
        double dt = median(dts);
        if (dt >= 0.5 && rows.get(rows.size() - 1)[c] - rows.get(0)[c] > 600) return dt >= 500 ? "us" : "ms";
        return "s";
    }

    static String unitOfLength(String header) {
        String h = header.toLowerCase(Locale.ROOT);
        if (h.matches(".*(\\bft\\b|feet|\\(ft\\)|\\[ft\\]|_ft\\b|foot).*")) return "ft";
        if (h.matches(".*(\\bm\\b|meter|metre|\\(m\\)|\\[m\\]|_m\\b).*")) return "m";
        return "auto";
    }

    static String unitOfPressure(String header, List<double[]> rows, int c) {
        String h = header.toLowerCase(Locale.ROOT);
        if (h.matches(".*(mbar|hpa|millibar).*")) return "mbar";
        if (h.matches(".*(inhg|in hg).*")) return "inHg";
        if (h.matches(".*psi.*")) return "psi";
        if (h.matches(".*(kpa).*")) return "kPa";
        if (h.matches(".*\\bpa\\b.*")) return "Pa";
        double v = rows.get(0)[c];
        if (v > 20000) return "Pa";
        if (v > 300) return "mbar";
        if (v > 50) return "kPa";
        if (v > 20) return "inHg";
        return "psi";
    }

    private static double pressureToPa(double v, String unit) {
        return switch (unit) {
            case "mbar" -> v * 100;
            case "kPa" -> v * 1000;
            case "inHg" -> v * 3386.389;
            case "psi" -> v * 6894.757;
            default -> v;
        };
    }

    /**
     * Converts to seconds from launch and metres above the pad, and measures the flight. {@code altUnit} "auto" is read
     * as feet (what most hobby altimeters log) unless {@code altUnitHint} says otherwise.
     */
    public FlightLog analyse(Mapping mapping, String altUnitHint) {
        Mapping m = mapping == null ? detected.copy() : mapping;
        used = m;
        String au = "auto".equals(m.altUnit) ? (altUnitHint == null ? "ft" : altUnitHint) : m.altUnit;
        if ("auto".equals(m.altUnit)) {
            notes.add("The altitude column doesn't name its unit; read as " + (au.equals("ft") ? "feet" : "metres") + ".");
        }
        double tScale = switch (m.timeUnit) {
            case "ms" -> 1e-3;
            case "us" -> 1e-6;
            default -> 1;
        };
        List<double[]> pts = new ArrayList<>();
        boolean usePressure = m.altCol < 0 && m.pressureCol >= 0;
        String pu = usePressure ? ("auto".equals(m.pressureUnit) ? unitOfPressure(headers.get(m.pressureCol), rows, m.pressureCol) : m.pressureUnit) : null;
        for (double[] r : rows) {
            double tt = r[m.timeCol] * tScale;
            double a = usePressure ? pressureToPa(r[m.pressureCol], pu) : r[m.altCol] * (au.equals("ft") ? FT : 1);
            double v = m.velocityCol >= 0 ? r[m.velocityCol] * (au.equals("ft") ? FT : 1) : Double.NaN;
            if (!Double.isNaN(tt) && !Double.isNaN(a)) pts.add(new double[]{tt, a, v});
        }
        pts.sort((x, y) -> Double.compare(x[0], y[0]));
        if (pts.size() < 10) throw new IllegalArgumentException("Too few samples with both a time and an altitude.");
        if (usePressure) {
            // Barometric altitude from the pad pressure (median of the first samples), ISA lapse rate.
            double p0 = median(firstOf(pts, 1, 20));
            for (double[] p : pts) p[1] = 44330.77 * (1 - Math.pow(p[1] / p0, 0.190263));
            notes.add(String.format("Altitude worked out from pressure (%s), pad at %.1f mbar.", pu, p0 / 100));
        }
        int n = pts.size();
        double[] tt = new double[n], aa = new double[n], vv = new double[n];
        for (int i = 0; i < n; i++) {
            tt[i] = pts.get(i)[0];
            aa[i] = pts.get(i)[1];
            vv[i] = pts.get(i)[2];
        }
        double[] sm = smooth(aa, 5);

        // Pad: median of the samples before anything moves (at least the first 10, at most the first 3 s).
        int launch = -1;
        double pad = median(Arrays.copyOf(sm, Math.min(n, 10)));
        for (int i = 0; i < n - 3; i++) {
            if (sm[i] - pad > 5 && sm[i + 1] - pad > 5 && sm[i + 2] - pad > 5) {
                launch = i;
                break;
            }
        }
        if (launch < 0) throw new IllegalArgumentException("Couldn't find the launch: the altitude never rises 5 m above the pad.");
        int pre = launch;
        while (pre > 0 && sm[pre] - pad > 0.5) pre--;
        // Refine the pad from the quiet part before launch.
        double[] quiet = Arrays.copyOfRange(aa, 0, Math.max(1, pre));
        if (quiet.length >= 3) pad = median(quiet);
        double t0 = tt[pre];
        padAltitudeM = usePressure ? 0 : pad;

        int len = n - pre;
        t = new double[len];
        alt = new double[len];
        vel = m.velocityCol >= 0 ? new double[len] : null;
        for (int i = 0; i < len; i++) {
            t[i] = tt[pre + i] - t0;
            alt[i] = aa[pre + i] - pad;
            if (vel != null) vel[i] = vv[pre + i];
        }
        double[] s = smooth(alt, 5);
        int ap = 0;
        for (int i = 1; i < len; i++) if (s[i] > s[ap]) ap = i;
        apogeeM = s[ap];
        apogeeTimeS = t[ap];
        if (vel != null) {
            maxVelocityMs = 0;
            for (int i = 0; i <= ap; i++) if (!Double.isNaN(vel[i])) maxVelocityMs = Math.max(maxVelocityMs, Math.abs(vel[i]));
        } else {
            maxVelocityMs = Double.NaN;
            for (int i = 1; i <= ap; i++) {
                double dt = t[i] - t[i - 1];
                if (dt > 0) {
                    double v = (s[i] - s[i - 1]) / dt;
                    if (Double.isNaN(maxVelocityMs) || v > maxVelocityMs) maxVelocityMs = v;
                }
            }
            notes.add("No velocity column; top speed is from the altitude slope and reads low on fast boosts.");
        }

        descentRateMs = descentRate(t, s, ap, apogeeM);

        // Touchdown: first point after apogee within 3 m of the pad that stays under 5 m.
        int land = -1;
        for (int i = ap; i < len; i++) {
            if (s[i] < 3) {
                boolean stays = true;
                for (int k = i; k < len; k++) if (s[k] > 5) {
                    stays = false;
                    break;
                }
                if (stays) {
                    land = i;
                    break;
                }
            }
        }
        if (land >= 0) {
            flightTimeS = t[land];
            flightTimeEstimatedS = flightTimeS;
        } else {
            double last = s[len - 1];
            flightTimeEstimatedS = Double.isNaN(descentRateMs) || descentRateMs <= 0 ? Double.NaN : t[len - 1] + last / descentRateMs;
            notes.add(String.format("The log ends %.0f m up; flight time is extrapolated at the descent rate.", last));
        }
        return this;
    }

    /** Least-squares slope of altitude against time while between 60% and 10% of apogee height, after apogee. */
    public static double descentRate(double[] t, double[] alt, int apogeeIdx, double apogee) {
        double hi = 0.6 * apogee, lo = 0.1 * apogee;
        double st = 0, sa = 0, stt = 0, sta = 0;
        int k = 0;
        for (int i = apogeeIdx; i < t.length; i++) {
            if (alt[i] <= hi && alt[i] >= lo) {
                st += t[i];
                sa += alt[i];
                stt += t[i] * t[i];
                sta += t[i] * alt[i];
                k++;
            }
            if (alt[i] < lo) break;
        }
        if (k < 3) return Double.NaN;
        double slope = (k * sta - st * sa) / (k * stt - st * st);
        return -slope;
    }

    private static double[] firstOf(List<double[]> pts, int idx, int count) {
        double[] out = new double[Math.min(count, pts.size())];
        for (int i = 0; i < out.length; i++) out[i] = pts.get(i)[idx];
        return out;
    }

    static double[] smooth(double[] a, int w) {
        double[] out = new double[a.length];
        int h = w / 2;
        double[] buf = new double[w];
        for (int i = 0; i < a.length; i++) {
            int lo = Math.max(0, i - h), hi = Math.min(a.length - 1, i + h), n = hi - lo + 1;
            System.arraycopy(a, lo, buf, 0, n);
            out[i] = median(Arrays.copyOf(buf, n));
        }
        return out;
    }

    static double median(double[] v) {
        double[] c = Arrays.stream(v).filter(x -> !Double.isNaN(x)).sorted().toArray();
        if (c.length == 0) return Double.NaN;
        return c.length % 2 == 1 ? c[c.length / 2] : (c[c.length / 2 - 1] + c[c.length / 2]) / 2;
    }

    /** Altitude at time {@code at} by linear interpolation (NaN outside the log). */
    public double altitudeAt(double at) {
        return interp(t, alt, at);
    }

    public static double interp(double[] xs, double[] ys, double x) {
        if (xs.length == 0 || x < xs[0] || x > xs[xs.length - 1]) return Double.NaN;
        int lo = 0, hi = xs.length - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (xs[mid] <= x) lo = mid;
            else hi = mid;
        }
        double span = xs[hi] - xs[lo];
        return span <= 0 ? ys[lo] : ys[lo] + (ys[hi] - ys[lo]) * (x - xs[lo]) / span;
    }
}
