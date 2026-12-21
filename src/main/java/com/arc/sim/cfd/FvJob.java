package com.arc.sim.cfd;

import com.arc.sim.ProgressListener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * One finite-volume run of the CFD tab (2D body + fin section, or 3D), as plain settings, so the same run can happen
 * in the panel's own process or on another computer (a worker of the web server). {@link #run} is the only place the
 * solver is started; the panel and the worker both call it.
 */
public final class FvJob {

    public boolean threeD;
    public double velocity, altitudeM, temperatureOffsetK, yPlus, roughness, alphaDeg;
    public CfdStudy.Density density = CfdStudy.Density.MEDIUM;
    public int iterations;
    public boolean secondOrder, consistent, rollBetween;
    /** 2D only: where to write the OpenFOAM case, or null. */
    public File caseDir;

    /** What a run gives the panel. */
    public static final class Answer implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        public CfdStudy.FvRun fv;
        public CfdStudy.Fv3Run fv3;
        /** Every fifth iteration: iteration, continuity, momentum, nuTilda, Cd. */
        public List<double[]> resid = new ArrayList<>();
    }

    public Answer run(CfdStudy study, Consumer<String> log, ProgressListener progress) throws Exception {
        // The same rocket, settings and solver mode as an earlier run: its answer, without solving again.
        String key = caseDir != null ? null : CfdCache.hash("answer", String.valueOf(CfdCache.VERSION), study.orkHash(),
                new java.util.TreeMap<>(toMap()).toString(), String.valueOf(com.arc.sim.Resolution.fastCfd()));
        if (key != null) {
            Answer cached = CfdCache.answer(key);
            if (cached != null) {
                log.accept("Same rocket file and settings as an earlier run: its answer, without solving again.\n");
                if (progress != null) progress.onProgress(1, 1, 0);
                return cached;
            }
        }
        // Long runs checkpoint every 10 minutes and are noted as going, so a restart picks them up again.
        if (key != null) {
            CfdCache.RUN_KEY.set(key);
            CfdResume.begin(key, this, study.orkFile);
        }
        try {
            Answer a = compute(study, log, progress);
            if (key != null) CfdCache.putAnswer(key, a);
            return a;
        } finally {
            if (key != null) {
                CfdCache.RUN_KEY.remove();
                CfdResume.end(key);
            }
        }
    }

    private Answer compute(CfdStudy study, Consumer<String> log, ProgressListener progress) throws Exception {
        Answer a = new Answer();
        Atmosphere atm = new Atmosphere(altitudeM, temperatureOffsetK);
        // Consistent (SIMPLEC) settings are written into the case so OpenFOAM and the built-in solver agree.
        CfdStudyHooks.CONSISTENT.set(consistent);
        try {
            if (threeD) {
                a.fv3 = study.runFiniteVolume3d(velocity, atm, density, yPlus, iterations, secondOrder, roughness, alphaDeg, rollBetween,
                        log, progress, mon -> {
                            if (mon.iteration % 5 == 0) a.resid.add(new double[]{mon.iteration, mon.continuity, mon.momentum, mon.nuTilda, mon.cd});
                        });
            } else {
                a.fv = study.runFiniteVolume(velocity, atm, density, yPlus, iterations, secondOrder, roughness, caseDir, log, progress,
                        mon -> {
                            if (mon.iteration % 5 == 0) a.resid.add(new double[]{mon.iteration, mon.continuity, mon.momentum, mon.nuTilda, mon.cd});
                        });
            }
        } finally {
            CfdStudyHooks.CONSISTENT.remove();
        }
        return a;
    }

    public String name() {
        return threeD ? "CFD 3D finite volume" : "CFD finite volume";
    }

    // ------------------------------------------------------------------ to and from a worker

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("threeD", threeD);
        m.put("velocity", velocity);
        m.put("altitudeM", altitudeM);
        m.put("temperatureOffsetK", temperatureOffsetK);
        m.put("yPlus", yPlus);
        m.put("roughness", roughness);
        m.put("alphaDeg", alphaDeg);
        m.put("density", density.name());
        m.put("iterations", iterations);
        m.put("secondOrder", secondOrder);
        m.put("consistent", consistent);
        m.put("rollBetween", rollBetween);
        m.put("writeCase", caseDir != null);
        return m;
    }

    /** A job from {@link #toMap}; the OpenFOAM case, if any, goes to {@code caseDir}. */
    public static FvJob fromMap(Map<String, Object> m, File caseDir) {
        FvJob j = new FvJob();
        j.threeD = Boolean.TRUE.equals(m.get("threeD"));
        j.velocity = num(m, "velocity");
        j.altitudeM = num(m, "altitudeM");
        j.temperatureOffsetK = num(m, "temperatureOffsetK");
        j.yPlus = num(m, "yPlus");
        j.roughness = num(m, "roughness");
        j.alphaDeg = num(m, "alphaDeg");
        j.density = CfdStudy.Density.valueOf(String.valueOf(m.getOrDefault("density", "MEDIUM")));
        j.iterations = (int) num(m, "iterations");
        j.secondOrder = Boolean.TRUE.equals(m.get("secondOrder"));
        j.consistent = Boolean.TRUE.equals(m.get("consistent"));
        j.rollBetween = Boolean.TRUE.equals(m.get("rollBetween"));
        j.caseDir = Boolean.TRUE.equals(m.get("writeCase")) ? caseDir : null;
        return j;
    }

    private static double num(Map<String, Object> m, String k) {
        Object o = m.get(k);
        return o instanceof Number n ? n.doubleValue() : 0;
    }

    public static byte[] pack(Answer a) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ObjectOutputStream o = new ObjectOutputStream(b)) {
            o.writeObject(a);
        }
        return b.toByteArray();
    }

    /** Reads an Answer back, refusing every class that a CFD result does not hold. */
    public static Answer unpack(byte[] bytes) throws IOException, ClassNotFoundException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes)) {
            @Override
            protected Class<?> resolveClass(ObjectStreamClass desc) throws IOException, ClassNotFoundException {
                String n = desc.getName();
                boolean ok = n.startsWith("com.arc.sim.cfd.") || n.startsWith("[") || n.equals("java.util.ArrayList")
                        || n.equals("java.io.File") || n.startsWith("java.lang.") || n.equals("java.util.LinkedHashMap")
                        || n.equals("java.util.HashMap");
                if (!ok) throw new java.io.InvalidClassException(n, "not part of a CFD result");
                return super.resolveClass(desc);
            }
        }) {
            in.setObjectInputFilter(info -> info.depth() > 40 || info.references() > 5_000_000 ? java.io.ObjectInputFilter.Status.REJECTED
                    : java.io.ObjectInputFilter.Status.UNDECIDED);
            return (Answer) in.readObject();
        }
    }
}
