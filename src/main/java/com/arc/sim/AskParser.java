package com.arc.sim;

import com.arc.sim.fin.WindTunnel;
import com.arc.sim.lib.DefaultRocket;
import com.arc.sim.lib.Designs;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a prompt into tasks for {@link AskRunner}: splits it into clauses, takes the numbers and names out of each
 * (winds, motors, heights, times, parachutes, nickels, launch time, fins) and lets {@link AskModel} say which task the
 * rest means. Later clauses keep what earlier ones said unless they say otherwise.
 */
final class AskParser {

    private static final double MPH = 0.44704;
    static final int MAX_TASKS = 12;
    private static final String UNKNOWN = "?";

    private AskParser() {
    }

    /** What a clause gave; null or empty = not said. */
    static final class Slots {
        List<String> motors = new ArrayList<>();
        Double delayS, targetFt, timeMinS, timeMaxS, eggG, noseG, tempC, fanPct;
        List<Double> windsMs = new ArrayList<>(), chutesIn = new ArrayList<>(), finMm = new ArrayList<>();
        List<WindTunnel.Section> sections = new ArrayList<>();
        Integer hour;
        String rocket;
        /** Today's weather; tomorrow's isn't something it can fly. */
        boolean live, perfect;

        /** Fills what this clause left out from an earlier one. */
        void inherit(Slots o) {
            if (motors.isEmpty()) {
                motors = new ArrayList<>(o.motors);
                if (delayS == null) delayS = o.delayS;
            }
            if (windsMs.isEmpty() && !live) {
                windsMs = new ArrayList<>(o.windsMs);
                live = o.live;
            }
            if (chutesIn.isEmpty()) chutesIn = new ArrayList<>(o.chutesIn);
            if (finMm.isEmpty()) finMm = new ArrayList<>(o.finMm);
            if (sections.isEmpty()) sections = new ArrayList<>(o.sections);
            if (targetFt == null) targetFt = o.targetFt;
            if (timeMinS == null) {
                timeMinS = o.timeMinS;
                timeMaxS = o.timeMaxS;
            }
            if (eggG == null) eggG = o.eggG;
            if (noseG == null) noseG = o.noseG;
            if (tempC == null) tempC = o.tempC;
            if (hour == null) hour = o.hour;
            if (rocket == null) rocket = o.rocket;
        }

        boolean any() {
            return !motors.isEmpty() || !windsMs.isEmpty() || !chutesIn.isEmpty() || !finMm.isEmpty() || !sections.isEmpty() || live
                    || targetFt != null || timeMinS != null || eggG != null || noseG != null || hour != null || fanPct != null || delayS != null;
        }

        ArcScore.Targets targets() {
            ArcScore.Targets a = ArcScore.Targets.arc2027();
            return new ArcScore.Targets(targetFt == null ? a.targetFt() : targetFt, timeMinS == null ? a.timeMinS() : timeMinS, timeMaxS == null ? a.timeMaxS() : timeMaxS);
        }

        Slots copy() {
            Slots s = new Slots();
            s.inherit(this);
            s.fanPct = fanPct;
            s.perfect = perfect;
            return s;
        }
    }

    static final class Task {
        final String kind;
        final Slots s;
        /** Uses the rocket an earlier task in the list saved. */
        boolean fromEarlier;

        Task(String kind, Slots s) {
            this.kind = kind;
            this.s = s;
        }

        private String on() {
            String r = fromEarlier ? "the rocket from the step before" : s.rocket == null ? "the rocket" : s.rocket;
            if (!s.motors.isEmpty()) r += " on the " + String.join(", ", s.motors) + (s.delayS == null ? "" : String.format(Locale.ROOT, "-%.0f", s.delayS));
            if (!s.chutesIn.isEmpty()) r += String.format(Locale.ROOT, ", %s in chute", numbers(s.chutesIn, 1));
            if (s.noseG != null) r += String.format(Locale.ROOT, ", %.0f g ballast (%.0f nickels)", s.noseG, s.noseG / 5);
            if (s.eggG != null) r += String.format(Locale.ROOT, ", %.0f g eggs", s.eggG);
            if (s.tempC != null) r += String.format(Locale.ROOT, ", %.0f F", s.tempC * 1.8 + 32);
            return r;
        }

        private String wind() {
            return s.live ? "today's weather" : s.windsMs.isEmpty() ? "a typical late-March day" + at() : numbers(s.windsMs, MPH) + " mph wind";
        }

        private String at() {
            return s.hour == null ? "" : " at " + LateMarch.clock(LateMarch.hour(s.hour));
        }

        private String target(boolean time) {
            ArcScore.Targets t = s.targets();
            return String.format(Locale.ROOT, "%.0f ft", t.targetFt()) + (time ? String.format(Locale.ROOT, " and %.0f to %.0f s", t.timeMinS(), t.timeMaxS()) : "");
        }

        private String fin() {
            return (s.sections.isEmpty() ? WindTunnel.Section.DOUBLE_WEDGE : s.sections.get(0)).label + ", " + Math.round(s.finMm.isEmpty() ? 30 : s.finMm.get(0)) + " mm";
        }

        /** One line saying what will be run, with the values it will use. */
        String text() {
            return switch (kind) {
                case "setup" -> "Find the best setup for " + (fromEarlier ? "the rocket from the step before" : s.rocket == null ? "the rocket" : s.rocket) + ": "
                        + (s.motors.isEmpty() ? "the motors in its file" : String.join(", ", s.motors)) + ", chutes "
                        + (s.chutesIn.isEmpty() ? "15, 18, 20, 24" : numbers(s.chutesIn, 1)) + " in, for " + target(true) + ", late March" + at();
                case "hours" -> "Find the best hour to fly " + on() + " in late March, for " + target(true);
                case "days" -> "Fly " + on() + " on every late-March day on file" + at() + ", scored for " + target(true);
                case "fly" -> "Fly " + on() + " in " + wind() + " (12 flights)";
                case "ballast" -> "Solve the ballast of " + on() + " for " + target(false) + " in " + wind();
                case "card" -> "Make the windy-day card for " + on() + ", 0 to 20 mph, for " + target(true);
                case "motors" -> "Compare every ARC-legal motor that fits " + on() + " in " + wind();
                case "design" -> "Design Solver on " + on() + ": ballast, fins and chute hole for " + target(true) + " in " + (s.windsMs.isEmpty() && !s.live ? "late March" + at() : wind());
                case "weather" -> "Weather-Driven Design on " + on() + " for " + target(true) + " in " + (s.windsMs.isEmpty() && !s.live ? "late March" + at() : wind());
                case "safety" -> "Safety check of " + on() + " in " + wind();
                case "parts" -> "Export the printable parts of " + on() + " (STL and OBJ)";
                case "tunnel" -> "Wind tunnel (simulated): " + fin() + " at " + String.format(Locale.ROOT, "%.0f%% fan (%.1f m/s)", fan(), WindTunnel.speed(fan())) + ", up and down";
                case "fins" -> "Wind tunnel (simulated): all 20 fins, 80 sweeps";
                case "speeds" -> "Wind tunnel (simulated): " + fin() + " at 55, 70, 85 and 100% fan";
                case "sweep" -> "Full Factorial Sweep of " + on() + " at SPAAR, quick grid (675 conditions)";
                default -> kind;
            };
        }

        double fan() {
            return s.fanPct != null ? s.fanPct : s.windsMs.isEmpty() ? 100 : WindTunnel.fanFor(s.windsMs.get(0));
        }

        boolean tunnelTask() {
            return kind.equals("tunnel") || kind.equals("fins") || kind.equals("speeds");
        }

        boolean savesRocket() {
            return kind.equals("setup") || kind.equals("design") || kind.equals("weather");
        }
    }

    private static final java.util.Map<String, String> NAMES = java.util.Map.ofEntries(java.util.Map.entry("setup", "\"find the best setup\""), java.util.Map.entry("hours", "\"best hour to fly\""),
            java.util.Map.entry("days", "\"how does it do in late March\""), java.util.Map.entry("fly", "\"fly it at 10 mph\""), java.util.Map.entry("ballast", "\"how many nickels for 10 mph\""),
            java.util.Map.entry("card", "\"make the windy-day card\""), java.util.Map.entry("motors", "\"compare all motors\""), java.util.Map.entry("design", "\"solve the fins for 800 ft\""),
            java.util.Map.entry("weather", "\"weather-driven design\""), java.util.Map.entry("safety", "\"run the safety check\""), java.util.Map.entry("parts", "\"export the parts\""),
            java.util.Map.entry("tunnel", "\"run the wind tunnel\""), java.util.Map.entry("fins", "\"test all 20 fins\""), java.util.Map.entry("speeds", "\"speed test in the tunnel\""),
            java.util.Map.entry("sweep", "\"run the quick sweep\""));

    static final class Plan {
        final List<Task> tasks = new ArrayList<>();
        /** Clauses it couldn't place, and anything it left out. */
        final List<String> notes = new ArrayList<>();
        boolean help;
    }

    // ------------------------------------------------------------------ clauses

    private static final String VERB = "(?:run|fly|launch|simulate|find|make|test|check|compare|export|solve|design|sweep|show|give|get|do|tell|optimi[sz]e|pick|rank|save|predict|what|how|which|when|is|does)";
    private static final Pattern SPLIT = Pattern.compile("(?i)\\s*(?:;|\\n|[.?!](?=\\s|$)|,?\\s*\\b(?:and then|then|after that|afterwards)\\b,?|(?:,\\s*and|,|\\band|&)\\s+(?:also\\s+)?(?=" + VERB + "\\b))\\s*");

    /** A number, or a name with one in it like a motor, that nothing below claimed. */
    private static final Pattern UNREAD = Pattern.compile("(?i)\\b[a-z]{0,3}\\d[\\w.]*\\b");
    private static final Pattern LATER = Pattern.compile("(?i)\\b(tomorrow|next (week|weekend|saturday|sunday)|forecast)\\b");

    static Plan parse(String prompt) {
        Plan plan = new Plan();
        AskModel model = AskModel.get();
        Task last = null;
        Slots context = null;
        int lastFrom = 0;
        boolean lastGave = false;
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<String> clauses = java.util.Arrays.stream(SPLIT.split(prompt.trim())).filter(c -> !c.isBlank()).toList();
        for (int i = 0; i < clauses.size(); i++) {
            String clause = clauses.get(i);
            Slots s = new Slots();
            String marked = extract(clause, s);
            if (s.rocket != null && s.rocket.startsWith(UNKNOWN)) {
                plan.notes.add("There is no design called " + s.rocket.substring(1) + ", so I left out \"" + clause.trim() + "\".");
                continue;
            }
            if (LATER.matcher(clause).find()) {
                plan.notes.add("I left out \"" + clause.trim() + "\": I can fly today's weather or a wind you give, not a forecast. Launch Day and Weather-Driven Design have those.");
                continue;
            }
            Matcher odd = UNREAD.matcher(marked.replaceAll("(?i)\\b(?:20 (?:different )?fins|\\d+ flights?|3-?d)\\b", " "));
            if (odd.find()) {
                boolean name = Character.isLetter(odd.group().charAt(0));
                plan.notes.add("I don't know what \"" + odd.group() + "\" is" + (name ? ", so I left out \"" + clause.trim() + "\"." : ", so I didn't use it."));
                if (name) continue;
            }
            String kind;
            if (s.any() && nothingElse(marked)) {
                // Only values: more of the same task, or the setting for the next one.
                if (last == null && i + 1 < clauses.size()) {
                    if (context != null) s.inherit(context);
                    context = s;
                    continue;
                }
                kind = last != null ? last.kind : s.motors.size() > 1 ? "setup" : !s.sections.isEmpty() || !s.finMm.isEmpty() ? "tunnel" : "fly";
            } else {
                AskModel.Guess g = model.guess(marked);
                kind = g.task();
                if (!g.sure() || kind.equals(AskModel.NONE)) {
                    String near = kind.equals(AskModel.NONE) || kind.equals("help") || g.share() < 0.25 || g.known() < 0.3 ? "" : " If you meant " + NAMES.get(kind) + ", say it another way.";
                    plan.notes.add("I didn't understand \"" + clause.trim() + "\", so I left it out." + near);
                    continue;
                }
            }
            if (kind.equals("help")) {
                plan.help = true;
                continue;
            }
            // Motors in a wind you give are a flight on each; without one, a setup search over the March days.
            boolean wind = !s.windsMs.isEmpty() || s.live;
            if (kind.equals("motors") && !s.motors.isEmpty() || kind.equals("setup") && s.motors.size() > 1 && wind) kind = wind ? "fly" : "setup";
            if (kind.equals("setup") && wind) plan.notes.add("The setup search uses every late-March day on file, not the wind you gave.");
            if (kind.equals("tunnel") && s.sections.size() > 3) kind = "fins";
            Task t = new Task(kind, s);
            if (last != null) {
                Slots own = s.copy();
                if (last.tunnelTask() == t.tunnelTask()) s.inherit(last.s);
                if (!t.tunnelTask() && own.rocket == null && (last.savesRocket() || last.fromEarlier)) {
                    t.fromEarlier = true;
                    // The saved rocket already carries what the search settled.
                    s.motors = own.motors;
                    s.delayS = own.delayS;
                    s.chutesIn = own.chutesIn;
                    s.noseG = own.noseG;
                    s.eggG = own.eggG;
                }
                // "How high does it go and how long does it fly at 10 mph" is one flight.
                if (last.kind.equals(kind) && !lastGave && !t.fromEarlier) plan.tasks.subList(lastFrom, plan.tasks.size()).clear();
            } else if (context != null) {
                s.inherit(context);
            }
            lastFrom = plan.tasks.size();
            lastGave = s.any();
            for (Task one : spread(t)) if (seen.add(one.text())) plan.tasks.add(one);
            last = t;
        }
        if (plan.tasks.size() > MAX_TASKS) {
            plan.notes.add("That makes " + plan.tasks.size() + " tasks; I kept the first " + MAX_TASKS + ".");
            plan.tasks.subList(MAX_TASKS, plan.tasks.size()).clear();
        }
        return plan;
    }

    /** Whether a clause has nothing in it but values and small words. */
    private static boolean nothingElse(String marked) {
        for (String t : AskModel.tokens(marked)) {
            if (!t.startsWith("qq") && !Pattern.matches("a|an|the|and|or|at|with|in|on|for|try|now|again|it|do|about|v|vs|target|goal|aim|hit|wind|both|same|use|us|say|like", t)) return false;
        }
        return true;
    }

    /** A task given several winds, motors, chutes or fins, one for each. Only the setup search takes several at once. */
    private static List<Task> spread(Task t) {
        List<Task> out = new ArrayList<>(List.of(t));
        if (t.kind.equals("setup")) return out;
        if (!t.tunnelTask()) {
            out = each(out, x -> x.s.motors, (x, v) -> x.motors = new ArrayList<>(List.of(v)));
            out = each(out, x -> x.s.chutesIn, (x, v) -> x.chutesIn = new ArrayList<>(List.of(v)));
            if (!t.kind.equals("hours") && !t.kind.equals("days") && !t.kind.equals("card") && !t.kind.equals("parts")) out = each(out, x -> x.s.windsMs, (x, v) -> x.windsMs = new ArrayList<>(List.of(v)));
        } else if (!t.kind.equals("fins")) {
            out = each(out, x -> x.s.sections, (x, v) -> x.sections = new ArrayList<>(List.of(v)));
            out = each(out, x -> x.s.finMm, (x, v) -> x.finMm = new ArrayList<>(List.of(v)));
            if (t.kind.equals("tunnel")) out = each(out, x -> x.s.windsMs, (x, v) -> x.windsMs = new ArrayList<>(List.of(v)));
        }
        return out;
    }

    private static <T> List<Task> each(List<Task> in, Function<Task, List<T>> of, java.util.function.BiConsumer<Slots, T> set) {
        List<Task> out = new ArrayList<>();
        for (Task t : in) {
            if (of.apply(t).size() < 2) {
                out.add(t);
                continue;
            }
            for (T v : of.apply(t)) {
                Slots s = t.s.copy();
                set.accept(s, v);
                Task one = new Task(t.kind, s);
                one.fromEarlier = t.fromEarlier;
                out.add(one);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ numbers and names

    private static final String N = "\\d+(?:\\.\\d+)?", LIST = "(" + N + "(?:\\s*(?:,\\s*and|,\\s*or|,|and|or|to|vs\\.?|&|/|-)\\s*" + N + ")*)";

    private static Pattern p(String s) {
        return Pattern.compile("(?i)" + s);
    }

    private static final Pattern WIND = p(LIST + "\\s*(mph|miles? (?:per|an) hour|m/s|mps|meters? per second|km/?h|kph|knots?|kts?)\\b");
    private static final Pattern CALM = p("\\b(?:no wind|zero wind|calm(?: air| day)?|still air)\\b");
    private static final Pattern MOTOR = p("\\b(?:(aerotech|estes|quest|cesaroni|cti|klima)\\s+)?((?:[de]\\d{1,3}|[fg]\\d{2,3})(?:[a-z]{1,2})?)(?:\\s*-\\s*(\\d{1,2}))?\\b(?!\\s*mm)");
    /** "42T" and "20W", as they get said. */
    private static final Pattern SHORT_MOTOR = p("\\b(\\d{2}(?:T|W))(?:-(\\d{1,2}))?\\b");
    private static final Pattern FEET = p("\\b(\\d{2,4})\\s*(?:ft|feet|foot)\\b"), METRES = p("\\b(\\d{2,3})\\s*(?:m|meters?|metres?)\\b(?!\\s*/|\\s+per)");
    private static final Pattern WINDOW = p("\\b(" + N + ")\\s*(?:to|-|and)\\s*(" + N + ")\\s*(?:s|secs?|seconds?)\\b"), SECONDS = p("\\b(" + N + ")\\s*(?:s|secs?|seconds?)\\b");
    private static final Pattern DELAY = p("\\b(\\d{1,2})\\s*(?:s|secs?|seconds?)?\\s*delay\\b");
    private static final Pattern CHUTE = p(LIST + "\\s*(?:-?\\s*in(?:ch(?:es)?)?\\b|\"|'')");
    private static final Pattern EGG = p("\\b(\\d{2}(?:\\.\\d+)?)\\s*(?:g|grams?)\\s+eggs?\\b|\\beggs?\\s*(?:at|of|are|is|weigh(?:ing)?|:)?\\s*(\\d{2}(?:\\.\\d+)?)\\s*(?:g|grams?)\\b");
    private static final Pattern NICKELS = p("\\b(\\d{1,2})\\s*(?:nickels?|coins?)\\b");
    private static final Pattern GRAMS = p("\\b(\\d{1,3}(?:\\.\\d+)?)\\s*(?:g|grams?)\\b(?:\\s*(?:of)?\\s*(?:ballast|nose ?weight|weight|in the nose))?");
    private static final Pattern CLOCK = p("\\b(\\d{1,2})(?::([0-5]\\d))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)(?!\\w)|\\b(noon)\\b");
    private static final Pattern FIN_MM = p(LIST + "\\s*-?\\s*mm\\b");
    private static final Pattern FAN = p("\\b(\\d{2,3})\\s*(?:%|percent)(?:\\s*fan)?");
    private static final Pattern TEMP = p("(-?\\b\\d{1,3})\\s*(?:°|deg(?:rees)?)?\\s*(f|c|fahrenheit|celsius)\\b");
    private static final Pattern NACA = p("\\bnaca\\s*-?(00(?:06|12))\\b|\\b(00(?:06|12))\\b"), WEDGE = p("\\b(?:double )?wedge\\b|\\bdiamond\\b"), PLATE = p("\\bflat ?plates?\\b");
    private static final Pattern ROCKET = p("\\b(?:cswarc)?\\s?mod\\s?-?(\\d[a-e])(?:[- ]?(cad))?\\b");
    private static final Pattern LIVE = p("\\b(?:today'?s?|right now|current(?:ly)?|live|this) (?:weather|wind|conditions)\\b|\\btoday\\b|\\bright now\\b");
    private static final Pattern PERFECT = p("\\b(?:perfect|ideal|noise-?free|no noise)\\b(?: bench)?");

    /** The clause with every number and name replaced by a marker word, as the model reads it. */
    static String mark(String clause) {
        return extract(clause, new Slots());
    }

    static String extract(String clause, Slots s) {
        String t = " " + clause.replace('’', '\'').replace('–', '-') + " ";
        t = take(t, ROCKET, " qqrocket ", m -> s.rocket = rocketId(m));
        t = take(t, NACA, " qqsection ", m -> add(s.sections, (m.group(1) == null ? m.group(2) : m.group(1)).equals("0012") ? WindTunnel.Section.NACA0012 : WindTunnel.Section.NACA0006));
        t = take(t, WEDGE, " qqsection ", m -> add(s.sections, WindTunnel.Section.DOUBLE_WEDGE));
        t = take(t, PLATE, " qqsection ", m -> add(s.sections, WindTunnel.Section.FLAT_PLATE));
        t = take(t, WIND, " qqwind ", m -> {
            String u = m.group(2).toLowerCase(Locale.ROOT);
            double k = u.startsWith("mph") || u.startsWith("mile") ? MPH : u.startsWith("k") && (u.contains("h")) ? 1 / 3.6 : u.startsWith("k") ? 0.514444 : 1;
            for (double v : list(m.group(1), 5)) if (v * k <= 45) add(s.windsMs, v * k);
        });
        t = take(t, CALM, " qqwind ", m -> add(s.windsMs, 0.0));
        t = take(t, EGG, " qqegg ", m -> s.eggG = Double.parseDouble(m.group(1) == null ? m.group(2) : m.group(1)));
        t = take(t, DELAY, " qqdelay ", m -> s.delayS = Double.parseDouble(m.group(1)));
        t = take(t, MOTOR, " qqmotor ", m -> {
            add(s.motors, (m.group(1) == null ? "" : maker(m.group(1)) + " ") + m.group(2).toUpperCase(Locale.ROOT));
            if (m.group(3) != null) s.delayS = Double.parseDouble(m.group(3));
        });
        t = take(t, SHORT_MOTOR, " qqmotor ", m -> {
            add(s.motors, "F" + m.group(1).toUpperCase(Locale.ROOT));
            if (m.group(2) != null) s.delayS = Double.parseDouble(m.group(2));
        });
        t = take(t, CLOCK, " qqhour ", m -> {
            if (m.group(4) != null) s.hour = 12;
            else {
                int h = Integer.parseInt(m.group(1)) % 12 + (m.group(3).toLowerCase(Locale.ROOT).startsWith("p") ? 12 : 0);
                s.hour = m.group(2) != null && Integer.parseInt(m.group(2)) >= 30 ? h + 1 : h;
            }
        });
        t = take(t, FIN_MM, " qqmm ", m -> {
            for (double v : list(m.group(1), 5)) if (v >= WindTunnel.MIN_HEIGHT && v <= WindTunnel.MAX_HEIGHT) add(s.finMm, v);
        });
        t = take(t, CHUTE, " qqchute ", m -> {
            for (double v : list(m.group(1), 0)) if (v >= 4 && v <= 60) add(s.chutesIn, v);
        });
        t = take(t, FEET, " qqheight ", m -> s.targetFt = Double.parseDouble(m.group(1)));
        t = take(t, METRES, " qqheight ", m -> s.targetFt = Double.parseDouble(m.group(1)) / ArcScore.FT);
        t = take(t, WINDOW, " qqtime ", m -> {
            double a = Double.parseDouble(m.group(1)), b = Double.parseDouble(m.group(2));
            s.timeMinS = Math.min(a, b);
            s.timeMaxS = Math.max(a, b);
        });
        t = take(t, SECONDS, " qqtime ", m -> {
            s.timeMinS = Double.parseDouble(m.group(1)) - 1.5;
            s.timeMaxS = s.timeMinS + 3;
        });
        t = take(t, NICKELS, " qqnickel ", m -> s.noseG = 5 * Double.parseDouble(m.group(1)));
        t = take(t, GRAMS, " qqnickel ", m -> s.noseG = Double.parseDouble(m.group(1)));
        t = take(t, FAN, " qqfan ", m -> s.fanPct = Math.max(40, Math.min(100, Double.parseDouble(m.group(1)))));
        t = take(t, TEMP, " qqtemp ", m -> {
            double v = Double.parseDouble(m.group(1));
            s.tempC = m.group(2).toLowerCase(Locale.ROOT).startsWith("f") ? (v - 32) / 1.8 : v;
        });
        t = take(t, LIVE, " qqtoday ", m -> s.live = true);
        t = take(t, PERFECT, " ", m -> s.perfect = true);
        if (!s.windsMs.isEmpty()) s.live = false;
        return t;
    }

    private static String take(String t, Pattern p, String marker, java.util.function.Consumer<MatchResult> each) {
        Matcher m = p.matcher(t);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            each.accept(m.toMatchResult());
            m.appendReplacement(out, Matcher.quoteReplacement(marker));
        }
        return m.appendTail(out).toString();
    }

    private static <T> void add(List<T> l, T v) {
        if (!l.contains(v)) l.add(v);
    }

    /** "5, 10 and 15"; "0 to 20" goes up in steps of {@code step} when that gives six values or fewer (0 = no steps). */
    static List<Double> list(String text, double step) {
        List<Double> v = new ArrayList<>();
        Matcher m = Pattern.compile(N).matcher(text);
        while (m.find()) v.add(Double.parseDouble(m.group()));
        if (step > 0 && v.size() == 2 && text.matches("(?i).*\\d\\s*(to|-)\\s*\\d.*") && v.get(1) > v.get(0)) {
            double a = v.get(0), b = v.get(1);
            int n = (int) Math.round((b - a) / step);
            if (n >= 1 && n <= 5 && Math.abs(n * step - (b - a)) < 1e-9) {
                v.clear();
                for (int i = 0; i <= n; i++) v.add(a + i * step);
            }
        }
        return v;
    }

    private static String maker(String m) {
        return switch (m.toLowerCase(Locale.ROOT)) {
            case "aerotech" -> "AeroTech";
            case "estes" -> "Estes";
            case "quest" -> "Quest";
            case "klima" -> "Klima";
            default -> "Cesaroni";
        };
    }

    /** "mod 3c" is the default rocket when that is the current build of it; else the bundled design of that name. */
    private static String rocketId(MatchResult m) {
        String def = DefaultRocket.ID;
        String id = "MOD" + m.group(1).toUpperCase(Locale.ROOT) + (m.group(2) == null ? "" : "-CAD");
        if (def.toUpperCase(Locale.ROOT).startsWith(id)) return def;
        for (Designs.Design d : Designs.all()) if (d.id.equalsIgnoreCase(id)) return d.id;
        for (Designs.Design d : Designs.all()) if (d.id.toUpperCase(Locale.ROOT).startsWith(id)) return d.id;
        return UNKNOWN + id;
    }

    static String numbers(List<Double> v, double unit) {
        List<String> out = new ArrayList<>();
        for (double x : v) {
            double y = Math.round(x / unit * 10) / 10.0;
            out.add(y == Math.rint(y) ? String.valueOf((long) y) : String.valueOf(y));
        }
        return String.join(", ", out);
    }
}
