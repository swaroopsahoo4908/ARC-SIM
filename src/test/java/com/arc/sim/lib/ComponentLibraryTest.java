package com.arc.sim.lib;

import info.openrocket.core.motor.ThrustCurveMotor;
import info.openrocket.core.rocketcomponent.Parachute;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Catalog data, the print-density model and motor lookup. No network: the ThrustCurve.org sync runs on a fake transport. */
class ComponentLibraryTest {

    // ------------------------------------------------------------------ 3D print density

    @Test
    void printModelReproducesV2FinCalibration() {
        // V2 fins: 2.66 mm thick, 2 walls x 0.42 mm, 15% infill, weighed at 0.747 of solid.
        PrintProfile p = PrintProfile.of(Library.get().filament("pla-basic"), 2, 0.42, 0.15);
        assertEquals(0.747, p.solidFraction(2.66), 0.002);
        assertEquals(1240 * 0.747, p.effectiveDensityKgM3(0.00266), 3.0);
    }

    @Test
    void thinPartsPrintSolidAndThickPartsTendToInfill() {
        PrintProfile p = PrintProfile.of(Library.get().filament("pla-basic"), 2, 0.42, 0.15);
        assertEquals(1.0, p.solidFraction(1.5), 1e-9, "a part thinner than both skins is all perimeter");
        double thick = p.solidFraction(50);
        assertTrue(thick > 0.15 && thick < 0.25, "50 mm part should approach the infill fraction, got " + thick);
        assertTrue(p.solidFraction(3) > p.solidFraction(6), "fraction falls as the part gets thicker");
    }

    @Test
    void filamentDensitiesMatchBambuDataSheets() {
        Library lib = Library.get();
        assertEquals(1.24, lib.filament("pla-basic").densityGcm3, 1e-9);
        assertEquals(1.25, lib.filament("petg-basic").densityGcm3, 1e-9);
        assertEquals(1.05, lib.filament("asa").densityGcm3, 1e-9);
        assertTrue(lib.filament("pla-aero").foamFactor < 0.7, "Aero is foamed");
    }

    // ------------------------------------------------------------------ recovery catalogs

    @Test
    void catalogParachuteKeepsPublishedMassAndCd() {
        ParachuteSpec cfc15 = Library.get().parachute("fc-cfc-15");
        assertNotNull(cfc15);
        assertEquals(0.043, cfc15.massKg, 1e-9, "Fruity Chutes lists the CFC-15 at 43 g");
        Parachute p = new Parachute();
        cfc15.applyTo(p);
        assertEquals(15 * 0.0254, p.getDiameter(), 1e-4);
        assertTrue(p.isMassOverridden());
        assertEquals(0.043, p.getOverrideMass(), 1e-9);
    }

    @Test
    void catalogsAreReasonablyComplete() {
        Library lib = Library.get();
        assertTrue(lib.parachutes().size() >= 20, "parachutes: " + lib.parachutes().size());
        assertTrue(lib.cords().size() >= 40, "shock cords: " + lib.cords().size());
        assertTrue(lib.payloads().stream().anyMatch(p -> p.id.equals("arc2027-eggs-nominal")));
        for (ShockCordSpec c : lib.cords()) assertTrue(c.linearDensityKgM > 0, c.id);
    }

    // ------------------------------------------------------------------ motors

    @Test
    void databaseHasEveryOpenRocketMotor() {
        assertTrue(MotorLibrary.motorCount() > 1400, "motor count " + MotorLibrary.motorCount());
    }

    @Test
    void nameLookupPrefersCertificationCurve() {
        // AeroTech F20W/L has a 60.6 Ns curve listed first and a 51.7 Ns curve made from NAR data.
        ThrustCurveMotor f20 = MotorLibrary.find("F20W");
        assertNotNull(f20);
        assertEquals(51.75, f20.getTotalImpulseEstimate(), 0.1);
        assertTrue(MotorLibrary.isCertCurve(f20));
        assertTrue(MotorLibrary.alternatives(f20).size() >= 2);
        assertNotNull(MotorLibrary.curveNote(f20));
    }

    @Test
    void digestKeyPinsOneCurve() {
        ThrustCurveMotor f20 = MotorLibrary.find("F20W");
        for (ThrustCurveMotor alt : MotorLibrary.alternatives(f20)) {
            assertSame(alt, MotorLibrary.find(MotorLibrary.key(alt)));
        }
    }

    @Test
    void lookupFormsAgree() {
        ThrustCurveMotor a = MotorLibrary.find("F42T");
        assertNotNull(a);
        assertSame(a, MotorLibrary.find("AeroTech|F42T"));
        assertSame(a, MotorLibrary.find("AeroTech F42T/L"));
        assertEquals("F", MotorLibrary.impulseClass(a.getTotalImpulseEstimate()));
        assertNull(MotorLibrary.find("Q9999X"));
    }

    @Test
    void thrustCurveSyncAddsMissingMotorsOnly() throws Exception {
        // Unique per run: the motors folder outlives the JVM, and a motor already on disk counts as known.
        String run = Long.toString(System.nanoTime(), 36);
        String desig = "ZQ" + run.toUpperCase(java.util.Locale.ROOT) + "T";
        String motorId = "synctest-" + run;
        String eng = "; fake\n" + desig + " 18 70 3-5 0.0100 0.0200 SyncTestCo\n0.05 20.0\n0.50 12.0\n1.00 0.0\n";
        String data = Base64.getEncoder().encodeToString(eng.getBytes(StandardCharsets.US_ASCII));
        int before = MotorLibrary.motorCount();
        MotorLibrary.Transport fake = (endpoint, body) -> {
            if (endpoint.equals("search.json")) {
                if (!body.contains("\"impulseClass\":\"D\"")) return "{\"results\":[]}";
                return Json.write(Map.of("results", List.of(
                        Map.of("motorId", motorId, "manufacturer", "SyncTestCo", "manufacturerAbbrev", "SyncTestCo", "designation", desig),
                        Map.of("motorId", "known-1", "manufacturer", "AeroTech", "manufacturerAbbrev", "AeroTech", "designation", "F42T/L"))));
            }
            assertTrue(body.contains(motorId));
            assertFalse(body.contains("known-1"), "motors already in the database are not downloaded");
            return Json.write(Map.of("results", List.of(
                    Map.of("motorId", motorId, "format", "RASP", "source", "user", "data", data))));
        };
        try {
            MotorLibrary.SyncResult r = MotorLibrary.syncFromThrustCurve(null, fake, false);
            assertTrue(r.errors.isEmpty(), r.errors.toString());
            assertEquals(1, r.added);
            assertEquals(before + 1, MotorLibrary.motorCount());
            assertNotNull(MotorLibrary.find("SyncTestCo|" + desig));
        } finally {
            java.io.File[] left = new java.io.File(MotorLibrary.motorDir(), "thrustcurve").listFiles((d, n) -> n.startsWith("synctest-"));
            if (left != null) for (java.io.File f : left) f.delete();
        }
    }

    @Test
    void aPrintProfileReachesTubesNosesAndFins() throws Exception {
        var rocket = new com.arc.sim.SimRunner(Designs.extract(Designs.byId("MOD1E"))).getDocument().getRocket();
        for (var c : rocket) if (c instanceof info.openrocket.core.rocketcomponent.BodyTube || c instanceof info.openrocket.core.rocketcomponent.FinSet) assertTrue(RocketOptions.printedThicknessM(c) > 0, c.getName());
        PrintProfile petg = PrintProfile.of(Library.get().filament("petg-hf"), 2, 0.42, 0.15);
        RocketOptions.applyPrintProfile(rocket, petg, true);
        for (var c : rocket) {
            double t = RocketOptions.printedThicknessM(c);
            if (t > 0) assertEquals(petg.effectiveDensityKgM3(t), RocketOptions.material(c).getDensity(), 1e-6, c.getName());
        }
    }
}
