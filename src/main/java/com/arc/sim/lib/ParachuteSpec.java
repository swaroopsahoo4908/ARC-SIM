package com.arc.sim.lib;

import info.openrocket.core.material.Material;
import info.openrocket.core.rocketcomponent.Parachute;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A parachute product. Diameter is the nominal (flat or opening) diameter the manufacturer quotes. A NaN {@code cd}
 * leaves OpenRocket's automatic drag coefficient (0.8) in place; a NaN {@code massKg} lets OpenRocket compute the mass
 * from canopy area and line material instead of overriding it with a published weight.
 */
public final class ParachuteSpec {

    public final String id;
    public final String brand;
    public final String name;
    public final double diameterM;
    public final double cd;
    public final double massKg;
    public final String canopyMaterial;
    public final int lineCount;
    public final double lineLengthM;
    public final double spillHoleDiameterM;
    public final String source;
    public final boolean builtIn;

    public ParachuteSpec(String id, String brand, String name, double diameterM, double cd, double massKg,
                         String canopyMaterial, int lineCount, double lineLengthM, double spillHoleDiameterM,
                         String source, boolean builtIn) {
        if (diameterM <= 0) throw new IllegalArgumentException("Diameter must be positive.");
        this.id = id;
        this.brand = brand;
        this.name = name;
        this.diameterM = diameterM;
        this.cd = cd;
        this.massKg = massKg;
        this.canopyMaterial = canopyMaterial == null ? "Ripstop nylon" : canopyMaterial;
        this.lineCount = Math.max(1, lineCount);
        this.lineLengthM = lineLengthM > 0 ? lineLengthM : diameterM;
        this.spillHoleDiameterM = Math.max(0, spillHoleDiameterM);
        this.source = source == null ? "" : source;
        this.builtIn = builtIn;
    }

    public double diameterIn() {
        return diameterM / 0.0254;
    }

    /** Diameter of the equivalent solid canopy once the spill hole's area is removed. */
    public double effectiveDiameterM() {
        double d2 = diameterM * diameterM - spillHoleDiameterM * spillHoleDiameterM;
        return d2 > 0 ? Math.sqrt(d2) : diameterM;
    }

    public boolean hasPublishedMass() {
        return !Double.isNaN(massKg);
    }

    /** Copies this product onto an OpenRocket parachute: size, drag, lines, canopy and (if published) mass. */
    public void applyTo(Parachute p) {
        p.setDiameter(effectiveDiameterM());
        if (Double.isNaN(cd)) {
            p.setCDAutomatic(true);
        } else {
            p.setCDAutomatic(false);
            p.setCD(cd);
        }
        p.setLineCount(lineCount);
        p.setLineLength(lineLengthM);
        Material canopy = MaterialLibrary.find(Material.Type.SURFACE, canopyMaterial);
        if (canopy != null) p.setMaterial(canopy);
        if (hasPublishedMass()) {
            p.setMassOverridden(true);
            p.setOverrideMass(massKg);
        } else {
            p.setMassOverridden(false);
        }
        p.setName(label());
    }

    public String label() {
        return String.format(Locale.ROOT, "%s %s (%.0f in)", brand, name, diameterIn()).trim();
    }

    public Map<String, Object> toJson() {
        return Json.map("id", id, "brand", brand, "name", name, "label", label(), "diameterM", diameterM,
                "diameterIn", diameterIn(), "cd", Double.isNaN(cd) ? null : cd, "massKg", Double.isNaN(massKg) ? null : massKg,
                "canopyMaterial", canopyMaterial, "lineCount", lineCount, "lineLengthM", lineLengthM,
                "spillHoleDiameterM", spillHoleDiameterM, "source", source, "builtIn", builtIn);
    }

    public static ParachuteSpec fromJson(Map<String, Object> m) {
        return new ParachuteSpec(Json.str(m, "id", "chute-" + System.nanoTime()), Json.str(m, "brand", "Custom"),
                Json.str(m, "name", "Parachute"), Json.num(m, "diameterM", 0.4572), Json.num(m, "cd", Double.NaN),
                Json.num(m, "massKg", Double.NaN), Json.str(m, "canopyMaterial", "Ripstop nylon"),
                (int) Json.num(m, "lineCount", 6), Json.num(m, "lineLengthM", 0), Json.num(m, "spillHoleDiameterM", 0),
                Json.str(m, "source", "User defined"), false);
    }

    private static final double IN = 0.0254;
    private static final double OZ = 0.028349523125;

    private static ParachuteSpec b(String id, String brand, String name, double dIn, double cd, double massKg,
                                   String canopy, int lines, double spillIn, String source) {
        return new ParachuteSpec(id, brand, name, dIn * IN, cd, massKg, canopy, lines, dIn * IN, spillIn * IN, source, true);
    }

    static List<ParachuteSpec> builtIns() {
        List<ParachuteSpec> l = new ArrayList<>();
        String fc = "Fruity Chutes product page (shop.fruitychutes.com); Cd 1.5 to 1.6 quoted, 1.5 used";
        l.add(b("fc-cfc-12", "Fruity Chutes", "Classic Elliptical CFC-12", 12, 1.5, 0.037, "Ripstop nylon", 8, 0, fc));
        l.add(b("fc-cfc-15", "Fruity Chutes", "Classic Elliptical CFC-15", 15, 1.5, 0.043, "Ripstop nylon", 8, 0, fc));
        l.add(b("fc-cfc-24-s", "Fruity Chutes", "Compact Elliptical CFC-24-S", 24, 1.5, 0.045, "Ripstop nylon", 8, 0, fc));
        l.add(b("fc-cfc-36", "Fruity Chutes", "Classic Elliptical CFC-36", 36, 1.5, 4.5 * OZ, "Ripstop nylon", 12, 0, fc));
        l.add(b("fc-cfc-48", "Fruity Chutes", "Classic Elliptical CFC-48", 48, 1.5, 7.3 * OZ, "Ripstop nylon", 12, 0, fc));
        String tarc = "Fruity Chutes TARC line: 6-gore elliptical with spill hole, Cd 1.5; mass computed (not published)";
        for (int d = 16; d <= 24; d += 2) {
            l.add(b("fc-tarc-" + d, "Fruity Chutes", "TARC " + d, d, 1.5, Double.NaN, "Ripstop nylon", 6, 0, tarc));
        }
        l.add(b("tfr-xtype-18tm", "Top Flight", "X-Type Thin-Mil 18", 18, Double.NaN, 0.20 * OZ, "Ripstop nylon", 4, 0,
                "Top Flight Recovery XTPAR-18TM (retailer spec 0.20 oz); Cd not published, OpenRocket default used"));
        l.add(b("pml-18", "PML", "Dura-Chute PAR-18", 18, Double.NaN, 0.6 * OZ, "Ripstop nylon", 6, 4,
                "PML Dura-Chute: 15 deg conical, ~4 in spill hole, 0.6 oz; Cd not published"));
        l.add(b("pml-30", "PML", "Dura-Chute PAR-30", 30, Double.NaN, 2.4 * OZ, "Ripstop nylon", 6, 5,
                "PML Dura-Chute: 15 deg conical, ~5 in spill hole, 2.4 oz; Cd not published"));
        l.add(b("rocketman-24-sx", "Rocketman", "2 ft SpaceX-inspired", 24, Double.NaN, 1.23 * OZ, "Ripstop nylon", 8, 0,
                "the-rocketman.com product page (1.23 oz); Cd not published"));
        String estesNylon = "Estes Rip Stop Parachute (sizes 15-36 in); mass computed from OpenRocket ripstop nylon";
        for (int d : new int[]{15, 18, 24, 30, 36}) {
            l.add(b("estes-nylon-" + d, "Estes", "Rip Stop Nylon " + d, d, Double.NaN, Double.NaN, "Ripstop nylon", 6, 0, estesNylon));
        }
        String estesPlastic = "Estes printed LDPE parachute; mass computed from OpenRocket thin polyethylene";
        for (int d : new int[]{12, 15, 18, 24}) {
            l.add(b("estes-ldpe-" + d, "Estes", "Printed LDPE " + d, d, Double.NaN, Double.NaN, "Polyethylene (thin)", 6, 0, estesPlastic));
        }
        return l;
    }

    @Override
    public String toString() {
        return label();
    }
}
