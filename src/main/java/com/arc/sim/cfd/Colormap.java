package com.arc.sim.cfd;

import java.awt.Color;

/** Perceptual colour maps for field plots. */
public final class Colormap {
    private Colormap() {
    }

    /** Google "Turbo" rainbow (polynomial approximation by A. Mikhailov), t in [0, 1]. */
    public static Color turbo(double t) {
        t = Math.max(0, Math.min(1, t));
        double r = 0.13572138 + t * (4.61539260 + t * (-42.66032258 + t * (132.13108234 + t * (-152.94239396 + t * 59.28637943))));
        double g = 0.09140261 + t * (2.19418839 + t * (4.84296658 + t * (-14.18503333 + t * (4.27729857 + t * 2.82956604))));
        double b = 0.10667330 + t * (12.64194608 + t * (-60.58204836 + t * (110.36276771 + t * (-89.90310912 + t * 27.34824973))));
        return new Color(clamp(r), clamp(g), clamp(b));
    }

    /** Blue-white-red diverging map for signed fields (pressure coefficient), t in [0, 1] with 0.5 = zero. */
    public static Color diverging(double t) {
        t = Math.max(0, Math.min(1, t));
        double r, g, b;
        if (t < 0.5) {
            double s = t / 0.5;
            r = 0.23 + 0.77 * s;
            g = 0.30 + 0.70 * s;
            b = 0.75 + 0.25 * s;
        } else {
            double s = (t - 0.5) / 0.5;
            r = 1.0 - 0.30 * s;
            g = 1.0 - 0.85 * s;
            b = 1.0 - 0.85 * s;
        }
        return new Color(clamp(r), clamp(g), clamp(b));
    }

    private static int clamp(double v) {
        return (int) Math.round(255 * Math.max(0, Math.min(1, v)));
    }
}
