package com.arc.sim.cfd;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Finished finite-volume runs, kept so the next one is quicker:
 * <ul>
 *   <li>Answers: a run with the same rocket file, the same settings and the same solver mode as an earlier one gets
 *   that run's answer straight back (the solvers are deterministic, so it is the answer it would compute again).</li>
 *   <li>Flow fields: a run of the same rocket and mesh family at another speed or angle of attack starts from the
 *   nearest stored flow, scaled to its speed, instead of from free stream or a coarse warm-up. The converged answer
 *   doesn't depend on where it starts.</li>
 * </ul>
 * Kept in {@code ~/Library/Application Support/Arc-Sim/cfd-cache} (Mac) or {@code ~/.arc-sim/cfd-cache}, newest
 * 2 GB. {@link #VERSION} goes up whenever the solvers change, which retires every stored answer.
 */
final class CfdCache {

    static final int VERSION = 1;
    private static final long MAX_BYTES = 2L << 30;

    private CfdCache() {
    }

    static File dir() {
        String home = System.getProperty("user.home");
        File mac = new File(home, "Library/Application Support");
        File d = mac.isDirectory() ? new File(mac, "Arc-Sim/cfd-cache") : new File(home, ".arc-sim/cfd-cache");
        String override = System.getProperty("arcsim.cfdCache");
        if (override != null) d = new File(override);
        d.mkdirs();
        return d;
    }

    static String hash(String... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String p : parts) {
                md.update(p.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                md.update((byte) 0);
            }
            return HexFormat.of().formatHex(md.digest()).substring(0, 32);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String fileHash(File f) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(Files.readAllBytes(f.toPath()));
            return HexFormat.of().formatHex(md.digest()).substring(0, 32);
        } catch (Exception e) {
            return "unreadable:" + f.getAbsolutePath();
        }
    }

    // ------------------------------------------------------------------ answers

    static FvJob.Answer answer(String key) {
        File f = new File(dir(), "answer-" + key + ".bin.gz");
        if (!f.isFile()) return null;
        try (GZIPInputStream in = new GZIPInputStream(Files.newInputStream(f.toPath()))) {
            FvJob.Answer a = FvJob.unpack(in.readAllBytes());
            f.setLastModified(System.currentTimeMillis());
            return a;
        } catch (Exception e) {
            f.delete();
            return null;
        }
    }

    static void putAnswer(String key, FvJob.Answer a) {
        File f = new File(dir(), "answer-" + key + ".bin.gz"), tmp = new File(f.getPath() + ".tmp");
        try (GZIPOutputStream out = new GZIPOutputStream(Files.newOutputStream(tmp.toPath()))) {
            out.write(FvJob.pack(a));
        } catch (Exception e) {
            tmp.delete();
            return;
        }
        tmp.renameTo(f);
        prune();
    }

    // ------------------------------------------------------------------ flow fields

    /** A stored flow: the speed and angle it ran at, its mesh size, and the cell arrays (as floats). */
    static final class Field {
        double velocity, alphaDeg;
        int ni, nj, nk;
        float[][] arrays;
    }

    static void putField(String family, double velocity, double alphaDeg, int ni, int nj, int nk, double[]... arrays) {
        String name = String.format(java.util.Locale.ROOT, "field-%s-%.4f-%.3f.bin.gz", family, velocity, alphaDeg);
        File f = new File(dir(), name), tmp = new File(f.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp.toPath()))))) {
            out.writeInt(VERSION);
            out.writeDouble(velocity);
            out.writeDouble(alphaDeg);
            out.writeInt(ni);
            out.writeInt(nj);
            out.writeInt(nk);
            out.writeInt(arrays.length);
            for (double[] a : arrays) {
                out.writeInt(a.length);
                for (double v : a) out.writeFloat((float) v);
            }
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        tmp.renameTo(f);
        prune();
    }

    /** The stored flow of this family nearest in speed (log ratio) and angle of attack, or null. */
    static Field nearest(String family, double velocity, double alphaDeg) {
        File[] files = dir().listFiles((d, n) -> n.startsWith("field-" + family + "-") && n.endsWith(".bin.gz"));
        if (files == null || files.length == 0) return null;
        File best = null;
        double bestD = Double.POSITIVE_INFINITY;
        for (File f : files) {
            String[] p = f.getName().replace(".bin.gz", "").split("-");
            try {
                double v = Double.parseDouble(p[p.length - 2]), a = Double.parseDouble(p[p.length - 1]);
                double d = Math.abs(Math.log(velocity / v)) + Math.abs(alphaDeg - a) / 10;
                if (d < bestD) {
                    bestD = d;
                    best = f;
                }
            } catch (Exception ignored) {
            }
        }
        if (best == null) return null;
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new GZIPInputStream(Files.newInputStream(best.toPath()))))) {
            if (in.readInt() != VERSION) return null;
            Field fl = new Field();
            fl.velocity = in.readDouble();
            fl.alphaDeg = in.readDouble();
            fl.ni = in.readInt();
            fl.nj = in.readInt();
            fl.nk = in.readInt();
            fl.arrays = new float[in.readInt()][];
            for (int k = 0; k < fl.arrays.length; k++) {
                fl.arrays[k] = new float[in.readInt()];
                for (int i = 0; i < fl.arrays[k].length; i++) fl.arrays[k][i] = in.readFloat();
            }
            best.setLastModified(System.currentTimeMillis());
            return fl;
        } catch (IOException e) {
            best.delete();
            return null;
        }
    }

    /** Oldest files out until the cache is under its size. */
    private static void prune() {
        File[] files = dir().listFiles((d, n) -> n.endsWith(".bin.gz"));
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= MAX_BYTES) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) {
            if (total <= MAX_BYTES) break;
            total -= f.length();
            f.delete();
        }
    }

    // ------------------------------------------------------------------ checkpoints of long runs

    /** The run key of the finite-volume job on this thread (FvJob sets it), for its checkpoint files. */
    static final ThreadLocal<String> RUN_KEY = new ThreadLocal<>();

    static File checkpoint(String part) {
        String k = RUN_KEY.get();
        return k == null ? null : new File(dir(), "ckpt-" + k + "-" + part + ".bin.gz");
    }

    interface StateWriter {
        void write(DataOutputStream out) throws IOException;
    }

    interface StateReader {
        void read(DataInputStream in) throws IOException;
    }

    static void save(File f, StateWriter w) {
        File tmp = new File(f.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp.toPath()))))) {
            out.writeInt(VERSION);
            w.write(out);
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        tmp.renameTo(f);
    }

    static boolean load(File f, StateReader r) {
        if (f == null || !f.isFile()) return false;
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new GZIPInputStream(Files.newInputStream(f.toPath()))))) {
            if (in.readInt() != VERSION) return false;
            r.read(in);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static void writeArray(DataOutputStream out, double[] a) throws IOException {
        out.writeInt(a.length);
        for (double v : a) out.writeDouble(v);
    }

    static void readArray(DataInputStream in, double[] a) throws IOException {
        int n = in.readInt();
        if (n != a.length) throw new IOException("checkpoint is for another mesh");
        for (int i = 0; i < n; i++) a[i] = in.readDouble();
    }

    static void copy(float[] src, double[] dst, double scale) {
        int n = Math.min(src.length, dst.length);
        for (int i = 0; i < n; i++) dst[i] = src[i] * scale;
    }
}
