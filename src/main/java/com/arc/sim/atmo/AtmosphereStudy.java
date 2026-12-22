package com.arc.sim.atmo;

import com.arc.sim.EnvironmentPoint;
import com.arc.sim.LaunchSite;
import com.arc.sim.SimRunner;
import com.arc.sim.WindsAloft;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * The launch-day air and what each part of it does to the flight.
 * <ul>
 * <li>Pressure at the pad from a weather report's sea-level pressure: p = p_sl (1 - L h / T0)^(g / (R L)), the
 * standard atmosphere's lapse (L = 6.5 K/km).</li>
 * <li>Humid air: the vapour's partial pressure is RH times the saturation pressure (Magnus-Tetens form, 6.1078 x
 * 10^(7.5 T / (T + 237.3)) hPa), and water vapour is lighter than dry air (R_v = 461.5 against R_d = 287.05 J/kg K), so
 * rho = p_d / (R_d T) + p_v / (R_v T) is a little lower than dry air at the same pressure. OpenRocket models dry air only,
 * so the humid flight is flown at the pressure that gives dry air the humid density, p_eff = rho R_d T.</li>
 * <li>Density altitude: the standard-atmosphere height with the same density, h = (T0 / L) (1 - (rho / rho0)^(1 / 4.2559)).</li>
 * <li>Flights, each the mean of a few gust seeds: a standard day at the site with no wind; today's temperature and
 * pressure; plus humidity; plus the surface wind with the power law above 10 m; and, if the forecast could be fetched,
 * the forecast's own winds at height instead.</li>
 * </ul>
 */
public final class AtmosphereStudy {

    public static final double RD = 287.05, RV = 461.5, G0 = 9.80665, L = 0.0065, T0 = 288.15, P0 = 101325;
    public static final double EXP = G0 / (RD * L); // 5.2559

    public static final class Options {
        public double tempC = 15, pressureMbar = 1013, humidityPct = 50, windMs = 3, turbulencePct = 10;
        public boolean seaLevelPressure = true;
        public boolean forecast = true;
        public int hoursAhead = 0;
        public int seeds = 6;
    }

    public static final class Step {
        public String name, detail;
        public double apogeeM, timeS, apogeeSdM;
    }

    public static final class Result {
        public Options options;
        public LaunchSite site;
        public double padPressurePa, padTempK, dryDensity, moistDensity, isaDensityAtSite, densityAltitudeM, vapourPa, effectivePressurePa;
        public WindsAloft.Profile profile;
        public String forecastNote;
        public final List<Step> steps = new ArrayList<>();
        public final List<String> notes = new ArrayList<>();
    }

    private AtmosphereStudy() {
    }

    /** Saturation vapour pressure over water, Pa (Magnus-Tetens). */
    public static double saturationPa(double tempC) {
        return 610.78 * Math.pow(10, 7.5 * tempC / (tempC + 237.3));
    }

    public static double moistDensity(double p, double tK, double rh) {
        double pv = Math.max(0, Math.min(1, rh)) * saturationPa(tK - 273.15);
        return (p - pv) / (RD * tK) + pv / (RV * tK);
    }

    public static double densityAltitude(double rho) {
        double rho0 = P0 / (RD * T0);
        return T0 / L * (1 - Math.pow(rho / rho0, 1 / (EXP - 1)));
    }

    /** Pressure at height h above sea level from sea-level pressure, standard lapse. */
    public static double stationPressure(double seaLevelPa, double h) {
        return seaLevelPa * Math.pow(1 - L * h / T0, EXP);
    }

    /** Standard-atmosphere temperature and pressure at height h above sea level. */
    public static double[] isa(double h) {
        return new double[]{T0 - L * h, P0 * Math.pow(1 - L * h / T0, EXP)};
    }

    /** Density at a height z above the pad, from the pad's state with the standard lapse (humidity as a fixed fraction). */
    public static double densityAt(double padP, double padT, double z, double moistOverDry) {
        double t = padT - L * z;
        double p = padP * Math.pow(t / padT, EXP);
        return p / (RD * t) * moistOverDry;
    }

    public static Result run(SimRunner runner, LaunchSite site, Options o, Runnable tick) {
        Result r = new Result();
        r.options = o;
        r.site = site;
        double alt = site.altitudeM;
        r.padTempK = o.tempC + 273.15;
        r.padPressurePa = o.seaLevelPressure ? stationPressure(o.pressureMbar * 100, alt) : o.pressureMbar * 100;
        r.dryDensity = r.padPressurePa / (RD * r.padTempK);
        r.vapourPa = Math.max(0, Math.min(100, o.humidityPct)) / 100 * saturationPa(o.tempC);
        r.moistDensity = moistDensity(r.padPressurePa, r.padTempK, o.humidityPct / 100);
        r.effectivePressurePa = r.moistDensity * RD * r.padTempK;
        double[] isa = isa(alt);
        r.isaDensityAtSite = isa[1] / (RD * isa[0]);
        r.densityAltitudeM = densityAltitude(r.moistDensity);

        if (o.forecast) {
            try {
                LocalDateTime when = LocalDateTime.now().plusHours(Math.max(0, o.hoursAhead)).withMinute(0).withSecond(0).withNano(0);
                r.profile = WindsAloft.fetch(site.latitudeDeg, site.longitudeDeg, when);
                r.forecastNote = r.profile == null ? "No winds-aloft forecast could be fetched (offline?)." : r.profile.describe();
            } catch (Exception e) {
                r.forecastNote = "No winds-aloft forecast: " + e.getMessage();
            }
        }

        if (com.arc.sim.Variation.motorTemperature()) {
            r.notes.add("Motor temperature correction is on, so \"Today's air\" also includes the motor burning hotter or cooler at "
                    + String.format(java.util.Locale.ROOT, "%.0f C", o.tempC) + " than on a 20 C day, not only the air.");
        }
        double turb = o.turbulencePct / 100;
        runner.setWindsAloft(null);
        runner.setPowerLawOnly(true);
        try {
            r.steps.add(fly(runner, "Standard day", String.format("%.1f C, %.0f mbar at the pad, calm", isa[0] - 273.15, isa[1] / 100),
                    new EnvironmentPoint(0, 0, 0, 0, isa[0] - 273.15, isa[1] / 100, site), o.seeds, tick));
            r.steps.add(fly(runner, "Today's air (dry)", String.format("%.1f C, %.1f mbar at the pad, calm", o.tempC, r.padPressurePa / 100),
                    new EnvironmentPoint(0, 0, 0, 0, o.tempC, r.padPressurePa / 100, site), o.seeds, tick));
            r.steps.add(fly(runner, "+ humidity", String.format("%.0f%% RH: flown at %.1f mbar for the same density", o.humidityPct, r.effectivePressurePa / 100),
                    new EnvironmentPoint(0, 0, 0, 0, o.tempC, r.effectivePressurePa / 100, site), o.seeds, tick));
            r.steps.add(fly(runner, "+ surface wind", String.format("%.1f m/s, %.0f%% turbulence, 1/7 power law above 10 m", o.windMs, o.turbulencePct),
                    new EnvironmentPoint(o.windMs, 0, turb, 270, o.tempC, r.effectivePressurePa / 100, site), o.seeds, tick));
            if (r.profile != null) {
                runner.setPowerLawOnly(false);
                runner.setWindsAloft(r.profile);
                r.steps.add(fly(runner, "Forecast winds aloft", String.format("%.1f m/s at 10 m from %.0f deg, the forecast's shape above", r.profile.surfaceSpeed(), r.profile.surfaceDir()),
                        new EnvironmentPoint(r.profile.surfaceSpeed(), 0, turb, r.profile.surfaceDir(), o.tempC, r.effectivePressurePa / 100, site), o.seeds, tick));
            }
        } finally {
            runner.setWindsAloft(null);
            runner.setPowerLawOnly(false);
        }
        return r;
    }

    private static Step fly(SimRunner runner, String name, String detail, EnvironmentPoint env, int seeds, Runnable tick) {
        Step s = new Step();
        s.name = name;
        s.detail = detail;
        double sum = 0, sum2 = 0, ts = 0;
        int n = 0;
        for (int k = 0; k < Math.max(1, seeds); k++) {
            SimRunner.FlightResult f = runner.run(env, 1000L + k);
            if (tick != null) tick.run();
            if (f == null || !f.ok) continue;
            sum += f.apogeeM;
            sum2 += f.apogeeM * f.apogeeM;
            ts += f.flightTimeS;
            n++;
        }
        s.apogeeM = n == 0 ? Double.NaN : sum / n;
        s.timeS = n == 0 ? Double.NaN : ts / n;
        s.apogeeSdM = n < 2 ? 0 : Math.sqrt(Math.max(0, (sum2 - n * s.apogeeM * s.apogeeM) / (n - 1)));
        return s;
    }
}
