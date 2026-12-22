package com.arc.sim.loads;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.LaunchSite;
import com.arc.sim.SimRunner;
import com.arc.sim.lib.Designs;
import info.openrocket.core.aerodynamics.BarrowmanCalculator;
import info.openrocket.core.aerodynamics.FlightConditions;
import info.openrocket.core.logging.WarningSet;
import info.openrocket.core.rocketcomponent.FlightConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AirframeAnalysisTest {

    @Test
    void bucklingAndHalving() {
        // 66 mm tube, 0.84 mm wall, PLA: classical 2160 * t/R * 0.616, knockdown 1 - 0.901 (1 - e^(-sqrt(R/t)/16)).
        double r = 0.033 - 0.00042, t = 0.00084;
        double classical = 2160 * t / r / Math.sqrt(3 * (1 - 0.35 * 0.35));
        double phi = Math.sqrt(r / t) / 16;
        assertEquals((1 - 0.901 * (1 - Math.exp(-phi))) * classical, AirframeAnalysis.bucklingStress(2160, 0.35, r, t), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, AirframeAnalysis.halvingCycles(0));
        assertEquals(0, AirframeAnalysis.halvingCycles(1.2));
        assertEquals(Math.log(2) * Math.sqrt(1 - 0.01) / (2 * Math.PI * 0.1), AirframeAnalysis.halvingCycles(0.1), 1e-12);
    }

    @Test
    void mod3bLoadsAndStability() throws Exception {
        SimRunner runner = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        EnvironmentPoint env = new EnvironmentPoint(4.0, 1.0, 0.1, 270, 15, 1013, LaunchSite.MDRA_SOD_FARM);
        AirframeAnalysis.Options o = new AirframeAnalysis.Options();
        AirframeAnalysis.Result r = AirframeAnalysis.run(runner, env, o);
        FlightConfiguration cfg = runner.getDocument().getRocket().getFlightConfiguration(runner.getDocument().getSimulation(0).getFlightConfigurationId());
        FlightConditions fc = new FlightConditions(cfg);
        fc.setMach(0.1);
        fc.setAOA(Math.toRadians(1));
        double cpTotal = new BarrowmanCalculator().getCP(cfg, fc, new WarningSet()).x;
        System.out.printf("CNa %.2f /rad, CP parts %.1f mm vs total %.1f mm, length %.0f mm, launch %.1f g%n", r.cnAlpha, r.cpBarrowmanM * 1000, cpTotal * 1000, r.lengthM * 1000, r.launchMassKg * 1000);
        assertEquals(cpTotal, r.cpBarrowmanM, 0.002, "component centres of pressure add up to the rocket's");
        assertTrue(r.closure < 0.02, "bending moment closes at the tail: " + r.closure);
        assertNotNull(r.weakest);
        AirframeAnalysis.Station w = r.weakest;
        System.out.printf("weakest %s at %.0f mm: M %.2f N m, N %.1f N, tension %.2f MPa (MS %.2f), comp %.2f MPa vs allowable %.2f MPa (MS %.2f) at t=%.2f%n",
                w.part, w.x * 1000, w.maxBendingNm, w.maxAxialN, w.tensionMPa, w.tensionMargin, w.compressionMPa, w.compressionAllowMPa, w.bucklingMargin, w.tWorst);
        double maxM = 0, maxN = 0;
        for (AirframeAnalysis.Station s : r.stations) { maxM = Math.max(maxM, s.maxBendingNm); maxN = Math.max(maxN, s.maxAxialN); }
        System.out.printf("max bending %.2f N m, max axial %.1f N%n", maxM, maxN);
        assertTrue(maxM > 0.01 && maxM < 50, "bending " + maxM);
        assertTrue(maxN > 1 && maxN < 300, "axial " + maxN);
        for (AirframeAnalysis.FinLoad f : r.fins) System.out.printf("fin %s x%d: %.2f N, root %.3f N m, %.2f MPa (MS %.2f) at t=%.2f%n", f.name, f.count, f.forceN, f.rootMomentNm, f.stressMPa, f.margin, f.t);
        assertFalse(r.fins.isEmpty());
        System.out.printf("rail exit %.2f s %.1f m/s alpha %.1f deg; fn %.2f Hz zeta %.3f; burnout fn %.2f zeta %.3f; min zeta %.3f at %.2f; wind turn %.1f deg, max tilt %.1f%n",
                r.railExitT, r.railExitV, r.railExitAlphaDeg, r.fnRail, r.zetaRail, r.fnBurnout, r.zetaBurnout, r.minZeta, r.tMinZeta, r.windTurnDeg, r.maxTiltDeg);
        assertTrue(r.fnRail > 0.5 && r.fnRail < 30, "rail frequency " + r.fnRail);
        assertTrue(r.zetaRail > 0 && r.zetaRail < 2, "rail damping " + r.zetaRail);
        assertNotNull(r.gustRail);
        assertEquals(Math.toDegrees(Math.atan(o.gustMs / r.railExitV)), r.gustRail[0], 0.5);
        for (String n : r.notes) System.out.println("note: " + n);
        assertTrue(r.windTurnDeg >= 0 && r.windTurnDeg < 45, "wind turn " + r.windTurnDeg);
        for (AirframeAnalysis.Station s : r.stations) {
            if (Double.isNaN(s.compressionAllowMPa)) continue;
            assertTrue(s.compressionAllowMPa <= o.tubeStrengthMPa + 1e-9);
        }
    }

    /** A free uniform beam pushed at one end: M(x) = F x (1 - x/L)^2, 4 F L / 27 at L / 3. */
    @Test
    void freeBeamClosedForm() {
        int n = 2001;
        double length = 0.65, f0 = 10, total = 0.7;
        double[] xs = new double[n], f = new double[n], m = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = length * i / (n - 1);
            m[i] = total / (n - 1) * (i == 0 || i == n - 1 ? 0.5 : 1);
        }
        f[0] = f0;
        double[] b = AirframeAnalysis.bending(xs, f, m);
        double peak = 0, at = 0;
        for (int i = 0; i < n; i++) {
            double x = xs[i];
            assertEquals(f0 * x * Math.pow(1 - x / length, 2), b[i], 2e-3 * f0 * length);
            if (b[i] > peak) {
                peak = b[i];
                at = x;
            }
        }
        assertEquals(4 * f0 * length / 27, peak, 2e-3);
        assertEquals(length / 3, at, 2e-3);
        assertEquals(0, b[n - 1], 1e-9);
    }

    /** The station loads add up to OpenRocket's own total normal force and centre of pressure at every angle. */
    @Test
    void stationLoadsAddUpToOpenRocketsNormalForce() throws Exception {
        SimRunner runner = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        FlightConfiguration cfg = runner.getDocument().getRocket().getFlightConfiguration(runner.getDocument().getSimulation(0).getFlightConfigurationId());
        double[] xs = new double[241], out = new double[241];
        for (int i = 0; i < xs.length; i++) xs[i] = cfg.getLength() * i / 240;
        AirframeAnalysis.ForceTable t = AirframeAnalysis.forceTable(cfg, 0.12, xs);
        double slope = 0;
        for (double deg : new double[]{1, 2, 5.5, 10, 15, 20}) {
            FlightConditions fc = new FlightConditions(cfg);
            fc.setMach(0.12);
            fc.setAOA(Math.toRadians(deg));
            var whole = new BarrowmanCalculator().getAerodynamicForces(cfg, fc, new WarningSet());
            t.at(Math.toRadians(deg), out);
            double cn = 0, cm = 0;
            for (int i = 0; i < out.length; i++) {
                cn += out[i];
                cm += out[i] * xs[i];
            }
            if (deg == 1) slope = whole.getCN() / Math.toRadians(1);
            System.out.printf("alpha %4.1f: CN stations %.4f, OpenRocket %.4f, straight line from 1 deg %.4f; CP %.1f vs %.1f mm%n",
                    deg, cn, whole.getCN(), slope * Math.toRadians(deg), cm / cn * 1000, whole.getCP().x * 1000);
            assertEquals(whole.getCN(), cn, 0.02 * whole.getCN());
            assertEquals(whole.getCP().x, cm / cn, 0.004);
        }
    }

    /** What the 3D view draws agrees with the numbers in the summary, and it paints in both modes. */
    @Test
    void theViewShowsTheSameLoads() throws Exception {
        SimRunner runner = new SimRunner(Designs.extract(Designs.byId("MOD3B")));
        AirframeAnalysis.Options o = new AirframeAnalysis.Options();
        AirframeAnalysis.Result r = AirframeAnalysis.run(runner, new EnvironmentPoint(4.0, 1.0, 0.1, 270, 15, 1013, LaunchSite.MDRA_SOD_FARM), o);
        AirframeAnalysis.Sample worst = r.samples.get(0);
        for (AirframeAnalysis.Sample s : r.samples) if (s.maxBendingNm > worst.maxBendingNm) worst = s;
        double top = 0;
        for (float v : worst.bendingNm) top = Math.max(top, Math.abs(v));
        assertEquals(worst.maxBendingNm, top, 1e-6);
        double[] load = new double[r.stations.size()];
        r.table.at(worst.alphaRad, load);
        double stations = 0, parts = 0, moment = 0, pm = 0;
        for (int i = 0; i < load.length; i++) {
            stations += load[i] * worst.q * r.refAreaM2;
            moment += load[i] * worst.q * r.refAreaM2 * r.stations.get(i).x;
        }
        for (AirframeAnalysis.PartForce p : r.forces(worst)) {
            parts += p.forceN();
            pm += p.forceN() * p.x();
        }
        assertEquals(stations, parts, 1e-3 * stations);
        assertEquals(moment, pm, 2e-3 * moment);
        for (int k = 0; k < r.fins.size(); k++) {
            AirframeAnalysis.FinLoad f = r.fins.get(k);
            assertEquals(f.stressMPa, f.stressPerN[0] * Math.abs(f.forceN), 0.01 * f.stressMPa, "root stress from the span distribution");
            assertEquals(0, f.stressPerN[f.stressPerN.length - 1], 1e-9);
        }
        for (AirframePanel.Mode m : AirframePanel.Mode.values()) {
            Airframe3D v = new Airframe3D(m);
            v.show(r);
            java.awt.image.BufferedImage img = v.scene().render(600, 320);
            java.util.Set<Integer> colours = new java.util.HashSet<>();
            for (int x = 0; x < 600; x += 3) for (int y = 0; y < 320; y += 3) colours.add(img.getRGB(x, y));
            assertTrue(colours.size() > 200, m + " drew " + colours.size() + " colours");
        }
    }

    /** Thinner printed wall, same loads: stress goes up as the section shrinks, close to t for t in a thin tube. */
    @Test
    void printedWallSetsTheStress() throws Exception {
        EnvironmentPoint env = new EnvironmentPoint(4.0, 1.0, 0.1, 270, 15, 1013, LaunchSite.MDRA_SOD_FARM);
        AirframeAnalysis.Options file = new AirframeAnalysis.Options(), printed = new AirframeAnalysis.Options();
        printed.wallMm = 0.84;
        AirframeAnalysis.Result a = AirframeAnalysis.run(new SimRunner(Designs.extract(Designs.byId("MOD2B"))), env, file),
                b = AirframeAnalysis.run(new SimRunner(Designs.extract(Designs.byId("MOD2B"))), env, printed);
        AirframeAnalysis.Station x = a.stations.get(150), y = b.stations.get(150);
        assertEquals(0.002, x.wall, 1e-9);
        assertEquals(0.00084, y.wall, 1e-9);
        assertEquals(x.maxBendingNm, y.maxBendingNm, 1e-9);
        assertEquals(x.area / y.area, y.compressionMPa / x.compressionMPa, 0.1);
        System.out.printf("MOD2B weakest margin: file wall %.1f, 0.84 mm %.1f (%.2f MPa against %.1f)%n",
                Math.min(a.weakest.tensionMargin, a.weakest.bucklingMargin), Math.min(b.weakest.tensionMargin, b.weakest.bucklingMargin), b.weakest.compressionMPa, b.weakest.compressionAllowMPa);
    }

    /** Uniform tube with a known moment: the bend is M L^2 / (8 E I) sag, seen from the best straight line. */
    @Test
    void deflectionOfAUniformlyBentTube() {
        AirframeAnalysis.Result r = new AirframeAnalysis.Result();
        r.options = new AirframeAnalysis.Options();
        AirframeAnalysis.Sample s = new AirframeAnalysis.Sample();
        int n = 241;
        s.bendingNm = new float[n];
        double length = 0.6, inertia = 5e-8, e = r.options.tubeModulusMPa * 1e6, m = 0.3;
        for (int i = 0; i < n; i++) {
            AirframeAnalysis.Station st = new AirframeAnalysis.Station();
            st.x = length * i / (n - 1);
            st.inertia = inertia;
            r.stations.add(st);
            s.bendingNm[i] = (float) m;
        }
        double[] w = r.deflection(s);
        assertEquals(m * length * length / (8 * e * inertia), (w[0] + w[n - 1]) / 2 - w[n / 2], 0.01 * m * length * length / (8 * e * inertia));
        assertTrue(w[0] > 0 && w[n / 2] < 0, "a positive moment bends the ends up");
    }
}
