package com.arc.sim.cfd;

import com.arc.sim.CadTemplate;
import com.arc.sim.SimRunner;
import info.openrocket.core.aerodynamics.BarrowmanCalculator;
import info.openrocket.core.aerodynamics.FlightConditions;
import info.openrocket.core.logging.WarningSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Validation of the CFD engine against analytic results, correlations, OpenRocket and the OpenFOAM file format. */
class CfdTest {

    static CfdStudy study;

    @BeforeAll
    static void load() throws Exception {
        study = new CfdStudy(CadTemplate.extractBundled());
    }

    @Test
    void foamDictionaryRoundTrip() {
        String text = "FoamFile { version 2.0; format ascii; class dictionary; object fvSolution; }\n"
                + "// comment\nsolvers { p { solver PCG; preconditioner DIC; tolerance 1e-06; relTol 0.05; }\n"
                + " \"(U|nuTilda)\" { solver smoothSolver; smoother GaussSeidel; nSweeps 2; } }\n"
                + "/* block */ SIMPLE { nNonOrthogonalCorrectors 0; consistent yes; residualControl { p 2e-5; } }\n"
                + "relaxationFactors { fields { p 0.3; } equations { \"(U|nuTilda).*\" 0.7; } }\n"
                + "div(phi,U) bounded Gauss linearUpwind grad(U);\n";
        FoamDict d = FoamDict.parse(text);
        assertEquals("PCG", d.word("solvers/p/solver", null));
        assertEquals(0.05, d.number("solvers/p/relTol", 0), 1e-12);
        assertTrue(d.bool("SIMPLE/consistent", false));
        assertEquals(2e-5, d.number("SIMPLE/residualControl/p", 0), 1e-15);
        assertEquals(0.7, d.matchingNumber("relaxationFactors/equations", "nuTilda", 0), 1e-12);
        assertNotNull(d.matching("solvers", "U"));
        assertEquals("bounded", d.word("div(phi,U)", null));
        StringBuilder sb = new StringBuilder();
        d.appendBody(sb, 0);
        FoamDict again = FoamDict.parse(sb.toString());
        assertEquals(0.3, again.number("relaxationFactors/fields/p", 0), 1e-12);
        assertEquals("GaussSeidel", again.word("solvers/\"(U|nuTilda)\"/smoother", null));
    }

    @Test
    void laminarFlatPlateMatchesBlasius() {
        double L = 1, U = 1.5, nu = 1.5e-5;
        AxiMesh.Spec sp = new AxiMesh.Spec();
        sp.axisymmetric = false;
        sp.bodyLength = L;
        sp.plateLength = L;
        sp.profile = x -> 0;
        sp.upstream = 0.3;
        sp.wake = 0.3;
        sp.farField = 0.5;
        sp.firstCell = 2e-4;
        sp.lowerCells = 0;
        sp.upperCells = 50;
        sp.tipSpacing = 3e-3;
        sp.bodyMaxSpacing = 1.5e-2;
        sp.farMaxSpacing = 0.04;
        FvSolver.Settings s = new FvSolver.Settings();
        s.velocity = U;
        s.nu = nu;
        s.turbulent = false;
        s.maxIterations = 1200;
        s.refArea = L;
        s.firstOrderIterations = 150;
        s.averageWindow = 150;
        FvSolver solver = new FvSolver(new AxiMesh(sp), s);
        solver.solve(null);
        double re = U * L / nu;
        double blasius = 1.328 / Math.sqrt(re);
        assertEquals(blasius, solver.cd, 0.06 * blasius, "plate drag vs Blasius");
        for (double[] row : solver.surface()) {
            if (Math.abs(row[0] - 0.5) < 0.01) {
                double cf = 0.664 / Math.sqrt(U * row[0] / nu);
                assertEquals(cf, row[3], 0.06 * cf, "local Cf at x = 0.5");
            }
        }
    }

    @Test
    void sphereSurfaceSpeedMatchesPotentialFlow() {
        double R = 0.05;
        BodyProfile sphere = profile(x -> Math.sqrt(Math.max(0, R * R - (x - R) * (x - R))), 2 * R, 400);
        FastAero fa = new FastAero(sphere, null, null, new FastAero.Options());
        FastAero.Result r = fa.analyse(1.0, Atmosphere.at(0));
        double minCp = 1;
        for (double cp : r.cp) minCp = Math.min(minCp, cp);
        // Potential flow over a sphere: Cp = 1 - 9/4 sin^2(theta), minimum -1.25 at the equator.
        assertEquals(-1.25, minCp, 0.05);
    }

    @Test
    void vortexLatticeMatchesHelmbold() {
        FinSpec f = new FinSpec();
        f.rootChord = 0.1;
        f.tipChord = 0.1;
        f.sweep = 0;
        f.span = 0.15;       // two fins: aspect ratio 3
        f.count = 2;
        f.bodyRadius = 0;
        BodyProfile b = profile(x -> 0.02, 0.5, 50);
        double[] vlm = new FastAero(b, f, null, new FastAero.Options()).vortexLattice(1.0);
        double ar = 3.0;
        double helmbold = 2 * Math.PI * ar / (2 + Math.sqrt(4 + ar * ar));
        assertEquals(helmbold, vlm[0], 0.05 * helmbold, "lift slope");
        assertEquals(0.25 * f.rootChord, vlm[1], 0.03 * f.rootChord, "CP near quarter chord");
    }

    @Test
    void fastSolverAgreesWithOpenRocketOnStabilityAndDrag() throws Exception {
        Atmosphere atm = Atmosphere.at(0);
        FastAero.Result r = study.fast(study.finishRoughness, true, null).analyse(50, atm);
        var config = study.rocket.getSelectedConfiguration();
        FlightConditions fc = new FlightConditions(config);
        fc.setMach(50 / atm.speedOfSound);
        fc.setAOA(0);
        WarningSet ws = new WarningSet();
        BarrowmanCalculator calc = new BarrowmanCalculator();
        var cp = calc.getCP(config, fc, ws);
        double orCd = calc.getAerodynamicForces(config, fc, ws).getCD();
        assertEquals(cp.weight, r.cnAlpha, 0.05 * cp.weight, "CN alpha vs Barrowman");
        assertEquals(cp.x, r.xcp, 0.005, "CP vs Barrowman (within 5 mm)");
        assertEquals(orCd, r.cd, 0.15 * orCd, "Cd vs OpenRocket (different models, within 15%)");
        assertTrue(r.cdBase > 0 && r.cdBodyFriction > 0 && r.cdFinFriction > 0);
    }

    @Test
    void apogeeFromCfdDragIsCloseToOpenRocket() {
        Atmosphere atm = Atmosphere.at(0);
        FastAero fa = study.fast(study.finishRoughness, true, null);
        List<double[]> table = CfdStudy.dragCurve(fa, atm, 0.4, 12);
        CfdStudy.Flight fl = study.flight(table, 0, 0, 0);
        double or = study.openRocketApogee(15, 1013.25);
        assertTrue(fl.apogee > 50, "flies");
        assertEquals(or, fl.apogee, 0.15 * or, "1-DOF apogee vs OpenRocket");
    }

    @Test
    void wedgeCaseIsAValidPolyMeshAndRoundTrips(@TempDir File dir) throws Exception {
        Atmosphere atm = Atmosphere.at(0);
        study.exportWedgeCase(dir, 40, atm, CfdStudy.Density.COARSE, 1.0, 1234);
        for (String f : new String[]{"system/controlDict", "system/fvSchemes", "system/fvSolution", "constant/transportProperties",
                "constant/turbulenceProperties", "0/U", "0/p", "0/nuTilda", "0/nut", "constant/polyMesh/points",
                "constant/polyMesh/faces", "constant/polyMesh/owner", "constant/polyMesh/neighbour", "constant/polyMesh/boundary"}) {
            assertTrue(new File(dir, f).isFile(), f);
        }
        FvSolver.Settings s = new FoamCase(dir).readSettings();
        assertEquals(40, s.velocity, 1e-9);
        assertEquals(1234, s.maxIterations);
        assertEquals(atm.kinematicViscosity, s.nu, 1e-12);
        List<String> owner = body(new File(dir, "constant/polyMesh/owner"));
        List<String> neigh = body(new File(dir, "constant/polyMesh/neighbour"));
        List<String> faces = body(new File(dir, "constant/polyMesh/faces"));
        assertEquals(Integer.parseInt(owner.get(0)), Integer.parseInt(faces.get(0)));
        int nInternal = Integer.parseInt(neigh.get(0));
        int prevOwner = -1, prevNeigh = -1;
        for (int k = 0; k < nInternal; k++) {
            int o = Integer.parseInt(owner.get(2 + k)), n = Integer.parseInt(neigh.get(2 + k));
            assertTrue(o < n, "owner below neighbour");
            assertTrue(o > prevOwner || (o == prevOwner && n > prevNeigh), "upper-triangular order");
            prevOwner = o;
            prevNeigh = n;
        }
        for (int k = 2; k < faces.size() - 1; k++) {
            String f = faces.get(k);
            assertTrue(Integer.parseInt(f.substring(0, f.indexOf('('))) >= 3, "face with at least 3 points");
        }
    }

    @Test
    void finiteVolumeBodyRunsAndFrictionIsPlausible() throws Exception {
        Atmosphere atm = Atmosphere.at(0);
        AxiMesh mesh = study.bodyMesh(40, atm.kinematicViscosity, CfdStudy.Density.COARSE, 1.0);
        FvSolver.Settings s = study.fvSettings(40, atm.kinematicViscosity, 400, true, study.body.refArea, study.body.length);
        FvSolver solver = new FvSolver(mesh, s);
        solver.solve(null);
        assertTrue(Double.isFinite(solver.cd));
        // Turbulent flat-plate friction on the same wetted area (Schlichting).
        double re = 40 * study.body.length / atm.kinematicViscosity;
        double cf = 0.455 / Math.pow(Math.log10(re), 2.58);
        double est = cf * study.body.wettedArea() / study.body.refArea;
        assertEquals(est, solver.cdViscous, 0.2 * est, "viscous drag vs flat-plate estimate");
        assertTrue(solver.maxYPlus() < 40);
        FlowField field = new FlowField(solver);
        int c = field.locate(0.3, study.body.radius(0.3) + 0.05);
        assertTrue(c >= 0);
        assertEquals(1.0, field.value(FlowField.Quantity.SPEED, c), 0.1, "near-freestream speed off the body");
    }

    @Test
    void finSweepRanksAndBiggerFinsAreMoreStable() {
        Atmosphere atm = Atmosphere.at(0);
        FinSpec small = study.fins.clone(), big = study.fins.clone();
        small.span = 0.05;
        big.span = 0.09;
        CfdStudy.FinDesign a = study.evaluate(small, atm, 50, study.finishRoughness, true, 0, 0, 0.4);
        CfdStudy.FinDesign b = study.evaluate(big, atm, 50, study.finishRoughness, true, 0, 0, 0.4);
        assertTrue(b.marginLaunch > a.marginLaunch, "larger span moves CP aft");
        assertTrue(b.cd > a.cd, "larger fins add drag");
        assertTrue(b.finMass > a.finMass);
        assertTrue(a.apogee > 0 && b.apogee > 0);
    }

    @Test
    void pdfWriterProducesAValidFile(@TempDir File dir) throws Exception {
        CfdReport.Pdf pdf = new CfdReport.Pdf();
        CfdReport.Pdf.Page p = pdf.page();
        p.text(48, 800, 12, true, "Test (with parentheses) and ν µm");
        p.image(pdf.jpeg(new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB)), 48, 600, 200, 100);
        File out = new File(dir, "t.pdf");
        pdf.write(out);
        byte[] b = Files.readAllBytes(out.toPath());
        String s = new String(b, StandardCharsets.ISO_8859_1);
        assertTrue(s.startsWith("%PDF-1.4"));
        assertTrue(s.trim().endsWith("%%EOF"));
        int xref = Integer.parseInt(s.substring(s.lastIndexOf("startxref") + 10, s.lastIndexOf("%%EOF")).trim());
        assertTrue(s.startsWith("xref", xref), "startxref points at the xref table");
    }

    /** A deliberately small meridian grid so the 3D tests run in seconds. */
    static AxiMesh smallMeridian(double v, double nu) {
        AxiMesh m = study.meridianMesh3d(v, nu, CfdStudy.Density.COARSE, 1.0);
        AxiMesh.Spec sp = m.spec;
        sp.lowerCells = 10;
        sp.upperCells = 34;
        sp.tipSpacing *= 2;
        sp.baseSpacing *= 2;
        sp.shoulderSpacing *= 2;
        sp.bodyMaxSpacing *= 2;
        return new AxiMesh(sp);
    }

    @Test
    void mesh3dIsClosedAndCarriesTheFins() {
        Atmosphere atm = Atmosphere.at(0);
        AxiMesh mm = smallMeridian(40, atm.kinematicViscosity);
        Mesh3D m = new Mesh3D(mm, study.fins, true, 0, 12, study.finFirstCell(40, atm.kinematicViscosity, CfdStudy.Density.COARSE));
        assertEquals(3, m.finLayers.length, "half model with a fin in the pitch plane: fins at 0, 90 and 180 degrees");
        int finCells = 0;
        for (byte k : m.kind) if (k == Mesh3D.FIN_SOLID) finCells++;
        assertTrue(finCells > 100);
        int finFaces = 0;
        for (byte t : m.type) if (t == Mesh3D.FIN) finFaces++;
        assertTrue(finFaces > 200);
        double worst = 0;
        for (int i = 0; i < m.ni; i++) {
            for (int k = 0; k < m.nk; k++) {
                for (int j = 0; j < m.nj; j++) {
                    int[] fs = {m.fI(i + 1, j, k), m.fI(i, j, k), m.fJ(i, j + 1, k), m.fJ(i, j, k), m.fK(i, j, k + 1), m.fK(i, j, k)};
                    double x = 0, y = 0, z = 0, a = 0;
                    for (int q = 0; q < 6; q++) {
                        double sg = q % 2 == 0 ? 1 : -1;
                        x += sg * m.sx[fs[q]];
                        y += sg * m.sy[fs[q]];
                        z += sg * m.sz[fs[q]];
                        a += m.area[fs[q]];
                    }
                    worst = Math.max(worst, Math.sqrt(x * x + y * y + z * z) / a);
                    assertTrue(m.vol[m.id(i, j, k)] > 0);
                }
            }
        }
        assertTrue(worst < 1e-10, "every cell is closed");
        // The interior fin layer at 90 degrees is as thick as the fin's flat middle section.
        FinSpec f = study.fins;
        double x = f.rootLeadingEdgeX + 0.2 * f.rootChord, r = f.bodyRadius + 0.5 * f.span;
        int i = 0;
        while (mm.xv[i + 1] < x) i++;
        int j = 0;
        while (mm.rv[i][j + 1] < r) j++;
        int k = m.finLayers[1];
        double t = (m.theta[m.vid(i, j, k + 1)] - m.theta[m.vid(i, j, k)]) * mm.rv[i][j];
        assertEquals(f.thickness, t, 0.05 * f.thickness);
    }

    @Test
    void threeDSectorMatchesTheAxisymmetricSolver() {
        Atmosphere atm = Atmosphere.at(0);
        AxiMesh mm = smallMeridian(40, atm.kinematicViscosity);
        FvSolver.Settings s2 = study.fvSettings(40, atm.kinematicViscosity, 150, true, study.body.refArea, study.body.length);
        FvSolver.Settings s3 = study.fvSettings(40, atm.kinematicViscosity, 150, true, study.body.refArea, study.body.length);
        s3.pressureMaxIter = 150;
        s3.pressureRelTol = 0.05;
        FvSolver two = new FvSolver(mm, s2);
        two.solve(null);
        Fv3Solver three = new Fv3Solver(new Mesh3D(mm, null, false, 0, 4, 0), s3, 0);
        three.solve(null);
        assertEquals(two.cdViscous, three.caViscous, 0.03 * two.cdViscous, "skin friction");
        assertEquals(two.cd, three.cd, 0.06 * two.cd, "total drag");
        FlowField slice = three.snapshot().slice(2);
        int c = slice.locate(0.3, study.body.radius(0.3) + 0.05);
        assertTrue(c >= 0);
        assertEquals(1.0, slice.value(FlowField.Quantity.SPEED, c), 0.1);
    }

    @Test
    void threeDAngleOfAttackRunsAndReportsNormalForce() {
        // A smoke test: 120 iterations is far from converged (CN settles over a few thousand), so this only checks
        // that the half-rocket case runs, stays finite and puts a normal force on the windward side.
        Atmosphere atm = Atmosphere.at(0);
        AxiMesh mm = smallMeridian(40, atm.kinematicViscosity);
        FvSolver.Settings s = study.fvSettings(40, atm.kinematicViscosity, 120, true, study.body.refArea, study.body.length);
        s.secondOrder = false;
        s.pressureMaxIter = 150;
        s.pressureRelTol = 0.05;
        Fv3Solver sol = new Fv3Solver(new Mesh3D(mm, study.fins, true, 0, 12,
                study.finFirstCell(40, atm.kinematicViscosity, CfdStudy.Density.COARSE)), s, 4);
        sol.solve(null);
        assertTrue(Double.isFinite(sol.cd) && Double.isFinite(sol.cn) && Double.isFinite(sol.xcp));
        assertTrue(sol.cn > 0, "normal force toward the crossflow");
        assertTrue(sol.finYPlus() > 5, "fin wall-function cells sit off the viscous sublayer");
        List<double[]> wall = sol.wallFaces();
        assertTrue(wall.stream().anyMatch(r -> r[14] > 0));
    }

    static BodyProfile profile(java.util.function.DoubleUnaryOperator r, double length, int n) {
        double[] xs = new double[n + 1], rs = new double[n + 1];
        for (int k = 0; k <= n; k++) {
            double t = 0.5 * (1 - Math.cos(Math.PI * k / n));
            xs[k] = length * t;
            rs[k] = r.applyAsDouble(xs[k]);
        }
        return new BodyProfile(xs, rs);
    }

    static List<String> body(File f) throws Exception {
        String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        s = s.substring(s.indexOf("// * *"));
        s = s.substring(s.indexOf('\n') + 1);
        return java.util.Arrays.stream(s.split("\n")).map(String::trim).filter(l -> !l.isEmpty()).toList();
    }

    /** The MOD3 boattail used to blow the boundary layer up: Cd 2.1 on MOD3C, over 200 on MOD3B at the tab's own settings. */
    @org.junit.jupiter.api.Test
    void aSharpBoattailKeepsASaneDrag() throws Exception {
        for (String id : new String[]{"MOD3A", "MOD3B", "MOD3C-CAD"}) {
            CfdStudy s = new CfdStudy(com.arc.sim.lib.Designs.extract(com.arc.sim.lib.Designs.byId(id)));
            double last = 0;
            for (double k : new double[]{0, 50e-6, 100e-6, 150e-6, 200e-6}) {
                double cd = s.fast(k, true, null).analyse(63, Atmosphere.at(100)).cd;
                org.junit.jupiter.api.Assertions.assertTrue(cd > 0.15 && cd < 0.5, id + " at " + k * 1e6 + " um: " + cd);
                org.junit.jupiter.api.Assertions.assertTrue(cd > last, "rougher is draggier: " + id + " " + cd + " after " + last);
                last = cd;
            }
        }
    }
}
