package com.arc.sim.lib;

import com.arc.sim.RocketComponents;
import com.arc.sim.RocketInspector;
import com.arc.sim.SimRunner;
import info.openrocket.core.document.OpenRocketDocument;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.ShockCord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The parachute and shock cord picked in Rocket options are the ones that fly, the ones Inspect Rocket lists, and
 * the parachute the engines hold fixed, even when the rocket has a drogue ahead of the main.
 */
class RecoveryOptionsTest {

    /** MOD3C with a small drogue added in front of its 15 in main, so "first" and "main" differ. */
    private static OpenRocketDocument withDrogue() throws Exception {
        OpenRocketDocument doc = new SimRunner(Designs.extract(Designs.byId("MOD3C"))).getDocument();
        Parachute main = RocketComponents.findMainParachute(doc.getRocket());
        Parachute drogue = new Parachute();
        drogue.setName("Drogue 6 in");
        drogue.setDiameter(6 * 0.0254);
        main.getParent().addChild(drogue, 0);
        return doc;
    }

    private static Parachute byName(Rocket r, String name) {
        for (RocketComponent c : r) if (c instanceof Parachute p && p.getName().equals(name)) return p;
        return null;
    }

    @Test
    void mainParachuteIsTheLargestEverywhere() throws Exception {
        OpenRocketDocument doc = withDrogue();
        Rocket r = doc.getRocket();
        Parachute main = RocketComponents.findMainParachute(r);
        assertEquals("Parachute 15 in", main.getName(), "not the drogue that comes first");
        assertSame(main, RocketInspector.suggestMainParachuteDefault(RocketInspector.listParachutes(r)), "Inspect Rocket picks the same one");
    }

    @Test
    void chuteOptionReplacesTheMainNotTheDrogue() throws Exception {
        OpenRocketDocument doc = withDrogue();
        RocketOptions o = RocketOptions.fromJson(Map.of("parachute", "estes-nylon-18"));
        o.applyTo(doc);
        Rocket r = doc.getRocket();
        assertNotNull(byName(r, "Drogue 6 in"), "drogue untouched");
        Parachute main = RocketComponents.findMainParachute(r);
        assertEquals(18 * 0.0254, main.getDiameter(), 0.002, main.getName());
        assertEquals(Library.get().parachute("estes-nylon-18").label(), main.getName());
        assertTrue(RocketOptions.recoverySummary(r, null).contains(main.getName()), "the Flies with line names it");
    }

    @Test
    void chuteOptionFollowsTheHeldParachute() throws Exception {
        OpenRocketDocument doc = withDrogue();
        Parachute drogue = byName(doc.getRocket(), "Drogue 6 in");
        RocketOptions o = RocketOptions.fromJson(Map.of("parachute", "fc-cfc-12", "parachuteTarget", drogue.getID().toString()));
        o.applyTo(doc);
        assertEquals(12 * 0.0254, drogue.getDiameter(), 0.002, "the picked (held fixed) parachute is the one replaced");
        assertEquals(15 * 0.0254, byName(doc.getRocket(), "Parachute 15 in").getDiameter(), 0.002);
    }

    @Test
    void cordLengthOnItsOwnChangesTheCord() throws Exception {
        OpenRocketDocument doc = withDrogue();
        RocketOptions o = RocketOptions.fromJson(Map.of("cordLengthM", 1.8));
        assertFalse(o.isEmpty(), "a length alone is an option");
        o.applyTo(doc);
        ShockCord cord = RocketComponents.findShockCordFor(doc.getRocket(), RocketComponents.findMainParachute(doc.getRocket()));
        assertEquals(1.8, cord.getCordLength(), 1e-9);
        assertTrue(RocketOptions.recoverySummary(doc.getRocket(), null).contains("1.80 m"));
    }

    @Test
    void preparedCopyFliesWhatWasSet(@TempDir Path tmp) throws Exception {
        File ork = Designs.extract(Designs.byId("MOD3C"));
        RocketOptions o = RocketOptions.fromJson(Map.of("parachute", "estes-nylon-18", "cord", Library.get().cords().get(0).id, "cordLengthM", 1.5));
        File out = o.prepare(ork, tmp.toFile(), new StringBuilder());
        Rocket r = new SimRunner(out).getDocument().getRocket();
        Parachute main = RocketComponents.findMainParachute(r);
        assertEquals(18 * 0.0254, main.getDiameter(), 0.002);
        ShockCord cord = RocketComponents.findShockCordFor(r, main);
        assertEquals(1.5, cord.getCordLength(), 1e-9);
        assertSame(main.getParent(), cord.getParent(), "the cord changed is the one beside the parachute");
    }
}
