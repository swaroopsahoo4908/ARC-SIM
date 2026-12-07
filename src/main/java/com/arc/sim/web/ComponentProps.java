package com.arc.sim.web;

import com.arc.sim.lib.Json;
import com.arc.sim.lib.MaterialLibrary;
import com.arc.sim.lib.RocketOptions;
import info.openrocket.core.material.Material;
import info.openrocket.core.motor.MotorConfiguration;
import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.*;
import info.openrocket.core.rocketcomponent.position.AxialMethod;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Editable properties of an OpenRocket component as a schema the browser renders as a form: key, label, kind
 * (number, int, bool, enum, material, text), SI unit, current value and choices. {@link #set} writes one value back.
 */
public final class ComponentProps {

    private ComponentProps() {
    }

    private record Prop(String key, String label, String kind, String unit, Function<RocketComponent, Object> get,
                        BiConsumer<RocketComponent, Object> set, List<String> choices, String materialType) {
    }

    private static double d(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        return Double.parseDouble(String.valueOf(v).trim());
    }

    private static boolean b(Object v) {
        return v instanceof Boolean bb ? bb : Boolean.parseBoolean(String.valueOf(v));
    }

    private static Prop num(String key, String label, String unit, Function<RocketComponent, Object> g, BiConsumer<RocketComponent, Double> s) {
        return new Prop(key, label, "number", unit, g, (c, v) -> s.accept(c, d(v)), null, null);
    }

    private static Prop integer(String key, String label, Function<RocketComponent, Object> g, BiConsumer<RocketComponent, Integer> s) {
        return new Prop(key, label, "int", "", g, (c, v) -> s.accept(c, (int) Math.round(d(v))), null, null);
    }

    private static Prop bool(String key, String label, Function<RocketComponent, Object> g, BiConsumer<RocketComponent, Boolean> s) {
        return new Prop(key, label, "bool", "", g, (c, v) -> s.accept(c, b(v)), null, null);
    }

    private static <E extends Enum<E>> Prop enumProp(String key, String label, Class<E> type, Function<RocketComponent, Object> g,
                                                     BiConsumer<RocketComponent, E> s) {
        List<String> ch = new ArrayList<>();
        for (E e : type.getEnumConstants()) ch.add(e.name());
        return new Prop(key, label, "enum", "", c -> {
            Object v = g.apply(c);
            return v instanceof Enum<?> e ? e.name() : v;
        }, (c, v) -> s.accept(c, Enum.valueOf(type, String.valueOf(v))), ch, null);
    }

    private static Prop material(String key, String label, Material.Type type, Function<RocketComponent, Material> g,
                                 BiConsumer<RocketComponent, Material> s) {
        return new Prop(key, label, "material", MaterialLibrary.unit(type), c -> {
            Material m = g.apply(c);
            return m == null ? null : Json.map("name", m.getName(), "density", m.getDensity());
        }, (c, v) -> {
            Map<String, Object> mv = Json.obj(v);
            String name = Json.str(mv, "name", v instanceof String sv ? sv : null);
            double dens = Json.num(mv, "density", Double.NaN);
            Material m = MaterialLibrary.find(type, name);
            if (m == null || (!Double.isNaN(dens) && Math.abs(m.getDensity() - dens) > 1e-9)) {
                if (Double.isNaN(dens)) throw new IllegalArgumentException("Unknown material " + name);
                m = Material.newMaterial(type, name, dens, true);
            }
            s.accept(c, m);
        }, null, type.name());
    }

    private static List<Prop> props(RocketComponent c) {
        List<Prop> p = new ArrayList<>();
        p.add(new Prop("name", "Name", "text", "", RocketComponent::getName, (x, v) -> x.setName(String.valueOf(v)), null, null));

        if (c instanceof NoseCone) {
            p.add(enumProp("shape", "Shape", Transition.Shape.class, x -> ((Transition) x).getShapeType(), (x, v) -> ((Transition) x).setShapeType(v)));
            p.add(num("shapeParameter", "Shape parameter", "", x -> ((Transition) x).getShapeParameter(), (x, v) -> ((Transition) x).setShapeParameter(v)));
            p.add(num("length", "Length", "m", x -> ((Transition) x).getLength(), (x, v) -> ((Transition) x).setLength(v)));
            p.add(num("baseRadius", "Base radius", "m", x -> ((NoseCone) x).getBaseRadius(), (x, v) -> ((NoseCone) x).setBaseRadius(v)));
        } else if (c instanceof Transition) {
            p.add(enumProp("shape", "Shape", Transition.Shape.class, x -> ((Transition) x).getShapeType(), (x, v) -> ((Transition) x).setShapeType(v)));
            p.add(num("shapeParameter", "Shape parameter", "", x -> ((Transition) x).getShapeParameter(), (x, v) -> ((Transition) x).setShapeParameter(v)));
            p.add(num("length", "Length", "m", x -> ((Transition) x).getLength(), (x, v) -> ((Transition) x).setLength(v)));
            p.add(num("foreRadius", "Fore radius", "m", x -> ((Transition) x).getForeRadius(), (x, v) -> ((Transition) x).setForeRadius(v)));
            p.add(num("aftRadius", "Aft radius", "m", x -> ((Transition) x).getAftRadius(), (x, v) -> ((Transition) x).setAftRadius(v)));
        } else if (c instanceof BodyTube) {
            p.add(num("length", "Length", "m", x -> ((BodyTube) x).getLength(), (x, v) -> ((BodyTube) x).setLength(v)));
            p.add(num("outerRadius", "Outer radius", "m", x -> ((BodyTube) x).getOuterRadius(), (x, v) -> ((BodyTube) x).setOuterRadius(v)));
        } else if (c instanceof InnerTube || c instanceof TubeCoupler) {
            p.add(num("length", "Length", "m", RocketComponent::getLength, (x, v) -> ((RingComponent) x).setLength(v)));
        } else if (c instanceof LaunchLug) {
            p.add(num("length", "Length", "m", RocketComponent::getLength, (x, v) -> ((LaunchLug) x).setLength(v)));
        }
        if (c instanceof SymmetricComponent) {
            p.add(num("thickness", "Wall thickness", "m", x -> ((SymmetricComponent) x).getThickness(), (x, v) -> ((SymmetricComponent) x).setThickness(v)));
            p.add(bool("filled", "Filled (solid)", x -> ((SymmetricComponent) x).isFilled(), (x, v) -> ((SymmetricComponent) x).setFilled(v)));
        }
        if (c instanceof ThicknessRingComponent) {
            p.add(num("outerRadius", "Outer radius", "m", x -> ((ThicknessRingComponent) x).getOuterRadius(), (x, v) -> ((ThicknessRingComponent) x).setOuterRadius(v)));
            p.add(num("thickness", "Wall thickness", "m", x -> ((ThicknessRingComponent) x).getThickness(), (x, v) -> ((ThicknessRingComponent) x).setThickness(v)));
        }
        if (c instanceof RadiusRingComponent) {
            p.add(num("length", "Thickness (axial)", "m", RocketComponent::getLength, (x, v) -> ((RadiusRingComponent) x).setLength(v)));
            p.add(num("outerRadius", "Outer radius", "m", x -> ((RadiusRingComponent) x).getOuterRadius(), (x, v) -> ((RadiusRingComponent) x).setOuterRadius(v)));
            if (!(c instanceof Bulkhead)) {
                p.add(num("innerRadius", "Inner radius", "m", x -> ((RadiusRingComponent) x).getInnerRadius(), (x, v) -> ((RadiusRingComponent) x).setInnerRadius(v)));
            }
        }
        if (c instanceof LaunchLug) {
            p.add(num("outerRadius", "Outer radius", "m", x -> ((LaunchLug) x).getOuterRadius(), (x, v) -> ((LaunchLug) x).setOuterRadius(v)));
            p.add(num("thickness", "Wall thickness", "m", x -> ((LaunchLug) x).getThickness(), (x, v) -> ((LaunchLug) x).setThickness(v)));
        }
        if (c instanceof FinSet) {
            p.add(integer("finCount", "Fin count", x -> ((FinSet) x).getFinCount(), (x, v) -> ((FinSet) x).setFinCount(v)));
            if (c instanceof TrapezoidFinSet) {
                p.add(num("rootChord", "Root chord", "m", x -> ((TrapezoidFinSet) x).getRootChord(), (x, v) -> ((TrapezoidFinSet) x).setRootChord(v)));
                p.add(num("tipChord", "Tip chord", "m", x -> ((TrapezoidFinSet) x).getTipChord(), (x, v) -> ((TrapezoidFinSet) x).setTipChord(v)));
                p.add(num("sweep", "Sweep length", "m", x -> ((TrapezoidFinSet) x).getSweep(), (x, v) -> ((TrapezoidFinSet) x).setSweep(v)));
                p.add(num("height", "Height (span)", "m", x -> ((TrapezoidFinSet) x).getHeight(), (x, v) -> ((TrapezoidFinSet) x).setHeight(v)));
            } else if (c instanceof EllipticalFinSet) {
                p.add(num("length", "Root chord", "m", x -> ((EllipticalFinSet) x).getLength(), (x, v) -> ((EllipticalFinSet) x).setLength(v)));
                p.add(num("height", "Height (span)", "m", x -> ((EllipticalFinSet) x).getHeight(), (x, v) -> ((EllipticalFinSet) x).setHeight(v)));
            }
            p.add(num("thickness", "Thickness", "m", x -> ((FinSet) x).getThickness(), (x, v) -> ((FinSet) x).setThickness(v)));
            p.add(enumProp("crossSection", "Cross section", FinSet.CrossSection.class, x -> ((FinSet) x).getCrossSection(), (x, v) -> ((FinSet) x).setCrossSection(v)));
            p.add(num("cant", "Cant", "rad", x -> ((FinSet) x).getCantAngle(), (x, v) -> ((FinSet) x).setCantAngle(v)));
            p.add(num("filletRadius", "Fillet radius", "m", x -> ((FinSet) x).getFilletRadius(), (x, v) -> ((FinSet) x).setFilletRadius(v)));
        }
        if (c instanceof MassComponent) {
            p.add(num("mass", "Mass", "kg", x -> ((MassComponent) x).getComponentMass(), (x, v) -> ((MassComponent) x).setComponentMass(v)));
            p.add(enumProp("massType", "Purpose", MassComponent.MassComponentType.class, x -> ((MassComponent) x).getMassComponentType(),
                    (x, v) -> ((MassComponent) x).setMassComponentType(v)));
        }
        if (c instanceof MassObject) {
            p.add(num("length", "Packed length", "m", RocketComponent::getLength, (x, v) -> ((MassObject) x).setLength(v)));
            p.add(num("radius", "Packed radius", "m", x -> ((MassObject) x).getRadius(), (x, v) -> ((MassObject) x).setRadius(v)));
        }
        if (c instanceof Parachute) {
            p.add(num("diameter", "Diameter", "m", x -> ((Parachute) x).getDiameter(), (x, v) -> ((Parachute) x).setDiameter(v)));
            p.add(bool("cdAuto", "Automatic Cd", x -> ((Parachute) x).isCDAutomatic(), (x, v) -> ((Parachute) x).setCDAutomatic(v)));
            p.add(num("cd", "Cd", "", x -> ((Parachute) x).getCD(), (x, v) -> {
                ((Parachute) x).setCDAutomatic(false);
                ((Parachute) x).setCD(v);
            }));
            p.add(integer("lineCount", "Line count", x -> ((Parachute) x).getLineCount(), (x, v) -> ((Parachute) x).setLineCount(v)));
            p.add(num("lineLength", "Line length", "m", x -> ((Parachute) x).getLineLength(), (x, v) -> ((Parachute) x).setLineLength(v)));
            p.add(material("lineMaterial", "Line material", Material.Type.LINE, x -> ((Parachute) x).getLineMaterial(), (x, v) -> ((Parachute) x).setLineMaterial(v)));
        }
        if (c instanceof Streamer) {
            p.add(num("stripLength", "Strip length", "m", x -> ((Streamer) x).getStripLength(), (x, v) -> ((Streamer) x).setStripLength(v)));
            p.add(num("stripWidth", "Strip width", "m", x -> ((Streamer) x).getStripWidth(), (x, v) -> ((Streamer) x).setStripWidth(v)));
        }
        if (c instanceof ShockCord) {
            p.add(num("cordLength", "Cord length", "m", x -> ((ShockCord) x).getCordLength(), (x, v) -> ((ShockCord) x).setCordLength(v)));
        }
        if (c instanceof StructuralComponent) {
            p.add(material("material", "Material", Material.Type.BULK, x -> ((StructuralComponent) x).getMaterial(), (x, v) -> ((StructuralComponent) x).setMaterial(v)));
        } else if (c instanceof RecoveryDevice) {
            p.add(material("material", "Material", Material.Type.SURFACE, x -> ((RecoveryDevice) x).getMaterial(), (x, v) -> ((RecoveryDevice) x).setMaterial(v)));
        } else if (c instanceof ShockCord) {
            p.add(material("material", "Material", Material.Type.LINE, x -> ((ShockCord) x).getMaterial(), (x, v) -> ((ShockCord) x).setMaterial(v)));
        }
        if (c instanceof MotorMount) {
            p.add(bool("motorMount", "Motor mount", x -> ((MotorMount) x).isMotorMount(), (x, v) -> ((MotorMount) x).setMotorMount(v)));
            p.add(num("overhang", "Motor overhang", "m", x -> ((MotorMount) x).getMotorOverhang(), (x, v) -> ((MotorMount) x).setMotorOverhang(v)));
        }
        if (!(c instanceof Rocket) && !(c instanceof AxialStage)) {
            p.add(enumProp("axialMethod", "Position relative to", AxialMethod.class, RocketComponent::getAxialMethod, RocketComponent::setAxialMethod));
            p.add(num("axialOffset", "Position offset", "m", RocketComponent::getAxialOffset, RocketComponent::setAxialOffset));
            p.add(bool("massOverridden", "Override mass", RocketComponent::isMassOverridden, RocketComponent::setMassOverridden));
            p.add(num("overrideMass", "Override mass value", "kg", RocketComponent::getOverrideMass, (x, v) -> {
                x.setMassOverridden(true);
                x.setOverrideMass(v);
            }));
            p.add(bool("cgOverridden", "Override CG", RocketComponent::isCGOverridden, RocketComponent::setCGOverridden));
            p.add(num("overrideCG", "Override CG (from front)", "m", RocketComponent::getOverrideCGX, (x, v) -> {
                x.setCGOverridden(true);
                x.setOverrideCGX(v);
            }));
        }
        return p;
    }

    public static List<Object> describe(RocketComponent c, FlightConfigurationId fcid) {
        List<Object> out = new ArrayList<>();
        for (Prop p : props(c)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", p.key);
            m.put("label", p.label);
            m.put("kind", p.kind);
            m.put("unit", p.unit);
            Object v;
            try {
                v = p.get.apply(c);
            } catch (Exception e) {
                v = null;
            }
            m.put("value", v);
            if (p.choices != null) m.put("choices", p.choices);
            if (p.materialType != null) m.put("materialType", p.materialType);
            out.add(m);
        }
        return out;
    }

    public static void set(RocketComponent c, String key, Object value) {
        for (Prop p : props(c)) {
            if (p.key.equals(key)) {
                p.set.accept(c, value);
                return;
            }
        }
        throw new IllegalArgumentException(c.getComponentName() + " has no editable property '" + key + "'.");
    }

    /** Extra read-only facts shown beside the form. */
    public static Map<String, Object> facts(RocketComponent c, FlightConfigurationId fcid) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("type", c.getComponentName());
        f.put("className", c.getClass().getSimpleName());
        try {
            f.put("componentMassKg", c.getComponentMass());
        } catch (Exception ignored) {
        }
        double t = RocketOptions.printedThicknessM(c);
        if (t > 0) f.put("printThicknessM", t);
        if (c instanceof MotorMount mm && mm.isMotorMount()) {
            MotorConfiguration mc = mm.getMotorConfig(fcid);
            if (mc != null && mc.getMotor() instanceof ThrustCurveMotor m) {
                f.put("motor", Json.map("designation", m.getDesignation(), "manufacturer", m.getManufacturer().getSimpleName(),
                        "delayS", mc.getEjectionDelay()));
            }
        }
        return f;
    }
}
