package com.arc.sim.lib;

import info.openrocket.core.rocketcomponent.position.AxialMethod;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.RocketComponent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A set of payload masses that can be dropped into any rocket. Applying a preset replaces the rocket's current
 * payload (mass components typed PAYLOAD, or named "Egg ...") with these items, stacked from where the old payload
 * started, so the same airframe can be flown with light, nominal and heavy eggs or with a different payload entirely.
 */
public final class PayloadPreset {

    public static final class Item {
        public final String name;
        public final double massKg;
        public final double lengthM;
        public final double radiusM;

        public Item(String name, double massKg, double lengthM, double radiusM) {
            if (massKg < 0) throw new IllegalArgumentException("Payload mass can't be negative.");
            this.name = name;
            this.massKg = massKg;
            this.lengthM = lengthM > 0 ? lengthM : 0.045;
            this.radiusM = radiusM > 0 ? radiusM : 0.0225;
        }

        Map<String, Object> toJson() {
            return Json.map("name", name, "massKg", massKg, "lengthM", lengthM, "radiusM", radiusM);
        }

        static Item fromJson(Map<String, Object> m) {
            return new Item(Json.str(m, "name", "Payload"), Json.num(m, "massKg", 0.06), Json.num(m, "lengthM", 0.045),
                    Json.num(m, "radiusM", 0.0225));
        }
    }

    public final String id;
    public final String name;
    public final String description;
    public final List<Item> items;
    public final boolean builtIn;

    public PayloadPreset(String id, String name, String description, List<Item> items, boolean builtIn) {
        this.id = id;
        this.name = name;
        this.description = description == null ? "" : description;
        this.items = List.copyOf(items);
        this.builtIn = builtIn;
    }

    public double totalMassKg() {
        double s = 0;
        for (Item i : items) s += i.massKg;
        return s;
    }

    public static boolean isPayload(RocketComponent c) {
        if (!(c instanceof MassComponent mc)) return false;
        if (mc.getMassComponentType() == MassComponent.MassComponentType.PAYLOAD) return true;
        return mc.getName() != null && mc.getName().toLowerCase(Locale.ROOT).startsWith("egg");
    }

    /**
     * Replaces the payload in {@code root}'s subtree. Returns the parent the items were placed in. If the rocket has
     * no payload yet, they go in {@code fallbackParent} starting {@code fallbackOffsetM} below its top.
     */
    public RocketComponent applyTo(RocketComponent root, RocketComponent fallbackParent, double fallbackOffsetM) {
        List<MassComponent> old = new ArrayList<>();
        collect(root, old);
        RocketComponent parent = fallbackParent;
        double start = fallbackOffsetM;
        if (!old.isEmpty()) {
            MassComponent first = old.get(0);
            parent = first.getParent();
            start = first.getAxialMethod() == AxialMethod.TOP ? first.getAxialOffset() : 0.0;
            for (MassComponent m : old) {
                if (m.getParent() == parent && m.getAxialMethod() == AxialMethod.TOP) start = Math.min(start, m.getAxialOffset());
            }
            for (MassComponent m : old) m.getParent().removeChild(m);
        }
        if (parent == null) throw new IllegalStateException("No component to hold the payload.");
        double pos = start;
        for (Item it : items) {
            MassComponent mc = new MassComponent(it.lengthM, it.radiusM, it.massKg);
            mc.setName(it.name);
            mc.setMassComponentType(MassComponent.MassComponentType.PAYLOAD);
            parent.addChild(mc);
            mc.setAxialMethod(AxialMethod.TOP);
            mc.setAxialOffset(pos);
            pos += it.lengthM + 0.002;
        }
        return parent;
    }

    private static void collect(RocketComponent c, List<MassComponent> out) {
        if (isPayload(c)) out.add((MassComponent) c);
        for (RocketComponent ch : c.getChildren()) collect(ch, out);
    }

    public Map<String, Object> toJson() {
        List<Object> its = new ArrayList<>();
        for (Item i : items) its.add(i.toJson());
        return Json.map("id", id, "name", name, "description", description, "items", its, "totalMassKg", totalMassKg(),
                "builtIn", builtIn);
    }

    public static PayloadPreset fromJson(Map<String, Object> m) {
        List<Item> its = new ArrayList<>();
        for (Object o : Json.arr(m.get("items"))) its.add(Item.fromJson(Json.obj(o)));
        return new PayloadPreset(Json.str(m, "id", "payload-" + System.nanoTime()), Json.str(m, "name", "Custom payload"),
                Json.str(m, "description", ""), its, false);
    }

    private static PayloadPreset eggs(String id, String name, String desc, double eachKg, int count) {
        List<Item> its = new ArrayList<>();
        for (int i = 1; i <= count; i++) its.add(new Item("Egg " + i, eachKg, 0.045, 0.0225));
        return new PayloadPreset(id, name, desc, its, true);
    }

    static List<PayloadPreset> builtIns() {
        String rule = "ARC 2027: two raw large hen's eggs, 55 to 63 g each, up to 45 mm diameter, any orientation.";
        List<PayloadPreset> l = new ArrayList<>();
        l.add(eggs("arc2027-eggs-min", "ARC 2027 eggs, lightest (2 x 55 g)", rule + " Lightest legal eggs, no holder.", 0.055, 2));
        l.add(eggs("arc2027-eggs-nominal", "ARC 2027 eggs, nominal (2 x 59 g)", rule + " Mid-range eggs, no holder.", 0.059, 2));
        l.add(eggs("arc2027-eggs-max", "ARC 2027 eggs, heaviest (2 x 63 g)", rule + " Heaviest legal eggs, no holder.", 0.063, 2));
        l.add(eggs("arc2027-eggs-80", "ARC 2027 eggs + holders (2 x 80 g)",
                "Egg plus protection at 80 g each, the value used in CSWARCMOD1E through 3C.", 0.080, 2));
        l.add(eggs("arc-single-egg", "Single large egg (59 g)", "One nominal large egg, no holder.", 0.059, 1));
        l.add(new PayloadPreset("none", "No payload", "Removes the payload entirely.", List.of(), true));
        return l;
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "%s (%.0f g)", name, totalMassKg() * 1000);
    }
}
