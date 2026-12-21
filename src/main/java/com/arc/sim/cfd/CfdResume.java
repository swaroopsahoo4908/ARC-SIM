package com.arc.sim.cfd;

import com.arc.sim.lib.Json;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Long finite-volume runs that were going when Arc-Sim stopped (a crash, a restart of the Mac, Restart Arc-Sim) start
 * again when it opens, from their last checkpoint (every 10 minutes), as background jobs for whoever started them.
 * The answer lands in the CFD cache, so running the same case again in the CFD tab shows it at once. A run that was
 * cancelled or failed is not resumed.
 */
public final class CfdResume {

    private CfdResume() {
    }

    static File pendingFile(String key) {
        return new File(CfdCache.dir(), "pending-" + key + ".json");
    }

    /** Notes a run as going, with what it takes to start it again. */
    static void begin(String key, FvJob job, File ork) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ork", ork.getAbsolutePath());
        m.put("job", job.toMap());
        m.put("owner", com.arc.sim.web.Jobs.currentOwner());
        m.put("fast", com.arc.sim.Resolution.fastCfd());
        try {
            Files.writeString(pendingFile(key).toPath(), Json.write(m), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    /** The run finished, failed or was cancelled: nothing to resume, and its checkpoints go. */
    static void end(String key) {
        pendingFile(key).delete();
        File[] ck = CfdCache.dir().listFiles((d, n) -> n.startsWith("ckpt-" + key + "-"));
        if (ck != null) for (File f : ck) f.delete();
    }

    /** Queues every interrupted run again. Called once when Arc-Sim starts. */
    public static void resumeAll() {
        File[] pend = CfdCache.dir().listFiles((d, n) -> n.startsWith("pending-") && n.endsWith(".json"));
        if (pend == null) return;
        for (File f : pend) {
            try {
                Map<String, Object> m = Json.obj(Json.parse(Files.readString(f.toPath(), StandardCharsets.UTF_8)));
                File ork = new File(Json.str(m, "ork", ""));
                if (!ork.isFile()) {
                    f.delete();
                    continue;
                }
                FvJob job = FvJob.fromMap(Json.obj(m.get("job")), null);
                Object owner = m.get("owner");
                boolean fast = Json.bool(m, "fast", false);
                f.delete(); // the new job writes its own note
                com.arc.sim.web.Jobs.start("Resume: " + job.name() + " of " + ork.getName(), "cfd",
                        owner == null ? null : String.valueOf(owner), l -> {
                            CfdStudy study = new CfdStudy(ork);
                            return com.arc.sim.Resolution.with(fast, () -> {
                                FvJob.Answer a = job.run(study, s -> System.out.print(s), l);
                                return a.fv3 != null ? "3D Cd " + a.fv3.cd : a.fv != null ? "Cd " + a.fv.cd : null;
                            });
                        });
                System.out.println("Resuming an interrupted " + job.name() + " of " + ork.getName() + " from its last checkpoint.");
            } catch (Exception e) {
                System.out.println("Couldn't resume " + f.getName() + ": " + e.getMessage());
                f.delete();
            }
        }
    }
}
