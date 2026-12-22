package com.arc.sim.loads;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.SimRunner;
import info.openrocket.core.aerodynamics.AerodynamicForces;
import info.openrocket.core.aerodynamics.BarrowmanCalculator;
import info.openrocket.core.aerodynamics.FlightConditions;
import info.openrocket.core.logging.WarningSet;
import info.openrocket.core.masscalc.CMAnalysisEntry;
import info.openrocket.core.masscalc.MassCalculator;
import info.openrocket.core.motor.Motor;
import info.openrocket.core.motor.MotorConfiguration;
import info.openrocket.core.rocketcomponent.AxialStage;
import info.openrocket.core.rocketcomponent.ComponentAssembly;
import info.openrocket.core.rocketcomponent.FinSet;
import info.openrocket.core.rocketcomponent.FlightConfiguration;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.rocketcomponent.SymmetricComponent;
import info.openrocket.core.simulation.FlightData;
import info.openrocket.core.simulation.FlightDataBranch;
import info.openrocket.core.simulation.FlightDataType;
import info.openrocket.core.simulation.FlightEvent;
import info.openrocket.core.util.Coordinate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Structural loads and dynamic stability of one flight, from OpenRocket's own flight record (speed, air, thrust, drag,
 * mass, CG, inertia, angle of attack) and its Barrowman force breakdown per component.
 *
 * <h2>Loads</h2>
 * The airframe is a rigid beam. At each time step from liftoff to apogee (or the parachute, if sooner):
 * <ul>
 * <li>Axial: the part ahead of a station is pushed by the part behind it, N(x) = m_f(x) (T - D) / m + D_f(x), with m_f
 * the mass ahead of x and D_f the drag of the components ahead of x (compression positive).</li>
 * <li>Lateral: each component's normal force q A CN_i(alpha), OpenRocket's Barrowman value at that angle (body lift
 * grows with sin^2 alpha and is a third of the total at 15 degrees), acts at its own centre of pressure, or spread
 * along the tube for a body tube. The rocket
 * answers as a rigid body (a_n = sum F / m, pitch acceleration = moment about the CG / I), and each slice of mass
 * pushes back with its own acceleration. Shear and bending moment at x are the sums over everything ahead of x; they
 * return to zero at the tail, which the result checks.</li>
 * <li>alpha is the flight's own angle of attack plus a design gust from the side, atan(gust / V), after the rail.</li>
 * <li>Stress in the wall: N / A plus or minus M R / I for the ring section of each body component. The tension side is
 * checked against the printed material's tensile strength across layers (a tube printed upright pulls its layers
 * apart when it bends); the compression side against thin-shell buckling, the classical sigma_cr = E t / (R sqrt(3 (1 -
 * nu^2))) times NASA SP-8007's knockdown for isotropic cylinders, 1 - 0.901 (1 - exp(-sqrt(R/t) / 16)).</li>
 * <li>Fin roots: one fin's share of the fin set's normal force at its area centroid, root stress 6 M / (c_r t^2).</li>
 * </ul>
 *
 * <h2>Stability</h2>
 * The pitch motion as a damped spring (frozen coefficients at each instant):
 * corrective moment C1 = q A CNa (x_cp - x_cg); aerodynamic damping C2a = rho V A / 2 sum CNa_i (x_i - x_cg)^2;
 * jet damping C2r = mdot (x_nozzle - x_cg)^2; natural frequency w_n = sqrt(C1 / I); damping ratio
 * zeta = (C2a + C2r) / (2 sqrt(C1 I)). A side gust that turns the relative wind by alpha_0 then dies away as
 * alpha_0 e^(-zeta w_n t) (cos w_d t + zeta w_n / w_d sin w_d t).
 */
public final class AirframeAnalysis {

    public static final double G0 = 9.80665;

    public static final class Options {
        /** Side gust added to the flight's own angle of attack after the rail, m/s. */
        public double gustMs = 5;
        /** Tube wall tensile strength across layers (Bambu PLA Basic, Z: 35 MPa). */
        public double tubeStrengthMPa = 35;
        /** Tube wall modulus along the axis (Bambu PLA Basic, Z: 2160 MPa). */
        public double tubeModulusMPa = 2160;
        public double poisson = 0.35;
        /**
         * Wall actually printed, mm, for every hollow part; 0 = the file's own. The ARC files carry 2.00 mm (their masses
         * are overridden, so nothing else shows it) where the V2.1 and MOD2B CAD print 0.84 mm, and 1.26 mm on the lower body.
         */
        public double wallMm = 0;
        /** Fin bending strength in the print plane (Bambu PLA Basic, X-Y bending: 76 MPa). */
        public double finStrengthMPa = 76;
        public double safetyFactor = 1.5;
        public long seed = 1;
    }

    /** One instant of the flight. */
    public static final class Sample {
        public double t, v, q, rho, alphaFlightDeg, alphaGustDeg, thrust, drag, mass, cg, cp, inertia;
        public double marginCal = Double.NaN, c1 = Double.NaN, c2a = Double.NaN, c2r = Double.NaN, fn = Double.NaN, zeta = Double.NaN;
        public double maxBendingNm, maxAxialN;
        /** Angle of attack the loads were taken at, rad, and the loads at every station (bending signed: + bends the ends up). */
        public double alphaRad;
        public float[] bendingNm, axialN;
    }

    /** One part's normal force at an instant: where it acts and how much, N. */
    public record PartForce(String name, double x, double forceN) {
    }

    /** One station along the airframe and the worst it saw. */
    public static final class Station {
        public double x, outerR, wall;
        public boolean solid;
        public String part = "";
        public double area, inertia;
        public double maxAxialN, maxBendingNm, tAxial, tBending;
        /** Compression allowable: shell buckling or crushing at the material strength, whichever is lower. */
        public double tensionMPa, compressionMPa, bucklingMPa = Double.NaN, compressionAllowMPa = Double.NaN,
                tensionMargin = Double.NaN, bucklingMargin = Double.NaN, tWorst;
    }

    public static final class FinLoad {
        public String name;
        public int count;
        public double forceN, rootMomentNm, stressMPa, margin, t, spanCentroidM, rootChordM, thicknessM;
        /** Bending stress up the span for 1 N on the fin spread evenly over its area, MPa, at spanM. */
        public double[] spanM, stressPerN;
    }

    public static final class Result {
        public final List<Sample> samples = new ArrayList<>();
        public final List<Station> stations = new ArrayList<>();
        public final List<FinLoad> fins = new ArrayList<>();
        public final List<String> notes = new ArrayList<>();
        public Station weakest;
        public double lengthM, refAreaM2, refLengthM, cnAlpha, cpBarrowmanM, launchMassKg;
        public double railExitT = Double.NaN, railExitV = Double.NaN, railExitAlphaDeg = Double.NaN, burnoutT = Double.NaN, endT;
        /** How far the rocket tips from where the rail pointed it: 2 s after the rail, and the most before burnout. */
        public double windTurnDeg = Double.NaN, maxTiltDeg = Double.NaN;
        public double minZeta = Double.NaN, tMinZeta, fnRail = Double.NaN, zetaRail = Double.NaN, fnBurnout = Double.NaN, zetaBurnout = Double.NaN;
        /** Closure of the bending moment at the tail over the worst moment seen (should be about 0). */
        public double closure;
        /** Gust responses, angle of attack in degrees against time after the gust. */
        public double[] gustT, gustRail, gustBurnout;
        public Options options;
        public com.arc.sim.RocketGeometryExtractor.Geometry geometry;
        ForceTable table;

        /** Each part's normal force at an instant of the flight. */
        public List<PartForce> forces(Sample s) {
            List<PartForce> out = new ArrayList<>();
            for (int k = 0; table != null && k < table.parts.size(); k++) {
                double[] c = table.part(k, s.alphaRad);
                if (c[0] != 0) out.add(new PartForce(table.parts.get(k), c[1], c[0] * s.q * refAreaM2));
            }
            return out;
        }

        /** One fin's force at an instant (its set's total over half the fins), N. */
        public double finForce(int set, Sample s) {
            double f = s.q * refAreaM2 * table.fin(set, s.alphaRad);
            return fins.get(set).count >= 2 ? f / (fins.get(set).count / 2.0) : f;
        }

        /** How the airframe bends at an instant, m sideways at each station, with the best straight line taken out. */
        public double[] deflection(Sample s) {
            int n = stations.size();
            double[] w = new double[n];
            double slope = 0, e = options.tubeModulusMPa * 1e6;
            for (int k = 1; k < n; k++) {
                Station st = stations.get(k);
                double dx = st.x - stations.get(k - 1).x;
                if (st.inertia > 0) slope += s.bendingNm[k] / (e * st.inertia) * dx;
                w[k] = w[k - 1] + slope * dx;
            }
            double sx = 0, sy = 0, sxx = 0, sxy = 0;
            for (int k = 0; k < n; k++) {
                double x = stations.get(k).x;
                sx += x;
                sy += w[k];
                sxx += x * x;
                sxy += x * w[k];
            }
            double b = (n * sxy - sx * sy) / (n * sxx - sx * sx), a = (sy - b * sx) / n;
            for (int k = 0; k < n; k++) w[k] -= a + b * stations.get(k).x;
            return w;
        }
    }

    private AirframeAnalysis() {
    }

    // --------------------------------------------------------------------------------------------------- parts

    /** One aerodynamic part: normal force slope (per rad, on the reference area), centre of pressure, drag share, middle. */
    record AeroPart(String name, double cnAlpha, double xcp, double cd, double xMid, RocketComponent comp) {
    }

    static List<AeroPart> aeroParts(FlightConfiguration cfg, double mach) {
        FlightConditions fc = new FlightConditions(cfg);
        fc.setMach(Math.max(0.05, mach));
        double a = Math.toRadians(1);
        fc.setAOA(a);
        Map<RocketComponent, AerodynamicForces> fm = new BarrowmanCalculator().getForceAnalysis(cfg, fc, new WarningSet());
        List<AeroPart> out = new ArrayList<>();
        for (Map.Entry<RocketComponent, AerodynamicForces> e : fm.entrySet()) {
            RocketComponent c = e.getKey();
            if (c instanceof ComponentAssembly || c instanceof Rocket) continue;
            AerodynamicForces f = e.getValue();
            double cd = Double.isNaN(f.getCD()) ? 0 : Math.max(0, f.getCD());
            double x0 = c.getComponentLocations()[0].x;
            out.add(new AeroPart(c.getName(), f.getCN() / Math.sin(a), f.getCP().x, cd, x0 + c.getLength() / 2, c));
        }
        return out;
    }

    /** Angles the normal forces are tabulated at, degrees; past the last one the last is used. */
    static final double ALPHA_STEP_DEG = 2, ALPHA_MAX_DEG = 40;

    /** Normal force coefficient on each station against angle of attack, and each fin set's total. */
    static final class ForceTable {
        double[][] cn;                       // [angle][station]
        final List<FinSet> fins = new ArrayList<>();
        final List<double[]> finCn = new ArrayList<>();
        final List<String> parts = new ArrayList<>();
        final List<RocketComponent> comps = new ArrayList<>();
        final List<double[][]> partCn = new ArrayList<>();      // [part][angle] -> CN, CN x

        private static double[] weights(double alphaRad) {
            double u = Math.min(ALPHA_MAX_DEG, Math.toDegrees(Math.abs(alphaRad))) / ALPHA_STEP_DEG;
            int i = Math.min((int) u, (int) (ALPHA_MAX_DEG / ALPHA_STEP_DEG) - 1);
            return new double[]{i, u - i};
        }

        void at(double alphaRad, double[] out) {
            double[] w = weights(alphaRad);
            double[] lo = cn[(int) w[0]], hi = cn[(int) w[0] + 1];
            for (int k = 0; k < out.length; k++) out[k] = lo[k] + (hi[k] - lo[k]) * w[1];
        }

        /** CN and centre of pressure of one part. */
        double[] part(int k, double alphaRad) {
            double[] w = weights(alphaRad), lo = partCn.get(k)[(int) w[0]], hi = partCn.get(k)[(int) w[0] + 1];
            double cn = lo[0] + (hi[0] - lo[0]) * w[1], m = lo[1] + (hi[1] - lo[1]) * w[1];
            return new double[]{cn, cn == 0 ? 0 : m / cn};
        }

        double fin(int set, double alphaRad) {
            double[] w = weights(alphaRad), c = finCn.get(set);
            return c[(int) w[0]] + (c[(int) w[0] + 1] - c[(int) w[0]]) * w[1];
        }
    }

    static ForceTable forceTable(FlightConfiguration cfg, double mach, double[] xs) {
        ForceTable t = new ForceTable();
        int n = (int) Math.round(ALPHA_MAX_DEG / ALPHA_STEP_DEG) + 1;
        t.cn = new double[n][xs.length];
        double dx = xs[1] - xs[0];
        for (int i = 1; i < n; i++) {
            FlightConditions fc = new FlightConditions(cfg);
            fc.setMach(Math.max(0.05, mach));
            fc.setAOA(Math.toRadians(i * ALPHA_STEP_DEG));
            for (Map.Entry<RocketComponent, AerodynamicForces> e
                    : new BarrowmanCalculator().getForceAnalysis(cfg, fc, new WarningSet()).entrySet()) {
                RocketComponent c = e.getKey();
                if (c instanceof ComponentAssembly || c instanceof Rocket) continue;
                double cn = e.getValue().getCN(), x = e.getValue().getCP().x;
                if (Double.isNaN(cn) || cn == 0 || Double.isNaN(x)) continue;
                int part = t.comps.indexOf(c);
                if (part < 0) {
                    part = t.comps.size();
                    t.comps.add(c);
                    t.parts.add(c.getName());
                    t.partCn.add(new double[n][2]);
                }
                t.partCn.get(part)[i] = new double[]{cn, cn * x};
                if (c instanceof info.openrocket.core.rocketcomponent.BodyTube) {
                    double h = c.getLength() / 2;
                    int parts = Math.max(1, (int) Math.round(2 * h / dx));
                    for (int k = 0; k < parts; k++) place(t.cn[i], xs, dx, x - h + 2 * h * (k + 0.5) / parts, cn / parts);
                } else {
                    place(t.cn[i], xs, dx, x, cn);
                }
                if (c instanceof FinSet f) {
                    int at = t.fins.indexOf(f);
                    if (at < 0) {
                        t.fins.add(f);
                        t.finCn.add(new double[n]);
                        at = t.fins.size() - 1;
                    }
                    t.finCn.get(at)[i] = cn;
                }
            }
        }
        return t;
    }

    /** Put a load on the two stations either side of x so its size and its moment are both kept. */
    private static void place(double[] to, double[] xs, double dx, double x, double load) {
        double u = Math.max(0, Math.min(xs.length - 1.000001, (x - xs[0]) / dx));
        int i = (int) u;
        to[i] += load * (1 - (u - i));
        to[i + 1] += load * (u - i);
    }

    /**
     * Bending moment along a free rigid beam: loads {@code f} (N) and masses {@code m} (kg) on evenly spaced stations
     * {@code xs}. The beam answers with its own sideways and pitch acceleration, so nothing holds it up; the moment
     * comes back to zero at the far end. (A uniform beam pushed at one end gives F x (1 - x/L)^2, at most 4 F L / 27.)
     */
    static double[] bending(double[] xs, double[] f, double[] m) {
        int n = xs.length;
        double ms = 0, cg = 0, fs = 0;
        for (int k = 0; k < n; k++) {
            ms += m[k];
            cg += m[k] * xs[k];
            fs += f[k];
        }
        cg /= Math.max(1e-12, ms);
        double inertia = 0, moment = 0;
        for (int k = 0; k < n; k++) {
            inertia += m[k] * (xs[k] - cg) * (xs[k] - cg);
            moment += f[k] * (cg - xs[k]);
        }
        double an = fs / Math.max(1e-12, ms), beta = moment / Math.max(1e-15, inertia);
        double[] out = new double[n];
        double shear = 0;
        for (int k = 1; k < n; k++) {
            shear += f[k - 1] - m[k - 1] * (an + beta * (cg - xs[k - 1]));
            out[k] = out[k - 1] + shear * (xs[k] - xs[k - 1]);
        }
        return out;
    }

    /** Mass slices on the station grid at launch (kg per station) and the motor's own slices (the part that burns). */
    static double[][] massSlices(FlightConfiguration cfg, double[] xs) {
        double[] all = new double[xs.length], motor = new double[xs.length];
        double dx = xs.length > 1 ? xs[1] - xs[0] : 1;
        for (CMAnalysisEntry e : MassCalculator.getCMAnalysis(cfg).values()) {
            if (e.totalCM == null || e.totalCM.weight <= 0) continue;
            if (e.source instanceof Rocket || e.source instanceof AxialStage) continue;
            double m = e.totalCM.weight, cm = e.totalCM.x, x0, len;
            boolean isMotor = e.source instanceof Motor;
            if (e.source instanceof RocketComponent c && !(c instanceof ComponentAssembly)) {
                x0 = c.getComponentLocations()[0].x;
                len = c.getLength();
            } else if (isMotor) {
                len = ((Motor) e.source).getLength();
                x0 = cm - len / 2;
            } else {
                continue;
            }
            // Spread over the part, on a window centred on its CG so the slices keep the CG where the file puts it.
            double h = len > 0 ? Math.max(0, Math.min(len / 2, Math.min(cm - x0, x0 + len - cm))) : 0;
            spread(isMotor ? motor : all, xs, dx, cm - h, cm + h, m);
        }
        for (int i = 0; i < xs.length; i++) all[i] += motor[i];
        return new double[][]{all, motor};
    }

    private static void spread(double[] to, double[] xs, double dx, double a, double b, double m) {
        int i0 = (int) Math.round((a - xs[0]) / dx), i1 = (int) Math.round((b - xs[0]) / dx);
        i0 = Math.max(0, Math.min(xs.length - 1, i0));
        i1 = Math.max(0, Math.min(xs.length - 1, i1));
        int n = i1 - i0 + 1;
        for (int i = i0; i <= i1; i++) to[i] += m / n;
    }

    /** The body part covering x: outer radius, wall (radius if filled), name. */
    static Object[] section(FlightConfiguration cfg, double x) {
        for (RocketComponent c : cfg.getActiveComponents()) {
            if (!(c instanceof SymmetricComponent sc)) continue;
            double x0 = c.getComponentLocations()[0].x;
            if (x < x0 || x > x0 + c.getLength()) continue;
            double r = sc.getRadius(x - x0);
            if (r <= 0) continue;
            double t = sc.isFilled() ? r : Math.min(r, sc.getThickness());
            return new Object[]{r, t, c.getName(), sc.isFilled() || t >= r};
        }
        return null;
    }

    static double nozzleX(FlightConfiguration cfg) {
        double best = Double.NaN;
        for (MotorConfiguration mc : cfg.getActiveMotors()) {
            if (!(mc.getMount() instanceof RocketComponent c)) continue;
            double aft = c.getComponentLocations()[0].x + c.getLength() + mc.getMount().getMotorOverhang();
            best = Double.isNaN(best) ? aft : Math.max(best, aft);
        }
        return Double.isNaN(best) ? cfg.getLength() : best;
    }

    /** SP-8007's knockdown on the classical buckling stress of an isotropic cylinder in axial compression. */
    public static double bucklingStress(double e, double nu, double r, double t) {
        if (t <= 0 || r <= 0 || t >= r) return Double.NaN;
        double classical = e * t / (r * Math.sqrt(3 * (1 - nu * nu)));
        double knock = 1 - 0.901 * (1 - Math.exp(-Math.sqrt(r / t) / 16));
        return knock * classical;
    }

    /** Spanwise area centroid of one fin from its outline (x along the root, y out from the body). */
    static double spanCentroid(FinSet f) {
        Coordinate[] p = f.getFinPoints();
        double a = 0, cy = 0;
        for (int i = 0; i < p.length; i++) {
            Coordinate u = p[i], w = p[(i + 1) % p.length];
            double cr = u.x * w.y - w.x * u.y;
            a += cr;
            cy += (u.y + w.y) * cr;
        }
        if (Math.abs(a) < 1e-12) return f.getSpan() / 3;
        return Math.abs(cy / (3 * a));
    }

    /** Chord of a fin at height y from its outline, m. */
    static double chordAt(Coordinate[] p, double y) {
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (int i = 0; i < p.length; i++) {
            Coordinate a = p[i], b = p[(i + 1) % p.length];
            if (Math.min(a.y, b.y) > y || Math.max(a.y, b.y) < y) continue;
            double x = Math.abs(b.y - a.y) < 1e-12 ? a.x : a.x + (b.x - a.x) * (y - a.y) / (b.y - a.y);
            lo = Math.min(lo, x);
            hi = Math.max(hi, x);
        }
        return hi > lo ? hi - lo : 0;
    }

    /** Bending stress up the span with the force spread evenly over the fin: M(s) = p int_s^b c(y) (y - s) dy, 6 M / (c t^2). */
    private static void spanStress(FinSet f, FinLoad fl) {
        Coordinate[] p = f.getFinPoints();
        double b = 0;
        for (Coordinate q : p) b = Math.max(b, q.y);
        int n = 41, fine = 400;
        double area = 0, dy = b / fine;
        double[] c = new double[fine];
        for (int i = 0; i < fine; i++) {
            c[i] = chordAt(p, (i + 0.5) * dy);
            area += c[i] * dy;
        }
        fl.spanM = new double[n];
        fl.stressPerN = new double[n];
        for (int k = 0; k < n; k++) {
            double s = b * k / (n - 1), m = 0;
            for (int i = 0; i < fine; i++) if ((i + 0.5) * dy > s) m += c[i] * ((i + 0.5) * dy - s) * dy;
            double chord = chordAt(p, Math.min(s, b * 0.999));
            fl.spanM[k] = s;
            fl.stressPerN[k] = area > 0 && chord > 1e-6 && fl.thicknessM > 0 ? 6 * m / area / (chord * fl.thicknessM * fl.thicknessM) / 1e6 : 0;
        }
    }

    // --------------------------------------------------------------------------------------------------- run

    public static Result run(SimRunner runner, EnvironmentPoint env, Options o) throws Exception {
        runner.setSeed(o.seed);
        FlightData data = runner.simulateData(env);
        FlightConfiguration cfg = runner.getDocument().getRocket()
                .getFlightConfiguration(runner.getDocument().getSimulation(0).getFlightConfigurationId());
        Result r = analyse(data.getBranch(0), cfg, o);
        try {
            r.geometry = com.arc.sim.RocketGeometryExtractor.extract(runner.getDocument().getRocket());
        } catch (Exception ignored) {
            // no 3D view, the numbers stand
        }
        return r;
    }

    static double[] arr(FlightDataBranch b, FlightDataType t) {
        List<Double> l = b.get(t);
        double[] out = new double[l == null ? 0 : l.size()];
        for (int i = 0; i < out.length; i++) out[i] = l.get(i) == null ? Double.NaN : l.get(i);
        return out;
    }

    private static double at(double[] a, int i) {
        return i < a.length ? a[i] : Double.NaN;
    }

    static Result analyse(FlightDataBranch b, FlightConfiguration cfg, Options o) {
        Result r = new Result();
        r.options = o;
        double[] t = arr(b, FlightDataType.TYPE_TIME), v = arr(b, FlightDataType.TYPE_VELOCITY_TOTAL),
                thrust = arr(b, FlightDataType.TYPE_THRUST_FORCE), drag = arr(b, FlightDataType.TYPE_DRAG_FORCE),
                mass = arr(b, FlightDataType.TYPE_MASS), cgx = arr(b, FlightDataType.TYPE_CG_LOCATION),
                cpx = arr(b, FlightDataType.TYPE_CP_LOCATION), inertia = arr(b, FlightDataType.TYPE_LONGITUDINAL_INERTIA),
                aoa = arr(b, FlightDataType.TYPE_AOA), press = arr(b, FlightDataType.TYPE_AIR_PRESSURE),
                temp = arr(b, FlightDataType.TYPE_AIR_TEMPERATURE), mach = arr(b, FlightDataType.TYPE_MACH_NUMBER),
                zenith = arr(b, FlightDataType.TYPE_ORIENTATION_THETA);
        FlightEvent rail = b.getFirstEvent(FlightEvent.Type.LAUNCHROD), burn = b.getFirstEvent(FlightEvent.Type.BURNOUT),
                apo = b.getFirstEvent(FlightEvent.Type.APOGEE), dep = b.getFirstEvent(FlightEvent.Type.RECOVERY_DEVICE_DEPLOYMENT),
                lift = b.getFirstEvent(FlightEvent.Type.LIFTOFF);
        double tRail = rail != null ? rail.getTime() : Double.NaN;
        double tEnd = Math.min(apo != null ? apo.getTime() : Double.MAX_VALUE, dep != null ? dep.getTime() : Double.MAX_VALUE);
        if (tEnd == Double.MAX_VALUE) tEnd = t.length > 0 ? t[t.length - 1] : 0;
        r.endT = tEnd;
        r.burnoutT = burn != null ? burn.getTime() : Double.NaN;
        double maxMach = 0;
        for (int i = 0; i < t.length && t[i] <= tEnd; i++) if (!Double.isNaN(at(mach, i))) maxMach = Math.max(maxMach, mach[i]);

        FlightConditions fc = new FlightConditions(cfg);
        r.refAreaM2 = fc.getRefArea();
        r.refLengthM = fc.getRefLength();
        List<AeroPart> parts = aeroParts(cfg, maxMach);
        double cnaSum = 0, cpw = 0, cdSum = 0;
        for (AeroPart p : parts) {
            cnaSum += p.cnAlpha();
            cpw += p.cnAlpha() * p.xcp();
            cdSum += p.cd();
        }
        r.cnAlpha = cnaSum;
        r.cpBarrowmanM = cnaSum != 0 ? cpw / cnaSum : Double.NaN;

        // Station grid and sections.
        r.lengthM = cfg.getLength();
        int ns = 241;
        double[] xs = new double[ns];
        for (int i = 0; i < ns; i++) xs[i] = r.lengthM * i / (ns - 1);
        for (int i = 0; i < ns; i++) {
            Station s = new Station();
            s.x = xs[i];
            Object[] sec = section(cfg, Math.min(xs[i], r.lengthM - 1e-6));
            if (sec != null) {
                s.outerR = (Double) sec[0];
                s.wall = (Double) sec[1];
                s.part = (String) sec[2];
                s.solid = (Boolean) sec[3];
                if (o.wallMm > 0 && !s.solid) s.wall = Math.min(s.outerR, o.wallMm / 1000);
                double ri = s.solid ? 0 : Math.max(0, s.outerR - s.wall);
                s.area = Math.PI * (s.outerR * s.outerR - ri * ri);
                s.inertia = Math.PI / 4 * (Math.pow(s.outerR, 4) - Math.pow(ri, 4));
                if (!s.solid) s.bucklingMPa = bucklingStress(o.tubeModulusMPa, o.poisson, s.outerR - s.wall / 2, s.wall);
                s.compressionAllowMPa = Double.isNaN(s.bucklingMPa) ? o.tubeStrengthMPa : Math.min(s.bucklingMPa, o.tubeStrengthMPa);
            }
            r.stations.add(s);
        }

        double[][] slices = massSlices(cfg, xs);
        double[] mAll = slices[0], mMotor = slices[1];
        double sliceTotal = 0, motorTotal = 0;
        for (int i = 0; i < ns; i++) {
            sliceTotal += mAll[i];
            motorTotal += mMotor[i];
        }
        r.launchMassKg = MassCalculator.calculateLaunch(cfg).getMass();
        if (sliceTotal > 0 && Math.abs(sliceTotal - r.launchMassKg) > 0.005 * r.launchMassKg) {
            r.notes.add(String.format("Part masses add to %.1f g against OpenRocket's %.1f g at launch; scaled to match.",
                    sliceTotal * 1000, r.launchMassKg * 1000));
            double k = r.launchMassKg / sliceTotal;
            for (int i = 0; i < ns; i++) {
                mAll[i] *= k;
                mMotor[i] *= k;
            }
            motorTotal *= k;
        }
        double m0 = t.length > 0 && !Double.isNaN(mass[0]) ? mass[0] : r.launchMassKg;
        double xNozzle = nozzleX(cfg);

        // Drag share ahead of each station.
        double[] dragAhead = new double[ns];
        for (int i = 0; i < ns; i++) {
            double s = 0;
            for (AeroPart p : parts) if (p.xMid() <= xs[i]) s += p.cd();
            dragAhead[i] = cdSum > 0 ? s / cdSum : xs[i] / Math.max(1e-9, r.lengthM);
        }

        // Fins.
        ForceTable table = forceTable(cfg, maxMach, xs);
        r.table = table;
        List<FinSet> finSets = table.fins;
        for (FinSet f : finSets) {
            FinLoad fl = new FinLoad();
            fl.name = f.getName();
            fl.count = f.getFinCount();
            fl.spanCentroidM = spanCentroid(f);
            fl.rootChordM = f.getLength();
            fl.thicknessM = f.getThickness();
            spanStress(f, fl);
            r.fins.add(fl);
        }

        double gust = Math.max(0, o.gustMs);
        double worstMoment = 0, worstClosure = 0;
        double lastT = -1;
        double[] m = new double[ns], load = new double[ns];
        for (int i = 0; i < t.length; i++) {
            if (t[i] > tEnd) break;
            if (lift != null && t[i] < lift.getTime()) continue;
            if (i > 0 && t[i] - lastT < 0.004) continue;
            lastT = t[i];
            double vi = at(v, i);
            if (Double.isNaN(vi) || vi < 0.5) continue;
            Sample s = new Sample();
            s.t = t[i];
            s.v = vi;
            double tk = Double.isNaN(at(temp, i)) ? 288.15 : temp[i], p = Double.isNaN(at(press, i)) ? 101325 : press[i];
            s.rho = p / (287.05 * tk);
            s.q = 0.5 * s.rho * vi * vi;
            s.thrust = Double.isNaN(at(thrust, i)) ? 0 : thrust[i];
            s.drag = Double.isNaN(at(drag, i)) ? 0 : drag[i];
            s.mass = Double.isNaN(at(mass, i)) ? m0 : mass[i];
            s.cg = Double.isNaN(at(cgx, i)) ? Double.NaN : cgx[i];
            s.cp = Double.isNaN(at(cpx, i)) || cpx[i] <= 0 ? r.cpBarrowmanM : cpx[i];
            s.inertia = at(inertia, i);
            boolean offRail = !Double.isNaN(tRail) && t[i] >= tRail;
            double af = Double.isNaN(at(aoa, i)) ? 0 : Math.abs(aoa[i]);
            double ag = offRail && gust > 0 ? Math.atan(gust / vi) : 0;
            s.alphaFlightDeg = Math.toDegrees(af);
            s.alphaGustDeg = Math.toDegrees(ag);
            double alpha = offRail ? af + ag : 0;

            // Mass now: the motor's slices lose what has burnt.
            double burnt = Math.max(0, m0 - s.mass);
            double kMotor = motorTotal > 0 ? Math.max(0, 1 - burnt / motorTotal) : 1;
            double mSum = 0, cgSum = 0;
            for (int k = 0; k < ns; k++) {
                m[k] = mAll[k] - mMotor[k] * (1 - kMotor);
                mSum += m[k];
                cgSum += m[k] * xs[k];
            }
            // The loads use the sliced mass's own CG and inertia, so forces and inertia balance exactly; the
            // stability numbers use OpenRocket's.
            double cgL = cgSum / Math.max(1e-9, mSum), iL = 0;
            for (int k = 0; k < ns; k++) iL += m[k] * (xs[k] - cgL) * (xs[k] - cgL);
            if (Double.isNaN(s.cg)) s.cg = cgL;
            if (Double.isNaN(s.inertia) || s.inertia <= 0) s.inertia = iL;

            // Lateral: component forces at this angle, then the free beam's moments from the nose back.
            table.at(alpha, load);
            for (int k = 0; k < ns; k++) load[k] *= s.q * r.refAreaM2;
            double[] bend = bending(xs, load, m);
            s.alphaRad = alpha;
            s.bendingNm = new float[ns];
            s.axialN = new float[ns];
            double axialPerKg = (s.thrust - s.drag) / Math.max(1e-9, mSum);
            double massAhead = 0;
            double maxM = 0, maxN = 0;
            for (int k = 0; k < ns; k++) {
                double bm = bend[k];
                double axial = massAhead * axialPerKg + s.drag * dragAhead[k];
                massAhead += m[k];
                Station st = r.stations.get(k);
                double abm = Math.abs(bm);
                s.bendingNm[k] = (float) bm;
                s.axialN[k] = (float) axial;
                if (k == ns - 1) {
                    worstClosure = Math.max(worstClosure, abm);
                    continue;
                }
                maxM = Math.max(maxM, abm);
                maxN = Math.max(maxN, Math.abs(axial));
                if (abm > st.maxBendingNm) {
                    st.maxBendingNm = abm;
                    st.tBending = s.t;
                }
                if (Math.abs(axial) > Math.abs(st.maxAxialN)) {
                    st.maxAxialN = axial;
                    st.tAxial = s.t;
                }
                if (st.area > 0) {
                    double sb = abm * st.outerR / st.inertia / 1e6, sn = axial / st.area / 1e6;
                    double tension = sb - sn, comp = sb + sn;
                    double tm = tension > 0 ? o.tubeStrengthMPa / (o.safetyFactor * tension) - 1 : Double.POSITIVE_INFINITY;
                    double bmrg = comp > 0 ? st.compressionAllowMPa / (o.safetyFactor * comp) - 1 : Double.POSITIVE_INFINITY;
                    double worst = Math.min(tm, bmrg), prev = Math.min(nz(st.tensionMargin), nz(st.bucklingMargin));
                    if (Double.isNaN(st.tensionMargin) || worst < prev) {
                        st.tensionMPa = tension;
                        st.compressionMPa = comp;
                        st.tensionMargin = tm;
                        st.bucklingMargin = bmrg;
                        st.tWorst = s.t;
                    }
                }
            }
            s.maxBendingNm = maxM;
            s.maxAxialN = maxN;
            worstMoment = Math.max(worstMoment, maxM);

            // Fins: one fin's share at its spanwise centroid.
            for (int k = 0; k < finSets.size(); k++) {
                FinLoad fl = r.fins.get(k);
                double fset = s.q * r.refAreaM2 * table.fin(k, alpha);
                double share = fl.count >= 2 ? fset / (fl.count / 2.0) : fset;
                double mr = share * fl.spanCentroidM;
                double sig = fl.rootChordM > 0 && fl.thicknessM > 0 ? 6 * mr / (fl.rootChordM * fl.thicknessM * fl.thicknessM) / 1e6 : Double.NaN;
                if (Math.abs(mr) > Math.abs(fl.rootMomentNm)) {
                    fl.forceN = share;
                    fl.rootMomentNm = mr;
                    fl.stressMPa = sig;
                    fl.t = s.t;
                    fl.margin = sig > 0 ? o.finStrengthMPa / (o.safetyFactor * sig) - 1 : Double.POSITIVE_INFINITY;
                }
            }

            // Stability.
            if (offRail) stability(s, parts, r, xNozzle, b, t, mass, i);
            r.samples.add(s);
        }
        r.closure = worstMoment > 0 ? worstClosure / worstMoment : 0;
        for (Station st : r.stations) {
            if (Double.isNaN(st.tensionMargin) && Double.isNaN(st.bucklingMargin)) continue;
            if (r.weakest == null || Math.min(nz(st.tensionMargin), nz(st.bucklingMargin))
                    < Math.min(nz(r.weakest.tensionMargin), nz(r.weakest.bucklingMargin))) r.weakest = st;
        }

        // Rail exit, wind turn and gust responses.
        if (!Double.isNaN(tRail)) {
            int ir = index(t, tRail);
            r.railExitT = tRail;
            r.railExitV = at(v, ir);
            r.railExitAlphaDeg = Math.toDegrees(Math.abs(nz0(at(aoa, ir))));
            double z0 = at(zenith, ir);
            int i2 = index(t, tRail + 2);
            if (!Double.isNaN(z0) && i2 < zenith.length && !Double.isNaN(zenith[i2])) r.windTurnDeg = Math.toDegrees(Math.abs(zenith[i2] - z0));
            double tilt = Double.NaN;
            double tTo = Double.isNaN(r.burnoutT) ? tEnd : r.burnoutT;
            for (int i = ir; i < t.length && t[i] <= tTo; i++) {
                if (Double.isNaN(at(zenith, i)) || Double.isNaN(z0)) continue;
                double d = Math.abs(zenith[i] - z0);
                tilt = Double.isNaN(tilt) ? d : Math.max(tilt, d);
            }
            r.maxTiltDeg = Double.isNaN(tilt) ? Double.NaN : Math.toDegrees(tilt);
        }
        Sample sr = first(r.samples, r.railExitT), sb = first(r.samples, r.burnoutT);
        if (sr != null) {
            r.fnRail = sr.fn;
            r.zetaRail = sr.zeta;
        }
        if (sb != null) {
            r.fnBurnout = sb.fn;
            r.zetaBurnout = sb.zeta;
        }
        for (Sample s : r.samples) {
            if (Double.isNaN(s.zeta) || s.t > r.endT - 0.3) continue;
            if (Double.isNaN(r.minZeta) || s.zeta < r.minZeta) {
                r.minZeta = s.zeta;
                r.tMinZeta = s.t;
            }
        }
        int n = 201;
        r.gustT = new double[n];
        for (int i = 0; i < n; i++) r.gustT[i] = 2.0 * i / (n - 1);
        r.gustRail = sr == null ? null : gustResponse(sr, gust, r.gustT);
        r.gustBurnout = sb == null ? null : gustResponse(sb, gust, r.gustT);
        if (r.closure > 0.05) r.notes.add(String.format("The bending moment closes to %.0f%% of its peak at the tail (should be near 0).", r.closure * 100));
        return r;
    }

    private static void stability(Sample s, List<AeroPart> parts, Result r, double xNozzle, FlightDataBranch b, double[] t, double[] mass, int i) {
        double a = r.refAreaM2;
        s.marginCal = (s.cp - s.cg) / r.refLengthM;
        s.c1 = s.q * a * r.cnAlpha * (s.cp - s.cg);
        double sum = 0;
        for (AeroPart p : parts) sum += p.cnAlpha() * (p.xcp() - s.cg) * (p.xcp() - s.cg);
        s.c2a = 0.5 * s.rho * s.v * a * sum;
        double mdot = 0;
        if (s.thrust > 0 && i > 0 && i + 1 < t.length && i + 1 < mass.length) {
            double dt = t[i + 1] - t[i - 1];
            if (dt > 0 && !Double.isNaN(mass[i + 1]) && !Double.isNaN(mass[i - 1])) mdot = Math.max(0, (mass[i - 1] - mass[i + 1]) / dt);
        }
        s.c2r = mdot * (xNozzle - s.cg) * (xNozzle - s.cg);
        if (s.c1 > 0 && s.inertia > 0) {
            double wn = Math.sqrt(s.c1 / s.inertia);
            s.fn = wn / (2 * Math.PI);
            s.zeta = (s.c2a + s.c2r) / (2 * Math.sqrt(s.c1 * s.inertia));
        }
    }

    /** Angle of attack after a side gust turns the relative wind by atan(gust / V), frozen coefficients, in degrees. */
    static double[] gustResponse(Sample s, double gust, double[] ts) {
        if (Double.isNaN(s.fn) || Double.isNaN(s.zeta)) return null;
        double a0 = Math.toDegrees(Math.atan(gust / s.v)), wn = 2 * Math.PI * s.fn, z = s.zeta;
        double[] out = new double[ts.length];
        for (int i = 0; i < ts.length; i++) {
            double tt = ts[i];
            if (z < 1) {
                double wd = wn * Math.sqrt(1 - z * z);
                out[i] = a0 * Math.exp(-z * wn * tt) * (Math.cos(wd * tt) + z * wn / wd * Math.sin(wd * tt));
            } else {
                double rt = Math.sqrt(z * z - 1), s1 = -wn * (z - rt), s2 = -wn * (z + rt);
                out[i] = a0 * (s2 * Math.exp(s1 * tt) - s1 * Math.exp(s2 * tt)) / (s2 - s1);
            }
        }
        return out;
    }

    /** Cycles for a wobble to halve at damping ratio z (infinite at 0, none past critical). */
    public static double halvingCycles(double z) {
        if (Double.isNaN(z) || z >= 1) return 0;
        if (z <= 0) return Double.POSITIVE_INFINITY;
        return Math.log(2) * Math.sqrt(1 - z * z) / (2 * Math.PI * z);
    }

    private static Sample first(List<Sample> ss, double t) {
        if (Double.isNaN(t)) return null;
        for (Sample s : ss) if (s.t >= t && !Double.isNaN(s.zeta)) return s;
        return null;
    }

    private static int index(double[] t, double time) {
        for (int i = 0; i < t.length; i++) if (t[i] >= time) return i;
        return Math.max(0, t.length - 1);
    }

    private static double nz(double v) {
        return Double.isNaN(v) ? Double.POSITIVE_INFINITY : v;
    }

    private static double nz0(double v) {
        return Double.isNaN(v) ? 0 : v;
    }
}
