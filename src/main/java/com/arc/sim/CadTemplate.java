package com.arc.sim;

import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.document.Simulation;
import info.openrocket.core.file.GeneralRocketLoader;
import info.openrocket.core.file.GeneralRocketSaver;
import info.openrocket.core.rocketcomponent.*;
import info.openrocket.core.rocketcomponent.position.AxialMethod;
import info.openrocket.core.startup.OpenRocketCore;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The ARC V2 template rocket: an OpenRocket file whose airframe, fins and masses come from the CAD (ARC_V2_1, the
 * 2026-12-04 revision), and whose motors, parachute, shock cord, eggs, altimeter and ballast come from CSWARCMOD1E.
 *
 * Masses: every printed part carries a mass override equal to its estimated print mass and a CG override at the
 * centroid of the extruded material (see {@code /cad/arc_v2_parts.json}: each part is sliced at 0.20 mm with Bambu
 * Studio's Standard settings, walls and solid layers count fully and sparse regions at 15%; the material factor is
 * calibrated on the weighed V2 prints). Non-printed items keep the MOD1E masses.
 *
 * Solver structure is the one the Design Solver and Weather-Driven Design expect (see {@link RocketComponents}): the ballast MassComponent sits
 * inside the lowest body tube of the last stage, there is one main Parachute, and the fins are a TrapezoidFinSet.
 * No other MassComponent may be added to the lowest tube, because the solver scales every MassComponent found there.
 *
 * Run {@code CadTemplate <CSWARCMOD1E.ork> <out.ork> [basic|aero]} to regenerate the file from the CAD part table.
 */
public final class CadTemplate {

    public static final String RESOURCE = "/cad/ARC_V2_template.ork";
    public static final String DISPLAY_NAME = "ARC V2.1 (CAD template)";

    private static PrintMaterial buildMaterial = PrintMaterial.BASIC;

    private CadTemplate() {
    }

    /** Copies the bundled template to a temp file and returns it. */
    public static File extractBundled() throws IOException {
        return extractBundled(PrintMaterial.current());
    }

    public static File extractBundled(PrintMaterial material) throws IOException {
        String res = material.templateResource();
        try (InputStream in = CadTemplate.class.getResourceAsStream(res)) {
            if (in == null) throw new IOException("bundled template " + res + " is missing");
            File tmp = File.createTempFile("arc-v2-template-" + material.id + "-", ".ork");
            tmp.deleteOnExit();
            Files.copy(in, tmp.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return tmp;
        }
    }

    public static final class PartMass {
        public final String id, name, orComponent;
        public final double volumeMm3, extrudedVolumeMm3, massG, cgFromNoseTipMm;

        PartMass(String id, String name, String orComponent, double volumeMm3, double extrudedVolumeMm3, double massG, double cg) {
            this.id = id;
            this.name = name;
            this.orComponent = orComponent;
            this.volumeMm3 = volumeMm3;
            this.extrudedVolumeMm3 = extrudedVolumeMm3;
            this.massG = massG;
            this.cgFromNoseTipMm = cg;
        }
    }

    public static List<PartMass> partTable() {
        return partTable(PrintMaterial.BASIC);
    }

    /** The printed parts with their estimated print mass in the given filament. */
    @SuppressWarnings("unchecked")
    public static List<PartMass> partTable(PrintMaterial material) {
        Object root = MiniJson.parse(CadModel.partsJson());
        List<PartMass> out = new ArrayList<>();
        for (Object o : (List<Object>) ((Map<String, Object>) root).get("parts")) {
            Map<String, Object> m = (Map<String, Object>) o;
            double mass = MiniJson.asDouble(m.get(material == PrintMaterial.AERO ? "massAeroG" : "massG"), 0);
            out.add(new PartMass((String) m.get("id"), (String) m.get("name"), (String) m.get("orComponent"),
                    MiniJson.asDouble(m.get("volumeMm3"), 0), MiniJson.asDouble(m.get("extrudedVolumeMm3"), 0), mass,
                    MiniJson.asDouble(m.get("cgFromNoseTipMm"), 0)));
        }
        return out;
    }

    public static double printedMassG() {
        return printedMassG(PrintMaterial.BASIC);
    }

    public static double printedMassG(PrintMaterial material) {
        double sum = 0;
        for (PartMass p : partTable(material)) sum += p.massG;
        return sum;
    }

    private static PartMass part(List<PartMass> t, String id) {
        for (PartMass p : t) if (p.id.equals(id)) return p;
        throw new IllegalStateException("part table has no entry '" + id + "'");
    }

    private static void override(RocketComponent c, PartMass p) {
        double startMm = c.getComponentLocations()[0].x * 1000.0;
        c.setMassOverridden(true);
        c.setOverrideMass(p.massG / 1000.0);
        c.setSubcomponentsOverriddenMass(false);
        c.setCGOverridden(true);
        c.setOverrideCGX((p.cgFromNoseTipMm - startMm) / 1000.0);
        c.setSubcomponentsOverriddenCG(false);
    }

    @SuppressWarnings("unchecked")
    private static double[][] profile(String section, String key) {
        Map<String, Object> root = (Map<String, Object>) MiniJson.parse(CadModel.partsJson());
        List<Object> pts = (List<Object>) ((Map<String, Object>) root.get(section)).get(key);
        double[][] out = new double[pts.size()][];
        for (int i = 0; i < out.length; i++) {
            List<Object> q = (List<Object>) pts.get(i);
            out[i] = new double[]{MiniJson.asDouble(q.get(0), 0), MiniJson.asDouble(q.get(1), 0)};
        }
        return out;
    }

    private static void place(RocketComponent c, AxialMethod m, double offsetM) {
        c.setAxialMethod(m);
        c.setAxialOffset(offsetM);
    }

    /** Builds the template document from CSWARCMOD1E. Returns a short report in {@code log}. */
    public static OpenRocketDocument build(File mod1eOrk, StringBuilder log) throws Exception {
        OpenRocketCore.initialize();
        OpenRocketDocument doc = new GeneralRocketLoader(mod1eOrk).load();
        Rocket rocket = doc.getRocket();
        rocket.setName(buildMaterial == PrintMaterial.BASIC ? DISPLAY_NAME : "ARC V2.1 (CAD template, " + buildMaterial.label + ")");
        List<PartMass> table = partTable(buildMaterial);

        RocketComponent stage = rocket.getChild(rocket.getChildCount() - 1);
        NoseCone nose = (NoseCone) stage.getChild(0);
        BodyTube upper = (BodyTube) stage.getChild(1);
        Transition trans = (Transition) stage.getChild(2);
        BodyTube lower = (BodyTube) stage.getChild(3);
        upper.setName("Upper");
        lower.setName("Lower");

        nose.setLength(CadModel.NOSE_LEN_M);
        nose.setAftRadius(CadModel.UPPER_RADIUS_M);
        nose.setThickness(0.0013);
        fitShape(nose, profile("nose", "profileFromTipMm"), "Nose cone", log);

        upper.setOuterRadiusAutomatic(true);
        upper.setLength(CadModel.UPPER_LEN_M);
        upper.setThickness(0.00084);

        trans.setLength(CadModel.TRANSITION_LEN_M);
        trans.setForeRadiusAutomatic(true);
        trans.setAftRadius(CadModel.LOWER_RADIUS_M);
        trans.setThickness(0.00084);
        fitShape(trans, profile("transition", "profileFromForeEndMm"), "Transition", log);

        lower.setOuterRadius(CadModel.LOWER_RADIUS_M);
        lower.setLength(CadModel.LOWER_LEN_M);
        lower.setThickness(0.00111);
        // The retainer cap holds the motor's aft end 12 mm behind the airframe; the 102 mm stop takes a 114 mm motor.
        lower.setMotorOverhang(0.012);

        // Payload and electronics: masses from MOD1E, positions in the V2.1 bays.
        for (int i = nose.getChildCount() - 1; i >= 0; i--) {
            RocketComponent c = nose.getChild(i);
            // Altimeter sled ends at the nose's threaded socket (18 mm deep), 134 mm from the tip.
            if (c instanceof MassComponent) place(c, AxialMethod.TOP, 0.134 - c.getLength());
        }
        int egg = 0;
        for (int i = upper.getChildCount() - 1; i >= 0; i--) {
            RocketComponent c = upper.getChild(i);
            if (c instanceof Bulkhead) {
                log.append("Removed MOD1E bulkhead from the upper tube (the CAD upper has its own conical bulkhead).\n");
                upper.removeChild(i);
            }
        }
        for (RocketComponent c : upper.getChildren()) {
            if (c instanceof MassComponent && c.getName().toLowerCase().contains("egg")) {
                // Eggs stack on the upper's bulkhead (coupler top at 312 mm from the tip) with MOD1E's 58 mm pitch and
                // 7 mm clearance: 260 to 305 mm and 202 to 247 mm.
                double topFromTip = c.getName().contains("1") ? 0.202 : 0.260;
                place(c, AxialMethod.TOP, topFromTip - CadModel.NOSE_LEN_M);
                egg++;
            } else if (c instanceof ShockCord) {
                place(c, AxialMethod.TOP, 0.392 - CadModel.NOSE_LEN_M);   // MOD1E: 80 mm aft of the upper/mid joint
            } else if (c instanceof Parachute) {
                place(c, AxialMethod.TOP, 0.412 - CadModel.NOSE_LEN_M);   // MOD1E: 100 mm aft of the joint
            }
        }
        if (egg != 2) log.append("Warning: expected two eggs in the upper tube, found ").append(egg).append(".\n");

        TrapezoidFinSet fins = null;
        InnerTube mount = null;
        List<RailButton> buttons = new ArrayList<>();
        for (RocketComponent c : lower.getChildren()) {
            if (c instanceof TrapezoidFinSet f && fins == null) fins = f;
            else if (c instanceof InnerTube t && mount == null) mount = t;
            else if (c instanceof RailButton rb) buttons.add(rb);
        }
        if (fins == null || mount == null) throw new IllegalStateException("MOD1E layout changed: fin set or engine mount not found");

        fins.setFilletRadius(0.0);
        fins.setFinShape(CadModel.FIN_ROOT_M, CadModel.FIN_TIP_M, CadModel.FIN_SWEEP_M, CadModel.FIN_HEIGHT_M, CadModel.FIN_THICKNESS_M);
        fins.setCrossSection(FinSet.CrossSection.AIRFOIL);
        place(fins, AxialMethod.BOTTOM, 0.0);

        mount.setOuterRadius(0.01643);
        mount.setThickness(0.01643 - 0.01475);
        mount.setLength(0.11875);
        place(mount, AxialMethod.BOTTOM, 0.012);   // positive = aft: the mount's threaded end sits 12 mm behind the airframe

        // Printed rail guides (oblong, 24.3 mm long, 6.2 mm proud): drag only, their mass is inside the lower print.
        while (buttons.size() < 2) {
            RailButton rb = new RailButton();
            lower.addChild(rb);
            buttons.add(rb);
        }
        double[] buttonCentreFromAftM = {0.040, 0.175};
        for (int i = 0; i < buttons.size(); i++) {
            RailButton rb = buttons.get(i);
            if (i >= 2) {
                lower.removeChild(rb);
                continue;
            }
            rb.setName("Rail guide " + (i + 1));
            rb.setOuterDiameter(0.00866);
            rb.setInnerDiameter(0.006);
            rb.setTotalHeight(0.0062);
            rb.setBaseHeight(0.0005);
            rb.setFlangeHeight(0.0024);
            rb.setScrewHeight(0.0);
            rb.setAngleOffset(Math.PI);
            place(rb, AxialMethod.MIDDLE, CadModel.LOWER_LEN_M / 2.0 - buttonCentreFromAftM[i]);
            rb.setMassOverridden(true);
            rb.setOverrideMass(0.0);
        }

        override(nose, part(table, "nose"));
        override(upper, part(table, "upper"));
        override(trans, part(table, "transition"));
        override(lower, part(table, "lower"));
        override(fins, part(table, "fins"));
        override(mount, part(table, "motor_mount"));

        // Fresh simulation: keep MOD1E's launch conditions, drop its stale flight data.
        Simulation old = doc.getSimulationCount() > 0 ? doc.getSimulation(0) : null;
        Simulation fresh = new Simulation(doc, rocket);
        fresh.setName("Simulation 1");
        if (old != null) {
            fresh.setFlightConfigurationId(old.getFlightConfigurationId());
            fresh.getOptions().copyConditionsFrom(old.getOptions());
            doc.removeSimulation(old);
        }
        doc.addSimulation(fresh);
        return doc;
    }

    /** Picks the OpenRocket shape and parameter that best match a CAD radius profile (x from the fore end, mm). */
    static void fitShape(Transition t, double[][] cad, String label, StringBuilder log) {
        Transition.Shape[] shapes = {Transition.Shape.CONICAL, Transition.Shape.OGIVE, Transition.Shape.ELLIPSOID,
                Transition.Shape.POWER, Transition.Shape.PARABOLIC, Transition.Shape.HAACK};
        double bestErr = Double.MAX_VALUE, bestParam = 0;
        Transition.Shape bestShape = Transition.Shape.CONICAL;
        for (Transition.Shape s : shapes) {
            t.setShapeType(s);
            double lo = s.minParameter(), hi = s.maxParameter();
            int steps = (s.usesParameter() && hi > lo) ? 201 : 1;
            for (int k = 0; k < steps; k++) {
                double p = steps == 1 ? s.defaultParameter() : lo + (hi - lo) * k / (steps - 1);
                if (s.usesParameter()) t.setShapeParameter(p);
                double se = 0;
                for (double[] pt : cad) {
                    double d = t.getRadius(pt[0] / 1000.0) * 1000.0 - pt[1];
                    se += d * d;
                }
                double rms = Math.sqrt(se / cad.length);
                if (rms < bestErr) {
                    bestErr = rms;
                    bestShape = s;
                    bestParam = s.usesParameter() ? p : s.defaultParameter();
                }
            }
        }
        t.setShapeType(bestShape);
        if (bestShape.usesParameter()) t.setShapeParameter(bestParam);
        log.append(String.format("%s shape: %s (parameter %.3f), RMS error vs CAD profile %.2f mm.%n", label,
                bestShape.name(), bestParam, bestErr));
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3) {
            System.err.println("usage: CadTemplate <CSWARCMOD1E.ork> <out.ork> [basic|aero, default basic]");
            System.exit(2);
        }
        if (args.length == 3) buildMaterial = PrintMaterial.fromId(args[2]);
        StringBuilder log = new StringBuilder();
        OpenRocketDocument doc = build(new File(args[0]), log);
        File out = new File(args[1]);
        new GeneralRocketSaver().save(out, doc);
        System.out.print(log);
        System.out.printf("Printed-part mass (%s, estimated): %.2f g%n", buildMaterial.label, printedMassG(buildMaterial));
        System.out.println("Wrote " + out.getAbsolutePath());
    }
}
