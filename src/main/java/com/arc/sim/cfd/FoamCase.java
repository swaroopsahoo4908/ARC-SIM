package com.arc.sim.cfd;

import static com.arc.sim.cfd.FoamDict.dims;
import static com.arc.sim.cfd.FoamDict.v;
import static com.arc.sim.cfd.FoamDict.vec;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * An OpenFOAM case directory: {@code system/}, {@code constant/}, {@code 0/}. The built-in solver reads its controls
 * from these files, and the same files run unchanged in OpenFOAM (simpleFoam, written for v1912 and later; the
 * dictionaries also load in the Foundation releases, which name the turbulence file momentumTransport).
 */
public final class FoamCase {

    public final File dir;

    public FoamCase(File dir) {
        this.dir = dir;
    }

    // ------------------------------------------------------------------------------------------- settings files

    /** Writes controlDict, fvSchemes, fvSolution, transportProperties and turbulenceProperties for the settings. */
    public void writeControls(FvSolver.Settings s, double lRef, double aRefForPatch, String forcePatch,
                              boolean wedge) throws IOException {
        FoamDict control = new FoamDict()
                .put("application", v("simpleFoam"))
                .put("startFrom", v("startTime"))
                .put("startTime", v(0))
                .put("stopAt", v("endTime"))
                .put("endTime", v((double) s.maxIterations))
                .put("deltaT", v(1))
                .put("writeControl", v("timeStep"))
                .put("writeInterval", v((double) Math.max(100, s.maxIterations / 4)))
                .put("purgeWrite", v(2))
                .put("writeFormat", v("ascii"))
                .put("writePrecision", v(8))
                .put("writeCompression", v("off"))
                .put("timeFormat", v("general"))
                .put("timePrecision", v(6))
                .put("runTimeModifiable", v("true"));
        FoamDict fc = control.sub("functions").sub("forceCoeffs");
        fc.put("type", v("forceCoeffs"))
                .put("libs", v(List.of("\"libforces.so\"")))
                .put("writeControl", v("timeStep"))
                .put("log", v("yes"))
                .put("patches", v(List.of(forcePatch)))
                .put("rho", v("rhoInf"))
                .put("rhoInf", v(1))
                .put("CofR", v(vec(0, 0, 0)))
                .put("liftDir", v(vec(0, 1, 0)))
                .put("dragDir", v(vec(1, 0, 0)))
                .put("pitchAxis", v(vec(0, 0, 1)))
                .put("magUInf", v(s.velocity))
                .put("lRef", v(lRef))
                .put("Aref", v(aRefForPatch));
        FoamDict yp = control.sub("functions").sub("yPlus");
        yp.put("type", v("yPlus")).put("libs", v(List.of("\"libfieldFunctionObjects.so\"")))
                .put("writeControl", v("writeTime"));
        control.write(new File(dir, "system/controlDict"), "dictionary", "controlDict", "system");

        FoamDict schemes = new FoamDict();
        schemes.sub("ddtSchemes").put("default", v("steadyState"));
        schemes.sub("gradSchemes").put("default", v("Gauss", "linear"));
        String uScheme = s.secondOrder ? "linearUpwind grad(U)" : "upwind";
        FoamDict div = schemes.sub("divSchemes");
        div.put("default", v("none"));
        div.put("div(phi,U)", v((Object[]) ("bounded Gauss " + uScheme).split(" ")));
        div.put("div(phi,nuTilda)", v((Object[]) ("bounded Gauss " + (s.secondOrder ? "limitedLinear 1" : "upwind")).split(" ")));
        div.put("div((nuEff*dev2(T(grad(U)))))", v("Gauss", "linear"));
        schemes.sub("laplacianSchemes").put("default", v("Gauss", "linear", "corrected"));
        schemes.sub("interpolationSchemes").put("default", v("linear"));
        schemes.sub("snGradSchemes").put("default", v("corrected"));
        schemes.sub("wallDist").put("method", v("meshWave"));
        schemes.write(new File(dir, "system/fvSchemes"), "dictionary", "fvSchemes", "system");

        FoamDict sol = new FoamDict();
        FoamDict solvers = sol.sub("solvers");
        solvers.sub("p").put("solver", v("PCG")).put("preconditioner", v("DIC"))
                .put("tolerance", v(1e-7)).put("relTol", v(s.pressureRelTol)).put("maxIter", v((double) s.pressureMaxIter));
        solvers.sub("\"(U|nuTilda)\"").put("solver", v("smoothSolver")).put("smoother", v("GaussSeidel"))
                .put("nSweeps", v((double) s.momentumSweeps)).put("tolerance", v(1e-8)).put("relTol", v(0.1));
        FoamDict simple = sol.sub("SIMPLE");
        simple.put("nNonOrthogonalCorrectors", v(1)).put("consistent", v(s.consistent ? "yes" : "no"));
        simple.sub("residualControl").put("p", v(s.continuityTol)).put("U", v(1e-6)).put("nuTilda", v(1e-6));
        FoamDict relax = sol.sub("relaxationFactors");
        relax.sub("fields").put("p", v(s.relaxP));
        relax.sub("equations").put("U", v(s.relaxU)).put("nuTilda", v(s.relaxNuTilda));
        // ARC-SIM extras, ignored by OpenFOAM.
        FoamDict arc = sol.sub("arcSim");
        arc.put("wallRoughness", v(s.roughness))
                .put("firstOrderIterations", v((double) s.firstOrderIterations))
                .put("averageWindow", v((double) s.averageWindow))
                .put("forceTolerance", v(s.forceTol));
        sol.write(new File(dir, "system/fvSolution"), "dictionary", "fvSolution", "system");

        new FoamDict().put("transportModel", v("Newtonian")).put("nu", v(s.nu))
                .write(new File(dir, "constant/transportProperties"), "dictionary", "transportProperties", "constant");
        FoamDict turb = new FoamDict().put("simulationType", v(s.turbulent ? "RAS" : "laminar"));
        turb.sub("RAS").put("RASModel", v("SpalartAllmaras")).put("turbulence", v("on")).put("printCoeffs", v("on"));
        turb.write(new File(dir, "constant/turbulenceProperties"), "dictionary", "turbulenceProperties", "constant");
        turb.write(new File(dir, "constant/momentumTransport"), "dictionary", "momentumTransport", "constant");
    }

    /** Reads solver controls back from the case files (so edits to the dictionaries drive the built-in solver). */
    public FvSolver.Settings readSettings() throws IOException {
        FvSolver.Settings s = new FvSolver.Settings();
        FoamDict control = FoamDict.read(new File(dir, "system/controlDict"));
        FoamDict schemes = FoamDict.read(new File(dir, "system/fvSchemes"));
        FoamDict sol = FoamDict.read(new File(dir, "system/fvSolution"));
        FoamDict transport = FoamDict.read(new File(dir, "constant/transportProperties"));
        File tp = new File(dir, "constant/turbulenceProperties");
        if (!tp.exists()) tp = new File(dir, "constant/momentumTransport");
        FoamDict turb = tp.exists() ? FoamDict.read(tp) : new FoamDict();
        FoamDict uField = FoamDict.read(new File(dir, "0/U"));

        s.maxIterations = (int) Math.round(control.number("endTime", s.maxIterations)
                / Math.max(1e-12, control.number("deltaT", 1)));
        s.nu = transport.number("nu", s.nu);
        s.turbulent = !"laminar".equals(turb.word("simulationType", "RAS"));
        // First order only when the interpolation scheme after "Gauss" is plain upwind.
        Object divU = schemes.lookup("divSchemes/div(phi,U)");
        if (divU instanceof List) {
            List<?> toks = (List<?>) divU;
            int g = toks.indexOf("Gauss");
            Object scheme = g >= 0 && g + 1 < toks.size() ? toks.get(g + 1) : null;
            s.secondOrder = scheme != null && !"upwind".equals(scheme);
        }
        s.relaxP = sol.matchingNumber("relaxationFactors/fields", "p", s.relaxP);
        s.relaxU = sol.matchingNumber("relaxationFactors/equations", "U", s.relaxU);
        s.relaxNuTilda = sol.matchingNumber("relaxationFactors/equations", "nuTilda", s.relaxNuTilda);
        s.continuityTol = sol.number("SIMPLE/residualControl/p", s.continuityTol);
        s.consistent = sol.bool("SIMPLE/consistent", s.consistent);
        FoamDict pSolver = sol.dict("solvers/p");
        if (pSolver != null) {
            s.pressureRelTol = pSolver.number("relTol", s.pressureRelTol);
            s.pressureMaxIter = (int) pSolver.number("maxIter", s.pressureMaxIter);
        }
        s.firstOrderIterations = (int) sol.number("arcSim/firstOrderIterations", s.firstOrderIterations);
        s.averageWindow = (int) sol.number("arcSim/averageWindow", s.averageWindow);
        s.forceTol = sol.number("arcSim/forceTolerance", s.forceTol);
        s.roughness = sol.number("arcSim/wallRoughness", s.roughness);
        // Inlet velocity magnitude from 0/U.
        Object inlet = uField.lookup("boundaryField/inlet/value");
        if (inlet instanceof List) {
            for (Object t : (List<?>) inlet) {
                if (t instanceof List) {
                    double mag = 0;
                    for (Object c : (List<?>) t) {
                        Double d = FoamDict.asNumber(c);
                        if (d != null) mag += d * d;
                    }
                    s.velocity = Math.sqrt(mag);
                }
            }
        }
        s.refArea = control.number("functions/forceCoeffs/Aref", s.refArea);
        s.refLength = control.number("functions/forceCoeffs/lRef", s.refLength);
        return s;
    }

    // ------------------------------------------------------------------------------------------- 2D wedge case

    /**
     * Writes the axisymmetric mesh as a 5 degree wedge polyMesh plus initial fields and controls. Patches: inlet,
     * outlet, top (slip), rocket (wall), front and back (wedge). Cells on the axis collapse to prisms, as blockMesh
     * makes them.
     */
    public void writeWedgeCase(AxiMesh m, FvSolver.Settings s, BodyProfile body) throws IOException {
        double half = Math.toRadians(2.5);
        double cs = Math.cos(half), sn = Math.sin(half);
        // Points
        Map<String, Integer> pointIds = new HashMap<>();
        List<double[]> pts = new ArrayList<>();
        int[][][] vid = new int[m.ni + 1][m.nj + 1][2];
        for (int i = 0; i <= m.ni; i++) {
            for (int j = 0; j <= m.nj; j++) {
                double x = m.xv[i], r = m.rv[i][j];
                if (r <= 1e-14) {
                    String key = String.format(Locale.ROOT, "%.12e", x);
                    Integer id = pointIds.get(key);
                    if (id == null) {
                        id = pts.size();
                        pts.add(new double[]{x, 0, 0});
                        pointIds.put(key, id);
                    }
                    vid[i][j][0] = id;
                    vid[i][j][1] = id;
                } else {
                    vid[i][j][0] = pts.size();
                    pts.add(new double[]{x, r * cs, r * sn});
                    vid[i][j][1] = pts.size();
                    pts.add(new double[]{x, r * cs, -r * sn});
                }
            }
        }
        // Cells
        int[] newId = new int[m.nc];
        Arrays.fill(newId, -1);
        int ncell = 0;
        for (int c = 0; c < m.nc; c++) if (!m.solid[c]) newId[c] = ncell++;
        double[][] centre = new double[ncell][];
        for (int c = 0; c < m.nc; c++) if (newId[c] >= 0) centre[newId[c]] = new double[]{m.xc[c], m.rc[c], 0};

        List<int[]> faces = new ArrayList<>();
        List<int[]> ownNei = new ArrayList<>();
        Map<String, List<int[]>> patchFaces = new LinkedHashMap<>();
        for (String pn : new String[]{"inlet", "outlet", "top", "rocket", "front", "back"}) patchFaces.put(pn, new ArrayList<>());
        List<int[]> internal = new ArrayList<>(); // {owner, neighbour, faceIndex}
        List<int[]> internalFaces = new ArrayList<>();
        for (int f = 0; f < m.nf; f++) {
            int o = m.own[f], q = m.nei[f];
            int[] poly = edgeFace(m, vid, f);
            if (poly == null) continue;
            int oo = newId[o];
            if (q >= 0) {
                int qq = newId[q];
                int lo = Math.min(oo, qq), hi = Math.max(oo, qq);
                poly = orientAlong(poly, pts, lo == oo ? m.sx[f] : -m.sx[f], lo == oo ? m.sr[f] : -m.sr[f]);
                internalFaces.add(poly);
                internal.add(new int[]{lo, hi, internalFaces.size() - 1});
            } else {
                String patch;
                switch (m.type[f]) {
                    case AxiMesh.INLET: patch = "inlet"; break;
                    case AxiMesh.OUTLET: patch = "outlet"; break;
                    case AxiMesh.TOP: patch = "top"; break;
                    case AxiMesh.WALL: patch = "rocket"; break;
                    default: continue; // collapsed axis faces
                }
                poly = orientAlong(poly, pts, m.sx[f], m.sr[f]);
                patchFaces.get(patch).add(concat(oo, poly));
            }
        }
        // Front and back wedge faces.
        for (int c = 0; c < m.nc; c++) {
            if (newId[c] < 0) continue;
            int i = m.iOf(c), j = m.jOf(c);
            int[][] q2 = {{i, j}, {i + 1, j}, {i + 1, j + 1}, {i, j + 1}};
            int[] fr = new int[4], bk = new int[4];
            for (int k = 0; k < 4; k++) {
                fr[k] = vid[q2[k][0]][q2[k][1]][0];
                bk[k] = vid[q2[3 - k][0]][q2[3 - k][1]][1];
            }
            int[] fd = dedupe(fr), bd = dedupe(bk);
            if (fd.length >= 3) patchFaces.get("front").add(concat(newId[c], orient(fd, pts, centre[newId[c]])));
            if (bd.length >= 3) patchFaces.get("back").add(concat(newId[c], orient(bd, pts, centre[newId[c]])));
        }
        internal.sort((a, b2) -> a[0] != b2[0] ? Integer.compare(a[0], b2[0]) : Integer.compare(a[1], b2[1]));
        for (int[] e : internal) {
            faces.add(internalFaces.get(e[2]));
            ownNei.add(new int[]{e[0], e[1]});
        }
        int nInternal = faces.size();
        Map<String, int[]> patchRange = new LinkedHashMap<>();
        for (Map.Entry<String, List<int[]>> e : patchFaces.entrySet()) {
            int start = faces.size();
            for (int[] pf : e.getValue()) {
                faces.add(Arrays.copyOfRange(pf, 1, pf.length));
                ownNei.add(new int[]{pf[0], -1});
            }
            patchRange.put(e.getKey(), new int[]{start, e.getValue().size()});
        }
        // Drop points that only solid cells used, renumbering the faces.
        int[] remap = new int[pts.size()];
        Arrays.fill(remap, -1);
        List<double[]> used = new ArrayList<>();
        for (int[] f : faces) {
            for (int k = 0; k < f.length; k++) {
                if (remap[f[k]] < 0) {
                    remap[f[k]] = used.size();
                    used.add(pts.get(f[k]));
                }
                f[k] = remap[f[k]];
            }
        }
        pts = used;
        File poly = new File(dir, "constant/polyMesh");
        poly.mkdirs();
        try (PrintWriter w = writer(new File(poly, "points"), "vectorField", "points")) {
            w.println(pts.size());
            w.println("(");
            for (double[] p : pts) w.printf(Locale.ROOT, "(%.16g %.16g %.16g)%n", p[0], p[1], p[2]);
            w.println(")");
        }
        try (PrintWriter w = writer(new File(poly, "faces"), "faceList", "faces")) {
            w.println(faces.size());
            w.println("(");
            for (int[] f : faces) {
                StringBuilder sb = new StringBuilder().append(f.length).append('(');
                for (int k = 0; k < f.length; k++) sb.append(k > 0 ? " " : "").append(f[k]);
                w.println(sb.append(')'));
            }
            w.println(")");
        }
        String note = "nPoints:" + pts.size() + "  nCells:" + ncell + "  nFaces:" + faces.size() + "  nInternalFaces:" + nInternal;
        try (PrintWriter w = writer(new File(poly, "owner"), "labelList", "owner", note)) {
            w.println(faces.size());
            w.println("(");
            for (int[] on : ownNei) w.println(on[0]);
            w.println(")");
        }
        try (PrintWriter w = writer(new File(poly, "neighbour"), "labelList", "neighbour", note)) {
            w.println(nInternal);
            w.println("(");
            for (int k = 0; k < nInternal; k++) w.println(ownNei.get(k)[1]);
            w.println(")");
        }
        try (PrintWriter w = writer(new File(poly, "boundary"), "polyBoundaryMesh", "boundary")) {
            w.println(patchRange.size());
            w.println("(");
            for (Map.Entry<String, int[]> e : patchRange.entrySet()) {
                String type = e.getKey().equals("rocket") ? "wall"
                        : e.getKey().equals("front") || e.getKey().equals("back") ? "wedge" : "patch";
                w.printf("    %s%n    {%n        type            %s;%n", e.getKey(), type);
                if (type.equals("wall")) w.println("        inGroups        List<word> 1(wall);");
                w.printf("        nFaces          %d;%n        startFace       %d;%n    }%n", e.getValue()[1], e.getValue()[0]);
            }
            w.println(")");
        }
        writeFields(s, List.of("front", "back"), "wedge");
        double wedgeFraction = 5.0 / 360.0;
        writeControls(s, body.length, body.refArea * wedgeFraction, "rocket", true);
        writeReadme(body, s, "2D axisymmetric wedge (5 degrees) of the ARC-SIM mesh",
                "simpleFoam", "Force coefficients use Aref = full reference area x 5/360, so Cd matches the whole body.");
    }

    private void writeFields(FvSolver.Settings s, List<String> emptyPatches, String emptyType) throws IOException {
        double nuT = s.nuTildaInlet * s.nu;
        FoamDict U = field("volVectorField", dims(0, 1, -1, 0, 0, 0, 0), v("uniform", vec(s.velocity, 0, 0)));
        FoamDict ub = U.sub("boundaryField");
        ub.sub("inlet").put("type", v("fixedValue")).put("value", v("uniform", vec(s.velocity, 0, 0)));
        ub.sub("outlet").put("type", v("inletOutlet")).put("inletValue", v("uniform", vec(0, 0, 0)))
                .put("value", v("uniform", vec(s.velocity, 0, 0)));
        ub.sub("top").put("type", v("slip"));
        ub.sub("rocket").put("type", v("noSlip"));
        for (String e : emptyPatches) ub.sub(e).put("type", v(emptyType));
        U.write(new File(dir, "0/U"), "volVectorField", "U", "0");

        FoamDict P = field("volScalarField", dims(0, 2, -2, 0, 0, 0, 0), v("uniform", 0.0));
        FoamDict pb = P.sub("boundaryField");
        pb.sub("inlet").put("type", v("zeroGradient"));
        pb.sub("outlet").put("type", v("fixedValue")).put("value", v("uniform", 0.0));
        pb.sub("top").put("type", v("slip"));
        pb.sub("rocket").put("type", v("zeroGradient"));
        for (String e : emptyPatches) pb.sub(e).put("type", v(emptyType));
        P.write(new File(dir, "0/p"), "volScalarField", "p", "0");

        FoamDict NT = field("volScalarField", dims(0, 2, -1, 0, 0, 0, 0), v("uniform", nuT));
        FoamDict nb = NT.sub("boundaryField");
        nb.sub("inlet").put("type", v("fixedValue")).put("value", v("uniform", nuT));
        nb.sub("outlet").put("type", v("inletOutlet")).put("inletValue", v("uniform", nuT)).put("value", v("uniform", nuT));
        nb.sub("top").put("type", v("slip"));
        nb.sub("rocket").put("type", v("fixedValue")).put("value", v("uniform", 0.0));
        for (String e : emptyPatches) nb.sub(e).put("type", v(emptyType));
        NT.write(new File(dir, "0/nuTilda"), "volScalarField", "nuTilda", "0");

        FoamDict NUT = field("volScalarField", dims(0, 2, -1, 0, 0, 0, 0), v("uniform", 0.0));
        FoamDict tb = NUT.sub("boundaryField");
        tb.sub("inlet").put("type", v("calculated")).put("value", v("uniform", 0.0));
        tb.sub("outlet").put("type", v("calculated")).put("value", v("uniform", 0.0));
        tb.sub("top").put("type", v("slip"));
        tb.sub("rocket").put("type", v("nutUSpaldingWallFunction")).put("value", v("uniform", 0.0));
        for (String e : emptyPatches) tb.sub(e).put("type", v(emptyType));
        NUT.write(new File(dir, "0/nut"), "volScalarField", "nut", "0");
    }

    private static FoamDict field(String cls, List<Object> dim, List<Object> internal) {
        return new FoamDict().put("dimensions", v(dim)).put("internalField", internal);
    }

    private void writeReadme(BodyProfile body, FvSolver.Settings s, String what, String app, String note)
            throws IOException {
        String text = String.format(Locale.ROOT,
                "ARC-SIM CFD case: %s%n%nBody length %.4f m, reference diameter %.4f m, reference area %.6e m^2.%n"
                        + "Freestream %.2f m/s, nu %.3e m^2/s, Re_L %.3e. Turbulence: %s.%n%n"
                        + "Run with OpenFOAM (v1912 or later):%n    %s%n%n%s%n"
                        + "The ARC-SIM CFD tab can also open this folder and run its built-in solver on the same files.%n",
                what, body.length, 2 * body.maxRadius, body.refArea, s.velocity, s.nu,
                s.velocity * body.length / s.nu, s.turbulent ? "Spalart-Allmaras" : "laminar",
                app.equals("simpleFoam") ? "simpleFoam  (checkMesh first if you like)" : "./Allrun", note);
        Files.write(new File(dir, "README.txt").toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    /** Face polygon for a 2D edge face swept through the wedge, duplicates removed; null if it collapses. */
    private static int[] edgeFace(AxiMesh m, int[][][] vid, int f) {
        int[] a, b;
        // Recover the two end vertices from the face geometry.
        int o = m.own[f];
        int i = m.iOf(o), j = m.jOf(o);
        int[][] q = {{i, j}, {i + 1, j}, {i + 1, j + 1}, {i, j + 1}};
        int dir = m.dirOwn[f];
        switch (dir) {
            case 0: a = q[1]; b = q[2]; break; // east
            case 1: a = q[3]; b = q[0]; break; // west
            case 2: a = q[2]; b = q[3]; break; // north
            default: a = q[0]; b = q[1]; break; // south
        }
        int[] poly = {vid[a[0]][a[1]][0], vid[b[0]][b[1]][0], vid[b[0]][b[1]][1], vid[a[0]][a[1]][1]};
        int[] d = dedupe(poly);
        return d.length >= 3 ? d : null;
    }

    private static int[] dedupe(int[] poly) {
        List<Integer> out = new ArrayList<>();
        for (int k = 0; k < poly.length; k++) {
            if (out.isEmpty() || out.get(out.size() - 1) != poly[k]) out.add(poly[k]);
        }
        while (out.size() > 1 && out.get(0).equals(out.get(out.size() - 1))) out.remove(out.size() - 1);
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Orders a swept edge face so its normal follows the 2D area vector (sx, sr) of the owner cell. */
    private static int[] orientAlong(int[] poly, List<double[]> pts, double sx, double sr) {
        double nx = 0, ny = 0;
        for (int k = 0; k < poly.length; k++) {
            double[] p = pts.get(poly[k]), q = pts.get(poly[(k + 1) % poly.length]);
            nx += (p[1] - q[1]) * (p[2] + q[2]);
            ny += (p[2] - q[2]) * (p[0] + q[0]);
        }
        if (nx * sx + ny * sr >= 0) return poly;
        int[] r = new int[poly.length];
        for (int k = 0; k < poly.length; k++) r[k] = poly[poly.length - 1 - k];
        return r;
    }

    /** Orders the face so its normal points away from the given cell centre. */
    private static int[] orient(int[] poly, List<double[]> pts, double[] cellCentre) {
        double nx = 0, ny = 0, nz = 0, cx = 0, cy = 0, cz = 0;
        for (int k = 0; k < poly.length; k++) {
            double[] p = pts.get(poly[k]), q = pts.get(poly[(k + 1) % poly.length]);
            nx += (p[1] - q[1]) * (p[2] + q[2]);
            ny += (p[2] - q[2]) * (p[0] + q[0]);
            nz += (p[0] - q[0]) * (p[1] + q[1]);
            cx += p[0];
            cy += p[1];
            cz += p[2];
        }
        cx /= poly.length;
        cy /= poly.length;
        cz /= poly.length;
        double dot = nx * (cx - cellCentre[0]) + ny * (cy - cellCentre[1]) + nz * (cz - cellCentre[2]);
        if (dot >= 0) return poly;
        int[] r = new int[poly.length];
        for (int k = 0; k < poly.length; k++) r[k] = poly[poly.length - 1 - k];
        return r;
    }

    private static int[] concat(int first, int[] rest) {
        int[] r = new int[rest.length + 1];
        r[0] = first;
        System.arraycopy(rest, 0, r, 1, rest.length);
        return r;
    }

    private static PrintWriter writer(File f, String cls, String object) throws IOException {
        return writer(f, cls, object, null);
    }

    private static PrintWriter writer(File f, String cls, String object, String note) throws IOException {
        f.getParentFile().mkdirs();
        PrintWriter w = new PrintWriter(f, StandardCharsets.UTF_8);
        String h = FoamDict.header(cls, object, "constant/polyMesh");
        if (note != null) h = h.replace("    class ", "    note        \"" + note + "\";\n    class ");
        w.print(h);
        return w;
    }

    // ------------------------------------------------------------------------------------------- 3D case

    /**
     * Writes a full 3D case around an STL of the rocket: blockMesh background, surfaceFeatureExtract,
     * snappyHexMesh with wall layers, simpleFoam with Spalart-Allmaras, forceCoeffs at the given angle of attack.
     */
    public void write3dCase(byte[] stlAscii, BodyProfile body, FvSolver.Settings s, double aoaDeg, int refinement)
            throws IOException {
        Files.createDirectories(new File(dir, "constant/triSurface").toPath());
        Files.write(new File(dir, "constant/triSurface/rocket.stl").toPath(), stlAscii);
        double L = body.length, R = body.maxRadius;
        double a = Math.toRadians(aoaDeg);
        double ux = s.velocity * Math.cos(a), uy = s.velocity * Math.sin(a);
        // Domain: 2L ahead, 5L behind, 1.5L radius box. Base cells about L/40.
        double x0 = -2 * L, x1 = 6 * L, h = 1.5 * L;
        double cell = L / 20.0;
        int nx = (int) Math.ceil((x1 - x0) / cell), ny = (int) Math.ceil(2 * h / cell);
        FoamDict bm = new FoamDict().put("scale", v(1));
        List<Object> verts = new ArrayList<>();
        double[][] vv = {{x0, -h, -h}, {x1, -h, -h}, {x1, h, -h}, {x0, h, -h}, {x0, -h, h}, {x1, -h, h}, {x1, h, h}, {x0, h, h}};
        for (double[] p : vv) verts.add(vec(p));
        bm.put("vertices", v(verts));
        List<Object> block = new ArrayList<>(List.of("hex", vec(0, 1, 2, 3, 4, 5, 6, 7), vec(nx, ny, ny), "simpleGrading", vec(1, 1, 1)));
        bm.put("blocks", v(block));
        bm.put("edges", v(new ArrayList<>()));
        FoamDict bnd = new FoamDict();
        List<Object> boundary = new ArrayList<>();
        boundary.add("inlet");
        boundary.add(patchDict("patch", vec(0, 4, 7, 3)));
        boundary.add("outlet");
        boundary.add(patchDict("patch", vec(1, 2, 6, 5)));
        boundary.add("top");
        boundary.add(patchDictMulti("patch", List.of(vec(0, 1, 5, 4), vec(3, 7, 6, 2), vec(0, 3, 2, 1), vec(4, 5, 6, 7))));
        bm.put("boundary", v(boundary));
        bm.put("mergePatchPairs", v(new ArrayList<>()));
        bm.write(new File(dir, "system/blockMeshDict"), "dictionary", "blockMeshDict", "system");

        FoamDict fe = new FoamDict();
        FoamDict rs = fe.sub("rocket.stl");
        rs.put("extractionMethod", v("extractFromSurface"));
        rs.sub("extractFromSurfaceCoeffs").put("includedAngle", v(150));
        rs.put("writeObj", v("no"));
        fe.write(new File(dir, "system/surfaceFeatureExtractDict"), "dictionary", "surfaceFeatureExtractDict", "system");

        FoamDict sh = new FoamDict().put("castellatedMesh", v("true")).put("snap", v("true")).put("addLayers", v("true"));
        sh.sub("geometry").sub("rocket.stl").put("type", v("triSurfaceMesh")).put("name", v("rocket"));
        FoamDict wake = sh.sub("geometry").sub("wakeBox");
        wake.put("type", v("searchableBox")).put("min", v(vec(-0.1 * L, -2.5 * R, -2.5 * R))).put("max", v(vec(2.5 * L, 2.5 * R, 2.5 * R)));
        FoamDict cc = sh.sub("castellatedMeshControls");
        cc.put("maxLocalCells", v(2000000)).put("maxGlobalCells", v(8000000)).put("minRefinementCells", v(10))
                .put("maxLoadUnbalance", v(0.1)).put("nCellsBetweenLevels", v(3));
        FoamDict feat = new FoamDict().put("file", v("\"rocket.eMesh\"")).put("level", v((double) refinement + 1));
        cc.put("features", v(List.of(feat)));
        cc.sub("refinementSurfaces").sub("rocket").put("level", v(vec(refinement, refinement + 1)))
                .sub("patchInfo").put("type", v("wall"));
        cc.put("resolveFeatureAngle", v(30));
        cc.sub("refinementRegions").sub("wakeBox").put("mode", v("inside")).put("levels", v(List.of(vec(1e15, refinement - 1))));
        cc.put("locationInMesh", v(vec(-L, 0.7 * h, 0.7 * h)));
        cc.put("allowFreeStandingZoneFaces", v("true"));
        FoamDict sc = sh.sub("snapControls");
        sc.put("nSmoothPatch", v(3)).put("tolerance", v(2.0)).put("nSolveIter", v(50)).put("nRelaxIter", v(5))
                .put("nFeatureSnapIter", v(10)).put("implicitFeatureSnap", v("false")).put("explicitFeatureSnap", v("true"))
                .put("multiRegionFeatureSnap", v("false"));
        FoamDict lc = sh.sub("addLayersControls");
        lc.put("relativeSizes", v("true"));
        lc.sub("layers").sub("rocket").put("nSurfaceLayers", v(5));
        lc.put("expansionRatio", v(1.2)).put("finalLayerThickness", v(0.5)).put("minThickness", v(0.05))
                .put("nGrow", v(0)).put("featureAngle", v(130)).put("slipFeatureAngle", v(30)).put("nRelaxIter", v(3))
                .put("nSmoothSurfaceNormals", v(1)).put("nSmoothNormals", v(3)).put("nSmoothThickness", v(10))
                .put("maxFaceThicknessRatio", v(0.5)).put("maxThicknessToMedialRatio", v(0.3))
                .put("minMedialAxisAngle", v(90)).put("nBufferCellsNoExtrude", v(0)).put("nLayerIter", v(50));
        FoamDict mq = sh.sub("meshQualityControls");
        mq.put("maxNonOrtho", v(65)).put("maxBoundarySkewness", v(20)).put("maxInternalSkewness", v(4))
                .put("maxConcave", v(80)).put("minVol", v(1e-13)).put("minTetQuality", v(1e-15)).put("minArea", v(-1))
                .put("minTwist", v(0.02)).put("minDeterminant", v(0.001)).put("minFaceWeight", v(0.05))
                .put("minVolRatio", v(0.01)).put("minTriangleTwist", v(-1)).put("nSmoothScale", v(4))
                .put("errorReduction", v(0.75));
        sh.put("mergeTolerance", v(1e-6));
        sh.write(new File(dir, "system/snappyHexMeshDict"), "dictionary", "snappyHexMeshDict", "system");

        new FoamDict().put("numberOfSubdomains", v(4)).put("method", v("scotch"))
                .write(new File(dir, "system/decomposeParDict"), "dictionary", "decomposeParDict", "system");

        FvSolver.Settings s3 = copy(s);
        s3.maxIterations = Math.max(s.maxIterations, 2000);
        s3.pressureRelTol = 0.05;
        writeFieldsVelocity(s3, ux, uy);
        writeControls(s3, L, body.refArea, "rocket", false);
        // A 3D case uses GAMG for pressure, as the OpenFOAM tutorials do.
        FoamDict sol = FoamDict.read(new File(dir, "system/fvSolution"));
        sol.dict("solvers").put("p", new FoamDict().put("solver", v("GAMG")).put("smoother", v("GaussSeidel"))
                .put("tolerance", v(1e-7)).put("relTol", v(0.05)));
        sol.dict("SIMPLE").put("nNonOrthogonalCorrectors", v(1)).put("consistent", v("yes"));
        sol.dict("relaxationFactors").dict("fields").put("p", v(1));
        sol.dict("relaxationFactors").dict("equations").put("U", v(0.9)).put("nuTilda", v(0.8));
        sol.write(new File(dir, "system/fvSolution"), "dictionary", "fvSolution", "system");
        FoamDict control = FoamDict.read(new File(dir, "system/controlDict"));
        double ca = Math.cos(a), sa = Math.sin(a);
        control.dict("functions").dict("forceCoeffs").put("dragDir", v(vec(ca, sa, 0))).put("liftDir", v(vec(-sa, ca, 0)))
                .put("CofR", v(vec(0, 0, 0)));
        control.write(new File(dir, "system/controlDict"), "dictionary", "controlDict", "system");

        String allrun = "#!/bin/sh\n"
                + "# ARC-SIM 3D CFD case. Needs OpenFOAM (v1912 or later) sourced in this shell.\n"
                + "cd \"${0%/*}\" || exit 1\n"
                + "set -e\n"
                + "blockMesh | tee log.blockMesh\n"
                + "surfaceFeatureExtract | tee log.surfaceFeatureExtract\n"
                + "snappyHexMesh -overwrite | tee log.snappyHexMesh\n"
                + "checkMesh | tee log.checkMesh\n"
                + "# Serial run. For 4 cores: decomposePar; mpirun -np 4 simpleFoam -parallel; reconstructPar\n"
                + "simpleFoam | tee log.simpleFoam\n";
        File ar = new File(dir, "Allrun");
        Files.write(ar.toPath(), allrun.getBytes(StandardCharsets.UTF_8));
        ar.setExecutable(true);
        Files.write(new File(dir, "Allrun.bat").toPath(), ("@echo off\r\nrem On Windows run this case inside WSL or the "
                + "OpenFOAM Docker image:\r\nrem   docker run -it -v \"%cd%\":/case opencfd/openfoam-default\r\nrem then: cd /case && ./Allrun\r\n")
                .getBytes(StandardCharsets.UTF_8));
        writeReadme(body, s3, String.format(Locale.ROOT, "3D snappyHexMesh case, angle of attack %.1f deg", aoaDeg),
                "Allrun", "Coefficients are for the whole rocket (Aref = reference area). Forces in postProcessing/forceCoeffs.");
    }

    private void writeFieldsVelocity(FvSolver.Settings s, double ux, double uy) throws IOException {
        writeFields(s, List.of(), "empty");
        // Replace the velocity vector with the angled freestream.
        FoamDict U = FoamDict.read(new File(dir, "0/U"));
        U.put("internalField", v("uniform", vec(ux, uy, 0)));
        U.dict("boundaryField").dict("inlet").put("value", v("uniform", vec(ux, uy, 0)));
        U.dict("boundaryField").dict("outlet").put("value", v("uniform", vec(ux, uy, 0)));
        U.dict("boundaryField").put("top", new FoamDict().put("type", v("freestreamVelocity"))
                .put("freestreamValue", v("uniform", vec(ux, uy, 0))));
        U.write(new File(dir, "0/U"), "volVectorField", "U", "0");
        FoamDict P = FoamDict.read(new File(dir, "0/p"));
        P.dict("boundaryField").put("top", new FoamDict().put("type", v("freestreamPressure"))
                .put("freestreamValue", v("uniform", 0.0)));
        P.write(new File(dir, "0/p"), "volScalarField", "p", "0");
        for (String f : new String[]{"nuTilda", "nut"}) {
            FoamDict d = FoamDict.read(new File(dir, "0/" + f));
            d.dict("boundaryField").put("top", f.equals("nut")
                    ? new FoamDict().put("type", v("calculated")).put("value", v("uniform", 0.0))
                    : new FoamDict().put("type", v("inletOutlet")).put("inletValue", v("uniform", s.nuTildaInlet * s.nu))
                    .put("value", v("uniform", s.nuTildaInlet * s.nu)));
            d.write(new File(dir, "0/" + f), "volScalarField", f, "0");
        }
    }

    private static FoamDict patchDict(String type, List<Object> face) {
        return patchDictMulti(type, List.of(face));
    }

    private static FoamDict patchDictMulti(String type, List<List<Object>> faces) {
        return new FoamDict().put("type", v(type)).put("faces", v(new ArrayList<Object>(faces)));
    }

    static FvSolver.Settings copy(FvSolver.Settings s) {
        FvSolver.Settings c = new FvSolver.Settings();
        c.velocity = s.velocity;
        c.nu = s.nu;
        c.turbulent = s.turbulent;
        c.nuTildaInlet = s.nuTildaInlet;
        c.secondOrder = s.secondOrder;
        c.firstOrderIterations = s.firstOrderIterations;
        c.maxIterations = s.maxIterations;
        c.relaxU = s.relaxU;
        c.relaxP = s.relaxP;
        c.relaxNuTilda = s.relaxNuTilda;
        c.consistent = s.consistent;
        c.roughness = s.roughness;
        c.continuityTol = s.continuityTol;
        c.forceTol = s.forceTol;
        c.averageWindow = s.averageWindow;
        c.pressureMaxIter = s.pressureMaxIter;
        c.pressureRelTol = s.pressureRelTol;
        c.momentumSweeps = s.momentumSweeps;
        c.refArea = s.refArea;
        c.refLength = s.refLength;
        return c;
    }
}
