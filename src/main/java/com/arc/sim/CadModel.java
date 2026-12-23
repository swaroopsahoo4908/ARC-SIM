package com.arc.sim;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * The team's printable airframes: ARC V2, as measured from the Onshape STEP export (ARC_V2_1.zip), and MOD3C, built from
 * the V2.9 parts (ARC_MOD3C_CAD.zip). {@link #match} picks the one a loaded rocket is, if any.
 *
 * Parts are stored as gzip-compressed indexed triangle meshes (see src/main/resources/cad) already placed in the
 * rocket frame used by {@link MeshExporter}: x runs from the nose tip aft, y and z are radial, units millimetres.
 * A fin is stored once per airframe in a fin-local frame (axial, radial, thickness) and is re-conformed to whatever fin
 * planform and thickness the loaded rocket has, so the Design Solver and Weather-Driven Design can resize fins and still get a matching CAD mesh.
 */
public final class CadModel {

    public static final double LENGTH_MM = 726.84;

    public static final double NOSE_LEN_M = 0.152;
    public static final double UPPER_LEN_M = 0.160;
    public static final double TRANSITION_LEN_M = 0.11484;
    public static final double LOWER_LEN_M = 0.300;
    public static final double UPPER_RADIUS_M = 0.027;
    public static final double LOWER_RADIUS_M = 0.033;
    public static final double FIN_ROOT_M = 0.130;
    public static final double FIN_TIP_M = 0.055;
    public static final double FIN_SWEEP_M = 0.055;
    public static final double FIN_HEIGHT_M = 0.070;
    public static final double FIN_THICKNESS_M = 0.00266;

    private static final double LENGTH_TOL_MM = 0.75;
    private static final double RADIUS_TOL_MM = 0.4;

    /** Triangle class per face: lets the viewer colour fins and internals differently. */
    public static final byte CLASS_AIRFRAME = 0, CLASS_FIN = 1, CLASS_INTERNAL = 2;

    static final class Mesh {
        final float[] v;
        final int[] t;

        Mesh(float[] v, int[] t) {
            this.v = v;
            this.t = t;
        }

        int triCount() {
            return t.length / 3;
        }
    }

    /** Flat triangle soup: 9 floats per triangle, plus a class byte per triangle. */
    public static final class Flat {
        public final float[] xyz;
        public final byte[] cls;

        public Flat(float[] xyz, byte[] cls) {
            this.xyz = xyz;
            this.cls = cls;
        }

        public int triCount() {
            return cls.length;
        }
    }

    /** What sets one airframe's CAD apart: where its meshes are, the .ork sections it stands for and its fin. */
    private record Spec(String name, String folder, double[] lengths, double[] fore, double[] aft, String[] sections,
                        double finRoot, double finTip, double finSweep, double finHeight, double finThickness,
                        String[] partNames, List<String> foreEndDown, double bodyMassG, double finMassG) {
        double lengthM() {
            double sum = 0;
            for (double l : lengths) sum += l;
            return sum;
        }
    }

    private static final Spec V2 = new Spec("ARC V2", "/cad/",
            new double[]{NOSE_LEN_M, UPPER_LEN_M, TRANSITION_LEN_M, LOWER_LEN_M},
            new double[]{0, UPPER_RADIUS_M, UPPER_RADIUS_M, LOWER_RADIUS_M},
            new double[]{UPPER_RADIUS_M, UPPER_RADIUS_M, LOWER_RADIUS_M, LOWER_RADIUS_M},
            new String[]{"nose cone", "upper tube", "transition", "lower tube"},
            FIN_ROOT_M, FIN_TIP_M, FIN_SWEEP_M, FIN_HEIGHT_M, FIN_THICKNESS_M,
            new String[]{"nose_cone", "upper_tube", "transition", "lower_tube", "motor_mount", "retainer_cap"}, List.of(),
            Double.NaN, Double.NaN);

    /**
     * MOD3C: 66 mm payload tube, boattail to a 40 mm tail, fins drawn at 50 mm span. The printed joints are not at the
     * .ork section ends (the tail is one part with the boattail), so its parts keep their own names. Masses are PLA
     * Basic, 1.2406 g per cm3 of extruded volume, the nickel cup in the nose included; the fin mass is for one fin as drawn.
     */
    private static final Spec MOD3C = new Spec("ARC MOD3C", "/cad/mod3c/",
            new double[]{0.100, 0.300, 0.115, 0.138},
            new double[]{0, 0.033, 0.033, 0.020},
            new double[]{0.033, 0.033, 0.020, 0.020},
            new String[]{"nose cone", "payload tube", "boattail", "tail tube"},
            0.130, 0.055, 0.055, 0.050, 0.00266,
            new String[]{"nose_cone", "upper", "mid", "lower_body", "motor_mount", "retainer_cap"},
            List.of("lower_body", "motor_mount"), 218.47, 9.041);

    private static final java.util.Map<Spec, CadModel> LOADED = new java.util.HashMap<>();

    private static synchronized CadModel load(Spec s) {
        CadModel m = LOADED.get(s);
        if (m == null) {
            try {
                m = new CadModel(s);
            } catch (IOException e) {
                throw new IllegalStateException("Could not read the bundled " + s.name + " CAD meshes: " + e.getMessage(), e);
            }
            LOADED.put(s, m);
        }
        return m;
    }

    /** ARC V2. */
    public static CadModel get() {
        return load(V2);
    }

    /** MOD3C. */
    public static CadModel mod3c() {
        return load(MOD3C);
    }

    /** The CAD airframe this rocket is, or null when it is neither. */
    public static CadModel match(RocketGeometryExtractor.Geometry g) {
        if (mismatch(V2, g) == null) return get();
        return mismatch(MOD3C, g) == null ? mod3c() : null;
    }

    /** Why {@link #match} is null, against the airframe the rocket is closest to; null when there is a match. */
    public static String noMatchReason(RocketGeometryExtractor.Geometry g) {
        String v2 = mismatch(V2, g), m3 = mismatch(MOD3C, g);
        if (v2 == null || m3 == null) return null;
        if (g == null || g.bodies.size() != 4) {
            return "the rocket does not have the four airframe sections of ARC V2 or MOD3C (nose, tube, transition, tube)";
        }
        RocketGeometryExtractor.BodyShape t = g.bodies.get(2);
        return t.aftRadius < t.foreRadius ? "it is not MOD3C: the " + m3 : "it is not ARC V2: the " + v2;
    }

    /** The CAD fin to conform to a fin set: MOD3C's (its tab fits a 40 mm tube) on tubes nearer 40 than 66 mm, else V2's. */
    static CadModel forFin(RocketGeometryExtractor.FinShape f) {
        double r = f.parentRadius;
        return r > 0 && r < (MOD3C.aft[3] + LOWER_RADIUS_M) / 2 ? mod3c() : get();
    }

    private final Spec spec;
    private final Mesh nose, upper, mid, lower, motorMount, retainer, fin;
    private Flat airframeOnly, airframeWithInternals;

    private CadModel(Spec s) throws IOException {
        spec = s;
        nose = read(s, "nose");
        upper = read(s, "upper");
        mid = read(s, "mid");
        lower = read(s, "lower");
        motorMount = read(s, "motor_mount");
        retainer = read(s, "retainer");
        fin = read(s, "fin");
    }

    /** "ARC V2" or "ARC MOD3C". */
    public String name() {
        return spec.name;
    }

    /** True for a part that prints with its forward end on the bed (more contact, or no overhang). */
    boolean printsForeEndDown(String part) {
        return spec.foreEndDown.contains(part);
    }

    /** "printed mass 254.6 g, PLA Basic" for this rocket: ARC V2 in the chosen filament, MOD3C (PLA Basic only) with its fins. */
    public String massNote(RocketGeometryExtractor.Geometry g) {
        if (Double.isNaN(spec.bodyMassG)) {
            return String.format("printed mass %.1f g, %s", PrintMaterial.current().printedMassG, PrintMaterial.current().label);
        }
        double fins = 0, one = volumeMm3(fin);
        for (RocketGeometryExtractor.FinShape f : g.fins) {
            fins += Math.max(1, f.finCount) * spec.finMassG * CadParts.volumeMm3(toTriangles(singleFin(f))) / one;
        }
        return String.format("printed mass %.1f g, %s", spec.bodyMassG + fins, PrintMaterial.BASIC.label);
    }

    private static double volumeMm3(Mesh m) {
        return CadParts.volumeMm3(new ArrayList<>(toTriangles(flatten(new Mesh[]{m}, new byte[]{CLASS_FIN}))));
    }

    private static Mesh read(Spec s, String name) throws IOException {
        String path = s.folder + name + ".arcmesh";
        try (InputStream raw = CadModel.class.getResourceAsStream(path)) {
            if (raw == null) throw new IOException("missing resource " + path);
            DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw), 1 << 16));
            byte[] magic = new byte[4];
            in.readFully(magic);
            if (!"ARCM".equals(new String(magic, StandardCharsets.US_ASCII))) throw new IOException("bad magic in " + path);
            int nv = Integer.reverseBytes(in.readInt());
            int nt = Integer.reverseBytes(in.readInt());
            float[] v = new float[nv * 3];
            for (int i = 0; i < v.length; i++) v[i] = Float.intBitsToFloat(Integer.reverseBytes(in.readInt()));
            int[] t = new int[nt * 3];
            for (int i = 0; i < t.length; i++) t[i] = Integer.reverseBytes(in.readInt());
            return new Mesh(v, t);
        }
    }

    /** Resource text of the part table (volumes, PLA masses, centres of gravity). */
    public static String partsJson() {
        try (InputStream in = CadModel.class.getResourceAsStream("/cad/arc_v2_parts.json")) {
            if (in == null) throw new IOException("missing /cad/arc_v2_parts.json");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Null when the loaded rocket is this airframe (nose, tube, transition, tube) within tolerance; otherwise a short
     * reason. Fins are free to differ, they are conformed separately.
     */
    public String mismatch(RocketGeometryExtractor.Geometry g) {
        return mismatch(spec, g);
    }

    private static String mismatch(Spec s, RocketGeometryExtractor.Geometry g) {
        if (g == null || g.bodies.size() != 4) {
            return "the rocket does not have the four airframe sections of " + s.name + " (nose, tube, transition, tube)";
        }
        RocketGeometryExtractor.BodyKind[] kinds = {
                RocketGeometryExtractor.BodyKind.NOSE_CONE, RocketGeometryExtractor.BodyKind.BODY_TUBE,
                RocketGeometryExtractor.BodyKind.TRANSITION, RocketGeometryExtractor.BodyKind.BODY_TUBE};
        double[] len = s.lengths, fore = s.fore, aft = s.aft;
        String[] names = s.sections;
        for (int i = 0; i < 4; i++) {
            RocketGeometryExtractor.BodyShape b = g.bodies.get(i);
            if (b.kind != kinds[i]) return names[i] + " is a different kind of section";
            if (Math.abs(b.length - len[i]) * 1000.0 > LENGTH_TOL_MM) {
                return String.format("%s is %.1f mm long (CAD: %.1f mm)", names[i], b.length * 1000.0, len[i] * 1000.0);
            }
            if (i > 0 && Math.abs(b.foreRadius - fore[i]) * 1000.0 > RADIUS_TOL_MM) {
                return String.format("%s fore radius is %.1f mm (CAD: %.1f mm)", names[i], b.foreRadius * 1000.0, fore[i] * 1000.0);
            }
            if (Math.abs(b.aftRadius - aft[i]) * 1000.0 > RADIUS_TOL_MM) {
                return String.format("%s aft radius is %.1f mm (CAD: %.1f mm)", names[i], b.aftRadius * 1000.0, aft[i] * 1000.0);
            }
        }
        return null;
    }

    /** Airframe, retainer and (optionally) the internal motor mount, plus conformed fins for every fin set. */
    public synchronized Flat build(RocketGeometryExtractor.Geometry g, boolean internals) {
        Flat base = internals ? airframeWithInternals() : airframeOnly();
        List<RocketGeometryExtractor.FinShape> fins = g == null ? new ArrayList<>() : g.fins;
        return append(base, finFlat(fins));
    }

    /** Only the fins (all fin sets), conformed to the given planforms. */
    public synchronized Flat buildFins(List<RocketGeometryExtractor.FinShape> fins) {
        return finFlat(fins);
    }

    public static List<MeshExporter.Triangle> toTriangles(Flat f) {
        List<MeshExporter.Triangle> out = new ArrayList<>(f.triCount());
        for (int i = 0; i < f.triCount(); i++) {
            int o = i * 9;
            out.add(new MeshExporter.Triangle(
                    new double[]{f.xyz[o], f.xyz[o + 1], f.xyz[o + 2]},
                    new double[]{f.xyz[o + 3], f.xyz[o + 4], f.xyz[o + 5]},
                    new double[]{f.xyz[o + 6], f.xyz[o + 7], f.xyz[o + 8]}));
        }
        return out;
    }

    public List<MeshExporter.Triangle> buildMesh(RocketGeometryExtractor.Geometry g) {
        return toTriangles(build(g, true));
    }

    public List<MeshExporter.Triangle> buildFinMesh(List<RocketGeometryExtractor.FinShape> fins) {
        return toTriangles(buildFins(fins));
    }

    /**
     * Each printed part of the airframe on its own, in the rocket frame: nose, upper, mid, lower, motor mount and
     * retainer cap (and MOD3C's nickel cup and 83 mm motor spacer). Fins come from {@link #singleFin}.
     */
    public synchronized java.util.LinkedHashMap<String, Flat> airframeParts() {
        java.util.LinkedHashMap<String, Flat> m = new java.util.LinkedHashMap<>();
        String[] n = spec.partNames;
        m.put(n[0], flatten(new Mesh[]{nose}, new byte[]{CLASS_AIRFRAME}));
        m.put(n[1], flatten(new Mesh[]{upper}, new byte[]{CLASS_AIRFRAME}));
        m.put(n[2], flatten(new Mesh[]{mid}, new byte[]{CLASS_AIRFRAME}));
        m.put(n[3], flatten(new Mesh[]{lower}, new byte[]{CLASS_AIRFRAME}));
        m.put(n[4], flatten(new Mesh[]{motorMount}, new byte[]{CLASS_INTERNAL}));
        m.put(n[5], flatten(new Mesh[]{retainer}, new byte[]{CLASS_INTERNAL}));
        if (spec == MOD3C) {
            try {
                m.put("ballast_cup", flatten(new Mesh[]{read(spec, "ballast_cup")}, new byte[]{CLASS_INTERNAL}));
                m.put("motor_spacer", flatten(new Mesh[]{read(spec, "motor_spacer")}, new byte[]{CLASS_INTERNAL}));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return m;
    }

    /** One fin (airfoil section and root tab) conformed to the fin set's planform, at 0 rotation in the rocket frame. */
    public synchronized Flat singleFin(RocketGeometryExtractor.FinShape fs) {
        RocketGeometryExtractor.FinShape one = RocketGeometryExtractor.copyOf(fs);
        one.finCount = 1;
        one.baseRotationRad = 0;
        return finFlat(List.of(one));
    }

    private Flat airframeOnly() {
        if (airframeOnly == null) {
            airframeOnly = flatten(new Mesh[]{nose, upper, mid, lower, retainer},
                    new byte[]{CLASS_AIRFRAME, CLASS_AIRFRAME, CLASS_AIRFRAME, CLASS_AIRFRAME, CLASS_INTERNAL});
        }
        return airframeOnly;
    }

    private Flat airframeWithInternals() {
        if (airframeWithInternals == null) {
            Mesh[] all = {nose, upper, mid, lower, retainer, motorMount};
            byte[] cls = {CLASS_AIRFRAME, CLASS_AIRFRAME, CLASS_AIRFRAME, CLASS_AIRFRAME, CLASS_INTERNAL, CLASS_INTERNAL};
            if (spec == MOD3C) {
                try {
                    all = new Mesh[]{nose, upper, mid, lower, retainer, motorMount, read(spec, "ballast_cup"), read(spec, "motor_spacer")};
                    cls = java.util.Arrays.copyOf(cls, 8);
                    cls[6] = cls[7] = CLASS_INTERNAL;
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
            airframeWithInternals = flatten(all, cls);
        }
        return airframeWithInternals;
    }

    private static Flat flatten(Mesh[] meshes, byte[] classes) {
        int n = 0;
        for (Mesh m : meshes) n += m.triCount();
        float[] xyz = new float[n * 9];
        byte[] cls = new byte[n];
        int tri = 0;
        for (int k = 0; k < meshes.length; k++) {
            Mesh m = meshes[k];
            for (int i = 0; i < m.triCount(); i++, tri++) {
                for (int c = 0; c < 3; c++) {
                    int vi = m.t[i * 3 + c] * 3;
                    xyz[tri * 9 + c * 3] = m.v[vi];
                    xyz[tri * 9 + c * 3 + 1] = m.v[vi + 1];
                    xyz[tri * 9 + c * 3 + 2] = m.v[vi + 2];
                }
                cls[tri] = classes[k];
            }
        }
        return new Flat(xyz, cls);
    }

    private static Flat append(Flat a, Flat b) {
        if (b.triCount() == 0) return a;
        float[] xyz = new float[a.xyz.length + b.xyz.length];
        System.arraycopy(a.xyz, 0, xyz, 0, a.xyz.length);
        System.arraycopy(b.xyz, 0, xyz, a.xyz.length, b.xyz.length);
        byte[] cls = new byte[a.cls.length + b.cls.length];
        System.arraycopy(a.cls, 0, cls, 0, a.cls.length);
        System.arraycopy(b.cls, 0, cls, a.cls.length, b.cls.length);
        return new Flat(xyz, cls);
    }

    private Flat finFlat(List<RocketGeometryExtractor.FinShape> fins) {
        int total = 0;
        for (RocketGeometryExtractor.FinShape f : fins) total += Math.max(1, f.finCount) * fin.triCount();
        float[] xyz = new float[total * 9];
        byte[] cls = new byte[total];
        int tri = 0;
        for (RocketGeometryExtractor.FinShape fs : fins) {
            int count = Math.max(1, fs.finCount);
            // Template planform, millimetres from the nose tip.
            double rb0 = spec.aft[3] * 1000.0, h0 = spec.finHeight * 1000.0;
            double le0 = (spec.lengthM() - spec.finRoot) * 1000.0, sw0 = spec.finSweep * 1000.0;
            double cr0 = spec.finRoot * 1000.0, ct0 = spec.finTip * 1000.0;
            // Requested planform.
            double rb1 = fs.parentRadius * 1000.0, h1 = fs.height * 1000.0;
            double le1 = fs.xStart * 1000.0, sw1 = fs.sweep * 1000.0;
            double cr1 = fs.rootChord * 1000.0, ct1 = fs.tipChord * 1000.0;
            double hScale = h0 > 0 ? h1 / h0 : 1.0;
            // Thickness follows the .ork (MOD3B prints 4 mm fins, the CAD fin is 2.66 mm); airfoil shape is kept.
            double tScale = fs.thickness > 0 ? fs.thickness / spec.finThickness : 1.0;
            for (int k = 0; k < count; k++) {
                double theta = fs.baseRotationRad + k * 2 * Math.PI / count;
                double ct = Math.cos(theta), st = Math.sin(theta);
                for (int i = 0; i < fin.triCount(); i++, tri++) {
                    for (int c = 0; c < 3; c++) {
                        int vi = fin.t[i * 3 + c] * 3;
                        double a = fin.v[vi], rho = fin.v[vi + 1], t = fin.v[vi + 2] * tScale;
                        double s = rho > rb0 ? Math.min(1.0, (rho - rb0) / h0) : 0.0;
                        double leS = le0 + sw0 * s, chord0 = cr0 + (ct0 - cr0) * s;
                        double u = chord0 > 1e-9 ? (a - leS) / chord0 : 0.0;
                        double chord1 = cr1 + (ct1 - cr1) * s;
                        double a1 = le1 + sw1 * s + u * chord1;
                        double rho1 = rho > rb0 ? rb1 + (rho - rb0) * hScale : rho + (rb1 - rb0);
                        xyz[tri * 9 + c * 3] = (float) a1;
                        xyz[tri * 9 + c * 3 + 1] = (float) (rho1 * ct - t * st);
                        xyz[tri * 9 + c * 3 + 2] = (float) (rho1 * st + t * ct);
                    }
                    cls[tri] = CLASS_FIN;
                }
            }
        }
        return new Flat(xyz, cls);
    }
}
