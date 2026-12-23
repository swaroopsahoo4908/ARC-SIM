package com.arc.sim;

import com.arc.sim.lib.Designs;
import info.openrocket.core.rocketcomponent.Rocket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Per-part CAD export used by the Design Solver, Weather-Driven Design and the Geometry Exporter. */
class CadPartsTest {

    private static RocketGeometryExtractor.Geometry geo(File ork) throws Exception {
        Rocket r = new SimRunner(ork).getDocument().getRocket();
        return RocketGeometryExtractor.extract(r);
    }

    private static Map<String, CadParts.Part> byName(List<CadParts.Part> parts) {
        Map<String, CadParts.Part> m = new HashMap<>();
        for (CadParts.Part p : parts) m.put(p.name, p);
        return m;
    }

    /** Every edge used by exactly two triangles, once in each direction: a closed, consistently wound solid. */
    private static void assertClosed(String name, List<MeshExporter.Triangle> tris) {
        Map<String, Integer> directed = new HashMap<>();
        for (MeshExporter.Triangle t : tris) {
            for (int e = 0; e < 3; e++) {
                double[] a = t.v[e], b = t.v[(e + 1) % 3];
                directed.merge(key(a) + ">" + key(b), 1, Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> e : directed.entrySet()) {
            assertEquals(1, e.getValue(), name + ": edge used twice in one direction");
            String[] ab = e.getKey().split(">");
            assertTrue(directed.containsKey(ab[1] + ">" + ab[0]), name + ": open edge");
        }
    }

    private static String key(double[] v) {
        return Math.round(v[0] * 1000) + "," + Math.round(v[1] * 1000) + "," + Math.round(v[2] * 1000);
    }

    @Test
    void v2TemplateGivesTheSixCadPartsAndOneFin() throws Exception {
        RocketGeometryExtractor.Geometry g = geo(CadTemplate.extractBundled());
        List<CadParts.Part> parts = CadParts.build(g, true);
        Map<String, CadParts.Part> m = byName(parts);
        assertEquals(List.of("nose_cone", "upper_tube", "transition", "lower_tube", "motor_mount", "retainer_cap", "fin"),
                parts.stream().map(p -> p.name).toList());
        assertTrue(m.get("fin").note.contains("1 of 4"));
        // One fin, lying flat: thickness along Z, root chord along X.
        double[] fb = CadParts.bounds(m.get("fin").tris);
        assertEquals(0, fb[0], 1e-6);
        assertEquals(0, fb[2], 1e-6);
        assertEquals(130.0, fb[3] - fb[0], 0.5);
        assertTrue(fb[5] - fb[2] < 4.0, "fin lies flat, z extent " + (fb[5] - fb[2]));
        // A single fin has a quarter of the volume of the four-fin mesh.
        double all = CadParts.volumeMm3(CadModel.get().buildFinMesh(g.fins));
        assertEquals(all / 4, CadParts.volumeMm3(m.get("fin").tris), all * 0.01);
        // Body parts stand on their aft face, nose up.
        for (String n : List.of("nose_cone", "upper_tube", "transition", "lower_tube")) {
            double[] b = CadParts.bounds(m.get(n).tris);
            assertEquals(0, b[2], 1e-6, n);
            assertEquals(0, (b[0] + b[3]) / 2, 3.0, n + " centred on the axis");
        }
        assertEquals(152.0, CadParts.bounds(m.get("nose_cone").tris)[5], 0.5);
    }

    @Test
    void otherAirframesGiveClosedGeneratedSolids() throws Exception {
        RocketGeometryExtractor.Geometry g = geo(Designs.extract(Designs.byId("MOD3B")));
        List<CadParts.Part> parts = CadParts.build(g, false);
        assertEquals(5, parts.size(), "four body sections and one fin");
        for (CadParts.Part p : parts) assertClosed(p.name, p.tris);
        Map<String, CadParts.Part> m = byName(parts);
        // 40 mm x 150 mm aft tube; the 32-sided section is 0.64 % under the true circle.
        assertEquals(Math.PI * 20 * 20 * 150, CadParts.volumeMm3(m.get("04_body_tube").tris), Math.PI * 20 * 20 * 150 * 0.01);
        // MOD3B fin: root 130, tip 55, span 70, 4.0 mm thick.
        assertEquals((130 + 55) / 2.0 * 70 * 4.0, CadParts.volumeMm3(m.get("fin").tris), 1.0);
        double[] nb = CadParts.bounds(m.get("01_nose_cone").tris);
        assertEquals(100.0, nb[5] - nb[2], 0.01);
    }

    @Test
    void mod3cGivesItsPrintablePartsTheRightWayUp() throws Exception {
        RocketGeometryExtractor.Geometry g = geo(Designs.extract(Designs.byId("MOD3C-CAD")));
        List<CadParts.Part> parts = CadParts.build(g, true);
        assertEquals(List.of("nose_cone", "upper", "mid", "lower_body", "motor_mount", "retainer_cap", "ballast_cup", "motor_spacer", "fin"),
                parts.stream().map(p -> p.name).toList());
        // B-rep volumes (cm3) and print heights (mm) of the delivered STEP files.
        double[] cm3 = {24.350, 40.957, 41.627, 38.214, 25.985, 4.367, 5.773, 4.351, 9.590}, high = {100, 162.5, 209, 253, 118.75, 12.5, 46.6, 32.5, 2.66};
        for (int i = 0; i < cm3.length; i++) {
            CadParts.Part p = parts.get(i);
            assertClosed(p.name, p.tris);
            assertEquals(cm3[i], CadParts.volumeMm3(p.tris) / 1000, 0.01, p.name);
            double[] b = CadParts.bounds(p.tris);
            assertEquals(0, b[2], 1e-3, p.name);
            assertEquals(high[i], b[5], i == 8 ? 0.8 : 0.1, p.name);
            assertTrue(p.note.startsWith("ARC MOD3C CAD"), p.note);
        }
        // The lower body stands on its 66 mm forward end, the 40 mm tail up.
        double wideLow = 0, wideHigh = 0;
        for (MeshExporter.Triangle t : parts.get(3).tris) {
            for (double[] v : t.v) {
                if (v[2] < 40) wideLow = Math.max(wideLow, Math.hypot(v[0], v[1]));
                if (v[2] > 250) wideHigh = Math.max(wideHigh, Math.hypot(v[0], v[1]));
            }
        }
        assertTrue(wideLow > 29 && wideHigh < 24, wideLow + " / " + wideHigh);
    }

    @Test
    void singleFinsGiveOneFinPerFinSet() throws Exception {
        RocketGeometryExtractor.Geometry g = geo(Designs.extract(Designs.byId("MOD3C")));
        List<CadParts.Part> fins = CadParts.singleFins(g.fins, true);
        assertEquals(g.fins.size(), fins.size());
        double[] b = CadParts.bounds(fins.get(0).tris);
        assertTrue(b[5] - b[2] < 4.0, "one fin, flat");
    }

    @Test
    void writesStlObjAndPartTable(@TempDir Path tmp) throws Exception {
        RocketGeometryExtractor.Geometry g = geo(CadTemplate.extractBundled());
        List<CadParts.Part> parts = CadParts.build(g, true);
        List<File> files = CadParts.write(parts, tmp.toFile(), "T");
        assertEquals(parts.size() * 2, files.size());
        File stl = new File(tmp.toFile(), "T_fin.stl");
        assertEquals(84 + 50L * byName(parts).get("fin").tris.size(), stl.length(), "binary STL");
        List<String> csv = Files.readAllLines(tmp.resolve("parts.csv"));
        assertEquals(parts.size() + 1, csv.size());
        assertTrue(csv.get(0).startsWith("part,stl,obj"));
    }
}
