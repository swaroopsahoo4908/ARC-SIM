package com.arc.sim;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * What a phrase means, whatever words it uses: a small sentence encoder (all-MiniLM-L6-v2 by sentence-transformers, Apache License 2.0,
 * cut to the words the app needs and rounded to 8 bits) that turns a phrase into 384 numbers, so "how screwed are we"
 * lands near "are we cooked" without sharing a word. {@link AskModel} mixes its opinion with its own.
 * It runs on this computer, in plain Java, in a few hundredths of a second, and takes about 50 MB that Java may take back.
 *
 * <p>{@code /ask/encoder.bin} is the encoder (made by {@code tools/make_encoder.py}); {@code /ask/meaning.bin} holds
 * every phrase of {@code examples.txt} and {@code knowledge.txt} already encoded. After changing those files,
 * run {@link #main} to make it again; a test fails until that is done.
 */
final class AskMeaning {

    private static final int MAGIC = 0x53454E31, DIM = 384, NEAR = 5;
    /** How fast belief falls off with distance from the nearest known phrases. */
    private static final double SOFT = 0.05;
    private static final int EPOCHS = 40;
    /** What the markers of {@link AskParser#mark} stand for, in words the encoder knows. */
    private static final Map<String, String> WORDS = new LinkedHashMap<>();

    static {
        String[] m = {"qqmotor", "motor", "qqwind", "10 mph wind", "qqchute", "18 inch parachute", "qqheight", "800 feet", "qqtime", "40 seconds",
                "qqnickel", "nickels", "qqegg", "egg", "qqrocket", "the rocket", "qqsite", "the field", "qqdate", "saturday", "qqhour", "morning",
                "qqprint", "plastic", "qqsection", "airfoil", "qqmm", "40 mm", "qqfan", "fan speed", "qqtemp", "40 degrees", "qqdelay", "delay", "qqsaved", "that one"};
        for (int i = 0; i < m.length; i += 2) WORDS.put(m[i], m[i + 1]);
    }

    private static AskMeaning shared;
    private static boolean tried;

    /** Null when the files can't be read; the word model then works alone. */
    static synchronized AskMeaning get() {
        if (!tried) {
            tried = true;
            try (InputStream in = AskMeaning.class.getResourceAsStream("/ask/meaning.bin")) {
                if (in != null) shared = new AskMeaning(in.readAllBytes());
            } catch (IOException | RuntimeException e) {
                shared = null;
            }
        }
        return shared;
    }

    /** Which phrases the file was made from. */
    final int made;
    private final String[] tasks;
    private final int[] label;
    private final byte[] phrases;
    /** The straight-line classifier: task by task, 384 weights and a constant. */
    private final float[] line;
    private static SoftReference<Encoder> encoder = new SoftReference<>(null);

    private AskMeaning(byte[] file) {
        ByteBuffer b = ByteBuffer.wrap(file).order(ByteOrder.BIG_ENDIAN);
        made = b.getInt();
        tasks = new String[b.getInt()];
        for (int i = 0; i < tasks.length; i++) {
            byte[] s = new byte[b.getShort()];
            b.get(s);
            tasks[i] = new String(s, StandardCharsets.UTF_8);
        }
        label = new int[b.getInt()];
        for (int i = 0; i < label.length; i++) label[i] = b.getShort();
        phrases = new byte[label.length * DIM];
        b.get(phrases);
        line = new float[tasks.length * (DIM + 1)];
        for (int i = 0; i < line.length; i++) line[i] = b.getFloat();
    }

    /** Whether the encoder has this word whole. */
    static boolean knows(String word) {
        Encoder e = encoder();
        return e != null && e.vocab.containsKey(word);
    }

    /** The belief in each task, by both readings of the encoded phrase: the straight line's and the nearest known phrases'. Null if it can't be read. */
    Map<String, double[]> shares(String marked) {
        Encoder e = encoder();
        if (e == null) return null;
        float[] x = e.encode(words(marked));
        double[] a = new double[tasks.length], k = new double[tasks.length];
        double[][] near = new double[tasks.length][NEAR];
        for (double[] n : near) Arrays.fill(n, -1);
        for (int i = 0, at = 0; i < label.length; i++, at += DIM) {
            float s = 0;
            for (int d = 0; d < DIM; d++) s += phrases[at + d] * x[d];
            double c = s / 254.0;
            double[] n = near[label[i]];
            if (c <= n[NEAR - 1]) continue;
            int j = NEAR - 1;
            for (; j > 0 && n[j - 1] < c; j--) n[j] = n[j - 1];
            n[j] = c;
        }
        for (int t = 0; t < tasks.length; t++) {
            float s = line[t * (DIM + 1) + DIM];
            for (int d = 0; d < DIM; d++) s += line[t * (DIM + 1) + d] * x[d];
            a[t] = s;
            double mean = 0;
            int have = 0;
            for (double c : near[t]) {
                if (c > -1) {
                    mean += c;
                    have++;
                }
            }
            k[t] = (0.7 * near[t][0] + 0.3 * mean / Math.max(1, have)) / SOFT;
        }
        soften(a);
        soften(k);
        Map<String, double[]> out = new HashMap<>();
        for (int t = 0; t < tasks.length; t++) out.put(tasks[t], new double[]{a[t], k[t]});
        return out;
    }

    private static void soften(double[] s) {
        double top = Arrays.stream(s).max().orElse(0), sum = 0;
        for (int i = 0; i < s.length; i++) sum += s[i] = Math.exp(s[i] - top);
        for (int i = 0; i < s.length; i++) s[i] /= sum;
    }

    private static synchronized Encoder encoder() {
        Encoder e = encoder.get();
        if (e == null) {
            try (InputStream in = AskMeaning.class.getResourceAsStream("/ask/encoder.bin")) {
                if (in == null) return null;
                encoder = new SoftReference<>(e = new Encoder(in.readAllBytes()));
            } catch (IOException | RuntimeException | OutOfMemoryError ex) {
                return null;
            }
        }
        return e;
    }

    private static String words(String marked) {
        for (var w : WORDS.entrySet()) marked = marked.replace(w.getKey(), w.getValue());
        return marked.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    /** Every phrase the assistant knows, by task, without repeats; the order is fixed. */
    private static Map<String, Set<String>> known() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (var e : AskModel.phrases().entrySet()) {
            Set<String> s = out.computeIfAbsent(e.getKey(), k -> new LinkedHashSet<>());
            for (String p : e.getValue()) {
                String w = words(AskParser.mark(p));
                if (!w.isEmpty()) s.add(w);
            }
        }
        return out;
    }

    static int stamp() {
        int h = 7;
        for (var e : known().entrySet()) {
            h = 31 * h + e.getKey().hashCode();
            for (String s : e.getValue()) h = 31 * h + s.hashCode();
        }
        return h;
    }

    /** Makes {@code meaning.bin} again; the argument is where to put it. Takes about a minute. */
    public static void main(String[] args) throws IOException {
        Path to = Path.of(args.length > 0 ? args[0] : "src/main/resources/ask/meaning.bin");
        Map<String, Set<String>> known = known();
        String[] tasks = known.keySet().toArray(String[]::new);
        List<String> text = new ArrayList<>();
        List<Integer> label = new ArrayList<>();
        for (int t = 0; t < tasks.length; t++) {
            for (String s : known.get(tasks[t])) {
                text.add(s);
                label.add(t);
            }
        }
        Encoder e = encoder();
        float[][] x = IntStream.range(0, text.size()).parallel().mapToObj(i -> e.encode(text.get(i))).toArray(float[][]::new);
        float[] line = learn(x, label, tasks.length);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(stamp());
        out.writeInt(tasks.length);
        for (String t : tasks) {
            byte[] s = t.getBytes(StandardCharsets.UTF_8);
            out.writeShort(s.length);
            out.write(s);
        }
        out.writeInt(x.length);
        for (int l : label) out.writeShort(l);
        for (float[] v : x) for (float f : v) out.writeByte(Math.max(-127, Math.min(127, Math.round(f * 254))));
        for (float f : line) out.writeFloat(f);
        Files.write(to, bytes.toByteArray());
        System.out.println(x.length + " phrases, " + tasks.length + " tasks, " + bytes.size() / 1024 + " KB");
    }

    private static float[] learn(float[][] x, List<Integer> label, int n) {
        float[] w = new float[n * (DIM + 1)];
        int[] count = new int[n];
        for (int l : label) count[l]++;
        List<Integer> order = new ArrayList<>(IntStream.range(0, x.length).boxed().toList());
        Random rng = new Random(1);
        double[] p = new double[n];
        for (int e = 0; e < EPOCHS; e++) {
            Collections.shuffle(order, rng);
            double rate = 6 / (1 + 0.1 * e);
            for (int i : order) {
                float[] v = x[i];
                int right = label.get(i);
                for (int t = 0; t < n; t++) {
                    float s = w[t * (DIM + 1) + DIM];
                    for (int d = 0; d < DIM; d++) s += w[t * (DIM + 1) + d] * v[d];
                    p[t] = s;
                }
                soften(p);
                // Tasks with few phrases count as much as those with many.
                double k = rate * Math.min(2, Math.sqrt(16.0 / count[right]));
                for (int t = 0; t < n; t++) {
                    float g = (float) (k * ((t == right ? 1 : 0) - p[t]));
                    if (Math.abs(g) < 1e-6) continue;
                    int at = t * (DIM + 1);
                    for (int d = 0; d < DIM; d++) w[at + d] += g * v[d];
                    w[at + DIM] += g * 0.1f;
                }
            }
            float keep = (float) (1 - 0.002 * rate);
            for (int i = 0; i < w.length; i++) w[i] *= keep;
        }
        return w;
    }

    /** The encoder itself: a 6-layer BERT, read from {@code encoder.bin}. */
    private static final class Encoder {
        private final int heads, longest;
        private final Map<String, Integer> vocab = new HashMap<>();
        private final float[] tableScale, place, firstScale, firstShift;
        private final byte[] table;
        private final Layer[] layers;

        /** Weights are kept input by input, so that a product is a run of plain additions, which Java does eight at a time. */
        private record Dense(float[] w, float[] b, int in, int out) {
            float[] of(float[] x, int n) {
                float[] y = new float[n * out];
                for (int r = 0; r < n; r++) {
                    int to = r * out, from = r * in;
                    System.arraycopy(b, 0, y, to, out);
                    for (int i = 0; i < in; i++) {
                        float v = x[from + i];
                        int at = i * out;
                        for (int o = 0; o < out; o++) y[to + o] += v * w[at + o];
                    }
                }
                return y;
            }
        }

        private record Norm(float[] scale, float[] shift) {
            void apply(float[] x, int n) {
                for (int r = 0, at = 0; r < n; r++, at += DIM) {
                    double mean = 0, var = 0;
                    for (int d = 0; d < DIM; d++) mean += x[at + d];
                    mean /= DIM;
                    for (int d = 0; d < DIM; d++) var += (x[at + d] - mean) * (x[at + d] - mean);
                    float m = (float) mean, k = (float) (1 / Math.sqrt(var / DIM + 1e-12));
                    for (int d = 0; d < DIM; d++) x[at + d] = (x[at + d] - m) * k * scale[d] + shift[d];
                }
            }
        }

        private record Layer(Dense query, Dense key, Dense value, Dense joined, Norm afterLook, Dense wide, Dense narrow, Norm afterThink) {
        }

        Encoder(byte[] file) {
            ByteBuffer b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt() != MAGIC) throw new IllegalArgumentException("encoder.bin");
            int tokens = b.getInt();
            if (b.getInt() != DIM) throw new IllegalArgumentException("encoder.bin");
            layers = new Layer[b.getInt()];
            heads = b.getInt();
            longest = b.getInt();
            byte[] text = new byte[b.getInt()];
            b.get(text);
            for (String s : new String(text, StandardCharsets.UTF_8).split("\n")) vocab.put(s, vocab.size());
            tableScale = floats(b, tokens * DIM / 16);
            table = new byte[tokens * DIM / 2];
            b.get(table);
            place = floats(b, longest * DIM);
            firstScale = floats(b, DIM);
            firstShift = floats(b, DIM);
            for (int l = 0; l < layers.length; l++) {
                layers[l] = new Layer(dense(b, DIM, DIM), dense(b, DIM, DIM), dense(b, DIM, DIM), dense(b, DIM, DIM), new Norm(floats(b, DIM), floats(b, DIM)),
                        dense(b, DIM, 4 * DIM), dense(b, 4 * DIM, DIM), new Norm(floats(b, DIM), floats(b, DIM)));
            }
        }

        private static float[] floats(ByteBuffer b, int n) {
            float[] f = new float[n];
            b.asFloatBuffer().get(f);
            b.position(b.position() + 4 * n);
            return f;
        }

        private static Dense dense(ByteBuffer b, int in, int out) {
            float[] scale = floats(b, out), w = new float[in * out];
            byte[] row = new byte[in];
            for (int o = 0; o < out; o++) {
                b.get(row);
                for (int i = 0; i < in; i++) w[i * out + o] = row[i] * scale[o];
            }
            return new Dense(w, floats(b, out), in, out);
        }

        /** The phrase as 384 numbers of total length 1. */
        float[] encode(String text) {
            int[] ids = tokens(text);
            int n = ids.length, size = DIM / heads;
            float[] x = new float[n * DIM];
            for (int r = 0; r < n; r++) {
                for (int d = 0; d < DIM; d++) {
                    int at = ids[r] * DIM + d, two = table[at / 2];
                    x[r * DIM + d] = (((at & 1) == 0 ? two & 15 : two >> 4 & 15) - 8) * tableScale[at / 16] + place[r * DIM + d];
                }
            }
            new Norm(firstScale, firstShift).apply(x, n);
            float root = (float) (1 / Math.sqrt(size));
            for (Layer l : layers) {
                float[] q = l.query.of(x, n), k = l.key.of(x, n), v = l.value.of(x, n), seen = new float[n * DIM];
                double[] a = new double[n];
                for (int h = 0; h < heads; h++) {
                    for (int r = 0; r < n; r++) {
                        for (int c = 0; c < n; c++) {
                            float s = 0;
                            for (int d = h * size; d < (h + 1) * size; d++) s += q[r * DIM + d] * k[c * DIM + d];
                            a[c] = s * root;
                        }
                        soften(a);
                        for (int c = 0; c < n; c++) {
                            float s = (float) a[c];
                            for (int d = h * size; d < (h + 1) * size; d++) seen[r * DIM + d] += s * v[c * DIM + d];
                        }
                    }
                }
                add(x, l.joined.of(seen, n));
                l.afterLook.apply(x, n);
                float[] w = l.wide.of(x, n);
                for (int i = 0; i < w.length; i++) w[i] = gelu(w[i]);
                add(x, l.narrow.of(w, n));
                l.afterThink.apply(x, n);
            }
            float[] out = new float[DIM];
            for (int r = 0; r < n; r++) for (int d = 0; d < DIM; d++) out[d] += x[r * DIM + d];
            double len = 0;
            for (float f : out) len += f * f;
            for (int d = 0; d < DIM; d++) out[d] /= (float) Math.sqrt(len);
            return out;
        }

        private static void add(float[] x, float[] y) {
            for (int i = 0; i < x.length; i++) x[i] += y[i];
        }

        private static float gelu(float x) {
            return (float) (0.5 * x * (1 + Math.tanh(0.7978845608 * (x + 0.044715 * x * x * x))));
        }

        /** Word pieces: each word as the longest known pieces, from its start. */
        private int[] tokens(String text) {
            List<Integer> out = new ArrayList<>();
            out.add(vocab.get("[CLS]"));
            for (String word : text.replaceAll("([^a-z0-9\\s])", " $1 ").trim().split("\\s+")) {
                List<Integer> pieces = new ArrayList<>();
                for (int i = 0, j; i < word.length(); i = j) {
                    Integer id = null;
                    for (j = word.length(); j > i && (id = vocab.get((i > 0 ? "##" : "") + word.substring(i, j))) == null; j--) ;
                    if (id == null) {
                        pieces = List.of(vocab.get("[UNK]"));
                        break;
                    }
                    pieces.add(id);
                }
                out.addAll(pieces);
                if (out.size() >= longest - 1) break;
            }
            while (out.size() > longest - 1) out.remove(out.size() - 1);
            out.add(vocab.get("[SEP]"));
            return out.stream().mapToInt(Integer::intValue).toArray();
        }
    }
}
