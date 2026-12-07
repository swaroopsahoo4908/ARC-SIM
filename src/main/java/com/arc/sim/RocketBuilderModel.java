package com.arc.sim;

import info.openrocket.core.aerodynamics.BarrowmanCalculator;
import info.openrocket.core.aerodynamics.FlightConditions;
import info.openrocket.core.database.motor.ThrustCurveMotorSet;
import info.openrocket.core.database.motor.ThrustCurveMotorSetDatabase;
import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.document.OpenRocketDocumentFactory;
import info.openrocket.core.document.Simulation;
import info.openrocket.core.file.GeneralRocketLoader;
import info.openrocket.core.file.GeneralRocketSaver;
import info.openrocket.core.file.motor.GeneralMotorLoader;
import info.openrocket.core.logging.WarningSet;
import info.openrocket.core.masscalc.MassCalculator;
import info.openrocket.core.masscalc.RigidBody;
import info.openrocket.core.material.Material;
import info.openrocket.core.motor.Manufacturer;
import info.openrocket.core.motor.Motor;
import info.openrocket.core.motor.MotorConfiguration;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.*;
import info.openrocket.core.startup.Application;
import info.openrocket.core.startup.OpenRocketCore;
import info.openrocket.core.util.Coordinate;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

public class RocketBuilderModel {

    private final OpenRocketDocument document;
    private final Rocket rocket;
    private FlightConfigurationId activeFcid;

    static {
        OpenRocketCore.initialize();
    }

    private RocketBuilderModel(OpenRocketDocument document, FlightConfigurationId activeFcid) {
        this.document = document;
        this.rocket = document.getRocket();
        this.activeFcid = activeFcid;
    }

    public static RocketBuilderModel newRocket() {
        OpenRocketDocument doc = OpenRocketDocumentFactory.createNewRocket();
        Rocket rocket = doc.getRocket();
        FlightConfigurationId fcid = new FlightConfigurationId();
        rocket.createFlightConfiguration(fcid);
        rocket.setSelectedConfiguration(fcid);

        Simulation sim = new Simulation(doc, rocket);
        sim.setName("Simulation 1");
        sim.setFlightConfigurationId(fcid);
        doc.addSimulation(sim);

        return new RocketBuilderModel(doc, fcid);
    }

    /** The ARC V2 template (CAD airframe, MOD1E motor / parachute / payload / ballast). Falls back to a blank rocket. */
    public static RocketBuilderModel newFromCadTemplate() {
        return newFromCadTemplate(PrintMaterial.current());
    }

    public static RocketBuilderModel newFromCadTemplate(PrintMaterial material) {
        try {
            return loadFromOrk(CadTemplate.extractBundled(material));
        } catch (Exception e) {
            System.err.println("Could not load the bundled ARC V2 template (" + e.getMessage() + "); starting blank.");
            return newRocket();
        }
    }

    public static RocketBuilderModel loadFromOrk(File orkFile) throws Exception {
        GeneralRocketLoader loader = new GeneralRocketLoader(orkFile);
        OpenRocketDocument doc = loader.load();
        Rocket rocket = doc.getRocket();

        FlightConfigurationId fcid;
        if (doc.getSimulationCount() > 0) {
            fcid = doc.getSimulation(0).getFlightConfigurationId();
        } else {
            fcid = new FlightConfigurationId();
            rocket.createFlightConfiguration(fcid);
            Simulation sim = new Simulation(doc, rocket);
            sim.setName("Simulation 1");
            sim.setFlightConfigurationId(fcid);
            doc.addSimulation(sim);
        }
        rocket.setSelectedConfiguration(fcid);

        return new RocketBuilderModel(doc, fcid);
    }

    public void saveToOrk(File out) throws Exception {
        new GeneralRocketSaver().save(out, document);
    }

    public OpenRocketDocument getDocument() {
        return document;
    }

    public Rocket getRocket() {
        return rocket;
    }

    public FlightConfigurationId getActiveFcid() {
        return activeFcid;
    }

    public RocketGeometryExtractor.Geometry previewGeometry() {
        return RocketGeometryExtractor.extract(rocket);
    }

    public enum StabilityRating {
        UNSTABLE, MARGINAL, STABLE, OVERSTABLE, UNKNOWN
    }

    public static final class StabilityInfo {
        public final boolean ok;
        public final String error;
        public final double massKg;
        public final double cgXM;
        public final double cpXM;
        public final double referenceDiameterM;
        public final double marginCalibers;
        public final StabilityRating rating;
        public final List<String> warnings;

        private StabilityInfo(boolean ok, String error, double massKg, double cgXM, double cpXM,
                               double referenceDiameterM, double marginCalibers, StabilityRating rating,
                               List<String> warnings) {
            this.ok = ok;
            this.error = error;
            this.massKg = massKg;
            this.cgXM = cgXM;
            this.cpXM = cpXM;
            this.referenceDiameterM = referenceDiameterM;
            this.marginCalibers = marginCalibers;
            this.rating = rating;
            this.warnings = warnings;
        }

        private static StabilityInfo failure(String error) {
            return new StabilityInfo(false, error, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, StabilityRating.UNKNOWN, List.of());
        }
    }

    public StabilityInfo computeStability() {
        try {
            FlightConfiguration config = rocket.getSelectedConfiguration();
            FlightConditions conditions = new FlightConditions(config);
            conditions.setMach(0.3);
            double refLength = conditions.getRefLength();
            if (!(refLength > 1e-9)) {
                return StabilityInfo.failure("No body diameter yet -- add a body tube or nose cone first.");
            }

            WarningSet warningSet = new WarningSet();
            BarrowmanCalculator barrowman = new BarrowmanCalculator();
            Coordinate cp = barrowman.getCP(config, conditions, warningSet);

            RigidBody launchMass = MassCalculator.calculateLaunch(config);
            Coordinate cg = launchMass.getCM();

            double margin = (cp.x - cg.x) / refLength;
            StabilityRating rating;
            if (Double.isNaN(margin)) {
                rating = StabilityRating.UNKNOWN;
            } else if (margin < 1.0) {
                rating = StabilityRating.UNSTABLE;
            } else if (margin < 1.5) {
                rating = StabilityRating.MARGINAL;
            } else if (margin <= 2.5) {
                rating = StabilityRating.STABLE;
            } else {
                rating = StabilityRating.OVERSTABLE;
            }

            List<String> warnings = new ArrayList<>();
            for (Object w : warningSet) warnings.add(w.toString());

            return new StabilityInfo(true, null, launchMass.getMass(), cg.x, cp.x, refLength, margin, rating, warnings);
        } catch (Exception e) {
            return StabilityInfo.failure("Not enough geometry to compute stability yet (" + e.getClass().getSimpleName() + ").");
        }
    }

    public enum ComponentType {
        AXIAL_STAGE("Stage", AxialStage.class, AxialStage::new),
        NOSE_CONE("Nose Cone", NoseCone.class, () -> {
            NoseCone nc = new NoseCone();
            nc.setLength(0.25);
            nc.setBaseRadius(0.033);
            nc.setThickness(0.0015);
            nc.setMaterial(MaterialCatalog.defaultBulk());
            return nc;
        }),
        BODY_TUBE("Body Tube", BodyTube.class, () -> {
            BodyTube bt = new BodyTube();
            bt.setLength(0.3);
            bt.setOuterRadius(0.033);
            bt.setThickness(0.0015);
            bt.setMaterial(MaterialCatalog.defaultBulk());
            return bt;
        }),
        TRANSITION("Transition", Transition.class, () -> {
            Transition t = new Transition();
            t.setLength(0.1);
            t.setForeRadius(0.033);
            t.setAftRadius(0.02);
            t.setThickness(0.0015);
            t.setMaterial(MaterialCatalog.defaultBulk());
            return t;
        }),
        TRAPEZOID_FIN_SET("Trapezoid Fin Set", TrapezoidFinSet.class, () -> {
            TrapezoidFinSet f = new TrapezoidFinSet();
            f.setFinCount(4);
            f.setRootChord(0.15);
            f.setTipChord(0.05);
            f.setSweep(0.08);
            f.setHeight(0.08);
            f.setThickness(0.003);
            f.setMaterial(MaterialCatalog.defaultBulk());
            return f;
        }),
        ELLIPTICAL_FIN_SET("Elliptical Fin Set", EllipticalFinSet.class, () -> {
            EllipticalFinSet f = new EllipticalFinSet();
            f.setFinCount(4);
            f.setLength(0.15);
            f.setHeight(0.08);
            f.setThickness(0.003);
            f.setMaterial(MaterialCatalog.defaultBulk());
            return f;
        }),
        LAUNCH_LUG("Launch Lug", LaunchLug.class, () -> {
            LaunchLug l = new LaunchLug();
            l.setLength(0.03);
            l.setOuterRadius(0.0035);
            l.setThickness(0.0007);
            l.setMaterial(MaterialCatalog.defaultBulk());
            return l;
        }),
        RAIL_BUTTON("Rail Button", RailButton.class, RailButton::new),
        INNER_TUBE("Inner Tube (Motor Mount)", InnerTube.class, () -> {
            InnerTube it = new InnerTube();
            it.setLength(0.28);
            it.setOuterRadius(0.0145);
            it.setThickness(0.001);
            it.setMotorMount(true);
            it.setMaterial(MaterialCatalog.defaultBulk());
            return it;
        }),
        CENTERING_RING("Centering Ring", CenteringRing.class, () -> {
            CenteringRing r = new CenteringRing();
            r.setOuterRadius(0.033);
            r.setInnerRadius(0.0145);
            r.setThickness(0.003);
            r.setMaterial(MaterialCatalog.defaultBulk());
            return r;
        }),
        BULKHEAD("Bulkhead", Bulkhead.class, () -> {
            Bulkhead b = new Bulkhead();
            b.setOuterRadius(0.033);
            b.setThickness(0.006);
            b.setMaterial(MaterialCatalog.defaultBulk());
            return b;
        }),
        TUBE_COUPLER("Tube Coupler", TubeCoupler.class, () -> {
            TubeCoupler c = new TubeCoupler();
            c.setLength(0.08);
            c.setOuterRadius(0.031);
            c.setThickness(0.0015);
            c.setMaterial(MaterialCatalog.defaultBulk());
            return c;
        }),
        ENGINE_BLOCK("Engine Block", EngineBlock.class, () -> {
            EngineBlock e = new EngineBlock();
            e.setOuterRadius(0.0145);
            e.setInnerRadius(0.011);
            e.setThickness(0.0035);
            e.setMaterial(MaterialCatalog.defaultBulk());
            return e;
        }),
        MASS_COMPONENT("Mass Component (Ballast/Avionics)", MassComponent.class, () -> {
            MassComponent m = new MassComponent();
            m.setComponentMass(0.05);
            m.setLength(0.02);
            m.setRadius(0.02);
            return m;
        }),
        PARACHUTE("Parachute", Parachute.class, () -> {
            Parachute p = new Parachute();
            p.setDiameter(0.4);
            p.setMaterial(MaterialCatalog.defaultSurface());
            p.setLineMaterial(MaterialCatalog.defaultLine());
            return p;
        }),
        STREAMER("Streamer", Streamer.class, () -> {
            Streamer s = new Streamer();
            s.setStripLength(0.6);
            s.setStripWidth(0.075);
            s.setMaterial(MaterialCatalog.defaultSurface());
            return s;
        }),
        SHOCK_CORD("Shock Cord", ShockCord.class, () -> {
            ShockCord s = new ShockCord();
            s.setCordLength(1.2);
            s.setMaterial(MaterialCatalog.defaultLine());
            return s;
        });

        public final String displayName;
        public final Class<? extends RocketComponent> componentClass;
        public final Supplier<? extends RocketComponent> factory;

        ComponentType(String displayName, Class<? extends RocketComponent> componentClass,
                      Supplier<? extends RocketComponent> factory) {
            this.displayName = displayName;
            this.componentClass = componentClass;
            this.factory = factory;
        }

        public boolean isAddableTo(RocketComponent parent) {
            if (parent == null) return false;
            if (!parent.allowsChildren()) return false;
            try {
                return parent.isCompatible(componentClass);
            } catch (Exception e) {
                return false;
            }
        }
    }

    public RocketComponent addComponent(RocketComponent parent, ComponentType type) {
        RocketComponent child = type.factory.get();
        parent.addChild(child);
        return child;
    }

    public void removeComponent(RocketComponent c) {
        RocketComponent parent = c.getParent();
        if (parent == null) {
            throw new IllegalArgumentException("Cannot remove the rocket root.");
        }
        parent.removeChild(c);
    }

    public void moveComponentUp(RocketComponent c) {
        RocketComponent parent = c.getParent();
        if (parent == null) return;
        int idx = parent.getChildPosition(c);
        if (idx > 0) parent.moveChild(c, idx - 1);
    }

    public void moveComponentDown(RocketComponent c) {
        RocketComponent parent = c.getParent();
        if (parent == null) return;
        int idx = parent.getChildPosition(c);
        if (idx < parent.getChildCount() - 1) parent.moveChild(c, idx + 1);
    }

    /**
     * Material lists for the builder's dropdowns. Delegates to {@link com.arc.sim.lib.MaterialLibrary}, which holds
     * OpenRocket's material database, extra rocketry stock and the user's custom materials (saved between sessions).
     */
    public static final class MaterialCatalog {
        private MaterialCatalog() {
        }

        public static List<Material> bulkMaterials() {
            return com.arc.sim.lib.MaterialLibrary.list(Material.Type.BULK);
        }

        public static List<Material> surfaceMaterials() {
            return com.arc.sim.lib.MaterialLibrary.list(Material.Type.SURFACE);
        }

        public static List<Material> lineMaterials() {
            return com.arc.sim.lib.MaterialLibrary.list(Material.Type.LINE);
        }

        public static Material defaultBulk() {
            Material m = com.arc.sim.lib.MaterialLibrary.find(Material.Type.BULK, "Carbon Fiber, Woven (CFRP)");
            return m != null ? m : bulkMaterials().get(0);
        }

        public static Material defaultSurface() {
            Material m = com.arc.sim.lib.MaterialLibrary.find(Material.Type.SURFACE, "Ripstop nylon");
            return m != null ? m : surfaceMaterials().get(0);
        }

        public static Material defaultLine() {
            Material m = com.arc.sim.lib.MaterialLibrary.find(Material.Type.LINE, "Kevlar 12-strand (3.2 mm, 1/8 in)");
            return m != null ? m : lineMaterials().get(0);
        }

        public static Material addCustom(Material.Type type, String name, double density) {
            return com.arc.sim.lib.MaterialLibrary.addCustom(type, name, density);
        }

        public static List<Material> materialsFor(Material.Type type) {
            return com.arc.sim.lib.MaterialLibrary.list(type);
        }
    }

    public List<ThrustCurveMotorSet> searchMotorSets(String query, Double mountDiameterM, double diameterToleranceM) {
        ThrustCurveMotorSetDatabase motorDb = com.arc.sim.lib.MotorLibrary.db();
        String needle = query == null ? "" : query.trim().toLowerCase();
        List<ThrustCurveMotorSet> matches = new ArrayList<>();
        for (ThrustCurveMotorSet ms : motorDb.getMotorSets()) {
            if (mountDiameterM != null && Math.abs(ms.getDiameter() - mountDiameterM) > diameterToleranceM) {
                continue;
            }
            if (!needle.isEmpty()) {
                String haystack = (ms.getManufacturer() + " " + ms.getDesignation() + " " + ms.getCommonName()).toLowerCase();
                if (!haystack.contains(needle)) continue;
            }
            matches.add(ms);
        }
        matches.sort(Comparator.comparingDouble(ThrustCurveMotorSet::getDiameter)
                .thenComparing(ms -> ms.getManufacturer().toString())
                .thenComparingLong(ThrustCurveMotorSet::getTotalImpulse));
        return matches;
    }

    private static final List<ThrustCurveMotor> CUSTOM_MOTORS = new ArrayList<>();

    public static List<ThrustCurveMotor> customMotors() {
        return List.copyOf(CUSTOM_MOTORS);
    }

    public static ThrustCurveMotor createCustomMotor(String designation, String manufacturerName,
            Motor.Type type, double diameterM, double lengthM, double burnTimeS, double totalImpulseNs,
            double initialMassKg, double propellantMassKg, double[] delaysS) {
        if (designation == null || designation.isBlank()) {
            throw new IllegalArgumentException("Designation can't be blank.");
        }
        if (burnTimeS <= 0 || totalImpulseNs <= 0 || diameterM <= 0 || lengthM <= 0) {
            throw new IllegalArgumentException("Burn time, total impulse, diameter, and length must all be positive.");
        }
        if (propellantMassKg >= initialMassKg) {
            throw new IllegalArgumentException("Propellant mass must be less than initial (loaded) mass.");
        }

        double burnoutMass = initialMassKg - propellantMassKg;
        double peakThrust = totalImpulseNs / (0.9 * burnTimeS);
        double[] times = {0.0, 0.1 * burnTimeS, 0.9 * burnTimeS, burnTimeS};
        double[] thrust = {0.0, peakThrust, peakThrust, 0.0};
        Coordinate[] cgPoints = new Coordinate[times.length];
        for (int i = 0; i < times.length; i++) {
            double mass = initialMassKg - (initialMassKg - burnoutMass) * (times[i] / burnTimeS);
            cgPoints[i] = new Coordinate(lengthM / 2.0, 0, 0, mass);
        }

        ThrustCurveMotor.Builder builder = new ThrustCurveMotor.Builder();
        builder.setManufacturer(Manufacturer.getManufacturer(
                (manufacturerName == null || manufacturerName.isBlank()) ? "Custom" : manufacturerName.trim()));
        builder.setDesignation(designation.trim());
        builder.setCommonName(designation.trim());
        builder.setDiameter(diameterM);
        builder.setLength(lengthM);
        builder.setMotorType(type == null ? Motor.Type.UNKNOWN : type);
        builder.setStandardDelays(delaysS != null && delaysS.length > 0 ? delaysS : new double[]{0.0});
        builder.setTimePoints(times);
        builder.setThrustPoints(thrust);
        builder.setCGPoints(cgPoints);
        builder.setInitialMass(initialMassKg);
        builder.setCaseInfo("Custom");
        builder.setPropellantInfo("Custom");
        builder.setDescription("Custom motor defined in Arc-Sim Rocket Builder (idealized trapezoidal thrust curve, " +
                "reproduces the specified total impulse and burn time exactly; not a certified thrust curve).");
        builder.setDigest("custom-" + designation.trim() + "-" + System.nanoTime());
        ThrustCurveMotor motor = builder.build();
        registerMotor(motor);
        return motor;
    }

    private static void registerMotor(ThrustCurveMotor motor) {
        CUSTOM_MOTORS.add(motor);
        Application.getThrustCurveMotorSetDatabase().addMotor(motor);
    }

    /** Imports a .eng/.rse/zip file. A copy goes into the motors/ folder next to the app, so it loads again on restart. */
    public static List<ThrustCurveMotor> importMotorFile(File file) throws Exception {
        List<ThrustCurveMotor> motors = com.arc.sim.lib.MotorLibrary.importFile(file);
        CUSTOM_MOTORS.addAll(motors);
        return motors;
    }

    public void assignMotor(MotorMount mount, ThrustCurveMotor motor) {
        MotorConfiguration mc = mount.getMotorConfig(activeFcid);
        mc.setMotor(motor);
        mc.useDefaultIgnition();
        mount.setMotorConfig(mc, activeFcid);
        mount.setMotorMount(true);
    }

    public void clearMotor(MotorMount mount) {
        MotorConfiguration mc = mount.getMotorConfig(activeFcid);
        mc.setMotor(null);
        mount.setMotorConfig(mc, activeFcid);
    }
}
