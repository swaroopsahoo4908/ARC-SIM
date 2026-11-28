package com.arc.sim.cfd;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.LaunchSite;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Live Launch: trajectory extraction, frame schedule and warm-start scaling. */
class LaunchTest {

    static LaunchTrajectory tr;

    @BeforeAll
    static void fly() throws Exception {
        File ork = new File("OpenRocket/CSWARCMOD1E.ork");
        if (!ork.isFile()) return;
        tr = LaunchTrajectory.simulate(ork,
                new EnvironmentPoint(3.0, 0.5, 0.1, 0, 15, 1013, LaunchSite.MDRA_SOD_FARM));
    }

    @Test
    void trajectoryEventsAreInFlightOrder() {
        assumeTrue(tr != null, "CSWARCMOD1E.ork not in the checkout");
        double lift = tr.timeOf(LaunchTrajectory.Kind.LIFTOFF, Double.NaN);
        double burn = tr.timeOf(LaunchTrajectory.Kind.BURNOUT, Double.NaN);
        double apo = tr.timeOf(LaunchTrajectory.Kind.APOGEE, Double.NaN);
        double deploy = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.NaN);
        double ground = tr.timeOf(LaunchTrajectory.Kind.GROUND_HIT, Double.NaN);
        assertTrue(lift < burn && burn < apo && apo < ground, "liftoff < burnout < apogee < ground hit");
        assertTrue(deploy > burn && deploy < ground, "parachute opens between burnout and landing");
        assertTrue(tr.apogee > 50, "apogee " + tr.apogee);
        assertFalse(tr.chutes.isEmpty(), "the rocket carries a parachute");
        LaunchTrajectory.Chute c = tr.chuteAt(ground);
        assertNotNull(c);
        assertTrue(c.diameter > 0 && c.cd > 0);
        assertNull(tr.chuteAt(burn), "no canopy open at burnout");
        // Interpolated state: altitude at apogee is the apogee, airspeed is Mach times the speed of sound.
        LaunchTrajectory.State s = tr.state(apo);
        assertEquals(tr.apogee, s.altitude, 0.02 * tr.apogee);
        LaunchTrajectory.State b = tr.state(burn);
        assertEquals(b.mach * b.speedOfSound, b.airspeed, 1e-6 * Math.max(1, b.airspeed));
    }

    @Test
    void scheduleIsSortedAndHitsEveryEvent() {
        assumeTrue(tr != null, "CSWARCMOD1E.ork not in the checkout");
        for (double interval : new double[]{1.0, 0.5, 2.0}) {
            List<Double> times = LaunchStudy.schedule(tr, interval);
            for (int k = 1; k < times.size(); k++)
                assertTrue(times.get(k) > times.get(k - 1), "strictly increasing at " + k);
            assertEquals(0, times.get(0), 1e-9);
            assertEquals(tr.flightTime, times.get(times.size() - 1), 1e-9);
            double merge = Math.min(0.15, 0.3 * interval);
            for (LaunchTrajectory.Event e : tr.events) {
                if (e.kind == LaunchTrajectory.Kind.LAUNCH || e.kind == LaunchTrajectory.Kind.LIFTOFF) continue;
                double best = Double.MAX_VALUE;
                for (double t : times) best = Math.min(best, Math.abs(t - e.time));
                assertTrue(best <= merge + 1e-9, e.label() + " at " + e.time + " has no frame within " + merge + " s");
            }
            // An event can take the place of a nearby tick, so a gap may stretch by the merge distance.
            for (int k = 1; k < times.size(); k++)
                assertTrue(times.get(k) - times.get(k - 1) <= interval + merge + 1e-9, "gap at " + times.get(k));
        }
    }

    @Test
    void warmStartScalesWithFreestream() {
        AxiMesh.Spec sp = new AxiMesh.Spec();
        sp.axisymmetric = false;
        sp.bodyLength = 1;
        sp.plateLength = 1;
        sp.profile = x -> 0;
        sp.upstream = 0.3;
        sp.wake = 0.3;
        sp.farField = 0.5;
        sp.firstCell = 1e-3;
        sp.lowerCells = 0;
        sp.upperCells = 20;
        sp.tipSpacing = 1e-2;
        sp.bodyMaxSpacing = 5e-2;
        sp.farMaxSpacing = 0.1;
        AxiMesh mesh = new AxiMesh(sp);
        FvSolver.Settings s1 = new FvSolver.Settings();
        s1.velocity = 5;
        s1.nu = 1.5e-5;
        s1.turbulent = true;
        s1.maxIterations = 60;
        s1.refArea = 1;
        FvSolver a = new FvSolver(mesh, s1);
        a.solve(null);
        FvSolver.Settings s2 = new FvSolver.Settings();
        s2.velocity = 15;
        s2.nu = 1.5e-5;
        s2.turbulent = true;
        s2.refArea = 1;
        FvSolver b = new FvSolver(mesh, s2);
        LaunchStudy.warm(b, a, s2);
        double r = 3;
        double floor = s2.nuTildaInlet * s2.nu;
        for (int c = 0; c < mesh.nc; c++) {
            if (mesh.solid[c]) continue;
            assertEquals(a.u[c] * r, b.u[c], 1e-9 * Math.max(1, Math.abs(b.u[c])));
            assertEquals(a.v[c] * r, b.v[c], 1e-9 * Math.max(1, Math.abs(b.v[c])));
            assertEquals(a.p[c] * r * r, b.p[c], 1e-9 * Math.max(1, Math.abs(b.p[c])));
            assertEquals(Math.max(a.nuTilda[c] * r, floor), b.nuTilda[c], 1e-15 + 1e-9 * b.nuTilda[c]);
        }
        for (int f = 0; f < mesh.nf; f++)
            assertEquals(a.flux[f] * r, b.flux[f], 1e-12 + 1e-9 * Math.abs(b.flux[f]));
    }

    @Test
    void flightViewHeatmapMatchesFieldValuesAndBlendsFrames() {
        AxiMesh.Spec sp = new AxiMesh.Spec();
        sp.axisymmetric = false;
        sp.bodyLength = 1;
        sp.plateLength = 1;
        sp.profile = x -> 0;
        sp.upstream = 0.3;
        sp.wake = 0.3;
        sp.farField = 0.5;
        sp.firstCell = 1e-3;
        sp.lowerCells = 0;
        sp.upperCells = 20;
        sp.tipSpacing = 1e-2;
        sp.bodyMaxSpacing = 5e-2;
        sp.farMaxSpacing = 0.1;
        AxiMesh m = new AxiMesh(sp);
        double uInf = 10;
        FlowField slow = uniform(m, 0.5 * uInf, uInf), fast = uniform(m, uInf, uInf);
        float[] a = FieldView.vertexValues(slow, FlowField.Quantity.SPEED);
        float[] b = FieldView.vertexValues(fast, FlowField.Quantity.SPEED);
        int res = 80;
        FlightView.Heat heat = new FlightView.Heat(m, slow.solid, 0.5, 0.4, res);
        int px = res / 2, py = 3 * res / 4;                   // x = 0.5, r = +0.2: inside the mesh
        double lo = 0, hi = 1.15, step = (hi - lo) / 511;
        java.awt.image.BufferedImage one = heat.render(a, null, 0, lo, hi, false, false, 1);
        assertColour(Colormap.turbo(0.5 / hi), one.getRGB(px, py), step / hi);
        java.awt.image.BufferedImage mid = heat.render(a, b, 0.5, lo, hi, false, false, 1);
        assertColour(Colormap.turbo(0.75 / hi), mid.getRGB(px, py), step / hi);
        // The lower half is the mirror image of the upper.
        assertEquals(mid.getRGB(px, py), mid.getRGB(px, res - 1 - py));
        // Outside the mesh the raster shows the freestream value.
        FlightView.Heat wide = new FlightView.Heat(m, slow.solid, 0.5, 3, res);
        java.awt.image.BufferedImage out = wide.render(a, null, 0, lo, hi, false, false, 1);
        assertColour(Colormap.turbo(1 / hi), out.getRGB(1, 1), step / hi);
    }

    private static FlowField uniform(AxiMesh m, double u, double uInf) {
        double[] uu = new double[m.nc], vv = new double[m.nc], pp = new double[m.nc], nt = new double[m.nc];
        java.util.Arrays.fill(uu, u);
        return new FlowField(m, uu, vv, null, pp, nt, m.solid, uInf, 1.5e-5);
    }

    private static void assertColour(java.awt.Color want, int got, double tol) {
        java.awt.Color g = new java.awt.Color(got, true);
        int d = Math.max(Math.abs(want.getRed() - g.getRed()), Math.max(Math.abs(want.getGreen() - g.getGreen()),
                Math.abs(want.getBlue() - g.getBlue())));
        assertTrue(d <= 6, "colour " + g + " vs " + want);
        assertEquals(255, g.getAlpha());
    }

    @Test
    void canopyShellIsWatertightAndOpenAtTheMouth() {
        double rp = 0.16, depth = 0.6 * rp;
        AxiMesh m = LaunchStudy.canopyMesh(rp, depth, 0, true, 18, 1.5e-5, CfdStudy.Density.COARSE, 1.0);
        double[] zero = new double[m.nc];
        FlowField f = new FlowField(m, zero, zero, null, zero, zero, m.solid, 18, 1.5e-5);
        // Walking in along the crown's normal from just outside to well inside, every path must cross solid cloth.
        for (int k = 1; k <= 60; k++) {
            double phi = Math.PI / 2 * k / 60.0;                     // toward 0 at the skirt edge, pi/2 at the apex
            double ex = Math.sin(phi), er = Math.cos(phi);            // point on the unit ellipse
            boolean hit = false;
            for (double rho = 1.04; rho >= 0.80 && !hit; rho -= 0.002) {
                double x = rho * depth * ex, r = rho * rp * er;
                if (x < 1e-6) continue;
                hit = f.solidAt(x, r);
            }
            assertTrue(hit, "no cloth between outside and inside at crown angle " + Math.toDegrees(phi));
        }
        // The mouth is open: fluid inside the cup on the axis, and just upstream of the mouth.
        assertFalse(f.solidAt(0.3 * depth, 0.2 * rp), "inside of the cup is fluid");
        assertTrue(f.cellAt(-0.05 * rp, 0.5 * rp) >= 0, "air ahead of the mouth");
        assertFalse(f.solidAt(1.2 * depth, 0.05 * rp), "air behind the apex");
        // With a spill hole the axis at the apex is open.
        AxiMesh mv = LaunchStudy.canopyMesh(rp, depth, 0.1 * rp, true, 18, 1.5e-5, CfdStudy.Density.COARSE, 1.0);
        double[] z2 = new double[mv.nc];
        FlowField fv = new FlowField(mv, z2, z2, null, z2, z2, mv.solid, 18, 1.5e-5);
        for (double x = 0.5 * depth; x <= 1.1 * depth; x += 0.01 * depth)
            assertFalse(fv.solidAt(x, 0.02 * rp), "spill hole open at x = " + x);
    }

    @Test
    void reflownTrajectoryReproducesOpenRocket() {
        assumeTrue(tr != null, "CSWARCMOD1E.ork not in the checkout");
        CfdTrajectory r = CfdTrajectory.fly("replay", tr, CfdTrajectory.openRocket(tr));
        assertTrue(r.landed);
        assertEquals(tr.apogee, r.apogee, 0.03 * tr.apogee, "apogee within 3% of OpenRocket's 6-DOF");
        assertEquals(tr.timeOf(LaunchTrajectory.Kind.APOGEE, 0), r.apogeeTime, 0.03 * r.apogeeTime);
        assertEquals(tr.flightTime, r.flightTime, 0.03 * tr.flightTime, "flight time within 3%");
        // OpenRocket airspeed = rocket velocity + its wind vector, so the air drifts the canopy against that vector.
        CfdTrajectory.Wind w = new CfdTrajectory.Wind(tr);
        assertEquals(Math.signum(CfdTrajectory.meanWind(tr)), Math.signum(w.at(150)), "logged wind and canopy drift agree");
        // Less drag must fly higher.
        CfdTrajectory slick = CfdTrajectory.fly("half drag", tr, (t, v) -> 0.5 * CfdTrajectory.openRocket(tr).cdA(t, v));
        assertTrue(slick.apogee > r.apogee + 5);
    }

    @Test
    void canopyInflationFollowsKnacke() {
        assumeTrue(tr != null, "CSWARCMOD1E.ork not in the checkout");
        LaunchStudy.Config cfg = new LaunchStudy.Config();
        LaunchStudy ls = new LaunchStudy(cfg, tr, null);
        double td = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.NaN);
        LaunchTrajectory.Chute c = tr.chuteAt(tr.flightTime);
        double tf = ls.fillTime();
        assertEquals(8 * c.diameter / tr.state(td).airspeed, tf, 1e-9, "t_f = n D0 / V_s with n = 8");
        assertEquals(0, ls.inflation(td), 1e-12);
        assertEquals(Math.pow(0.5, 6), ls.inflation(td + 0.5 * tf), 1e-12);
        assertEquals(1, ls.inflation(td + tf), 1e-12);
        assertEquals(1, ls.inflation(td + 5), 1e-12);
        // Frames are added through the opening.
        int during = 0;
        for (LaunchStudy.Frame f : ls.frames) if (f.time > td + 1e-6 && f.time < td + tf - 1e-6) during++;
        assertTrue(during >= 7, "frames inside the fill time: " + during);
        cfg.fillConstant = 0;
        assertEquals(1, new LaunchStudy(cfg, tr, null).inflation(td + 1e-3), 1e-12, "n = 0 opens instantly");
    }

    @Test
    void framesAreDenseWhereTheAirspeedMoves() {
        assumeTrue(tr != null, "CSWARCMOD1E.ork not in the checkout");
        LaunchStudy.Config cfg = new LaunchStudy.Config();
        LaunchStudy ls = new LaunchStudy(cfg, tr, null);
        LaunchStudy.Config sparse = new LaunchStudy.Config();
        sparse.interval = 1.0;
        sparse.maxSpeedStep = 0;
        int before = new LaunchStudy(sparse, tr, null).frames.size();
        assertTrue(ls.frames.size() >= 3 * before, ls.frames.size() + " frames against " + before + " at one a second");
        java.util.Map<LaunchStudy.Model, Double> peak = new java.util.EnumMap<>(LaunchStudy.Model.class);
        for (LaunchStudy.Frame f : ls.frames) peak.merge(f.model, f.velocity, Math::max);
        for (int k = 1; k < ls.frames.size(); k++) {
            LaunchStudy.Frame a = ls.frames.get(k - 1), b = ls.frames.get(k);
            assertTrue(b.time > a.time, "frames in time order");
            // An event replaces the grid point next to it, so a gap can stretch to 1.5 intervals.
            assertTrue(b.time - a.time <= 1.5 * cfg.interval + 1e-6, "gap " + (b.time - a.time) + " s at " + a.time);
            if (a.model != b.model || a.model == LaunchStudy.Model.NONE || b.time - a.time < 0.02) continue;
            double ref = Math.max(Math.max(a.velocity, b.velocity), 0.25 * peak.get(a.model));
            assertTrue(Math.abs(b.velocity - a.velocity) <= cfg.maxSpeedStep * ref + 1e-9,
                    String.format("airspeed %.2f -> %.2f m/s between %.3f and %.3f s", a.velocity, b.velocity, a.time, b.time));
        }
    }
}
