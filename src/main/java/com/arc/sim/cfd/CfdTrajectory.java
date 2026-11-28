package com.arc.sim.cfd;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Point-mass (3-DOF, vertical plane) flight re-flown with a chosen drag model, so the CFD drag can feed back into the
 * trajectory instead of only being compared against OpenRocket's.
 *
 * <p>Thrust and mass come from OpenRocket's run as functions of time, the air density as a function of altitude from
 * the same run, and the wind from the run's own wind log, averaged in 5 m altitude bands (a rocket's inertia smooths
 * the gusts, which a point mass would follow instantly). On the rail the rocket moves along the rail only. Off the rail,
 * the thrust follows OpenRocket's logged rocket axis while the motor burns, and drag acts along the relative wind; once
 * the motor is out the attitude no longer matters to a point mass. Deployment happens at OpenRocket's deployment time, since an ejection charge fires
 * on a timer and not at apogee. RK4 at 5 ms.
 *
 * <p>Flying OpenRocket's own drag coefficient through this model ({@link #openRocket}) checks the integrator against
 * OpenRocket's 6-DOF result; the difference is the cost of the 3-DOF assumptions and of flying in one vertical plane.
 */
public final class CfdTrajectory {

    /** Drag area C_D·A (m²) at time t and airspeed v. */
    public interface Drag {
        double cdA(double t, double airspeed);
    }

    public final String name;
    public final List<double[]> samples = new ArrayList<>();   // t, altitude, downrange, airspeed, drag, vz
    public double apogee, apogeeTime, maxAirspeed, flightTime, descentRate, landingDownrange;
    public double deployAirspeed = Double.NaN, peakOpeningForce = Double.NaN, railExitSpeed = Double.NaN;
    public boolean landed;

    private CfdTrajectory(String name) {
        this.name = name;
    }

    /** The state at time t, interpolated linearly between samples: t, altitude, downrange, airspeed, drag, vz. */
    public double[] at(double t) {
        if (samples.isEmpty()) return null;
        if (t <= samples.get(0)[0]) return samples.get(0).clone();
        for (int k = 1; k < samples.size(); k++) {
            double[] a = samples.get(k - 1), b = samples.get(k);
            if (t <= b[0]) {
                double u = b[0] > a[0] ? (t - a[0]) / (b[0] - a[0]) : 0;
                double[] r = new double[a.length];
                for (int i = 0; i < a.length; i++) r[i] = a[i] + u * (b[i] - a[i]);
                return r;
            }
        }
        return samples.get(samples.size() - 1).clone();
    }

    /** OpenRocket's own drag coefficient, as a function of time, on its reference area. */
    public static Drag openRocket(LaunchTrajectory tr) {
        return (t, v) -> {
            double cd = tr.state(Math.min(t, tr.flightTime)).cd;
            return Double.isFinite(cd) ? cd * tr.refArea : 0;
        };
    }

    /**
     * What the integrator needs to know about the vehicle and its air. {@link #of(LaunchTrajectory)} builds it from an
     * OpenRocket run; the tests build analytic ones.
     */
    public interface Vehicle {
        /** Time the motion starts (liftoff), s. */
        double start();

        double thrust(double t);

        double mass(double t);

        /** Elevation of the thrust axis above horizontal while thrusting, rad; NaN to thrust along the relative wind. */
        double attitude(double t);

        /** Sign of the thrust axis' horizontal component along +x when {@link #attitude} is set. */
        double side(double t);

        double density(double z);

        /** Horizontal wind along +x (the velocity of the air), m/s. */
        double wind(double z);

        /** Rail length (0 for none) and its direction cosines in the x-z plane. */
        double railLength();

        double railEx();

        double railEz();

        /** Time the recovery device deploys, s (infinity for none). */
        double deployTime();

        /** Stop here if the ground has not been reached, s. */
        double maxTime();

        default double gravity() {
            return 9.80665;
        }

        /** Initial altitude and velocity (vx, vz) for a start off the rail; null to start at rest on the rail. */
        default double[] initial() {
            return null;
        }
    }

    /** The vehicle and air of an OpenRocket run. */
    public static Vehicle of(LaunchTrajectory tr) {
        Density rho = new Density(tr);
        Wind wind = new Wind(tr);
        double t0 = tr.timeOf(LaunchTrajectory.Kind.LIFTOFF, 0);
        double tRail = tr.timeOf(LaunchTrajectory.Kind.RAIL_CLEAR, t0);
        LaunchTrajectory.State s0 = tr.state(t0), sr = tr.state(tRail);
        // Rail direction from OpenRocket's position at rail exit; its length from the distance travelled to it.
        double len = Math.max(0.1, Math.hypot(sr.altitude - s0.altitude, sr.downrange - s0.downrange));
        double ex0 = (sr.downrange - s0.downrange) / len, ez0 = (sr.altitude - s0.altitude) / len;
        if (!(ez0 > 0.2)) {
            ex0 = Math.cos(s0.theta);
            ez0 = Math.sin(s0.theta);
        }
        double ex = ex0, ez = ez0;
        double tDeploy = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.POSITIVE_INFINITY);
        return new Vehicle() {
            public double start() { return t0; }
            public double thrust(double t) { double f = tr.state(t).thrust; return Double.isFinite(f) ? Math.max(0, f) : 0; }
            public double mass(double t) { return tr.state(t).mass; }
            public double attitude(double t) { return tr.state(t).theta; }
            public double side(double t) { return Math.signum(tr.horizontalVelocity(t)); }
            public double density(double z) { return rho.at(z); }
            public double wind(double z) { return wind.at(z); }
            public double railLength() { return len; }
            public double railEx() { return ex; }
            public double railEz() { return ez; }
            public double deployTime() { return tDeploy; }
            public double maxTime() { return Math.max(3 * tr.flightTime, 60); }
        };
    }

    public static CfdTrajectory fly(String name, LaunchTrajectory tr, Drag drag) {
        return fly(name, of(tr), drag, 0.005);
    }

    /**
     * Integrates the flight with classical RK4 at step dt. On the rail the state is (distance along the rail, speed
     * along it); off the rail it is (x, z, vx, vz). Touchdown is interpolated linearly inside the last step.
     */
    public static CfdTrajectory fly(String name, Vehicle veh, Drag drag, double dt) {
        CfdTrajectory out = new CfdTrajectory(name);
        double t = veh.start();
        double ex = veh.railEx(), ez = veh.railEz(), railLen = veh.railLength();
        double tDeploy = veh.deployTime();
        double x = 0, z = 0, vx = 0, vz = 0;
        double[] rail = {0, 0};
        boolean onRail = railLen > 0;
        double[] init = veh.initial();
        if (init != null) {
            z = init[0];
            vx = init[1];
            vz = init[2];
            onRail = false;
        }
        double tEnd = veh.maxTime(), t0 = t;
        long step = 0;
        out.samples.add(new double[]{t, z, x, Math.hypot(vx - veh.wind(z), vz), 0, vz});
        out.apogee = z;
        out.apogeeTime = t;
        double nextSample = t + 0.05;
        double fill = 0;
        while (t < tEnd) {
            double xPrev = x, zPrev = z, tPrev = t, vzPrev = vz;
            if (onRail) {
                double[] k1 = railRate(veh, drag, t, rail, ex, ez);
                double[] k2 = railRate(veh, drag, t + dt / 2, add(rail, k1, dt / 2), ex, ez);
                double[] k3 = railRate(veh, drag, t + dt / 2, add(rail, k2, dt / 2), ex, ez);
                double[] k4 = railRate(veh, drag, t + dt, add(rail, k3, dt), ex, ez);
                for (int i = 0; i < 2; i++) rail[i] += dt * (k1[i] + 2 * k2[i] + 2 * k3[i] + k4[i]) / 6;
                if (rail[1] < 0 || (rail[0] < 0)) {
                    rail[0] = Math.max(0, rail[0]);
                    rail[1] = Math.max(0, rail[1]);
                }
                x = ex * rail[0];
                z = ez * rail[0];
                vx = ex * rail[1];
                vz = ez * rail[1];
                t = t0 + (++step) * dt;
                if (rail[0] >= railLen) {
                    onRail = false;
                    out.railExitSpeed = rail[1];
                }
            } else {
                double[] y = {x, z, vx, vz};
                double[] k1 = deriv(veh, drag, t, y);
                double[] k2 = deriv(veh, drag, t + dt / 2, add(y, k1, dt / 2));
                double[] k3 = deriv(veh, drag, t + dt / 2, add(y, k2, dt / 2));
                double[] k4 = deriv(veh, drag, t + dt, add(y, k3, dt));
                for (int i = 0; i < 4; i++) y[i] += dt * (k1[i] + 2 * k2[i] + 2 * k3[i] + k4[i]) / 6;
                x = y[0];
                z = y[1];
                vx = y[2];
                vz = y[3];
                t = t0 + (++step) * dt;
            }
            double va = Math.hypot(vx - veh.wind(z), vz);
            double dragN = 0.5 * veh.density(z) * va * va * drag.cdA(t, va);
            out.maxAirspeed = Math.max(out.maxAirspeed, va);
            if (z > out.apogee) {
                out.apogee = z;
                out.apogeeTime = t;
            }
            if (vzPrev > 0 && vz <= 0) {
                // Apogee inside this step: vz is near-linear across it, so z peaks at zPrev + vzPrev^2 / (2 a).
                double a = (vzPrev - vz) / (t - tPrev);
                double tau = vzPrev / a;
                double zTop = zPrev + 0.5 * vzPrev * tau;
                if (zTop > out.apogee - 1e-9) {
                    out.apogee = Math.max(zTop, out.apogee);
                    out.apogeeTime = tPrev + tau;
                }
            }
            if (t >= tDeploy && Double.isNaN(out.deployAirspeed)) out.deployAirspeed = va;
            if (t >= tDeploy && t <= tDeploy + 3) {
                fill = Math.max(fill, dragN);
                out.peakOpeningForce = fill;
            }
            if (t >= nextSample - 1e-12) {
                out.samples.add(new double[]{t, z, x, va, dragN, vz});
                // Every step through the canopy opening, where the load changes within milliseconds.
                nextSample += (t >= tDeploy - 0.1 && t <= tDeploy + 1) ? dt : 0.05;
            }
            if (!onRail && z <= 0 && vz < 0 && zPrev > 0) {
                double u = zPrev / (zPrev - z);
                out.landed = true;
                out.flightTime = tPrev + u * (t - tPrev);
                out.landingDownrange = xPrev + u * (x - xPrev);
                out.samples.add(new double[]{out.flightTime, 0, out.landingDownrange, va, dragN, vz});
                break;
            }
        }
        if (!out.landed) out.flightTime = t;
        // Descent rate: mean sink rate over the last 30% of the time under the canopy (or the descent).
        double from = Math.max(out.apogeeTime, Double.isFinite(tDeploy) ? tDeploy + 2 : out.apogeeTime);
        from = from + 0.7 * Math.max(0, out.flightTime - from);
        double sum = 0;
        int n = 0;
        for (double[] p : out.samples) if (p[0] >= from) {
            sum += -p[5];
            n++;
        }
        out.descentRate = n > 0 ? sum / n : Double.NaN;
        return out;
    }

    /** Rail state (s, v): ds/dt = v, dv/dt = (T - D)/m - g e_z, never pulled backwards down the rail. */
    private static double[] railRate(Vehicle veh, Drag drag, double t, double[] y, double ex, double ez) {
        double z = ez * y[0], v = Math.max(0, y[1]);
        // The headwind along the rail; the crosswind pushes on the rail, not along it.
        double va = Math.max(0, v - veh.wind(z) * ex);
        double d = 0.5 * veh.density(z) * va * va * drag.cdA(t, va);
        double a = (veh.thrust(t) - d) / veh.mass(t) - veh.gravity() * ez;
        if (v <= 0 && a < 0) a = 0;
        return new double[]{v, a};
    }

    /**
     * Point mass in the vertical plane: m dV/dt = T e_T - D V_a / |V_a| - m g e_z, V_a = V - W. The thrust axis e_T
     * follows the vehicle's attitude while it is set, otherwise the relative wind (zero angle of attack).
     */
    private static double[] deriv(Vehicle veh, Drag drag, double t, double[] y) {
        double m = veh.mass(t), thrust = veh.thrust(t);
        double ax = y[2] - veh.wind(y[1]), az = y[3];
        double va = Math.hypot(ax, az);
        double ux = va > 1e-9 ? ax / va : 0, uz = va > 1e-9 ? az / va : 0;
        double tx = ux, tz = uz;
        double th = veh.attitude(t);
        if (thrust > 0 && Double.isFinite(th)) {
            double side = veh.side(t);
            if (side == 0) side = Math.signum(ux);
            tx = Math.cos(th) * side;
            tz = Math.sin(th);
        }
        double d = 0.5 * veh.density(y[1]) * va * va * drag.cdA(t, va);
        return new double[]{y[2], y[3], (thrust * tx - d * ux) / m, (thrust * tz - d * uz) / m - veh.gravity()};
    }

    private static double[] add(double[] y, double[] k, double h) {
        double[] r = new double[y.length];
        for (int i = 0; i < y.length; i++) r[i] = y[i] + h * k[i];
        return r;
    }

    /** Mean horizontal drift under the canopy in OpenRocket's run (m/s, along the downrange axis): the wind it flew in. */
    static double meanWind(LaunchTrajectory tr) {
        double td = tr.timeOf(LaunchTrajectory.Kind.DEPLOYMENT, Double.NaN);
        double a = Double.isFinite(td) ? td + 3 : tr.timeOf(LaunchTrajectory.Kind.APOGEE, 0) + 3, b = tr.flightTime - 1;
        if (b - a < 2) return 0;
        LaunchTrajectory.State sa = tr.state(a), sb = tr.state(b);
        return (sb.downrange - sa.downrange) / (b - a);
    }

    /**
     * Wind along the downrange axis against altitude: OpenRocket's logged wind, averaged in 5 m altitude bands over the
     * whole flight (which smooths its gusts), held constant above and below the data. Falls back to the mean drift under
     * the canopy when OpenRocket logged no wind.
     */
    static final class Wind {
        final double[] h, w;

        double[][] series;

        Wind(LaunchTrajectory tr) {
            List<double[]> pts = new ArrayList<>();
            for (int k = 0; k < tr.t.length; k++)
                if (Double.isFinite(tr.windAlong[k]) && (pts.isEmpty() || tr.t[k] > pts.get(pts.size() - 1)[0]))
                    pts.add(new double[]{tr.t[k], tr.windAlong[k]});
            if (pts.size() > 1) {
                series = new double[2][pts.size()];
                for (int k = 0; k < pts.size(); k++) {
                    series[0][k] = pts.get(k)[0];
                    series[1][k] = pts.get(k)[1];
                }
            }
            double band = 5;
            java.util.TreeMap<Integer, double[]> bins = new java.util.TreeMap<>();
            for (int k = 0; k < tr.t.length; k++) {
                if (!Double.isFinite(tr.windAlong[k]) || !Double.isFinite(tr.alt[k])) continue;
                double[] b = bins.computeIfAbsent((int) Math.floor(Math.max(0, tr.alt[k]) / band), q -> new double[2]);
                b[0] += tr.windAlong[k];
                b[1]++;
            }
            if (bins.isEmpty()) {
                h = new double[]{0};
                w = new double[]{meanWind(tr)};
                return;
            }
            h = new double[bins.size()];
            w = new double[bins.size()];
            int i = 0;
            for (var e : bins.entrySet()) {
                h[i] = (e.getKey() + 0.5) * band;
                w[i] = e.getValue()[0] / e.getValue()[1];
                i++;
            }
        }

        /** OpenRocket's wind at time t as it logged it, gusts included; the altitude profile past its flight time. */
        double at(double t, double z) {
            if (series != null && t <= series[0][series[0].length - 1]) {
                double[] ts = series[0], ws = series[1];
                if (t <= ts[0]) return ws[0];
                int i = Arrays.binarySearch(ts, t);
                if (i >= 0) return ws[i];
                i = -i - 2;
                double u = (t - ts[i]) / (ts[i + 1] - ts[i]);
                return ws[i] + u * (ws[i + 1] - ws[i]);
            }
            return at(z);
        }

        double at(double z) {
            if (z <= h[0]) return w[0];
            if (z >= h[h.length - 1]) return w[w.length - 1];
            int i = Arrays.binarySearch(h, z);
            if (i >= 0) return w[i];
            i = -i - 2;
            double u = (z - h[i]) / (h[i + 1] - h[i]);
            return w[i] + u * (w[i + 1] - w[i]);
        }
    }

    /** Air density against altitude from OpenRocket's ascent, extended above it with an 8.4 km scale height. */
    static final class Density {
        final double[] h, r;

        Density(LaunchTrajectory tr) {
            int n = 0;
            double ta = tr.timeOf(LaunchTrajectory.Kind.APOGEE, tr.flightTime);
            List<double[]> pts = new ArrayList<>();
            for (int k = 0; k < tr.t.length; k++)
                if (tr.t[k] <= ta && Double.isFinite(tr.rho[k]) && Double.isFinite(tr.alt[k])) pts.add(new double[]{tr.alt[k], tr.rho[k]});
            pts.sort((p, q) -> Double.compare(p[0], q[0]));
            h = new double[Math.max(1, pts.size())];
            r = new double[Math.max(1, pts.size())];
            for (double[] p : pts) {
                if (n > 0 && p[0] <= h[n - 1] + 1e-6) continue;
                h[n] = p[0];
                r[n] = p[1];
                n++;
            }
            if (n == 0) {
                h[0] = 0;
                r[0] = 1.225;
                n = 1;
            }
            this.n = n;
        }

        final int n;

        double at(double z) {
            if (z <= h[0]) return r[0];
            if (z >= h[n - 1]) return r[n - 1] * Math.exp(-(z - h[n - 1]) / 8400.0);
            int i = Arrays.binarySearch(h, 0, n, z);
            if (i >= 0) return r[i];
            i = -i - 2;
            double u = (z - h[i]) / (h[i + 1] - h[i]);
            return r[i] + u * (r[i + 1] - r[i]);
        }
    }
}
