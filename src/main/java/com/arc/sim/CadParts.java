package com.arc.sim;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Splits a rocket into its printable parts and writes each one to its own STL and OBJ, placed for printing.
 *
 * <p>With the team CAD model (when the airframe is ARC V2 or MOD3C) the parts are the real printable ones: for V2 nose
 * cone, upper tube, transition, lower tube, motor mount, retainer cap, and one fin per fin set conformed to the solved
 * planform. Otherwise every body section of the .ork becomes a closed solid (outer surface and end caps, no wall) and
 * every fin set gives one fin: the CAD airfoil fin conformed to the planform and thickness when the CAD model is
 * selected, a flat plate otherwise.
 *
 * <p>Placement: body parts stand on their aft face with the rocket axis along +Z (nose up), centred on X = Y = 0
 * (MOD3C's lower body and motor mount stand on their forward end, which is how they print).
 * A fin lies flat on its side with the root edge along +X, span along +Y and thickness along +Z, its corner at the
 * origin. Units are millimetres. A {@code parts.csv} lists each file with its size, volume and triangle count.
 */
public final class CadParts {

    private CadParts() {
    }

    public static final class Part {
        public final String name;
        public final List<MeshExporter.Triangle> tris;
        public final String note;

        Part(String name, List<MeshExporter.Triangle> tris, String note) {
            this.name = name;
            this.tris = tris;
            this.note = note;
        }
    }

    /** The rocket's parts, already placed for printing. */
    public static List<Part> build(RocketGeometryExtractor.Geometry geo, boolean preferCad) {
        List<Part> parts = new ArrayList<>();
        CadModel m = preferCad ? CadModel.match(geo) : null;
        if (preferCad && m == null) {
            System.out.println("Team CAD model not used for the parts (" + CadModel.noMatchReason(geo)
                    + "); exporting generated body sections instead (fins still use the CAD airfoil).");
        }
        if (m != null) {
            for (Map.Entry<String, CadModel.Flat> e : m.airframeParts().entrySet()) {
                parts.add(new Part(e.getKey(), upright(CadModel.toTriangles(e.getValue()), m.printsForeEndDown(e.getKey())),
                        m.name() + " CAD" + ("motor_spacer".equals(e.getKey()) ? ", for 83 mm motors (F20W, F42T)"
                        : "ballast_cup".equals(e.getKey()) ? ", screws into the nose; holds up to 23 US nickels" : "")));
            }
            int i = 1;
            for (RocketGeometryExtractor.FinShape fs : geo.fins) {
                String name = geo.fins.size() == 1 ? "fin" : "fin_set" + i;
                parts.add(new Part(name, flat(CadModel.toTriangles(m.singleFin(fs))), finNote(fs, m.name() + " CAD airfoil, conformed")));
                i++;
            }
        } else {
            int n = 1;
            for (RocketGeometryExtractor.BodyShape b : geo.bodies) {
                String kind = switch (b.kind) {
                    case NOSE_CONE -> "nose_cone";
                    case TRANSITION -> "transition";
                    default -> "body_tube";
                };
                parts.add(new Part(String.format(Locale.ROOT, "%02d_%s", n++, kind), upright(MeshExporter.buildBodySolid(b), false),
                        "generated solid, no wall" + (b.label == null ? "" : " (" + b.label + ")")));
            }
            // The CAD airfoil fin conforms to any planform, so it is used whenever the CAD model is asked for.
            parts.addAll(singleFins(geo.fins, preferCad));
        }
        return parts;
    }

    /** One fin of each fin set, placed flat for printing. */
    public static List<Part> singleFins(List<RocketGeometryExtractor.FinShape> fins, boolean preferCad) {
        List<Part> parts = new ArrayList<>();
        int i = 1;
        for (RocketGeometryExtractor.FinShape fs : fins) {
            String name = fins.size() == 1 ? "fin" : "fin_set" + i;
            List<MeshExporter.Triangle> t = preferCad
                    ? CadModel.toTriangles(CadModel.forFin(fs).singleFin(fs))
                    : MeshExporter.buildSingleFlatFin(fs);
            parts.add(new Part(name, flat(t), finNote(fs, preferCad ? CadModel.forFin(fs).name() + " CAD airfoil, conformed" : "generated flat plate")));
            i++;
        }
        return parts;
    }

    /**
     * Writes {@code <base>_<part>.stl} (binary) and {@code .obj} for every part into {@code dir}, plus parts.csv.
     * Returns the files written, STL first.
     */
    public static List<File> write(List<Part> parts, File dir, String base) throws IOException {
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Could not create " + dir.getAbsolutePath());
        List<File> written = new ArrayList<>();
        try (PrintWriter csv = new PrintWriter(new File(dir, "parts.csv"), StandardCharsets.UTF_8)) {
            csv.println("part,stl,obj,size_x_mm,size_y_mm,size_z_mm,volume_cm3,triangles,source");
            for (Part p : parts) {
                File stl = new File(dir, base + "_" + p.name + ".stl");
                File obj = new File(dir, base + "_" + p.name + ".obj");
                MeshExporter.writeBinaryStl(p.tris, stl, base + "_" + p.name);
                MeshExporter.writeObj(p.tris, obj, base + "_" + p.name);
                written.add(stl);
                written.add(obj);
                double[] bb = bounds(p.tris);
                csv.printf(Locale.ROOT, "%s,%s,%s,%.2f,%.2f,%.2f,%.3f,%d,\"%s\"%n", p.name, stl.getName(), obj.getName(),
                        bb[3] - bb[0], bb[4] - bb[1], bb[5] - bb[2], volumeMm3(p.tris) / 1000.0, p.tris.size(), p.note);
            }
        }
        return written;
    }

    /** Builds, writes and logs the parts of {@code geo}; returns the folder. */
    public static File export(RocketGeometryExtractor.Geometry geo, boolean preferCad, File dir, String base) throws IOException {
        List<Part> parts = build(geo, preferCad);
        write(parts, dir, base);
        StringBuilder sb = new StringBuilder();
        for (Part p : parts) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(p.name);
        }
        System.out.println("Exported " + parts.size() + " CAD parts (STL + OBJ, mm) to " + dir.getAbsolutePath() + ": " + sb);
        return dir;
    }

    // ------------------------------------------------------------------ placement

    /**
     * Rocket frame (x aft from the tip) to print frame: axis along +Z, aft face on Z = 0, or the forward end when
     * foreDown. A rotation, not a mirror.
     */
    static List<MeshExporter.Triangle> upright(List<MeshExporter.Triangle> in, boolean foreDown) {
        double maxX = Double.NEGATIVE_INFINITY, minX = Double.POSITIVE_INFINITY;
        for (MeshExporter.Triangle t : in) {
            for (double[] v : t.v) {
                maxX = Math.max(maxX, v[0]);
                minX = Math.min(minX, v[0]);
            }
        }
        List<MeshExporter.Triangle> out = new ArrayList<>(in.size());
        for (MeshExporter.Triangle t : in) {
            double[][] p = new double[3][];
            for (int c = 0; c < 3; c++) {
                p[c] = foreDown ? new double[]{t.v[c][1], t.v[c][2], t.v[c][0] - minX}
                        : new double[]{t.v[c][2], t.v[c][1], maxX - t.v[c][0]};
            }
            out.add(new MeshExporter.Triangle(p[0], p[1], p[2]));
        }
        return out;
    }

    /** A fin at 0 rotation (span along +Y, thickness along Z) is already flat; move its bounding box to the origin. */
    static List<MeshExporter.Triangle> flat(List<MeshExporter.Triangle> in) {
        double[] bb = bounds(in);
        List<MeshExporter.Triangle> out = new ArrayList<>(in.size());
        for (MeshExporter.Triangle t : in) {
            double[][] p = new double[3][];
            for (int c = 0; c < 3; c++) p[c] = new double[]{t.v[c][0] - bb[0], t.v[c][1] - bb[1], t.v[c][2] - bb[2]};
            out.add(new MeshExporter.Triangle(p[0], p[1], p[2]));
        }
        return out;
    }

    // ------------------------------------------------------------------ measurements

    /** min x, y, z, max x, y, z */
    static double[] bounds(List<MeshExporter.Triangle> tris) {
        double[] b = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        for (MeshExporter.Triangle t : tris) {
            for (double[] v : t.v) {
                for (int d = 0; d < 3; d++) {
                    b[d] = Math.min(b[d], v[d]);
                    b[d + 3] = Math.max(b[d + 3], v[d]);
                }
            }
        }
        return b;
    }

    /** Enclosed volume by the divergence theorem; meaningful for closed meshes. */
    static double volumeMm3(List<MeshExporter.Triangle> tris) {
        double v = 0;
        for (MeshExporter.Triangle t : tris) {
            double[] a = t.v[0], b = t.v[1], c = t.v[2];
            v += a[0] * (b[1] * c[2] - b[2] * c[1]) - a[1] * (b[0] * c[2] - b[2] * c[0]) + a[2] * (b[0] * c[1] - b[1] * c[0]);
        }
        return Math.abs(v) / 6.0;
    }

    private static String finNote(RocketGeometryExtractor.FinShape fs, String source) {
        return String.format(Locale.ROOT, "%s; 1 of %d; root %.1f, tip %.1f, sweep %.1f, span %.1f, thickness %.2f mm", source,
                fs.finCount, fs.rootChord * 1000, fs.tipChord * 1000, fs.sweep * 1000, fs.height * 1000,
                (fs.thickness > 0 ? fs.thickness : (source.startsWith("ARC") ? CadModel.FIN_THICKNESS_M : 0.003)) * 1000);
    }
}
