package com.arc.sim;

/**
 * Whether web runs stop once their answer has settled ("Web runs stop when converged" on the Hosting tab, on by
 * default). It changes the finite-volume runs from the website (CfdStudy):
 * <ul>
 *   <li>2D: the body first solves on the next coarser mesh, then the real mesh starts from that flow instead of free
 *   stream. On the V2 template at 60 m/s (medium mesh) the wake otherwise takes more than 8,000 iterations to settle:
 *   cold, 8,000 iterations end at Cd 0.33415 and still drifting; warm, the same mesh settles to 0.33297 (window
 *   averages fixed to 5 digits) by about 3,900.</li>
 *   <li>3D: the axisymmetric flow on the 3D mesh's own meridian first, then the 3D solver starts from it.</li>
 *   <li>Both stop once the last four 300-iteration window averages of Cd agree to 0.1% with continuity below 1e-4.
 *   Four windows span a full swing of the slow wake oscillation, so a turning point can't pass for convergence
 *   (the full criterion, two windows within 0.02%, can be fooled that way).</li>
 * </ul>
 * Runs in the window keep the full criterion and a free-stream start, so they give the same numbers as before.
 * The Design Solver and Weather-Driven Design are unchanged: stopping their solvers at build resolution (0.05 mm, 0.1 g, 0.01 in) was tried on
 * MOD3C, saved about 5% and landed on the same design, so it was left out.
 */
public final class Resolution {

    public static final String WEB_CONVERGE = "web.stopWhenConverged";

    /** Tests and the command line: force the web setting on or off for this thread (null = follow the web/config). */
    private static final InheritableThreadLocal<Boolean> FORCE = new InheritableThreadLocal<>();

    private Resolution() {
    }

    public static final String APP_FAST_CFD = "cfd.fast";

    /**
     * True when finite-volume runs use the fast path (warm starts from a coarse mesh, the axisymmetric flow or a stored run, and the four-window stop): web jobs
     * with the Hosting setting on, and runs in the window when the CFD tab's "Fast solver" box is ticked (off by
     * default, so the window gives the same numbers as before unless asked).
     */
    public static boolean fastCfd() {
        Boolean f = FORCE.get();
        if (f != null) return f;
        if (CpuLimit.isWebWork()) return webSetting();
        return Boolean.parseBoolean(AppConfig.get().getField(APP_FAST_CFD, "false"));
    }

    public static void setAppFastCfd(boolean on) {
        AppConfig.get().setField(APP_FAST_CFD, String.valueOf(on));
        AppConfig.get().save();
    }

    public static boolean webSetting() {
        return Boolean.parseBoolean(AppConfig.get().getField(WEB_CONVERGE, "true"));
    }

    public static void setWebSetting(boolean on) {
        AppConfig.get().setField(WEB_CONVERGE, String.valueOf(on));
        AppConfig.get().save();
    }

    /** Runs {@code r} with the build-resolution setting forced on or off (for tests and comparisons). */
    public static <T> T with(boolean on, java.util.concurrent.Callable<T> r) throws Exception {
        Boolean before = FORCE.get();
        FORCE.set(on);
        try {
            return r.call();
        } finally {
            if (before == null) FORCE.remove();
            else FORCE.set(before);
        }
    }

}
