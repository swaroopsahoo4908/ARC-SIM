package com.arc.sim;

import info.openrocket.core.rocketcomponent.BodyTube;
import info.openrocket.core.rocketcomponent.MassComponent;
import info.openrocket.core.rocketcomponent.Parachute;
import info.openrocket.core.rocketcomponent.ShockCord;
import info.openrocket.core.rocketcomponent.Rocket;
import info.openrocket.core.rocketcomponent.RocketComponent;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class RocketComponents {

    public static BodyTube findLowestBodyTube(Rocket rocket) {
        List<RocketComponent> topLevel = rocket.getChildren();
        if (topLevel.isEmpty()) {
            throw new IllegalStateException("Rocket has no top-level components -- is this a valid .ork file?");
        }
        RocketComponent lastStage = topLevel.get(topLevel.size() - 1);

        BodyTube lowest = null;
        for (RocketComponent c : lastStage.getChildren()) {
            if (c instanceof BodyTube) lowest = (BodyTube) c;
        }
        if (lowest == null) {
            throw new IllegalStateException("No BodyTube found in stage '" + lastStage.getName() + "'.");
        }
        return lowest;
    }

    public static List<MassComponent> findBallastComponents(Rocket rocket) {
        BodyTube lowest = findLowestBodyTube(rocket);
        List<MassComponent> ballast = new ArrayList<>();
        for (RocketComponent c : lowest.getChildren()) {
            if (c instanceof MassComponent) ballast.add((MassComponent) c);
        }
        if (ballast.isEmpty()) {
            throw new IllegalStateException("No MassComponent found inside the lowest body tube ('" +
                    lowest.getName() + "'). Add one there in the OpenRocket GUI to act as ballast " +
                    "(the solver will drive its mass; starting value doesn't matter).");
        }
        return ballast;
    }

    /**
     * The main parachute: the largest by diameter (the first of equals). Rocket options, the engines and Inspect
     * Rocket all use this same rule, so the parachute an option replaces is the one the solver holds fixed.
     */
    public static Parachute findMainParachute(Rocket rocket) {
        Parachute best = null;
        for (RocketComponent c : rocket) {
            if (c instanceof Parachute p && (best == null || p.getDiameter() > best.getDiameter() + 1e-9)) best = p;
        }
        if (best == null) throw new IllegalStateException("No Parachute component found anywhere in the rocket.");
        return best;
    }

    /** The shock cord that goes with {@code chute}: one beside it (same parent) if any, else the first in the rocket. */
    public static ShockCord findShockCordFor(Rocket rocket, Parachute chute) {
        if (chute != null && chute.getParent() != null) {
            for (RocketComponent c : chute.getParent().getChildren()) if (c instanceof ShockCord sc) return sc;
        }
        return findFirst(rocket, ShockCord.class).orElse(null);
    }

    public static info.openrocket.core.rocketcomponent.TrapezoidFinSet findFinSet(Rocket rocket) {
        return findFirst(rocket, info.openrocket.core.rocketcomponent.TrapezoidFinSet.class)
                .orElseThrow(() -> new IllegalStateException("No TrapezoidFinSet found anywhere in the rocket."));
    }

    @SuppressWarnings("unchecked")
    private static <T> Optional<T> findFirst(RocketComponent node, Class<T> type) {
        if (type.isInstance(node)) return Optional.of((T) node);
        for (RocketComponent child : node.getChildren()) {
            Optional<T> r = findFirst(child, type);
            if (r.isPresent()) return r;
        }
        return Optional.empty();
    }

    public static class BallastControl {
        private final List<MassComponent> components;
        private final double[] baseMasses;
        private final double baseSum;

        private BallastControl(List<MassComponent> components, double[] baseMasses, double baseSum) {
            this.components = components;
            this.baseMasses = baseMasses;
            this.baseSum = baseSum;
        }

        /** The same control on a copy of the rocket (components matched by ID), scaling from the same base masses. */
        public BallastControl on(Rocket copy) {
            List<MassComponent> mapped = new java.util.ArrayList<>();
            for (MassComponent m : components) mapped.add((MassComponent) byId(copy, m));
            return new BallastControl(mapped, baseMasses, baseSum);
        }

        public BallastControl(List<MassComponent> components) {
            this.components = components;
            this.baseMasses = new double[components.size()];
            double sum = 0;
            for (int i = 0; i < components.size(); i++) {
                baseMasses[i] = components.get(i).getComponentMass();
                sum += baseMasses[i];
            }
            this.baseSum = sum;
        }

        public void setTotalKg(double totalKg) {
            if (baseSum <= 1e-9) {
                double each = totalKg / components.size();
                for (MassComponent m : components) setMassExactly(m, each);
            } else {
                for (int i = 0; i < components.size(); i++) {
                    setMassExactly(components.get(i), totalKg * (baseMasses[i] / baseSum));
                }
            }
        }

        public double getCurrentTotalKg() {
            double sum = 0;
            for (MassComponent m : components) sum += m.getComponentMass();
            return sum;
        }

        public int count() {
            return components.size();
        }
    }

    public static class ParachuteHoleControl {
        private final Parachute chute;
        private final double baseDiameterM;

        public ParachuteHoleControl(Parachute chute) {
            this.chute = chute;
            this.baseDiameterM = chute.getDiameter();
        }

        private ParachuteHoleControl(Parachute chute, double baseDiameterM) {
            this.chute = chute;
            this.baseDiameterM = baseDiameterM;
        }

        /** The same control on a copy of the rocket, cutting the hole from the same base diameter. */
        public ParachuteHoleControl on(Rocket copy) {
            return new ParachuteHoleControl((Parachute) byId(copy, chute), baseDiameterM);
        }

        public double getBaseDiameterM() {
            return baseDiameterM;
        }

        public void setHoleRadiusM(double holeRadiusM) {
            double holeDiam = 2.0 * Math.max(0.0, holeRadiusM);
            double underRoot = (baseDiameterM * baseDiameterM) - (holeDiam * holeDiam);
            double effectiveDiameterM = underRoot > 0 ? Math.sqrt(underRoot) : 0.0;
            setDiameterExactly(chute, effectiveDiameterM);
        }

        public void clearHole() {
            setDiameterExactly(chute, baseDiameterM);
        }
    }

    /** The component of {@code copy} with the same ID as {@code c} (copies made with copyWithOriginalID keep IDs). */
    public static <T extends RocketComponent> T byId(Rocket copy, T c) {
        for (RocketComponent x : copy) {
            if (x.getID().equals(c.getID()) && c.getClass().isInstance(x)) {
                @SuppressWarnings("unchecked") T t = (T) x;
                return t;
            }
        }
        throw new IllegalStateException("No " + c.getName() + " in the copied rocket");
    }

    /*
     * OpenRocket ignores a new parachute diameter or component mass within 1e-8 (relative) of the current one, so a
     * solver's tiny step could leave the old value in place and the flight would depend on what was set before.
     * These set the value exactly: the design flown is always the design asked for, whatever came before it.
     */

    static void setMassExactly(MassComponent m, double kg) {
        double target = Math.max(kg, 0);
        if (m.getComponentMass() == target) return;
        if (info.openrocket.core.util.MathUtil.equals(m.getComponentMass(), target)) m.setComponentMass(target * 2 + 1);
        m.setComponentMass(target);
    }

    static void setDiameterExactly(Parachute p, double d) {
        if (p.getDiameter() == d) return;
        if (info.openrocket.core.util.MathUtil.equals(p.getDiameter(), d)) p.setDiameter(d * 2 + 1);
        p.setDiameter(d);
    }
}
