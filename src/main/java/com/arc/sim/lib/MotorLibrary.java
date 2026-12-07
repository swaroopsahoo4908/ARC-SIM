package com.arc.sim.lib;

import com.arc.sim.AppConfig;
import info.openrocket.core.database.motor.ThrustCurveMotorSet;
import info.openrocket.core.database.motor.ThrustCurveMotorSetDatabase;
import info.openrocket.core.file.motor.GeneralMotorLoader;
import info.openrocket.core.motor.Motor;
import info.openrocket.core.motor.MotorConfiguration;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.FlightConfigurationId;
import info.openrocket.core.rocketcomponent.MotorMount;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.startup.Application;
import info.openrocket.core.startup.OpenRocketCore;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Every motor the app can fly: OpenRocket's bundled thrust-curve database (1,452 motors in 24.12), every
 * {@code .eng}/{@code .rse} file in the {@code motors/} folder next to the app (loaded at start-up, so imported and
 * downloaded motors survive a restart), and an optional sync that downloads the whole ThrustCurve.org catalogue into
 * that folder.
 */
public final class MotorLibrary {

    public static final String MOTOR_DIR = "motors";
    public static final String TC_SUBDIR = "thrustcurve";
    private static final String TC_API = "https://www.thrustcurve.org/api/v1/";

    private static volatile boolean localLoaded;
    private static final List<String> LOCAL_REPORT = new ArrayList<>();

    private MotorLibrary() {
    }

    @SuppressWarnings("deprecation")
    public static ThrustCurveMotorSetDatabase db() {
        OpenRocketCore.initialize();
        ensureLocalLoaded();
        return Application.getThrustCurveMotorSetDatabase();
    }

    public static File motorDir() {
        File d = new File(AppConfig.appDir(), MOTOR_DIR);
        d.mkdirs();
        return d;
    }

    // ------------------------------------------------------------------ search

    public static final class Query {
        public String text;
        public Double diameterMm;
        public String impulseClass;
        public String manufacturer;
        public Motor.Type type;
        public boolean includeOutOfProduction = true;
        public int limit = 500;
    }

    public static List<ThrustCurveMotor> search(Query q) {
        String needle = q.text == null ? "" : q.text.trim().toLowerCase(Locale.ROOT);
        List<ThrustCurveMotor> out = new ArrayList<>();
        for (ThrustCurveMotorSet set : db().getMotorSets()) {
            for (ThrustCurveMotor m : set.getMotors()) {
                if (q.diameterMm != null && Math.abs(m.getDiameter() * 1000 - q.diameterMm) > 0.75) continue;
                if (q.impulseClass != null && !q.impulseClass.isBlank()
                        && !impulseClass(m.getTotalImpulseEstimate()).equalsIgnoreCase(q.impulseClass.trim())) continue;
                if (q.manufacturer != null && !q.manufacturer.isBlank()
                        && !m.getManufacturer().matches(q.manufacturer.trim())
                        && !m.getManufacturer().getDisplayName().toLowerCase(Locale.ROOT).contains(q.manufacturer.trim().toLowerCase(Locale.ROOT))) continue;
                if (q.type != null && m.getMotorType() != q.type) continue;
                if (!q.includeOutOfProduction && !m.isAvailable()) continue;
                if (!needle.isEmpty()) {
                    String hay = (m.getManufacturer().getDisplayName() + " " + m.getManufacturer().getSimpleName() + " "
                            + m.getDesignation() + " " + m.getCommonName()).toLowerCase(Locale.ROOT);
                    if (!hay.contains(needle)) continue;
                }
                out.add(m);
            }
        }
        out.sort(Comparator.comparingDouble(ThrustCurveMotor::getTotalImpulseEstimate)
                .thenComparing((ThrustCurveMotor m) -> m.getManufacturer().getSimpleName())
                .thenComparing((ThrustCurveMotor m) -> m.getDesignation()));
        return out.size() > q.limit ? new ArrayList<>(out.subList(0, q.limit)) : out;
    }

    public static int motorCount() {
        int n = 0;
        for (ThrustCurveMotorSet s : db().getMotorSets()) n += s.getMotors().size();
        return n;
    }

    /** NAR letter class for a total impulse (1/8A to O). */
    public static String impulseClass(double ns) {
        if (ns <= 0.3125) return "1/8A";
        if (ns <= 0.625) return "1/4A";
        if (ns <= 1.25) return "1/2A";
        double top = 2.5;
        for (char c = 'A'; c <= 'O'; c++, top *= 2) if (ns <= top) return String.valueOf(c);
        return "P+";
    }

    /** Stable key that survives a restart: digest if present, else manufacturer|designation. */
    public static String key(ThrustCurveMotor m) {
        return m.getDigest() != null && !m.getDigest().isBlank() ? "digest:" + m.getDigest()
                : "name:" + m.getManufacturer().getSimpleName() + "|" + m.getDesignation();
    }

    /**
     * Finds a motor by {@link #key}, by digest, by "Manufacturer|Designation", or by bare designation
     * ("F42T", "F42T/L", "AeroTech F42T"). Returns null when nothing matches.
     *
     * <p>Many motors have more than one thrust curve in the database (333 of 1,088 sets in OpenRocket 24.12), and the
     * curves can differ: the AeroTech F20W/L set holds a 60.6 Ns curve and a 51.7 Ns curve made from NAR data. A name
     * picks the curve {@link #preferred} chooses; use a digest key, as the motor pickers do, to pin a specific curve.
     * {@link #alternatives} lists the others.
     */
    public static ThrustCurveMotor find(String spec) {
        if (spec == null || spec.isBlank()) return null;
        String s = spec.trim();
        if (s.startsWith("digest:")) {
            String digest = s.substring(7);
            for (ThrustCurveMotorSet set : db().getMotorSets()) {
                for (ThrustCurveMotor m : set.getMotors()) if (digest.equals(m.getDigest())) return m;
            }
            return null;
        }
        if (s.startsWith("name:")) s = s.substring(5);
        String maker = null;
        String desig;
        if (s.contains("|")) {
            maker = s.substring(0, s.indexOf('|')).trim();
            desig = s.substring(s.indexOf('|') + 1).trim();
        } else if (s.contains(" ")) {
            maker = s.substring(0, s.lastIndexOf(' ')).trim();
            desig = s.substring(s.lastIndexOf(' ') + 1).trim();
        } else {
            desig = s;
        }
        ThrustCurveMotorSet best = null;
        boolean bestExact = false;
        for (ThrustCurveMotorSet set : db().getMotorSets()) {
            if (set.getMotors().isEmpty()) continue;
            ThrustCurveMotor first = set.getMotors().get(0);
            if (s.equals(first.getDigest())) return first;
            String d = set.getDesignation();
            boolean exact = d.equalsIgnoreCase(desig);
            boolean nameOk = exact || first.getCommonName().equalsIgnoreCase(desig)
                    || stripSuffix(d).equalsIgnoreCase(stripSuffix(desig));
            if (!nameOk) continue;
            if (maker != null && !set.getManufacturer().matches(maker)
                    && !set.getManufacturer().getDisplayName().toLowerCase(Locale.ROOT).contains(maker.toLowerCase(Locale.ROOT))) continue;
            if (best == null || (exact && !bestExact)) {
                best = set;
                bestExact = exact;
            }
        }
        return best == null ? null : preferred(best.getMotors());
    }

    private static final java.util.regex.Pattern CERT_TAG =
            java.util.regex.Pattern.compile("\\b(NAR|TMT|CAR|cert|certified|certification)\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** True when a curve's description says it comes from certification data (NAR, TMT or CAR). */
    public static boolean isCertCurve(ThrustCurveMotor m) {
        return m.getDescription() != null && CERT_TAG.matcher(m.getDescription()).find();
    }

    /**
     * The curve a name lookup uses: OpenRocket's first curve, unless that one does not say where its data came from and
     * another curve in the set was made from certification data. That covers 13 sets in OpenRocket 24.12, among them
     * the AeroTech F20W/L, whose first curve integrates to 60.6 Ns against 51.7 Ns for the NAR-data curve.
     */
    static ThrustCurveMotor preferred(List<ThrustCurveMotor> curves) {
        ThrustCurveMotor first = curves.get(0);
        if (isCertCurve(first)) return first;
        for (ThrustCurveMotor m : curves) if (isCertCurve(m)) return m;
        return first;
    }

    /** Every thrust curve in the same set as {@code m} (same manufacturer and designation), OpenRocket's order. */
    public static List<ThrustCurveMotor> alternatives(ThrustCurveMotor m) {
        for (ThrustCurveMotorSet set : db().getMotorSets()) {
            if (set.getMotors().contains(m)) return List.copyOf(set.getMotors());
        }
        return List.of(m);
    }

    /** One line about the curve choice when a motor has more than one curve, else null. */
    public static String curveNote(ThrustCurveMotor m) {
        List<ThrustCurveMotor> alts = alternatives(m);
        if (alts.size() < 2) return null;
        StringBuilder sb = new StringBuilder();
        for (ThrustCurveMotor a : alts) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(String.format(Locale.ROOT, "%.1f Ns%s%s", a.getTotalImpulseEstimate(), isCertCurve(a) ? " cert data" : "",
                    a == m ? " (used)" : ""));
        }
        return m.getManufacturer().getSimpleName() + " " + m.getDesignation() + " has " + alts.size()
                + " thrust curves: " + sb + ". Pick by digest in the motor list to use another.";
    }

    private static String stripSuffix(String d) {
        int i = d.indexOf('/');
        return i > 0 ? d.substring(0, i) : d;
    }

    public static Map<String, Object> toJson(ThrustCurveMotor m) {
        Map<String, Object> j = new LinkedHashMap<>();
        j.put("key", key(m));
        j.put("manufacturer", m.getManufacturer().getDisplayName());
        j.put("manufacturerShort", m.getManufacturer().getSimpleName());
        j.put("designation", m.getDesignation());
        j.put("commonName", m.getCommonName());
        j.put("impulseClass", impulseClass(m.getTotalImpulseEstimate()));
        j.put("diameterMm", m.getDiameter() * 1000);
        j.put("lengthMm", m.getLength() * 1000);
        j.put("totalImpulseNs", m.getTotalImpulseEstimate());
        j.put("avgThrustN", m.getAverageThrustEstimate());
        j.put("maxThrustN", m.getMaxThrustEstimate());
        j.put("burnTimeS", m.getBurnTimeEstimate());
        j.put("launchMassG", m.getLaunchMass() * 1000);
        j.put("burnoutMassG", m.getBurnoutMass() * 1000);
        j.put("type", m.getMotorType().name());
        j.put("delays", m.getStandardDelays());
        j.put("available", m.isAvailable());
        j.put("digest", m.getDigest());
        j.put("samples", m.getSampleSize());
        j.put("certData", isCertCurve(m));
        String desc = m.getDescription() == null ? "" : m.getDescription().replace('\n', ' ').trim();
        j.put("description", desc.length() > 240 ? desc.substring(0, 240) + "..." : desc);
        return j;
    }

    public static List<Object> thrustCurve(ThrustCurveMotor m) {
        List<Object> pts = new ArrayList<>();
        double[] t = m.getTimePoints();
        double[] f = m.getThrustPoints();
        for (int i = 0; i < t.length; i++) pts.add(new double[]{t[i], f[i]});
        return pts;
    }

    // ------------------------------------------------------------------ assignment

    /** All motor mounts flagged as such in the rocket. */
    public static List<MotorMount> mounts(Rocket rocket) {
        List<MotorMount> out = new ArrayList<>();
        collectMounts(rocket, out);
        return out;
    }

    private static void collectMounts(RocketComponent c, List<MotorMount> out) {
        if (c instanceof MotorMount mm && mm.isMotorMount()) out.add(mm);
        for (RocketComponent ch : c.getChildren()) collectMounts(ch, out);
    }

    /**
     * Puts {@code motor} with {@code delayS} into configuration {@code fcid}, in the mount that already holds a motor
     * for that configuration, or else the first motor mount.
     */
    public static MotorMount assign(Rocket rocket, FlightConfigurationId fcid, ThrustCurveMotor motor, double delayS) {
        List<MotorMount> mounts = mounts(rocket);
        if (mounts.isEmpty()) throw new IllegalStateException("The rocket has no motor mount.");
        MotorMount target = mounts.get(0);
        for (MotorMount mm : mounts) {
            MotorConfiguration mc = mm.getMotorConfig(fcid);
            if (mc != null && mc.getMotor() != null) {
                target = mm;
                break;
            }
        }
        MotorConfiguration mc = target.getMotorConfig(fcid);
        mc.setMotor(motor);
        if (!Double.isNaN(delayS)) mc.setEjectionDelay(delayS);
        target.setMotorConfig(mc, fcid);
        return target;
    }

    // ------------------------------------------------------------------ local motor files

    /** Loads every motor file under {@code motors/} into the database once per run. */
    public static synchronized void ensureLocalLoaded() {
        if (localLoaded) return;
        localLoaded = true;
        File dir = new File(AppConfig.appDir(), MOTOR_DIR);
        if (!dir.isDirectory()) return;
        int[] count = {0};
        walk(dir, f -> {
            try {
                count[0] += register(f.getName(), Files.readAllBytes(f.toPath())).size();
            } catch (Exception e) {
                LOCAL_REPORT.add(f.getName() + ": " + e.getMessage());
            }
        });
        LOCAL_REPORT.add(0, "Loaded " + count[0] + " motor(s) from " + dir);
    }

    public static synchronized List<String> localReport() {
        return List.copyOf(LOCAL_REPORT);
    }

    private static void walk(File dir, Consumer<File> fn) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) walk(f, fn);
            else {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.endsWith(".eng") || n.endsWith(".rse") || n.endsWith(".zip")) fn.accept(f);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static List<ThrustCurveMotor> register(String fileName, byte[] bytes) throws Exception {
        GeneralMotorLoader loader = new GeneralMotorLoader();
        List<ThrustCurveMotor> out = new ArrayList<>();
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            for (ThrustCurveMotor.Builder b : loader.load(in, fileName)) {
                ThrustCurveMotor m = b.build();
                Application.getThrustCurveMotorSetDatabase().addMotor(m);
                out.add(m);
            }
        }
        return out;
    }

    /** Imports a motor file: copies it into {@code motors/} so it loads again next time, and registers it now. */
    public static List<ThrustCurveMotor> importFile(File f) throws Exception {
        byte[] bytes = Files.readAllBytes(f.toPath());
        return importBytes(f.getName(), bytes);
    }

    public static List<ThrustCurveMotor> importBytes(String fileName, byte[] bytes) throws Exception {
        db();
        List<ThrustCurveMotor> motors = register(fileName, bytes);
        if (motors.isEmpty()) throw new IllegalStateException("No motors found in " + fileName + " (expected .eng, .rse or a zip of them).");
        String safe = fileName.replaceAll("[^A-Za-z0-9._ -]", "_");
        Files.write(new File(motorDir(), safe).toPath(), bytes);
        return motors;
    }

    // ------------------------------------------------------------------ ThrustCurve.org sync

    public interface SyncListener {
        void onProgress(String message, int done, int total);
    }

    public static final class SyncResult {
        public int listed;
        public int downloaded;
        public int added;
        public int skippedKnown;
        public final List<String> errors = new ArrayList<>();
    }

    private static final String[] CLASSES = {"1/8A", "1/4A", "1/2A", "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K",
            "L", "M", "N", "O"};

    /**
     * Downloads the thrust curve of every ThrustCurve.org motor that OpenRocket's database lacks (matched by
     * manufacturer and designation) into {@code motors/thrustcurve/} and registers it. Uses the public v1 API:
     * search.json per impulse class (availability "all", hasDataFiles), then download.json in batches, preferring
     * RockSim files (they carry the mass curve) and certification data.
     */
    public static SyncResult syncFromThrustCurve(SyncListener listener) throws Exception {
        return syncFromThrustCurve(listener, new HttpTransport(), false);
    }

    public static SyncResult syncFromThrustCurve(SyncListener listener, boolean certCurvesForKnown) throws Exception {
        return syncFromThrustCurve(listener, new HttpTransport(), certCurvesForKnown);
    }

    public interface Transport {
        String post(String endpoint, String jsonBody) throws Exception;
    }

    static final class HttpTransport implements Transport {
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();

        @Override
        public String post(String endpoint, String body) throws Exception {
            HttpRequest req = HttpRequest.newBuilder(URI.create(TC_API + endpoint)).timeout(Duration.ofSeconds(120))
                    .header("Content-Type", "application/json").header("Accept", "application/json")
                    .header("User-Agent", "Arc-Sim motor sync")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
            HttpResponse<String> r = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() / 100 != 2) throw new IllegalStateException("ThrustCurve.org " + endpoint + " returned HTTP " + r.statusCode());
            return r.body();
        }
    }

    /**
     * @param certCurvesForKnown also download the NAR/TMT certification curve of motors the database already has, and
     *                           add it as another curve in the same set when it differs from the existing ones
     */
    public static SyncResult syncFromThrustCurve(SyncListener listener, Transport http, boolean certCurvesForKnown) throws Exception {
        SyncListener l = listener != null ? listener : (m, d, t) -> {
        };
        SyncResult res = new SyncResult();
        Set<String> known = new HashSet<>();
        for (ThrustCurveMotorSet s : db().getMotorSets()) {
            for (ThrustCurveMotor m : s.getMotors()) known.add(nameKey(m.getManufacturer().getSimpleName(), m.getDesignation()));
        }
        File out = new File(motorDir(), TC_SUBDIR);
        out.mkdirs();
        List<Map<String, Object>> wanted = new ArrayList<>();
        for (int i = 0; i < CLASSES.length; i++) {
            l.onProgress("Listing class " + CLASSES[i] + " motors", i, CLASSES.length);
            String body = Json.write(Json.map("impulseClass", CLASSES[i], "availability", "all", "hasDataFiles", true, "maxResults", 0));
            Map<String, Object> r = Json.obj(Json.parse(http.post("search.json", body)));
            for (Object o : Json.arr(r.get("results"))) {
                Map<String, Object> m = Json.obj(o);
                res.listed++;
                String mk = nameKey(Json.str(m, "manufacturerAbbrev", Json.str(m, "manufacturer", "")), Json.str(m, "designation", ""));
                String mk2 = nameKey(Json.str(m, "manufacturer", ""), Json.str(m, "designation", ""));
                if (known.contains(mk) || known.contains(mk2)) {
                    if (!certCurvesForKnown) {
                        res.skippedKnown++;
                        continue;
                    }
                    m.put("_certOnly", Boolean.TRUE);
                }
                if (new File(out, Json.str(m, "motorId", "x") + ".rse").isFile() || new File(out, Json.str(m, "motorId", "x") + ".eng").isFile()) {
                    res.skippedKnown++;
                    continue;
                }
                wanted.add(m);
            }
        }
        int batch = 25;
        for (int i = 0; i < wanted.size(); i += batch) {
            List<Map<String, Object>> chunk = wanted.subList(i, Math.min(wanted.size(), i + batch));
            l.onProgress("Downloading thrust curves", i, wanted.size());
            List<Object> ids = new ArrayList<>();
            for (Map<String, Object> m : chunk) ids.add(Json.str(m, "motorId", ""));
            Map<String, Object> r;
            try {
                r = Json.obj(Json.parse(http.post("download.json", Json.write(Json.map("motorIds", ids, "data", "file")))));
            } catch (Exception e) {
                res.errors.add("Batch at " + i + ": " + e.getMessage());
                continue;
            }
            Set<String> certOnly = new HashSet<>();
            for (Map<String, Object> m : chunk) if (Boolean.TRUE.equals(m.get("_certOnly"))) certOnly.add(Json.str(m, "motorId", ""));
            Map<String, Map<String, Object>> best = new LinkedHashMap<>();
            for (Object o : Json.arr(r.get("results"))) {
                Map<String, Object> f = Json.obj(o);
                String id = Json.str(f, "motorId", "");
                if (certOnly.contains(id) && !"cert".equals(Json.str(f, "source", ""))) continue;
                Map<String, Object> cur = best.get(id);
                if (cur == null || rank(f) > rank(cur)) best.put(id, f);
            }
            for (Map.Entry<String, Map<String, Object>> e : best.entrySet()) {
                Map<String, Object> f = e.getValue();
                String ext = "RockSim".equalsIgnoreCase(Json.str(f, "format", "")) ? ".rse" : ".eng";
                try {
                    byte[] data = Base64.getMimeDecoder().decode(Json.str(f, "data", ""));
                    String name = e.getKey() + ext;
                    List<ThrustCurveMotor> got = register(name, data);
                    Files.write(new File(out, name).toPath(), data);
                    res.downloaded++;
                    res.added += got.size();
                } catch (Exception ex) {
                    res.errors.add(e.getKey() + ": " + ex.getMessage());
                }
            }
        }
        l.onProgress("Done: " + res.added + " motor(s) added", wanted.size(), wanted.size());
        return res;
    }

    private static int rank(Map<String, Object> f) {
        int r = "RockSim".equalsIgnoreCase(Json.str(f, "format", "")) ? 10 : 0;
        String src = Json.str(f, "source", "");
        r += "cert".equals(src) ? 3 : "mfr".equals(src) ? 2 : 1;
        return r;
    }

    private static String nameKey(String maker, String designation) {
        return (maker + "|" + designation).toLowerCase(Locale.ROOT).replace(" ", "");
    }

    // used by tests that load a motor file without touching the app folder
    static List<ThrustCurveMotor> registerForTest(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            return register(f.getName(), in.readAllBytes());
        }
    }
}
