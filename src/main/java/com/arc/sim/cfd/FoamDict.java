package com.arc.sim.cfd;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reader and writer for OpenFOAM dictionary files (controlDict, fvSchemes, fvSolution, field files, ...).
 *
 * <p>Grammar handled: {@code key value...;} entries, nested {@code key { ... }} dictionaries, {@code ( ... )} lists,
 * {@code [ ... ]} dimension sets, quoted strings, and // and C-style comments. Directives ({@code #include},
 * {@code #inputMode}) and macro expansion ({@code $var}) are kept as plain tokens and not evaluated. Entry values are
 * stored as token lists; nested dictionaries as {@code FoamDict}; lists as {@code List<Object>}.
 */
public final class FoamDict {

    private final Map<String, Object> entries = new LinkedHashMap<>();

    public static FoamDict parse(String text) {
        Lexer lx = new Lexer(text);
        FoamDict d = new FoamDict();
        d.parseBody(lx, false);
        return d;
    }

    public static FoamDict read(File f) throws IOException {
        return parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
    }

    public Map<String, Object> entries() {
        return entries;
    }

    public FoamDict put(String key, Object value) {
        entries.put(key, value);
        return this;
    }

    public FoamDict sub(String key) {
        Object o = entries.get(key);
        if (o instanceof FoamDict) return (FoamDict) o;
        FoamDict d = new FoamDict();
        entries.put(key, d);
        return d;
    }

    /** Value at a slash-separated path ("SIMPLE/residualControl/p"), or null. */
    public Object lookup(String path) {
        String[] parts = path.split("/");
        Object cur = this;
        for (String p : parts) {
            if (!(cur instanceof FoamDict)) return null;
            cur = ((FoamDict) cur).entries.get(p);
            if (cur == null) return null;
        }
        return cur;
    }

    public FoamDict dict(String path) {
        Object o = lookup(path);
        return o instanceof FoamDict ? (FoamDict) o : null;
    }

    /** First token of an entry as a string. */
    public String word(String path, String dflt) {
        Object o = lookup(path);
        if (o instanceof List && !((List<?>) o).isEmpty()) {
            Object t = ((List<?>) o).get(0);
            return t instanceof String ? unquote((String) t) : String.valueOf(t);
        }
        return dflt;
    }

    public double number(String path, double dflt) {
        Object o = lookup(path);
        if (o instanceof List) {
            for (Object t : (List<?>) o) {
                Double d = asNumber(t);
                if (d != null) return d;
            }
        }
        return dflt;
    }

    public boolean bool(String path, boolean dflt) {
        String w = word(path, null);
        if (w == null) return dflt;
        switch (w.toLowerCase(Locale.ROOT)) {
            case "on": case "yes": case "true": case "y": return true;
            case "off": case "no": case "false": case "n": case "none": return false;
            default: return dflt;
        }
    }

    /** Looks up a key in a dictionary whose keys may be quoted regular expressions, e.g. "(U|nuTilda)". */
    public Object matching(String dictPath, String name) {
        FoamDict d = dictPath.isEmpty() ? this : dict(dictPath);
        if (d == null) return null;
        Object exact = d.entries.get(name);
        if (exact != null) return exact;
        for (Map.Entry<String, Object> e : d.entries.entrySet()) {
            String k = e.getKey();
            if (k.startsWith("\"") && k.endsWith("\"")) {
                try {
                    if (name.matches(k.substring(1, k.length() - 1))) return e.getValue();
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    public double matchingNumber(String dictPath, String name, double dflt) {
        Object o = matching(dictPath, name);
        if (o instanceof List) {
            for (Object t : (List<?>) o) {
                Double v = asNumber(t);
                if (v != null) return v;
            }
        }
        return dflt;
    }

    static Double asNumber(Object t) {
        if (t instanceof Double) return (Double) t;
        if (t instanceof String) {
            try {
                return Double.parseDouble((String) t);
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    static String unquote(String s) {
        return s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }

    // ------------------------------------------------------------------------------------------------ parsing

    private void parseBody(Lexer lx, boolean braced) {
        while (true) {
            String t = lx.next();
            if (t == null) return;
            if (t.equals("}")) {
                if (braced) return;
                continue;
            }
            if (t.equals(";")) continue;
            if (t.startsWith("#")) {
                // Directive: keep it with its argument so a round trip preserves it.
                String arg = lx.next();
                entries.put(t + " " + arg, new ArrayList<>());
                continue;
            }
            String key = t;
            String peek = lx.peek();
            if ("{".equals(peek)) {
                lx.next();
                FoamDict sub = new FoamDict();
                sub.parseBody(lx, true);
                entries.put(key, sub);
            } else {
                List<Object> value = new ArrayList<>();
                while (true) {
                    String v = lx.next();
                    if (v == null || v.equals(";")) break;
                    if (v.equals("}")) {
                        lx.pushBack(v);
                        break;
                    }
                    value.add(parseValue(lx, v));
                }
                entries.put(key, value);
            }
        }
    }

    private static Object parseValue(Lexer lx, String t) {
        if (t.equals("(") || t.equals("[")) {
            String close = t.equals("(") ? ")" : "]";
            List<Object> list = new ArrayList<>();
            if (t.equals("[")) list.add("[");
            while (true) {
                String v = lx.next();
                if (v == null || v.equals(close)) break;
                if (v.equals("{")) {
                    FoamDict d = new FoamDict();
                    d.parseBody(lx, true);
                    list.add(d);
                    continue;
                }
                list.add(parseValue(lx, v));
            }
            return list;
        }
        Double d = asNumber(t);
        return d != null ? (Object) d : t;
    }

    private static final class Lexer {
        private final String s;
        private int i;
        private String pushed;

        Lexer(String s) {
            this.s = s;
        }

        void pushBack(String t) {
            pushed = t;
        }

        String peek() {
            String t = next();
            pushed = t;
            return t;
        }

        String next() {
            if (pushed != null) {
                String t = pushed;
                pushed = null;
                return t;
            }
            while (i < s.length()) {
                char c = s.charAt(i);
                if (Character.isWhitespace(c)) {
                    i++;
                } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                    while (i < s.length() && s.charAt(i) != '\n') i++;
                } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                    int e = s.indexOf("*/", i + 2);
                    i = e < 0 ? s.length() : e + 2;
                } else {
                    break;
                }
            }
            if (i >= s.length()) return null;
            char c = s.charAt(i);
            if ("{}()[];".indexOf(c) >= 0) {
                i++;
                return String.valueOf(c);
            }
            if (c == '"') {
                int e = i + 1;
                while (e < s.length() && s.charAt(e) != '"') {
                    if (s.charAt(e) == '\\') e++;
                    e++;
                }
                String t = s.substring(i, Math.min(e + 1, s.length()));
                i = e + 1;
                return t;
            }
            int st = i;
            int depth = 0;
            while (i < s.length()) {
                char ch = s.charAt(i);
                if (Character.isWhitespace(ch) || ch == ';' || ch == '{' || ch == '}' || ch == '[' || ch == ']') break;
                // Words such as div(phi,U) or grad(U) carry balanced parentheses.
                if (ch == '(') {
                    if (i == st) break;
                    depth++;
                } else if (ch == ')') {
                    if (depth == 0) break;
                    depth--;
                }
                i++;
            }
            return s.substring(st, i);
        }
    }

    // ------------------------------------------------------------------------------------------------ writing

    /** Writes the file with a FoamFile header. */
    public void write(File f, String cls, String object, String location) throws IOException {
        f.getParentFile().mkdirs();
        StringBuilder sb = new StringBuilder();
        sb.append(header(cls, object, location));
        appendBody(sb, 0);
        sb.append("\n// ************************************************************************* //\n");
        Files.write(f.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    static String header(String cls, String object, String location) {
        StringBuilder sb = new StringBuilder();
        sb.append("/*--------------------------------*- C++ -*----------------------------------*\\\n");
        sb.append("  Written by ARC-SIM CFD (OpenFOAM dictionary format)\n");
        sb.append("\\*---------------------------------------------------------------------------*/\n");
        sb.append("FoamFile\n{\n    version     2.0;\n    format      ascii;\n");
        sb.append("    class       ").append(cls).append(";\n");
        if (location != null) sb.append("    location    \"").append(location).append("\";\n");
        sb.append("    object      ").append(object).append(";\n}\n");
        sb.append("// * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * //\n\n");
        return sb.toString();
    }

    void appendBody(StringBuilder sb, int indent) {
        String pad = "    ".repeat(indent);
        for (Map.Entry<String, Object> e : entries.entrySet()) {
            Object v = e.getValue();
            if (v instanceof FoamDict) {
                sb.append(pad).append(e.getKey()).append("\n").append(pad).append("{\n");
                ((FoamDict) v).appendBody(sb, indent + 1);
                sb.append(pad).append("}\n");
            } else if (e.getKey().startsWith("#")) {
                sb.append(pad).append(e.getKey()).append("\n");
            } else {
                sb.append(pad).append(e.getKey()).append(" ".repeat(Math.max(1, 16 - e.getKey().length())));
                List<?> toks = v instanceof List ? (List<?>) v : List.of(v);
                for (int k = 0; k < toks.size(); k++) {
                    if (k > 0) sb.append(' ');
                    sb.append(format(toks.get(k)));
                }
                sb.append(";\n");
            }
        }
    }

    static String format(Object o) {
        if (o instanceof Double) {
            double d = (Double) o;
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
            return String.format(Locale.ROOT, "%.8g", d).replaceAll("0+(e|$)", "$1").replaceAll("\\.(e|$)", "$1");
        }
        if (o instanceof Integer || o instanceof Long) return String.valueOf(o);
        if (o instanceof List) {
            List<?> l = (List<?>) o;
            boolean dims = !l.isEmpty() && "[".equals(l.get(0));
            StringBuilder sb = new StringBuilder(dims ? "[" : "(");
            for (int k = dims ? 1 : 0; k < l.size(); k++) {
                if (k > (dims ? 1 : 0)) sb.append(' ');
                sb.append(format(l.get(k)));
            }
            return sb.append(dims ? "]" : ")").toString();
        }
        if (o instanceof FoamDict) {
            StringBuilder sb = new StringBuilder("{ ");
            for (Map.Entry<String, Object> e : ((FoamDict) o).entries.entrySet()) {
                sb.append(e.getKey()).append(' ');
                List<?> toks = e.getValue() instanceof List ? (List<?>) e.getValue() : List.of(e.getValue());
                for (Object t : toks) sb.append(format(t)).append(' ');
                sb.append("; ");
            }
            return sb.append('}').toString();
        }
        return String.valueOf(o);
    }

    /** Convenience: an entry value from loose tokens, e.g. v("uniform", vec(50, 0, 0)). */
    public static List<Object> v(Object... tokens) {
        List<Object> l = new ArrayList<>();
        for (Object t : tokens) l.add(t instanceof Integer ? (Object) ((Integer) t).doubleValue() : t);
        return l;
    }

    public static List<Object> vec(double... xs) {
        List<Object> l = new ArrayList<>();
        for (double x : xs) l.add(x);
        return l;
    }

    public static List<Object> dims(int... d) {
        List<Object> l = new ArrayList<>();
        l.add("[");
        for (int x : d) l.add((double) x);
        return l;
    }
}
