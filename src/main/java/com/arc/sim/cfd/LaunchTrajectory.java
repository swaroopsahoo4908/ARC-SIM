package com.arc.sim.cfd;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.SimRunner;
import info.openrocket.core.document.Simulation;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.RecoveryDevice;
import info.openrocket.core.rocketcomponent.RocketComponent;
import info.openrocket.core.simulation.FlightData;
import info.openrocket.core.simulation.FlightDataBranch;
import info.openrocket.core.simulation.FlightDataType;
import info.openrocket.core.simulation.FlightEvent;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * One OpenRocket flight of the loaded design, reduced to what the live-launch view needs: the time series of the
 * sustainer branch, the flight events and the parachutes. Values between OpenRocket's time steps are interpolated
 * linearly.
 */
public final class LaunchTrajectory {

    public enum Kind { LAUNCH, LIFTOFF, RAIL_CLEAR, BURNOUT, EJECTION, DEPLOYMENT, APOGEE, GROUND_HIT, OTHER }

    public static final class Event {
        public final Kind kind;
        public final double time;
        public final String source;

        Event(Kind kind, double time, String source) {
            this.kind = kind;
            this.time = time;
            this.source = source;
        }

        public String label() {
            return switch (kind) {
                case LAUNCH -> "Ignition";
                case LIFTOFF -> "Lift-off";
                case RAIL_CLEAR -> "Rail clear";
                case BURNOUT -> "Burnout";
                case EJECTION -> "Ejection";
                case DEPLOYMENT -> "Deployment";
                case APOGEE -> "Apogee";
                case GROUND_HIT -> "Landing";
                default -> "Event";
            };
        }
    }

    /** A parachute in the design: flat (nominal) diameter, OpenRocket's drag coefficient on that area, deploy time. */
    public static final class Chute {
        public final String name;
        public final double diameter, cd;
        public double deployTime = Double.NaN;

        Chute(String name, double diameter, double cd) {
            this.name = name;
            this.diameter = diameter;
            this.cd = cd;
        }
    }

    /** State at one instant. Lengths m, speeds m/s, angles rad. */
    public static final class State {
        public double time, altitude, downrange, vz, vxy, speed, airspeed, mach, aoa, theta, mass, cd, drag, thrust;
        public double temperature, pressure, density, speedOfSound;
    }

    public final double[] t, alt, x, vz, vxy, speed, mach, aoa, theta, mass, cd, drag, thrust, temp, pres, rho, sos;
    /** Wind component along the downrange axis, m/s (OpenRocket's wind vector projected; NaN where not recorded). */
    public final double[] windAlong;
    public final List<Event> events = new ArrayList<>();
    public final List<Chute> chutes = new ArrayList<>();
    public final double apogee, flightTime, groundSpeed, refArea, siteAltitude;
    public final double windSpeed;

    private LaunchTrajectory(FlightDataBranch b, List<Chute> chutes, double windSpeed, double siteAltitude) {
        this.windSpeed = windSpeed;
        this.siteAltitude = siteAltitude;
        t = arr(b, FlightDataType.TYPE_TIME);
        alt = arr(b, FlightDataType.TYPE_ALTITUDE);
        double[] px = arr(b, FlightDataType.TYPE_POSITION_X), py = arr(b, FlightDataType.TYPE_POSITION_Y);
        // Horizontal position projected on the line from the pad to the landing point (or the farthest point).
        int far = 0;
        for (int k = 0; k < t.length; k++) if (Math.hypot(px[k], py[k]) > Math.hypot(px[far], py[far])) far = k;
        double dx = px[far], dy = py[far], dl = Math.hypot(dx, dy);
        double ex = dl > 1e-9 ? dx / dl : 1, ey = dl > 1e-9 ? dy / dl : 0;
        x = new double[t.length];
        for (int k = 0; k < t.length; k++) x[k] = fin(px[k]) * ex + fin(py[k]) * ey;
        vz = arr(b, FlightDataType.TYPE_VELOCITY_Z);
        vxy = arr(b, FlightDataType.TYPE_VELOCITY_XY);
        speed = arr(b, FlightDataType.TYPE_VELOCITY_TOTAL);
        mach = arr(b, FlightDataType.TYPE_MACH_NUMBER);
        aoa = arr(b, FlightDataType.TYPE_AOA);
        theta = arr(b, FlightDataType.TYPE_ORIENTATION_THETA);
        mass = arr(b, FlightDataType.TYPE_MASS);
        cd = arr(b, FlightDataType.TYPE_DRAG_COEFF);
        drag = arr(b, FlightDataType.TYPE_DRAG_FORCE);
        thrust = arr(b, FlightDataType.TYPE_THRUST_FORCE);
        temp = arr(b, FlightDataType.TYPE_AIR_TEMPERATURE);
        pres = arr(b, FlightDataType.TYPE_AIR_PRESSURE);
        rho = arr(b, FlightDataType.TYPE_AIR_DENSITY);
        // OpenRocket logs the length of its wind vector and that vector's heading clockwise from north (+y). It forms
        // airspeed as rocket velocity + wind vector (AbstractSimulationStepper), so the air itself moves the other way.
        double[] ws = arr(b, FlightDataType.TYPE_WIND_VELOCITY), wd = arr(b, FlightDataType.TYPE_WIND_DIRECTION);
        windAlong = new double[t.length];
        for (int k = 0; k < t.length; k++)
            windAlong[k] = Double.isFinite(ws[k]) && Double.isFinite(wd[k])
                    ? -ws[k] * (Math.sin(wd[k]) * ex + Math.cos(wd[k]) * ey) : Double.NaN;
        sos = arr(b, FlightDataType.TYPE_SPEED_OF_SOUND);
        double[] ref = arr(b, FlightDataType.TYPE_REFERENCE_AREA);
        double ra = 0;
        for (double r : ref) if (Double.isFinite(r) && r > 0) { ra = r; break; }
        refArea = ra;
        double ap = 0;
        for (double a : alt) if (Double.isFinite(a)) ap = Math.max(ap, a);
        apogee = ap;
        flightTime = t[t.length - 1];
        for (FlightEvent e : b.getEvents()) {
            Kind k = switch (e.getType()) {
                case LAUNCH -> Kind.LAUNCH;
                case LIFTOFF -> Kind.LIFTOFF;
                case LAUNCHROD -> Kind.RAIL_CLEAR;
                case BURNOUT -> Kind.BURNOUT;
                case EJECTION_CHARGE -> Kind.EJECTION;
                case RECOVERY_DEVICE_DEPLOYMENT -> Kind.DEPLOYMENT;
                case APOGEE -> Kind.APOGEE;
                case GROUND_HIT -> Kind.GROUND_HIT;
                default -> Kind.OTHER;
            };
            if (k == Kind.OTHER) continue;
            String src = e.getSource() == null ? "" : e.getSource().getName();
            events.add(new Event(k, e.getTime(), src));
            if (k == Kind.DEPLOYMENT) {
                for (Chute c : chutes) if (c.name.equals(src) && Double.isNaN(c.deployTime)) c.deployTime = e.getTime();
            }
        }
        this.chutes.addAll(chutes);
        State g = state(flightTime);
        groundSpeed = Math.abs(g.vz);
    }

    private static double fin(double v) {
        return Double.isFinite(v) ? v : 0;
    }

    private static double[] arr(FlightDataBranch b, FlightDataType type) {
        List<Double> l = b.get(type);
        int n = b.getLength();
        double[] a = new double[n];
        for (int k = 0; k < n; k++) a[k] = l == null || k >= l.size() || l.get(k) == null ? Double.NaN : l.get(k);
        return a;
    }

    /** Runs OpenRocket's first simulation of the design at the given conditions. */
    public static LaunchTrajectory simulate(File ork, EnvironmentPoint env) throws Exception {
        SimRunner r = new SimRunner(ork);
        r.setCalibration(null); // CFD checks OpenRocket's own drag
        SimRunner.FlightResult fr = r.run(env);
        if (!fr.ok) throw new IllegalStateException("OpenRocket simulation failed: " + fr.error);
        Simulation sim = r.getDocument().getSimulation(0);
        FlightData fd = sim.getSimulatedData();
        if (fd == null || fd.getBranchCount() == 0) throw new IllegalStateException("OpenRocket returned no flight data");
        List<Chute> chutes = new ArrayList<>();
        for (RocketComponent c : r.getDocument().getRocket()) {
            if (c instanceof Parachute p) chutes.add(new Chute(p.getName(), p.getDiameter(), p.getCD()));
            else if (c instanceof RecoveryDevice) {
                // Streamers and other devices: no canopy to mesh; listed so the view can say so.
                chutes.add(new Chute(c.getName(), 0, ((RecoveryDevice) c).getCD()));
            }
        }
        return new LaunchTrajectory(fd.getBranch(0), chutes, env.windSpeedAvgMs, env.site.altitudeM);
    }

    public Event first(Kind k) {
        for (Event e : events) if (e.kind == k) return e;
        return null;
    }

    public double timeOf(Kind k, double fallback) {
        Event e = first(k);
        return e == null ? fallback : e.time;
    }

    /** The parachute open at time tt (the largest one deployed by then), or null. */
    public Chute chuteAt(double tt) {
        Chute best = null;
        for (Chute c : chutes) {
            if (c.diameter <= 0 || Double.isNaN(c.deployTime) || c.deployTime > tt + 1e-9) continue;
            if (best == null || c.diameter > best.diameter) best = c;
        }
        return best;
    }

    /** Interpolated state at time tt (clamped to the flight). */
    /** Horizontal ground velocity along the downrange axis at time tt, m/s (central difference of the position). */
    public double horizontalVelocity(double tt) {
        double h = 0.02, a = Math.max(t[0], tt - h), b = Math.min(t[t.length - 1], tt + h);
        if (b <= a) return 0;
        return (state(b).downrange - state(a).downrange) / (b - a);
    }

    public State state(double tt) {
        int n = t.length;
        double tc = Math.max(t[0], Math.min(t[n - 1], tt));
        int k = 1;
        while (k < n - 1 && t[k] < tc) k++;
        double t0 = t[k - 1], t1 = t[k];
        double f = t1 > t0 ? (tc - t0) / (t1 - t0) : 0;
        State s = new State();
        s.time = tc;
        s.altitude = lerp(alt, k, f);
        s.downrange = lerp(x, k, f);
        s.vz = lerp(vz, k, f);
        s.vxy = lerp(vxy, k, f);
        s.speed = lerp(speed, k, f);
        s.mach = lerp(mach, k, f);
        s.aoa = lerp(aoa, k, f);
        s.theta = lerp(theta, k, f);
        s.mass = lerp(mass, k, f);
        s.cd = lerp(cd, k, f);
        s.drag = lerp(drag, k, f);
        s.thrust = lerp(thrust, k, f);
        s.temperature = lerp(temp, k, f);
        s.pressure = lerp(pres, k, f);
        s.density = lerp(rho, k, f);
        s.speedOfSound = lerp(sos, k, f);
        if (!Double.isFinite(s.speedOfSound) || s.speedOfSound <= 0)
            s.speedOfSound = Math.sqrt(1.4 * 287.05 * (Double.isFinite(s.temperature) ? s.temperature : 288.15));
        // Airspeed relative to the wind, from OpenRocket's Mach number.
        s.airspeed = Double.isFinite(s.mach) ? s.mach * s.speedOfSound : s.speed;
        return s;
    }

    private static double lerp(double[] a, int k, double f) {
        double v0 = a[k - 1], v1 = a[k];
        if (!Double.isFinite(v0)) return v1;
        if (!Double.isFinite(v1)) return v0;
        return v0 + (v1 - v0) * f;
    }
}
