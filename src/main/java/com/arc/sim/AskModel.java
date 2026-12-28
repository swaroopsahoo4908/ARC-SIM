package com.arc.sim;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The Ask tab's language model, a very small one: a softmax classifier over single words and word pairs that picks
 * which of the app's tasks a phrase means. It learns from {@code /ask/examples.txt} and the questions in {@code /ask/knowledge.txt} the first time it is used (about
 * a second), runs on this computer only, and knows nothing but those phrases. A misspelt word counts as the
 * nearest one it knows. {@link AskMeaning} adds a second opinion that doesn't depend on the words. Numbers and names are taken out first by {@link AskParser}, which leaves marker words in place.
 */
final class AskModel {

    /** Under this share, or with mostly unknown words, a phrase isn't understood; tasks that take minutes need more, and two opinions that agree need less. */
    static final double SURE = 0.42, SURE_LONG = 0.55, SURE_READ = 0.36;
    static final String NONE = "none";
    private static final Set<String> LONG = Set.of("design", "weather", "sweep");
    private static final int EPOCHS = 60;
    private static final Set<String> COMMON = Set.of("the", "a", "an", "it", "is", "in", "on", "at", "of", "for", "to", "and", "or", "with", "me", "my", "we", "our", "us", "i", "you",
            "this", "that", "do", "does", "will", "be", "are", "please", "can", "could", "would", "just", "now", "then", "also", "so", "if", "what", "how", "which", "s", "yo", "hey", "ok", "u", "ur", "w", "r", "im", "wanna", "gonna", "pls", "plz");

    /** Written answers are tasks named with this in front. */
    static final String KNOWN = "=";

    /**
     * @param share how much of the model's belief the task got
     * @param known how many of the phrase's telling words it has seen
     * @param next  the share of the second choice
     * @param read  whether {@link AskMeaning} had a say, which copes with unknown words
     */
    record Guess(String task, double share, double known, double next, boolean read) {
        Guess(String task) {
            this(task, 1, 1, 0, false);
        }

        boolean sure() {
            // An answer costs nothing to give, so a clear lead is enough for one.
            if (task.startsWith(KNOWN) && share >= 0.24 && share >= 2.5 * next && known >= 0.6) return true;
            return share >= (LONG.contains(task) ? SURE_LONG : read ? SURE_READ : SURE) && (known > 0.5 || read && share >= 0.45);
        }
    }

    private static AskModel shared;

    static synchronized AskModel get() {
        if (shared == null) {
            shared = new AskModel(phrases());
            shared.meaning = AskMeaning.get();
        }
        return shared;
    }

    /** Every phrase to learn from, by task. */
    static Map<String, List<String>> phrases() {
        Map<String, List<String>> m = AskText.examples();
        for (AskText.Entry e : AskText.knowledge().values()) m.put(KNOWN + e.name(), e.asks());
        return m;
    }

    /** The second opinion, for phrases that share no words with the known ones; null = none. */
    private AskMeaning meaning;

    private final List<String> tasks = new ArrayList<>();
    private final Map<String, Integer> index = new HashMap<>();
    private final Set<String> words = new HashSet<>();
    /** The shortest whole word seen for each stem, to spell a slip right again. */
    private final Map<String, String> whole = new HashMap<>();
    /** Weights by feature, then task: a phrase has few features, so this order keeps the sums short. */
    private final double[][] w;

    /** A phrase as the features it has and how much each counts. */
    private record Phrase(int[] at, double[] v) {
    }

    AskModel(Map<String, List<String>> examples) {
        List<String[]> text = new ArrayList<>();
        List<Integer> label = new ArrayList<>();
        for (var e : examples.entrySet()) {
            Set<String> seen = new HashSet<>();
            for (String s : e.getValue()) {
                String marked = AskParser.mark(s);
                for (String r : marked.toLowerCase(Locale.ROOT).split("[^a-z]+")) {
                    String[] stem = tokens(r);
                    if (stem.length == 1) whole.merge(stem[0], r, (a, b) -> a.length() <= b.length() ? a : b);
                }
                String[] t = tokens(marked);
                if (t.length == 0 || !seen.add(String.join(" ", t))) continue;
                Collections.addAll(words, t);
                text.add(t);
                label.add(tasks.size());
            }
            tasks.add(e.getKey());
        }
        List<Phrase> x = new ArrayList<>();
        for (String[] t : text) x.add(features(t, true));
        int n = tasks.size();
        w = new double[index.size()][n];
        int[] count = new int[n];
        for (int l : label) count[l]++;
        // Tasks with few examples count as much as those with many.
        double[] weight = new double[n];
        for (int i = 0; i < n; i++) weight[i] = Math.min(2, Math.sqrt(16.0 / Math.max(1, count[i])));
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < x.size(); i++) order.add(i);
        Random rng = new Random(1);
        double[] p = new double[n];
        for (int e = 0; e < EPOCHS; e++) {
            Collections.shuffle(order, rng);
            double rate = 1.2 / (1 + 0.05 * e);
            for (int i : order) {
                shares(x.get(i), p);
                int right = label.get(i);
                double k = rate * weight[right];
                int[] at = x.get(i).at;
                double[] v = x.get(i).v;
                for (int f = 0; f < at.length; f++) {
                    double[] row = w[at[f]];
                    double g = k * v[f];
                    for (int c = 0; c < n; c++) row[c] += g * ((c == right ? 1 : 0) - p[c]) - rate * 2e-4 * row[c];
                }
            }
        }
    }

    Guess guess(String marked) {
        String[] t = tokens(marked);
        int content = 0, known = 0;
        for (int i = 0; i < t.length; i++) {
            if (!words.contains(t[i])) t[i] = nearest(t[i]);
            if (COMMON.contains(t[i])) continue;
            content++;
            if (words.contains(t[i])) known++;
        }
        double[] p = new double[tasks.size()];
        shares(features(t, false), p);
        Map<String, double[]> also = meaning == null ? null : meaning.shares(spelled(marked));
        if (also != null) {
            for (int i = 0; i < p.length; i++) {
                double[] m = also.getOrDefault(tasks.get(i), new double[2]);
                p[i] = (0.5 * p[i] + m[0] + m[1]) / 2.5;
            }
        }
        int best = 0;
        for (int i = 1; i < p.length; i++) if (p[i] > p[best]) best = i;
        double next = 0;
        for (int i = 0; i < p.length; i++) if (i != best) next = Math.max(next, p[i]);
        return new Guess(tasks.get(best), p[best], content == 0 ? (known == 0 && t.length > 0 ? 1 : 0) : (double) known / content, next, also != null);
    }

    /** Slips of the finger put right, so the encoder sees words it has. */
    private String spelled(String marked) {
        return Pattern.compile("(?<![a-z'])[a-z]{4,}(?![a-z'])").matcher(marked.toLowerCase(Locale.ROOT)).replaceAll(r -> {
            String[] t = tokens(r.group());
            if (t.length != 1 || words.contains(t[0]) || r.group().startsWith("qq") || AskMeaning.knows(r.group())) return r.group();
            return whole.getOrDefault(nearest(t[0]), r.group());
        });
    }

    private Phrase features(String[] t, boolean learn) {
        Map<Integer, Double> f = new LinkedHashMap<>();
        for (int i = 0; i < t.length; i++) {
            add(f, t[i], COMMON.contains(t[i]) ? 0.4 : 1, learn);
            if (i > 0) add(f, t[i - 1] + " " + t[i], 0.7, learn);
        }
        double n = 0;
        for (double v : f.values()) n += v * v;
        double k = n == 0 ? 0 : 1 / Math.sqrt(n);
        int[] at = new int[f.size()];
        double[] v = new double[f.size()];
        int i = 0;
        for (var e : f.entrySet()) {
            at[i] = e.getKey();
            v[i++] = e.getValue() * k;
        }
        return new Phrase(at, v);
    }

    private void add(Map<Integer, Double> f, String name, double v, boolean learn) {
        Integer i = learn ? index.computeIfAbsent(name, k -> index.size()) : index.get(name);
        if (i != null) f.merge(i, v, Double::sum);
    }

    private void shares(Phrase x, double[] s) {
        java.util.Arrays.fill(s, 0);
        for (int f = 0; f < x.at.length; f++) {
            double[] row = w[x.at[f]];
            double v = x.v[f];
            for (int c = 0; c < s.length; c++) s[c] += row[c] * v;
        }
        double top = Double.NEGATIVE_INFINITY, sum = 0;
        for (double a : s) top = Math.max(top, a);
        for (int c = 0; c < s.length; c++) sum += s[c] = Math.exp(s[c] - top);
        for (int c = 0; c < s.length; c++) s[c] /= sum;
    }

    /** Lower-case words without plural and verb endings; digits that no slot claimed are dropped. */
    static String[] tokens(String text) {
        List<String> out = new ArrayList<>();
        for (String t : text.toLowerCase(Locale.ROOT).replace("'s", " ").replaceAll("[^a-z ]", " ").trim().split("\\s+")) {
            if (t.isEmpty()) continue;
            if (t.length() > 4 && t.endsWith("ing")) t = t.substring(0, t.length() - 3);
            else if (t.length() > 4 && t.endsWith("ies")) t = t.substring(0, t.length() - 3) + "y";
            else if (t.length() > 3 && t.endsWith("s") && !t.endsWith("ss")) t = t.substring(0, t.length() - 1);
            if (t.length() > 4 && t.endsWith("e")) t = t.substring(0, t.length() - 1);
            out.add(t);
        }
        return out.toArray(new String[0]);
    }

    /** The one known word closest in spelling, at one slip (two in long words), else the word itself. */
    private String nearest(String t) {
        if (t.length() < 4) return t;
        int most = t.length() >= 8 ? 2 : 1;
        String best = t;
        int d = most + 1;
        for (String k : words) {
            if (k.length() < 4 || Math.abs(k.length() - t.length()) > most) continue;
            int x = slips(t, k);
            if (x < d || x == d && x <= most && k.compareTo(best) < 0) {
                d = x;
                best = k;
            }
        }
        return best;
    }

    /** Edit distance, with two swapped letters as one slip. */
    static int slips(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            for (int j = 0; j <= b.length(); j++) {
                if (i == 0 || j == 0) {
                    d[i][j] = i + j;
                    continue;
                }
                d[i][j] = Math.min(Math.min(d[i - 1][j], d[i][j - 1]) + 1, d[i - 1][j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
            }
        }
        return d[a.length()][b.length()];
    }
}
