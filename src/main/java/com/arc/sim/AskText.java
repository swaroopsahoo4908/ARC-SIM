package com.arc.sim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the Ask tab was given to read, from {@code /ask/}: example phrases for its model, written answers to rocket
 * questions, small talk, and how people shorten words.
 */
final class AskText {

    /** Phrases one line with choices in it may turn into. */
    private static final int MOST = 40;

    private AskText() {
    }

    /** One written answer: ways to ask for it, and what to say. */
    record Entry(String name, List<String> asks, String answer) {
    }

    private static List<String> lines(String file) {
        List<String> out = new ArrayList<>();
        try (InputStream in = AskText.class.getResourceAsStream("/ask/" + file)) {
            if (in == null) throw new IOException("ask/" + file + " is missing from the jar");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line; (line = r.readLine()) != null; ) if (!line.startsWith("#") && !line.isBlank()) out.add(line.trim());
        } catch (IOException e) {
            throw new IllegalStateException("The Ask tab can't start: " + e.getMessage());
        }
        return out;
    }

    /** Task name to phrases, with the choices in each line written out. */
    static Map<String, List<String>> examples() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String line : lines("examples.txt")) {
            int c = line.indexOf(':');
            if (c > 0) out.computeIfAbsent(line.substring(0, c).trim(), k -> new ArrayList<>()).addAll(expand(line.substring(c + 1)));
        }
        return out;
    }

    private static Map<String, Entry> knowledge;

    static synchronized Map<String, Entry> knowledge() {
        if (knowledge == null) {
            Map<String, Entry> m = new LinkedHashMap<>();
            String name = null;
            List<String> asks = new ArrayList<>();
            for (String line : lines("knowledge.txt")) {
                if (line.startsWith("[") && line.endsWith("]")) {
                    name = line.substring(1, line.length() - 1);
                    asks = new ArrayList<>();
                } else if (line.startsWith("?")) {
                    asks.addAll(expand(line.substring(1)));
                } else if (line.startsWith("=") && name != null) {
                    m.put(name, new Entry(name, asks, line.substring(1).trim()));
                }
            }
            knowledge = m;
        }
        return knowledge;
    }

    private static Map<String, List<String>> replies;
    private static final Map<String, Integer> TURN = new java.util.HashMap<>();

    static synchronized boolean hasReply(String name) {
        if (replies == null) {
            replies = new LinkedHashMap<>();
            for (String line : lines("replies.txt")) {
                int c = line.indexOf(':');
                if (c > 0) replies.computeIfAbsent(line.substring(0, c).trim(), k -> new ArrayList<>()).add(line.substring(c + 1).trim());
            }
        }
        return replies.containsKey(name);
    }

    /** The next line for this kind of small talk; they take turns. */
    static synchronized String reply(String name) {
        if (!hasReply(name)) return "";
        List<String> l = replies.get(name);
        // Starts anywhere, so that the first line isn't the one heard after every launch, then goes round.
        return l.get(TURN.merge(name, java.util.concurrent.ThreadLocalRandom.current().nextInt(l.size()), (a, b) -> a + 1) % l.size());
    }

    // ------------------------------------------------------------------ choices

    /** "{a|b} c [d]" as "a c d", "a c", "b c d", "b c"; choices can sit inside others. */
    static List<String> expand(String s) {
        List<String> out = new ArrayList<>();
        for (String x : all(s)) {
            String t = x.trim().replaceAll("\\s+", " ");
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        if (out.size() <= MOST) return out;
        // Spread the ones kept over the whole list, so every choice still turns up.
        java.util.Collections.shuffle(out, new java.util.Random(7));
        return new ArrayList<>(out.subList(0, MOST));
    }

    private static List<String> all(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) != '{' && s.charAt(i) != '[') i++;
        if (i == s.length()) return List.of(s);
        char open = s.charAt(i), close = open == '{' ? '}' : ']';
        int depth = 0, j = i;
        List<String> parts = new ArrayList<>();
        int from = i + 1, other = 0;
        for (; j < s.length(); j++) {
            char c = s.charAt(j);
            if (c == open) depth++;
            else if (c == close && --depth == 0) break;
            else if (c == '{' || c == '[') other++;
            else if (c == '}' || c == ']') other--;
            else if (c == '|' && depth == 1 && other == 0 && open == '{') {
                parts.add(s.substring(from, j));
                from = j + 1;
            }
        }
        if (j == s.length()) throw new IllegalStateException("Unclosed choice in the Ask tab's text: " + s);
        parts.add(s.substring(from, j));
        if (open == '[') parts.add("");
        List<String> tails = all(s.substring(j + 1)), out = new ArrayList<>();
        for (String p : parts) for (String x : all(p)) for (String t : tails) out.add(s.substring(0, i) + x + t);
        return out;
    }

    // ------------------------------------------------------------------ how people type

    private static Map<String, String> slang;
    private static Pattern slangWords;
    private static final Map<String, Integer> UNITS = new java.util.HashMap<>();

    static {
        String[] w = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(" ");
        for (int i = 0; i < w.length; i++) UNITS.put(w[i], i);
        String[] t = "twenty thirty forty fifty sixty seventy eighty ninety".split(" ");
        for (int i = 0; i < t.length; i++) UNITS.put(t[i], 20 + 10 * i);
    }

    private static final String NUMBER = "(?:" + String.join("|", UNITS.keySet().stream().sorted((a, b) -> b.length() - a.length()).toList()) + ")";
    /** Number words are only read as numbers with something to count after them: "that one" isn't 1. */
    private static final Pattern HUNDRED = Pattern.compile("(?i)\\b(" + NUMBER + ")\\s+hundred(?:\\s+(?:and\\s+)?(" + NUMBER + ")(?:[\\s-]+(" + NUMBER + "))?)?\\b"),
            COUNTED = Pattern.compile("(?i)\\b(" + NUMBER + ")(?:[\\s-]+(" + NUMBER + "))?(?=(?:\\s+(?:or|and|to)\\s+" + NUMBER + ")*[\\s-]*(?:mph|miles?|inch|inches|in\\b|ft|feet|foot|sec|second|deg|nickel|gram|am\\b|pm\\b|o'?clock|percent|mm|knot|m/s))");

    private static synchronized Map<String, String> slang() {
        if (slang == null) {
            slang = new LinkedHashMap<>();
            for (String line : lines("slang.txt")) {
                int e = line.indexOf('=');
                if (e > 0) slang.put(line.substring(0, e).trim().toLowerCase(Locale.ROOT), line.substring(e + 1).trim());
            }
            String any = String.join("|", slang.keySet().stream().sorted((a, b) -> b.length() - a.length()).map(Pattern::quote).toList());
            slangWords = Pattern.compile("(?i)(?<![\\w'/])(?:" + any + ")(?![\\w'/])");
        }
        return slang;
    }

    /** The prompt with shortened words written out, filler dropped and number words as digits. */
    static String plain(String prompt) {
        String t = prompt.replace('\u2019', '\'').replace('\u2018', '\'').replace('\u201c', '"').replace('\u201d', '"').replace('\u2013', '-').replace('\u2014', ',').replace('\u2033', '"');
        // "w/the", "w/20W" and "@mdra" run into the next word.
        t = t.replaceAll("(?i)(?<![\\w/])w/(?=[a-z0-9])(?!o\\b)", "with ").replaceAll("@(?=\\w)", "at ");
        Map<String, String> words = slang();
        for (int pass = 0; pass < 2; pass++) {
            Matcher m = slangWords.matcher(t);
            StringBuilder b = new StringBuilder();
            while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(words.get(m.group().toLowerCase(Locale.ROOT))));
            String next = m.appendTail(b).toString();
            // A message that is nothing but filler ("bruh") stays as it was typed.
            if (next.replaceAll("[^A-Za-z0-9]", "").isEmpty()) break;
            t = next;
        }
        t = t.replaceAll("(?i)(^|[,;.!?]\\s*|\\b(?:and|then)\\s+)(?:can|could|would|will) you (?:please )?(?=\\w+ )", "$1");
        t = t.replaceAll("(?i)(^|[,;.!?]\\s*|\\b(?:and|then)\\s+)(?:i|we) (?:want|need)(?: to)? (?=\\w)", "$1give me ");
        t = replace(HUNDRED, t, m -> 100 * n(m.group(1)) + n(m.group(2)) + n(m.group(3)));
        t = replace(COUNTED, t, m -> n(m.group(1)) + n(m.group(2)));
        // The first number word of "five or ten mph" is still a word here.
        t = replace(Pattern.compile("(?i)\\b(" + NUMBER + ")(?=\\s*(?:,|or|and|to)\\s*(?:and\\s+|or\\s+)?\\d)"), t, m -> n(m.group(1)));
        return t.replaceAll("[ \\t]+", " ").trim();
    }

    private static int n(String w) {
        return w == null ? 0 : UNITS.get(w.toLowerCase(Locale.ROOT));
    }

    private static String replace(Pattern p, String t, java.util.function.ToIntFunction<Matcher> f) {
        Matcher m = p.matcher(t);
        StringBuilder b = new StringBuilder();
        while (m.find()) m.appendReplacement(b, String.valueOf(f.applyAsInt(m)));
        return m.appendTail(b).toString();
    }
}
