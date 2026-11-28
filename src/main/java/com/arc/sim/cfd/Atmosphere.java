package com.arc.sim.cfd;

/** International Standard Atmosphere (troposphere), with an optional temperature offset. */
public final class Atmosphere {
    public final double temperature, pressure, density, viscosity, kinematicViscosity, speedOfSound;

    public Atmosphere(double altitudeM, double temperatureOffsetK) {
        double t0 = 288.15 + temperatureOffsetK;
        double t = 288.15 - 0.0065 * altitudeM + temperatureOffsetK;
        double ratio = (288.15 - 0.0065 * altitudeM) / 288.15;
        pressure = 101325.0 * Math.pow(ratio, 5.25588);
        temperature = t;
        density = pressure / (287.05 * t);
        viscosity = 1.458e-6 * Math.pow(t, 1.5) / (t + 110.4); // Sutherland
        kinematicViscosity = viscosity / density;
        speedOfSound = Math.sqrt(1.4 * 287.05 * t);
        if (t0 <= 0) throw new IllegalArgumentException("temperature below absolute zero");
    }

    /** Air at a given static temperature (K) and pressure (Pa): ideal gas, Sutherland viscosity. */
    public Atmosphere(double temperatureK, double pressurePa, boolean fromState) {
        if (temperatureK <= 0 || pressurePa <= 0) throw new IllegalArgumentException("non-physical air state");
        temperature = temperatureK;
        pressure = pressurePa;
        density = pressurePa / (287.05 * temperatureK);
        viscosity = 1.458e-6 * Math.pow(temperatureK, 1.5) / (temperatureK + 110.4);
        kinematicViscosity = viscosity / density;
        speedOfSound = Math.sqrt(1.4 * 287.05 * temperatureK);
    }

    public static Atmosphere at(double altitudeM) {
        return new Atmosphere(altitudeM, 0);
    }
}
