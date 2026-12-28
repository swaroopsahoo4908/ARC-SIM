package com.arc.sim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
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

/**
 * The Ask tab's language model, a very small one: a softmax classifier over single words and word pairs that picks
 * which of the app's tasks a phrase means. It learns from {@code /ask/examples.txt} the first time it is used (well
 * under a second), runs on this computer only, and knows nothing but those phrases. A misspelt word counts as the
 * nearest one it knows. Numbers and names are taken out first by {@link AskParser}, which leaves marker words in place.
 */
final class AskModel {

    /** Under this share, or with mostly unknown words, a phrase isn't understood; tasks that take minutes need more. */
    static final double SURE = 0.42, SURE_LONG = 0.55;
    static final String NONE = "none";
    private static final Set<String> LONG = Set.of("design", "weather", "sweep");
    private static final int EPOCHS = 120;
    private static final Set<String> COMMON = Set.of("the", "a", "an", "it", "is", "in", "on", "at", "of", "for", "to", "and", "or", "with", "me", "my", "we", "our", "us", "i", "you",
            "this", "that", "do", "does", "will", "be", "are", "please", "can", "could", "would", "just", "now", "then", "also", "so", "if", "what", "how", "which", "s", "yo", "hey", "ok", "u", "ur", "w", "r", "im", "wanna", "gonna", "pls", "plz");

    record Guess(String task, double share, double known) {
        boolean sure() {
            return share >= (LONG.contains(task) ? SURE_LONG : SURE) && known >= 0.5;
        }
    }

    private static AskModel shared;

    static synchronized AskModel get() {
        if (shared == null) shared = new AskModel(read());
        return shared;
    }

    private final List<String> tasks = new ArrayList<>();
    private final Map<String, Integer> index = new HashMap<>();
    private final Set<String> words = new HashSet<>();
    private final double[][] w;

    static Map<String, List<String>> read() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        try (InputStream in = AskModel.class.getResourceAsStream("/ask/examples.txt")) {
            if (in == null) throw new IOException("ask/examples.txt is missing from the jar");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line; (line = r.readLine()) != null; ) {
                int c = line.indexOf(':');
                if (line.startsWith("#") || c < 1) continue;
                out.computeIfAbsent(line.substring(0, c).trim(), k -> new ArrayList<>()).add(line.substring(c + 1).trim());
            }
        } catch (IOException e) {
            throw new IllegalStateException("The Ask tab can't start: " + e.getMessage());
        }
        return out;
    }

    AskModel(Map<String, List<String>> examples) {
        List<String[]> text = new ArrayList<>();
        List<Integer> label = new ArrayList<>();
        for (var e : examples.entrySet()) {
            for (String s : e.getValue()) {
                String[] t = tokens(AskParser.mark(s));
                Collections.addAll(words, t);
                text.add(t);
                label.add(tasks.size());
            }
            tasks.add(e.getKey());
        }
        List<Map<Integer, Double>> x = new ArrayList<>();
        for (String[] t : text) x.add(features(t, true));
        w = new double[tasks.size()][index.size()];
        // Tasks with few examples count as much as those with many.
        double[] weight = new double[tasks.size()];
        for (int i = 0; i < weight.length; i++) weight[i] = Math.sqrt(16.0 / examples.get(tasks.get(i)).size());
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < x.size(); i++) order.add(i);
        Random rng = new Random(1);
        for (int e = 0; e < EPOCHS; e++) {
            Collections.shuffle(order, rng);
            double rate = 1.2 / (1 + 0.02 * e);
            for (int i : order) {
                double[] p = shares(x.get(i));
                for (int c = 0; c < p.length; c++) {
                    double g = rate * weight[label.get(i)] * ((c == label.get(i) ? 1 : 0) - p[c]);
                    for (var f : x.get(i).entrySet()) w[c][f.getKey()] += g * f.getValue() - rate * 2e-4 * w[c][f.getKey()];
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
        double[] p = shares(features(t, false));
        int best = 0;
        for (int i = 1; i < p.length; i++) if (p[i] > p[best]) best = i;
        return new Guess(tasks.get(best), p[best], content == 0 ? (known == 0 && t.length > 0 ? 1 : 0) : (double) known / content);
    }

    private Map<Integer, Double> features(String[] t, boolean learn) {
        Map<Integer, Double> f = new LinkedHashMap<>();
        for (int i = 0; i < t.length; i++) {
            add(f, t[i], COMMON.contains(t[i]) ? 0.4 : 1, learn);
            if (i > 0) add(f, t[i - 1] + " " + t[i], 0.7, learn);
        }
        double n = 0;
        for (double v : f.values()) n += v * v;
        double k = n == 0 ? 0 : 1 / Math.sqrt(n);
        f.replaceAll((a, v) -> v * k);
        return f;
    }

    private void add(Map<Integer, Double> f, String name, double v, boolean learn) {
        Integer i = learn ? index.computeIfAbsent(name, k -> index.size()) : index.get(name);
        if (i != null) f.merge(i, v, Double::sum);
    }

    private double[] shares(Map<Integer, Double> x) {
        double[] s = new double[w.length];
        double top = -1e9, sum = 0;
        for (int c = 0; c < s.length; c++) {
            for (var f : x.entrySet()) s[c] += w[c][f.getKey()] * f.getValue();
            top = Math.max(top, s[c]);
        }
        for (int c = 0; c < s.length; c++) sum += s[c] = Math.exp(s[c] - top);
        for (int c = 0; c < s.length; c++) s[c] /= sum;
        return s;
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
