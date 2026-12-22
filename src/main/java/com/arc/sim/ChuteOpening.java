package com.arc.sim;

import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.RecoveryDevice;
import info.openrocket.core.simulation.FlightEvent;
import info.openrocket.core.simulation.SimulationStatus;
import info.openrocket.core.simulation.listeners.AbstractSimulationListener;
import info.openrocket.core.util.Coordinate;
import info.openrocket.core.util.Pair;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * How a parachute actually opens, which OpenRocket treats as instant:
 * <ul>
 * <li>Ejection timing scatter. A motor's delay grain burns long or short. NFPA 1125 certification allows a measured
 * delay to be off the label by 1.5 s or 20% (whichever is greater, at most 3 s); that bound is taken as 3 standard
 * deviations, so a 6 s delay scatters with sd 0.5 s. Each flight's seed draws its own offset.</li>
 * <li>Canopy fill. From deployment the canopy's drag area grows as (t/t_f)^6 from 5% to full over the filling time
 * t_f = n D0 / V (Knacke's fill-distance form, n = 8 for a solid flat circular canopy; the sixth power is NSWC TR
 * 86-142's for solid cloth, the same law the Live Launch CFD uses), with V the airspeed at deployment. A 24 in canopy
 * opened at 15 m/s takes about 0.33 s.</li>
 * </ul>
 * OpenRocket's descent stepper takes steps up to 0.5 s with the canopy frozen across each one, far too long to see a
 * canopy open, so while one fills the flight is held to {@link #FILL_STEPS} steps per filling time and the drag area is
 * taken at the middle of each.
 * Electronics-triggered deployments keep their timing; they still fill.
 */
public final class ChuteOpening extends AbstractSimulationListener {

    public static final String SETTING = "chute.opening";
    /** Knacke's filling-distance constant for solid flat circular canopies. */
    static final double FILL_N = 8.0;
    static final double FILL_START = 0.05;
    /** Growth of drag area with time, solid cloth (NSWC TR 86-142). */
    static final double FILL_EXPONENT = 6.0;
    /** Steps per filling time while a canopy opens. */
    static final int FILL_STEPS = 60;
    /** Bump when the opening model changes, so cached results from the old one are not reused. */
    public static final int MODEL = 2;

    public static boolean enabled() {
        return Boolean.parseBoolean(AppConfig.get().getField(SETTING, "true"));
    }

    /** The standard deviation of a motor delay's actual burn, from the NFPA 1125 tolerance as a 3-sigma bound. */
    static double delaySd(double delayS) {
        return Math.min(3.0, Math.max(1.5, 0.2 * Math.max(0, delayS))) / 3.0;
    }

    /** Filling time of a canopy of nominal diameter {@code d0} opened at {@code v} m/s. */
    static double fillTime(double d0, double v) {
        return Math.min(1.5, FILL_N * d0 / Math.max(3.0, v));
    }

    /** Fraction of the full drag area at {@code x} = time since deployment over the filling time. */
    static double fraction(double x) {
        return x >= 1 ? 1 : Math.max(FILL_START, Math.pow(Math.max(0, x), FILL_EXPONENT));
    }

    /** Speed through the air (OpenRocket's own sum: ground velocity plus its wind vector), m/s. */
    private static double airspeed(SimulationStatus status) {
        double agl = status.getRocketPosition().z;
        double msl = agl + status.getSimulationConditions().getLaunchSite().getAltitude();
        Coordinate wind = status.getSimulationConditions().getWindModel().getWindVelocity(status.getSimulationTime(), msl, agl);
        return status.getRocketVelocity().add(wind).length();
    }

    private final Random rnd;
    private final Set<FlightEvent> shifted = new HashSet<>();
    private final Map<Parachute, double[]> filling = new IdentityHashMap<>();
    private final Map<Parachute, Object[]> original = new IdentityHashMap<>();

    private final boolean scatter;

    ChuteOpening(long seed, boolean scatter) {
        rnd = new Random(WindSeeder.mix(seed, 77));
        this.scatter = scatter;
    }

    /**
     * When the parachute comes out OpenRocket flies the rocket again from the pad, nested, to find the optimum delay
     * (it stops at apogee). Its listeners are copies of these and share this flight's state, so in that flight this
     * listener stays out of the way: otherwise it would rewrite the canopy's Cd in the middle of this flight's fill.
     * (Copies made for this same flight's later phases must share the state, so a fresh copy is not the answer.)
     */
    private static boolean nested(SimulationStatus status) {
        for (info.openrocket.core.simulation.listeners.SimulationListener l : status.getSimulationConditions().getSimulationListenerList()) {
            if (l instanceof info.openrocket.core.simulation.listeners.system.OptimumCoastListener) return true;
        }
        return false;
    }

    @Override
    public boolean preStep(SimulationStatus status) {
        if (nested(status)) return true;
        double t = status.getSimulationTime();
        // Ejection charges are queued at burnout + delay; move each once by its own draw.
        List<FlightEvent> todo = null;
        for (FlightEvent e : scatter ? status.getEventQueue() : List.<FlightEvent>of()) {
            if (e.getType() == FlightEvent.Type.EJECTION_CHARGE && !shifted.contains(e)) {
                if (todo == null) todo = new ArrayList<>();
                todo.add(e);
            }
        }
        if (todo != null) {
            for (FlightEvent e : todo) {
                double delay = e.getTime() - t;
                double at = Math.max(t + 0.001, e.getTime() + rnd.nextGaussian() * delaySd(delay));
                FlightEvent moved = new FlightEvent(e.getType(), at, e.getSource(), e.getData());
                status.getEventQueue().remove(e);
                shifted.add(moved);
                status.getEventQueue().add(moved);
            }
        }
        if (!filling.isEmpty()) {
            List<Parachute> done = new ArrayList<>();
            double step = Double.MAX_VALUE;
            for (Map.Entry<Parachute, double[]> f : filling.entrySet()) {
                double[] s = f.getValue();
                double h = Math.max(0.002, s[1] / FILL_STEPS), x = (t - s[0]) / s[1];
                f.getKey().setCD(s[2] * fraction(x + h / s[1] / 2));
                if (x >= 1) done.add(f.getKey());
                else step = Math.min(step, h);
            }
            // A step never runs past the next queued event, so an event nothing answers to caps this one.
            if (step < Double.MAX_VALUE) {
                status.getEventQueue().add(new FlightEvent(FlightEvent.Type.ALTITUDE, t + step, status.getConfiguration().getRocket(),
                        new Pair<>(Double.NaN, Double.NaN)));
            }
            for (Parachute p : done) {
                filling.remove(p);
                restore(p);
            }
        }
        return true;
    }

    @Override
    public boolean recoveryDeviceDeployment(SimulationStatus status, RecoveryDevice device) {
        if (nested(status)) return true;
        if (device instanceof Parachute p && !original.containsKey(p)) {
            original.put(p, new Object[]{p.getCD(), p.isCDAutomatic()});
            double cd = p.getCD();
            double tf = fillTime(p.getDiameter(), airspeed(status));
            filling.put(p, new double[]{status.getSimulationTime(), tf, cd});
            p.setCDAutomatic(false);
            p.setCD(cd * FILL_START);
        }
        return true;
    }

    private void restore(Parachute p) {
        Object[] o = original.get(p);
        if (o == null) return;
        p.setCD((Double) o[0]);
        p.setCDAutomatic((Boolean) o[1]);
    }

    @Override
    public void endSimulation(SimulationStatus status, info.openrocket.core.simulation.exception.SimulationException e) {
        if (nested(status)) return;
        for (Parachute p : original.keySet()) restore(p);
        filling.clear();
    }

    @Override
    public boolean isSystemListener() {
        return true;
    }
}
