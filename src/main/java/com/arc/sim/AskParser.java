package com.arc.sim;

import com.arc.sim.fin.WindTunnel;
import com.arc.sim.lib.DefaultRocket;
import com.arc.sim.lib.Designs;
import com.arc.sim.lib.Filament;
import com.arc.sim.lib.Library;
import com.arc.sim.lib.PrintProfile;

import java.io.File;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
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
    /** Today, for dates; tests set their own. */
    static java.time.Clock clock = java.time.Clock.systemDefaultZone();

    private AskParser() {
    }

    /** What a clause gave; null or empty = not said. */
    static final class Slots {
        List<String> motors = new ArrayList<>();
        Double delayS, targetFt, timeMinS, timeMaxS, eggG, noseG, tempC, fanPct;
        List<Double> windsMs = new ArrayList<>(), chutesIn = new ArrayList<>(), finMm = new ArrayList<>();
        List<WindTunnel.Section> sections = new ArrayList<>();
        /** Ballast to add to what is there, or take out (negative). */
        Double moreG;
        Integer hour;
        String rocket;
        /** Every rocket named, when it is more than one. */
        List<String> rockets = new ArrayList<>();
        LaunchSite site;
        LocalDate date;
        PrintProfile print;
        /** What a question about a flight is after, to answer that first: reach, window, drift, land, eggs, time, speed, rail. */
        String focus;
        /** The weather right now. */
        boolean live, perfect;
        /** "That one", "the winner": the rocket the last search saved. */
        boolean savedOne;

        /** Fills what this clause left out from an earlier one. */
        void inherit(Slots o) {
            if (motors.isEmpty()) {
                motors = new ArrayList<>(o.motors);
                if (delayS == null) delayS = o.delayS;
            }
            // A new day or place brings its own wind; a new wind can still blow on the same day.
            if (windsMs.isEmpty() && !live && date == null) windsMs = new ArrayList<>(o.windsMs);
            if (date == null && !live) {
                date = o.date;
                live = o.live;
            }
            if (site == null) site = o.site;
            if (print == null) print = o.print;
            if (chutesIn.isEmpty()) chutesIn = new ArrayList<>(o.chutesIn);
            if (finMm.isEmpty()) finMm = new ArrayList<>(o.finMm);
            if (sections.isEmpty()) sections = new ArrayList<>(o.sections);
            if (targetFt == null) targetFt = o.targetFt;
            if (timeMinS == null) {
                timeMinS = o.timeMinS;
                timeMaxS = o.timeMaxS;
            }
            if (eggG == null) eggG = o.eggG;
            if (noseG == null && moreG == null) {
                noseG = o.noseG;
                moreG = o.moreG;
            }
            if (tempC == null) tempC = o.tempC;
            if (hour == null) hour = o.hour;
            if (rocket == null) {
                rocket = o.rocket;
                rockets = new ArrayList<>(o.rockets);
            }
        }

        boolean any() {
            return site != null || date != null || print != null || rocket != null || savedOne || !motors.isEmpty() || !windsMs.isEmpty() || !chutesIn.isEmpty() || !finMm.isEmpty() || !sections.isEmpty() || live
                    || targetFt != null || timeMinS != null || eggG != null || noseG != null || moreG != null || hour != null || fanPct != null || delayS != null;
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
            s.focus = focus;
            s.savedOne = savedOne;
            return s;
        }
    }

    /** What was asked last in this conversation, so "what about 15 mph?" has something to change. */
    static final class Memory {
        Task last;
        /** The last thing asked that wasn't about the weather: asking about Saturday doesn't move the next flight there. */
        private Task run;
        /** The rocket the last search saved. */
        volatile File saved;
        /** What it asked "did you mean" about, for a yes. */
        private String offered;
        private Slots offeredWith;

        /** A copy to go back to when a prompt turns out not to run. */
        Memory copy() {
            Memory m = new Memory();
            m.back(this);
            return m;
        }

        /** Drops a "did you mean" that wasn't asked after all. */
        void unask() {
            offered = null;
        }

        /** Asks whether to run {@code kind} on what was run last; the next yes does. */
        void offer(String kind) {
            offered = kind;
            offeredWith = new Slots();
        }

        void back(Memory m) {
            last = m.last;
            run = m.run;
            saved = m.saved;
            offered = m.offered;
            offeredWith = m.offeredWith;
        }

        void clear() {
            offered = null;
            run = null;
            last = null;
            saved = null;
        }

        /** Keeps the last task, without the values it was given several of: which one is meant next isn't known. */
        void keep(List<Task> tasks) {
            if (tasks.isEmpty()) return;
            Task t = tasks.get(tasks.size() - 1);
            Slots s = t.s.copy(), first = tasks.get(0).s;
            boolean same = tasks.size() > 1 && tasks.get(0).kind.equals(t.kind);
            if (same && !first.motors.equals(s.motors)) {
                s.motors.clear();
                s.delayS = null;
            }
            if (same && !first.windsMs.equals(s.windsMs)) s.windsMs.clear();
            if (same && !first.chutesIn.equals(s.chutesIn)) s.chutesIn.clear();
            if (same && !first.finMm.equals(s.finMm)) s.finMm.clear();
            if (same && !first.sections.equals(s.sections)) s.sections.clear();
            if (same && !java.util.Objects.equals(first.rocket, s.rocket)) s.rocket = null;
            s.rockets.clear();
            last = new Task(t.kind, s);
            last.fromEarlier = t.fromEarlier;
            if (!t.kind.equals("wx")) run = last;
        }
    }

    static final class Task {
        final String kind;
        final Slots s;
        /** Over in a second or two, so it runs beside a longer job instead of after it. */
        boolean quick() {
            return List.of("wx", "info", "drag", "loads", "wobble", "safety").contains(kind);
        }

        /** Uses the rocket an earlier task in the list saved. */
        boolean fromEarlier;

        Task(String kind, Slots s) {
            this.kind = kind;
            this.s = s;
        }

        private String on() {
            String r = fromEarlier ? "the rocket saved before" : s.rocket == null ? "the rocket" : s.rocket;
            if (!s.motors.isEmpty()) r += " on the " + String.join(", ", s.motors) + (s.delayS == null ? "" : String.format(Locale.ROOT, "-%.0f", s.delayS));
            if (!s.chutesIn.isEmpty()) r += String.format(Locale.ROOT, ", %s in chute", numbers(s.chutesIn, 1));
            if (s.noseG != null) r += String.format(Locale.ROOT, ", %.0f g ballast (%.0f nickels)", s.noseG, s.noseG / 5);
            if (s.moreG != null) r += String.format(Locale.ROOT, ", %.0f nickels %s", Math.abs(s.moreG) / 5, s.moreG > 0 ? "added" : "taken out");
            if (s.eggG != null) r += String.format(Locale.ROOT, ", %.0f g eggs", s.eggG);
            if (s.print != null) r += ", in " + s.print.name;
            if (s.tempC != null) r += String.format(Locale.ROOT, ", %.0f F", s.tempC * 1.8 + 32);
            return r;
        }

        private String wind() {
            String place = s.site == null ? "" : " at " + s.site.label;
            if (s.live) return (s.windsMs.isEmpty() ? "the weather now" : numbers(s.windsMs, MPH) + " mph wind now") + place;
            if (s.date != null) return (s.windsMs.isEmpty() ? "the weather" : numbers(s.windsMs, MPH) + " mph wind") + place + " on " + day(s.date) + ", " + LateMarch.clock(s.hour == null ? LateMarch.HOUR : s.hour);
            return (s.windsMs.isEmpty() ? "a typical late-March day" + at() : numbers(s.windsMs, MPH) + " mph wind") + place;
        }

        private String at() {
            return s.hour == null ? "" : " at " + LateMarch.clock(LateMarch.hour(s.hour));
        }

        private boolean march() {
            return s.windsMs.isEmpty() && !s.live && s.date == null;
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
                case "setup" -> "Find the best setup for " + (fromEarlier ? "the rocket saved before" : s.rocket == null ? "the rocket" : s.rocket) + ": "
                        + (s.motors.isEmpty() ? "the motors in its file" : String.join(", ", s.motors)) + ", chutes "
                        + (s.chutesIn.isEmpty() ? "15, 18, 20, 24" : numbers(s.chutesIn, 1)) + " in, for " + target(true) + ", late March" + at();
                case "hours" -> "Find the best hour to fly " + on() + " in late March, for " + target(true);
                case "days" -> "Fly " + on() + " on every late-March day on file" + at() + ", scored for " + target(true);
                case "fly" -> "Fly " + on() + " in " + wind() + " (12 flights)";
                case "ballast" -> "Solve the ballast of " + on() + " for " + target(false) + " in " + wind();
                case "card" -> "Make the windy-day card for " + on() + ", 0 to 20 mph, for " + target(true);
                case "motors" -> "Compare every ARC-legal motor that fits " + on() + " in " + wind();
                case "design" -> "Design Solver on " + on() + ": ballast, fins and chute hole for " + target(true) + " in " + (march() ? "late March" + at() : wind());
                case "weather" -> "Weather-Driven Design on " + on() + " for " + target(true) + " in " + (march() ? "late March" + at() : wind());
                case "safety" -> "Safety check of " + on() + " in " + wind();
                case "parts" -> "Export the printable parts of " + on() + " (STL and OBJ)";
                case "tunnel" -> "Wind tunnel (simulated): " + fin() + " at " + String.format(Locale.ROOT, "%.0f%% fan (%.1f m/s)", fan(), WindTunnel.speed(fan())) + ", up and down";
                case "fins" -> "Wind tunnel (simulated): all 20 fins, 80 sweeps";
                case "speeds" -> "Wind tunnel (simulated): " + fin() + " at 55, 70, 85 and 100% fan";
                case "sweep" -> "Full Factorial Sweep of " + on() + " at SPAAR, quick grid (675 conditions)";
                case "wx" -> "Look up " + wind();
                case "info" -> "Look at " + on();
                case "drag" -> "Drag of " + on() + " (fast CFD)";
                case "loads" -> "Structural loads on " + on() + " in " + wind();
                case "wobble" -> "Dynamic stability of " + on() + " in " + wind();
                case "standing" -> "Where it stands: " + on() + " on every late-March day on file, and the safety check";
                case "air" -> "Fly " + on() + " at 35, 55 and 75 F in " + wind();
                default -> kind;
            };
        }

        /** A place or a day was asked for, so the answer should also say how to set the rocket up for it. */
        boolean rundown() {
            return kind.equals("fly") && s.windsMs.size() < 2 && (s.date != null || s.live);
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
            java.util.Map.entry("sweep", "\"run the quick sweep\""), java.util.Map.entry("wx", "\"what's the weather saturday at MDRA\""), java.util.Map.entry("info", "\"what does it weigh\""),
            java.util.Map.entry("standing", "\"where do we stand\""), java.util.Map.entry("read", "\"what do the results mean\""), java.util.Map.entry("points", "\"what does 820 ft and 41 seconds score\""), java.util.Map.entry("drag", "\"what's its drag\""), java.util.Map.entry("loads", "\"how strong is it\""),
            java.util.Map.entry("wobble", "\"how much does it wobble\""), java.util.Map.entry("air", "\"compare cold and warm air\""), java.util.Map.entry("tab", "\"open the CFD tab\""));

    static final class Plan {
        final List<Task> tasks = new ArrayList<>();
        /** Clauses it couldn't place, and anything it left out. */
        final List<String> notes = new ArrayList<>();
        /** Answers that need nothing run: rocket questions, small talk, a score. */
        final List<String> said = new ArrayList<>();
        boolean help, quiet, talk, repeat, clear, cancel, status, verdict, why;
        /** Something in it wasn't a task, a question it has an answer to or small talk it knows: chat, if anything. */
        boolean chat;
        /** Talk about the last answer: read, fix, explain, sure, recap, react. */
        final LinkedHashSet<String> about = new LinkedHashSet<>();
        /** Which tab's result that is about, as the kind of {@link Finding}; null = the last one, "all" = every one there is. */
        String topic;
        /** How sure the "did you mean" was; NaN = it didn't ask. */
        double offered = Double.NaN;
        /** Title of a tab to open. */
        String open;
    }

    // ------------------------------------------------------------------ clauses

    private static final String VERB = "(?:run|fly|launch|simulate|find|make|test|check|compare|export|solve|design|sweep|show|give|get|do|tell|optimi[sz]e|pick|rank|save|predict|what|how|which|when|is|does)";
    private static final Pattern SPLIT = Pattern.compile("(?i)\\s*(?:;|\\n|[.?!](?=\\s|$)|,?\\s*\\b(?:and then|then|after that|afterwards)\\b,?|(?:,\\s*and|,|\\band|&)\\s+(?:also\\s+)?(?!which (?:one|is|should))(?=" + VERB + "\\b))\\s*");

    /** A number, or a name with one in it like a motor, that nothing below claimed. */
    private static final Pattern UNREAD = Pattern.compile("(?i)\\b[a-z]{0,3}\\d[\\w.]*\\b");
    /** A field that isn't one of the sites. */
    private static final Pattern SERIOUS = Pattern.compile("(?i)\\b(?:kill(?:ing)? (?:my ?self|himself|herself|themselves)|suicid\\w*|self[- ]?harm\\w*|hurt(?:ing)? my ?self|want(?:ed)? to die|wanna die|end my life|kms)\\b");
    private static final Pattern THEN = Pattern.compile("(?i)\\bthen\\W*$|\\b(?:there|that day|those (?:conditions|winds?)|that (?:weather|wind))\\b");
    private static final Pattern PLACE = Pattern.compile("(?i)\\bat (?:the )?((?:[a-z']+ ){1,3}(?:farm|field|park|airport|school|base|ranch))\\b");

    static Plan parse(String prompt) {
        return parse(prompt, new Memory());
    }

    /** @param memory the conversation so far; what this prompt adds is kept in it */
    static Plan parse(String prompt, Memory memory) {
        Plan plan = new Plan();
        AskModel model = AskModel.get();
        Task last = null;
        Slots context = null;
        int lastFrom = 0;
        boolean lastGave = false;
        if (SERIOUS.matcher(prompt).find()) {
            plan.said.add(AskText.reply("serious"));
            return plan;
        }
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        String offered = memory.offered;
        memory.offered = null;
        List<String> clauses = java.util.Arrays.stream(SPLIT.split(AskText.plain(prompt))).filter(c -> !c.replaceAll("[^A-Za-z0-9]", "").isEmpty()).toList();
        for (int i = 0; i < clauses.size(); i++) {
            String clause = clauses.get(i).trim();
            Slots s = new Slots();
            String marked = extract(clause, s);
            if (s.rocket != null && s.rocket.startsWith(UNKNOWN)) {
                plan.notes.add("There is no design called " + s.rocket.substring(1) + ", so I left out \"" + clause + "\".");
                continue;
            }
            String kind;
            Task before = last != null ? last : memory.last;
            boolean onlyValues = nothingElse(marked);
            AskModel.Guess g = model.guess(marked);
            // "What is MOD3C" and "how windy is it at MDRA" are small words around a value too, but the model knows them.
            boolean question = g.share() >= 0.7 && (g.task().startsWith(AskModel.KNOWN) && s.windsMs.isEmpty() && s.motors.isEmpty() && s.rockets.size() < 2 || g.task().equals("wx") || g.task().equals("points") && !clause.matches("(?i).*\\b(?:target|goal|aim)\\b.*") || g.task().equals("info") || g.task().equals("standing") || g.task().equals("again"))
                    // "I got a 1480 on the SAT" isn't a Saturday.
                    || g.task().equals(AskModel.NONE) && g.share() >= 0.85 && s.motors.isEmpty() && s.windsMs.isEmpty() && s.chutesIn.isEmpty() && s.rocket == null;
            if (s.any() && onlyValues && !question) {
                // Only values: more of the same task, or the setting for the next one.
                if (last == null && i + 1 < clauses.size()) {
                    if (context != null) s.inherit(context);
                    context = s;
                    continue;
                }
                boolean tunnel = !s.sections.isEmpty() || !s.finMm.isEmpty() || s.fanPct != null;
                kind = before != null && before.tunnelTask() == tunnel ? before.kind : tunnel ? "tunnel" : s.motors.size() > 1 && s.windsMs.isEmpty() && s.date == null && !s.live ? "setup" : "fly";
                if (kind.equals("wx") && (!s.motors.isEmpty() || !s.chutesIn.isEmpty() || s.rocket != null)) kind = "fly";
            } else {
                kind = g.task();
                boolean answer = kind.startsWith(AskModel.KNOWN);
                Matcher odd = UNREAD.matcher(marked.replaceAll("(?i)\\b(?:20 (?:different )?fins|\\d+ flights?|3-?d)\\b", " "));
                if (!answer && !AskText.hasReply(kind) && odd.find()) {
                    boolean name = Character.isLetter(odd.group().charAt(0));
                    plan.notes.add("I don't know what \"" + odd.group() + "\" is" + (name ? ", so I left out \"" + clause + "\"." : ", so I didn't use it."));
                    if (name) continue;
                }
                Matcher place = PLACE.matcher(marked);
                if (!answer && s.site == null && place.find()) {
                    plan.notes.add("I don't have a field called \"" + place.group(1) + "\", so I left out \"" + clause + "\". I know SPAAR, both MDRA fields and the NAR clubs.");
                    continue;
                }
                if (kind.equals("yes") && g.sure() && offered != null) {
                    kind = offered;
                    s = memory.offeredWith;
                    g = new AskModel.Guess(kind);
                    offered = null;
                }
                // Asked for a flight in so many values that the odd word around them doesn't matter.
                boolean clear = s.motors.size() + s.chutesIn.size() + s.windsMs.size() + (s.site == null ? 0 : 1) + (s.date == null ? 0 : 1) + (s.rocket == null ? 0 : 1) + (s.print == null ? 0 : 1) >= 3;
                if (!g.sure() && clear && !kind.equals(AskModel.NONE)) {
                    if (kind.startsWith(AskModel.KNOWN) || AskText.hasReply(kind) || g.share() < 0.3) kind = "fly";
                } else if (!g.sure() || kind.equals(AskModel.NONE) || kind.equals("wx") && g.known() < 1) {
                    String asked = kind.startsWith(AskModel.KNOWN) ? "\"" + AskText.knowledge().get(kind.substring(1)).asks().get(0) + "\"" : NAMES.get(kind);
                    if (asked != null && g.share() >= 0.2 && g.known() >= 0.5 && memory.offered == null) {
                        plan.notes.add("I'm not sure about \"" + clause + "\". Did you mean " + asked + "? Say yes, or put it another way.");
                        memory.offered = kind;
                        plan.offered = g.share();
                        memory.offeredWith = s;
                    } else {
                        plan.notes.add("I didn't understand \"" + clause + "\", so I left it out.");
                    }
                    // Talk about motors and winds gets an answer from the simulator or none.
                    boolean values = !s.motors.isEmpty() || !s.windsMs.isEmpty() || !s.chutesIn.isEmpty();
                    plan.chat = !values;
                    if (values && kind.equals(AskModel.NONE)) plan.said.add(AskText.reply("measure"));
                    continue;
                }
            }
            if (kind.startsWith(AskModel.KNOWN)) {
                String text = AskText.knowledge().get(kind.substring(AskModel.KNOWN.length())).answer();
                if (!plan.said.contains(text)) plan.said.add(text);
                continue;
            }
            switch (kind) {
                case "help" -> {
                    plan.help = true;
                    continue;
                }
                case "repeat" -> {
                    plan.repeat = true;
                    continue;
                }
                case "clear", "cancel", "status", "verdict", "why" -> {
                    // "Is the sweep any good" is about that tab, not the last flight.
                    String topic = kind.equals("verdict") || kind.equals("why") ? topic(clause) : null;
                    if (topic != null) {
                        plan.topic = topic;
                        plan.about.add("read");
                        continue;
                    }
                    plan.verdict |= kind.equals("verdict");
                    plan.why |= kind.equals("why");
                    plan.clear |= kind.equals("clear");
                    plan.cancel |= kind.equals("cancel");
                    plan.status |= kind.equals("status");
                    continue;
                }
                case "read", "fix", "explain", "sure", "recap", "react" -> {
                    plan.about.add(kind);
                    String topic = topic(clause);
                    if (topic != null) plan.topic = topic;
                    continue;
                }
                case "tab" -> {
                    String title = tab(clause);
                    if (title == null) plan.notes.add("I don't know which tab you mean by \"" + clause + "\".");
                    else plan.open = title;
                    continue;
                }
                case "points" -> {
                    if (s.targetFt == null || s.timeMinS == null) {
                        plan.said.add("Give me a height and a time, like 820 feet and 41 seconds, and I'll score it.");
                    } else {
                        ArcScore.Targets t = ArcScore.Targets.arc2027();
                        double sec = 0.5 * (s.timeMinS + s.timeMaxS), off = s.targetFt - t.targetFt(), out = Math.max(0, Math.max(t.timeMinS() - sec, sec - t.timeMaxS()));
                        plan.said.add(String.format(Locale.ROOT, "%.0f ft and %s s scores %s: %s, and %s.", s.targetFt, trim(sec), trim(t.score(s.targetFt * ArcScore.FT, sec)),
                                off == 0 ? "right on the height" : String.format(Locale.ROOT, "%.0f ft %s", Math.abs(off), off > 0 ? "high" : "low"),
                                out == 0 ? "inside the time window" : trim(out) + " s " + (sec < t.timeMinS() ? "short" : "long") + ", at 4 points a second"));
                    }
                    continue;
                }
                case "reset" -> {
                    memory.clear();
                    last = null;
                    context = null;
                    plan.said.add(AskText.reply(kind));
                    continue;
                }
                case "again" -> {
                    if (before == null && s.any()) {
                        kind = "fly";
                        break;
                    }
                    if (before == null) {
                        plan.said.add("There's nothing to run again yet. What should I start with?");
                        continue;
                    }
                    // "Fly it again" after a weather question is the flight before it.
                    if (last == null && before.kind.equals("wx") && memory.run != null && clause.matches("(?i).*\\b(?:fly|flight|launch|sim\\w*|run)\\b.*")) before = memory.run;
                    kind = before.kind;
                }
                default -> {
                    if (AskText.hasReply(kind)) {
                        plan.quiet |= kind.equals("quiet");
                        plan.talk |= kind.equals("talk");
                        plan.said.add(AskText.reply(kind));
                        continue;
                    }
                }
            }
            if (kind.equals("fly")) s.focus = focus(clause);
            // Motors in a wind you give are a flight on each; without one, a setup search over the March days.
            boolean wind = !s.windsMs.isEmpty() || s.live || s.date != null;
            if (kind.equals("motors") && !s.motors.isEmpty() || kind.equals("setup") && s.motors.size() > 1 && wind) kind = wind ? "fly" : "setup";
            if (kind.equals("motors") && s.rockets.size() > 1) kind = "fly";
            if (kind.equals("tunnel") && s.sections.size() > 3) kind = "fins";
            if (kind.equals("wx") && s.targetFt != null) kind = "fly";
            if (kind.equals("wx") && s.date == null) s.live = true;
            if (last == null && before != null && before.kind.equals("wx") && !kind.equals("wx")) {
                // "Okay fly it then" means that day.
                if (onlyValues || THEN.matcher(prompt).find()) s.inherit(before.s);
                before = memory.run;
            }
            Task t = new Task(kind, s);
            if (before != null) {
                Slots own = s.copy();
                if (before.tunnelTask() == t.tunnelTask()) s.inherit(before.s);
                if (!t.tunnelTask() && own.rocket == null && (last != null && last.savesRocket() || before.fromEarlier || own.savedOne && memory.saved != null)) {
                    t.fromEarlier = true;
                    // The saved rocket already carries what the search settled.
                    s.motors = own.motors;
                    s.delayS = own.delayS;
                    s.chutesIn = own.chutesIn;
                    s.noseG = own.noseG;
                    s.moreG = own.moreG;
                    s.eggG = own.eggG;
                    s.rocket = null;
                    s.rockets.clear();
                    if (last != null) s.savedOne = false;
                }
                // "How high does it go and how long does it fly at 10 mph" is one flight.
                if (last != null && last.kind.equals(kind) && !lastGave && !t.fromEarlier) plan.tasks.subList(lastFrom, plan.tasks.size()).clear();
            }
            if (last == null && context != null) {
                s.inherit(context);
            }
            if (kind.equals("setup") && wind) plan.notes.add("The setup search flies every late-March day on file, not " + (s.date != null || s.live ? "that day" : "the wind you gave") + ".");
            if ((kind.equals("days") || kind.equals("hours")) && (s.date != null || s.live || s.site != null && s.site != LaunchSite.SPAAR_LANCASTER)) {
                plan.notes.add("That one uses the late-March days on file for Lancaster, whatever the place or date.");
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
        memory.keep(plan.tasks);
        return plan;
    }

    /** Words for the result of each tab, the more particular ones first. */
    private static final String[][] TOPICS = {
            {"all", "\\b(?:all|every|everything|each)\\b.*\\b(?:results?|runs?|tabs?|sims?|simulations?|data|findings)\\b|\\beverything (?:we|i|you)\\b"},
            {"launch", "\\blive launch\\b"}, {"log", "\\bflight logs?\\b|\\baltimeter\\b|\\breal flight\\b|\\blog fit\\b"},
            {"finsweep", "\\bfin sweeps?\\b"}, {"finlab", "\\bfin ?lab\\b|\\bpolars?\\b|\\bstatic sweeps?\\b"}, {"tunnel", "\\btunnel\\b|\\bbench\\b"},
            {"cfd", "\\bcfd\\b|\\bfinite volume\\b|\\bmesh study\\b|\\bopenfoam\\b"}, {"sweep", "\\bsweeps?\\b|\\bfactorial\\b|\\bmonte carlo\\b"},
            {"hours", "\\b(?:best|launch) hours?\\b|\\bhour (?:search|results?)\\b"}, {"setup", "\\bsetups?\\b|\\bfinder\\b"}, {"solver", "\\bsolver?\\b|\\bdesign solve\\b"},
            {"weather", "\\bweather[- ]driven\\b|\\bweather design\\b"}, {"loads", "\\bloads?\\b|\\bstructur\\w*|\\bstress\\w*"}, {"stability", "\\bstability\\b|\\bdamping\\b"},
            {"atmosphere", "\\batmospher\\w*"}, {"motors", "\\bmotor compar\\w*|\\bcompar\\w* .*\\bmotors\\b"}};

    static String topic(String clause) {
        for (String[] t : TOPICS) if (Pattern.compile("(?i)" + t[1]).matcher(clause).find()) return t[0];
        return null;
    }

    private static final String[][] FOCUS = {
            {"eggs", "\\beggs?\\b.*\\b(?:make|surviv\\w*|break|crack|okay|ok|live|safe)\\b|\\b(?:surviv\\w*|break|crack)\\b.*\\beggs?\\b"},
            {"window", "\\b(?:in|inside|hit|make) the (?:time )?window\\b"},
            {"reach", "\\b(?:will|does|can|could|would|is|do)\\b.*\\b(?:reach|make|hit|get to|clear)\\b.*\\b(?:\\d{3}|target|it|height|altitude)\\b"},
            {"drift", "\\bdrift\\w*\\b|\\bhow far (?!up)|\\bblow\\w* away\\b"}, {"land", "\\bland\\w*\\b|\\bhit the ground\\b|\\bcome down\\b|\\btouch ?down\\b"},
            {"rail", "\\brail\\b"}, {"speed", "\\bhow fast\\b|\\btop speed\\b"}, {"time", "\\bhow long\\b|\\bin the air\\b|\\bflight time\\b|\\bhow many seconds\\b"}};

    private static String focus(String clause) {
        for (String[] f : FOCUS) if (Pattern.compile("(?i)" + f[1]).matcher(clause).find()) return f[0];
        return null;
    }

    private static String trim(double v) {
        double r = Math.round(v * 10) / 10.0;
        return r == Math.rint(r) ? String.valueOf((long) r) : String.valueOf(r);
    }

    static String day(LocalDate d) {
        return d.format(DateTimeFormatter.ofPattern(d.getYear() == LocalDate.now(clock).getYear() ? "EEE d MMM" : "EEE d MMM yyyy", Locale.ENGLISH));
    }

    private static final String[][] TABS = {{"live launch", "CFD"}, {"cfd", "CFD"}, {"fin lab", "Fin Lab"}, {"wind tunnel|tunnel", "Wind Tunnel"}, {"setup", "Setup Finder"}, {"builder|build", "Rocket Builder"},
            {"data viewer|viewer|results", "Data Viewer"}, {"hosting", "Hosting"}, {"launch day", "Launch Day"}, {"flight log|altimeter", "Flight Logs"}, {"design solver|solver", "Design Solver"},
            {"sweep|factorial", "Full Factorial Sweep"}, {"weather", "Weather-Driven Design"}, {"load|structur", "Structural Loads"}, {"stability", "Dynamic Stability"}, {"atmospher", "Atmosphere"},
            {"librar|component", "Component Library"}, {"export|geometry", "Geometry Exporter"}};

    private static String tab(String clause) {
        for (String[] t : TABS) if (Pattern.compile("(?i)\\b(?:" + t[0] + ")").matcher(clause).find()) return t[1];
        return null;
    }

    /** Words that carry nothing next to a list of values: "give me a ... on the ... with a ..." */
    private static final Pattern SMALL = Pattern.compile("a|an|the|and|or|at|with|in|on|for|to|of|from|by|try|now|again|it|do|about|v|vs|versus|against|target|goal|aim|hit|wind|windy|both|same|use|us|say|then|but|instead|"
            + "what|how|if|is|was|were|put|give|me|show|let|go|get|got|have|has|make|run|one|this|that|we|i|you|my|our|out|up|ok|yo|hey|also|maybe|chute|parachut|motor|rocket|swap|switch|chang|"
            + "field|farm|site|profil|print|filament|there|day|will|be|there|be|please|so|um|well|yeah|yes|no|only|some|as|weather|condition");

    private static boolean nothingElse(String marked) {
        String[] tokens = AskModel.tokens(marked);
        boolean weather = false;
        for (String t : tokens) {
            if (!t.startsWith("qq") && !SMALL.matcher(t).matches()) return false;
            weather |= t.equals("weather") || t.equals("condition");
        }
        // "What's the weather on Saturday" is a question of its own.
        return !weather;
    }

    /** A task given several winds, motors, chutes or fins, one for each. Only the setup search takes several at once. */
    private static List<Task> spread(Task t) {
        List<Task> out = new ArrayList<>(List.of(t));
        if (t.kind.equals("setup")) return out;
        if (!t.tunnelTask()) {
            out = each(out, x -> x.s.rockets, (x, v) -> {
                x.rocket = v;
                x.rockets = new ArrayList<>(List.of(v));
            });
            out = each(out, x -> x.s.motors, (x, v) -> x.motors = new ArrayList<>(List.of(v)));
            out = each(out, x -> x.s.chutesIn, (x, v) -> x.chutesIn = new ArrayList<>(List.of(v)));
            if (!t.kind.equals("hours") && !t.kind.equals("days") && !t.kind.equals("standing") && !t.kind.equals("card") && !t.kind.equals("parts") && !t.kind.equals("info") && !t.kind.equals("drag") && !t.kind.equals("wx")) out = each(out, x -> x.s.windsMs, (x, v) -> x.windsMs = new ArrayList<>(List.of(v)));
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
    private static final Pattern MOTOR = p("\\b(?:(aerotech|estes|quest|cesaroni|cti|klima)\\s+)?((?:[de]\\d{1,3}|[fg][- ]?\\d{2,3})(?:[a-z]{1,2})?)(?:\\s*-\\s*(\\d{1,2})|\\s+(\\d{1,2})(?=\\s*(?:$|,|(?:on|in|at|with|and|motor)\\b)))?\\b(?!\\s*mm)");
    /** "42T" and "20W", as they get said. */
    private static final Pattern SHORT_MOTOR = p("\\b(\\d{2}(?:T|W))(?:-(\\d{1,2}))?\\b");
    private static final Pattern FEET = p("\\b(\\d{2,4})\\s*(?:ft|feet|foot)\\b"), METRES = p("\\b(\\d{2,3})\\s*(?:m|meters?|metres?)\\b(?!\\s*/|\\s+per)");
    private static final Pattern WINDOW = p("\\b(\\d{1,2}(?:\\.\\d+)?)\\s*(?:to|-|and)\\s*(" + N + ")\\s*(?:s|secs?|seconds?)\\b"), SECONDS = p("\\b(" + N + ")\\s*(?:s|secs?|seconds?)\\b");
    private static final Pattern DELAY = p("\\b(\\d{1,2})\\s*(?:s|secs?|seconds?)?\\s*delay\\b");
    private static final Pattern CHUTE = p(LIST + "\\s*(?:-?\\s*in(?:ch(?:es)?)?\\b|\"|'')");
    private static final Pattern EGG = p("\\b(\\d{2}(?:\\.\\d+)?)\\s*(?:g|grams?)\\s+eggs?\\b|\\beggs?\\s*(?:at|of|are|is|weigh(?:ing)?|:)?\\s*(\\d{2}(?:\\.\\d+)?)\\s*(?:g|grams?)\\b");
    private static final Pattern NICKELS = p("\\b(\\d{1,2})\\s*(?:nickels?|coins?)\\b");
    private static final Pattern MORE_NICKELS = p("\\b(add(?:ed|ing)?|put(?: in)?|plus|minus|cut|drop|take(?: out| off)?|took(?: out| off)?|taking out|remove|lose|pull(?: out)?) (\\d{1,2}) (?:more )?nickels?(?: out| off| in)?\\b|\\b(\\d{1,2}) (more|extra|added|fewer|less) nickels?\\b");
    private static final Pattern GRAMS = p("\\b(\\d{1,3}(?:\\.\\d+)?)\\s*(?:g|grams?)\\b(?:\\s*(?:of)?\\s*(?:ballast|nose ?weight|weight|in the nose))?");
    private static final Pattern CLOCK = p("\\b(\\d{1,2})(?::([0-5]\\d))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)(?!\\w)|\\b(noon)\\b");
    private static final Pattern FIN_MM = p(LIST + "\\s*-?\\s*mm\\b");
    private static final Pattern FAN = p("\\b(\\d{2,3})\\s*(?:%|percent)(?:\\s*fan)?");
    private static final Pattern TEMP = p("(-?\\b\\d{1,3})\\s*(?:°|deg(?:rees)?)?\\s*(f|c|fahrenheit|celsius)\\b");
    private static final Pattern NACA = p("\\bnaca\\s*-?(00(?:06|12))\\b|\\b(00(?:06|12))\\b"), WEDGE = p("\\b(?:double )?wedge\\b|\\bdiamond\\b"), PLATE = p("\\b(?:flat ?)?plates?\\b");
    /** "MOD3C", "mod 3c", "the 3c"; without "mod" only names that exist, so "3d" stays a word. */
    private static final Pattern ROCKET = p("\\b(?:cswarc)?\\s?mod(?:el)?\\s?-?(\\d\\s?[a-e])(?:[- ]?(cad))?\\b|\\b(1e|2[ab]|3[a-c])(?:[- ](cad))?\\b(?:'s)?");
    private static final Pattern NOW = p("\\b(?:today'?s?|right now|current(?:ly)?|live|this) (?:weather|wind|conditions)\\b|\\bright now\\b"), TODAY = p("\\b(?:today|tonight|this (?:morning|afternoon|evening))\\b");
    private static final Pattern PERFECT = p("\\b(?:perfect|ideal|noise-?free|no noise)\\b(?: bench)?");
    private static final Pattern THAT_ONE = p("\\b(?:that|the (?:new|saved|solved|winning)) (?:one|rocket|setup|design|build)\\b|\\bthe winner\\b");

    private static final String MONTHS = "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?", DAYS = "mon(?:day)?|tues?(?:day)?|wed(?:nesday)?|thur?s?(?:day)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?";
    private static final Pattern SLASHED = p("\\b(?:on )?(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}|\\d{2}))?\\b"),
            MONTH_DAY = p("\\b(?:on )?(" + MONTHS + ")\\.? (?:the )?(\\d{1,2})(?:st|nd|rd|th)?\\b(?:,? (\\d{4})\\b)?"), DAY_MONTH = p("\\b(?:on )?(?:the )?(\\d{1,2})(?:st|nd|rd|th)? (?:of )?(" + MONTHS + ")\\b(?:,? (\\d{4})\\b)?"),
            THE_DAY = p("\\b(?:on )?the (\\d{1,2})(?:st|nd|rd|th)\\b"), IN_MONTH = p("\\bin (?!march|may\\b)(" + MONTHS + ")\\b"),
            WEEKDAY = p("\\b(?:on |this |coming )?(next )?(" + DAYS + ")\\b"), WEEKEND = p("\\b(?:on )?(?:(this|the)|(next)) weekend\\b"), IN_DAYS = p("\\bin (\\d{1,2}) (day|week)s?\\b"), TOMORROW = p("\\b(?:(day after) )?tomorrow\\b"), NEXT_WEEK = p("\\b(?:a week from (?:now|today)|next week)\\b");

    private static final Pattern PLA = p("(?:\\b(?:std|standard|default|normal|regular|plain|our|usual)\\.? )?\\b(pla|petg|abs|asa|tpu)\\b(?:[- ]?(basic|matte|glow|cf|aero|hf|foam(?:ed|ing)?|lw|lightweight))?\\b(?: filament)?(?: print)?(?: (?:profile|settings|print|build))?"),
            STANDARD_PRINT = p("\\b(?:std|standard|default|normal|usual) (?:print(?:ing)?(?: profile| settings)?|profile|filament|material)\\b"),
            WALLS = p("(?:\\bwith )?\\b(\\d) (?:walls?|perimeters?|loops?)\\b"), INFILL = p("(?:\\bwith )?\\b(\\d{1,3}) ?(?:%|percent) (?:infill|fill)\\b");
    /** Winds people say without a number, in mph. */
    private static final Object[][] WINDY = {
            {p("\\b(?:on|in) an? (?:windy|gusty) (?:day|one)\\b"), 15.0},
            {p("\\b(?:super|really|rlly|very|hella|crazy|insanely|mad|stupid|so) (?:windy|gusty)\\b|\\b(?:windy|gusty) (?:af|asf|as hell|as heck)\\b|\\b(?:howling|strong|heavy|high) winds?\\b"), 18.0},
            {p("\\b(?:kind of|sort of|a (?:bit|little)|slightly|somewhat|moderately) (?:windy|gusty|breezy)\\b|\\bmoderate winds?\\b|\\b(?:some|medium) winds?\\b"), 10.0},
            {p("\\b(?:light|little|gentle|slight|low) (?:winds?|breeze)\\b|\\b(?:a )?(?:breeze|breezy)\\b|\\bbarely any wind\\b"), 5.0},
            {p("(?<!too |how |be |is it |it is |every )\\b(?:pretty |quite )?windy\\b(?![- ](?:day|card))"), 15.0}};
    /** "At 15" with no unit: the hour when there is a day in the clause, else the wind in mph. */
    private static final Pattern BARE_AT = p("\\b(?:at|in|handle|do in) (\\d{1,2})((?:\\s*(?:,\\s*and|,\\s*or|,|\\band|\\bor|\\bto|-)\\s*\\d{1,2})*)\\b(?![\\w%./:\"]|\\s*(?:g|mm|ft|in|m|s|sec|k|deg|nickel|coin|percent|flight|test|day|week)\\w*\\b)");
    /** Team motors by their number alone: "on the 42". */
    private static final Pattern BARE_MOTOR = p("\\b(?:on|with|use|using|try|vs|versus|or|and|the) (?:the |a |an )?(?:aerotech )?(42|20)(?:s|er)?\\b(?![\\w%./:\"-]|\\s*(?:g|mm|mph|ft|feet|in|inch|m|s|sec|k|deg|nickel|coin|percent|fin|flight|test|mile|m/s|knot|minute|day|week|different|c|f|degree|foot|gram|chute|parachute)\\w*\\b)");
    private static final Pattern MOTOR_PAIR = p("\\b(42|20) (?:or|vs|versus|and) (?:the )?(42|20)\\b(?!\\s*(?:%|mph|ft|feet|in|inch|s|sec|g|mm|m|nickel|fin|deg|percent|mile|minute)\\w*\\b)");
    private static final Pattern CHUTE_WORD = p("\\b(\\d{1,2})s? (?:chute|parachute|canopy)\\b|\\b(?:chute|parachute) (?:of |to |at |is |= ?)?(\\d{1,2})\\b(?! ?(?:s|sec|g|mm|mph|nickel|coin|m|ft|feet|am|pm|walls?)\\w*\\b)");
    private static final Pattern PART_OF_DAY = p("(?<!good )\\b(?:(?:in |early in )?(?:the )?(?:(early morning|sunrise|dawn|crack of dawn|first thing)|(morning)|(midday|(?:at )lunch(?:time)?|lunchtime)|(afternoon)|(evening|sunset|dusk)))\\b"),
            CLOCK_24 = p("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b(?!\\s*(?:am|pm))"), OCLOCK = p("\\b(\\d{1,2}) ?o'?clock\\b");
    private static final Pattern BARE_FEET = p("\\b(?:to|for|hit|hits|reach|get|target|of) (7[5-9]\\d|8[0-4]\\d|850)\\b(?! ?\\w*(?:g|mm|mph|s|sec)\\b)|\\b(\\d{3,4})(?=(?: and| in| at|,)? +qqtime\\b)");

    /** The clause with every number and name replaced by a marker word, as the model reads it. */
    static String mark(String clause) {
        return extract(AskText.plain(clause), new Slots());
    }

    static String extract(String clause, Slots s) {
        String t = " " + clause + " ";
        t = take(t, ROCKET, " qqrocket ", m -> add(s.rockets, rocketId(m)));
        if (!s.rockets.isEmpty()) s.rocket = s.rockets.stream().filter(r -> r.startsWith(UNKNOWN)).findFirst().orElse(s.rockets.get(0));
        t = sites(t, s);
        t = take(t, THAT_ONE, " qqsaved ", m -> s.savedOne = true);
        t = take(t, NACA, " qqsection ", m -> add(s.sections, (m.group(1) == null ? m.group(2) : m.group(1)).equals("0012") ? WindTunnel.Section.NACA0012 : WindTunnel.Section.NACA0006));
        t = take(t, WEDGE, " qqsection ", m -> add(s.sections, WindTunnel.Section.DOUBLE_WEDGE));
        t = take(t, PLATE, " qqsection ", m -> add(s.sections, WindTunnel.Section.FLAT_PLATE));
        t = take(t, WIND, " qqwind ", m -> {
            String u = m.group(2).toLowerCase(Locale.ROOT);
            double k = u.startsWith("mph") || u.startsWith("mile") ? MPH : u.startsWith("k") && (u.contains("h")) ? 1 / 3.6 : u.startsWith("k") ? 0.514444 : 1;
            for (double v : list(m.group(1), 5)) if (v * k <= 45) add(s.windsMs, v * k);
        });
        t = take(t, CALM, " qqwind ", m -> add(s.windsMs, 0.0));
        if (s.windsMs.isEmpty()) for (Object[] w : WINDY) t = take(t, (Pattern) w[0], " qqwind ", m -> add(s.windsMs, (Double) w[1] * MPH));
        t = print(t, s);
        t = take(t, EGG, " qqegg ", m -> s.eggG = Double.parseDouble(m.group(1) == null ? m.group(2) : m.group(1)));
        t = take(t, DELAY, " qqdelay ", m -> s.delayS = Double.parseDouble(m.group(1)));
        t = take(t, MOTOR, " qqmotor ", m -> {
            add(s.motors, (m.group(1) == null ? "" : maker(m.group(1)) + " ") + m.group(2).replaceAll("[- ]", "").toUpperCase(Locale.ROOT));
            String d = m.group(3) != null ? m.group(3) : m.group(4);
            if (d != null) s.delayS = Double.parseDouble(d);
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
        t = take(t, OCLOCK, " qqhour ", m -> s.hour = daytime(Integer.parseInt(m.group(1))));
        t = take(t, CLOCK_24, " qqhour ", m -> s.hour = Integer.parseInt(m.group(1)) + (Integer.parseInt(m.group(2)) >= 30 ? 1 : 0));
        t = take(t, PART_OF_DAY, " qqhour ", m -> {
            if (s.hour == null) s.hour = m.group(1) != null ? 7 : m.group(2) != null ? 9 : m.group(3) != null ? 12 : m.group(4) != null ? 14 : 17;
        });
        t = take(t, FIN_MM, " qqmm ", m -> {
            for (double v : list(m.group(1), 5)) if (v >= WindTunnel.MIN_HEIGHT && v <= WindTunnel.MAX_HEIGHT) add(s.finMm, v);
        });
        t = take(t, CHUTE, " qqchute ", m -> {
            for (double v : list(m.group(1), 0)) if (v >= 4 && v <= 60) add(s.chutesIn, v);
        });
        t = take(t, CHUTE_WORD, " qqchute ", m -> {
            double v = Double.parseDouble(m.group(1) == null ? m.group(2) : m.group(1));
            if (v >= 4 && v <= 60) add(s.chutesIn, v);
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
        t = take(t, MORE_NICKELS, " qqnickel ", m -> {
            boolean more = m.group(1) != null ? m.group(1).matches("(?i)add(?:ed|ing)?|put(?: in)?|plus") : m.group(4).matches("(?i)more|extra|added");
            s.moreG = (more ? 5 : -5) * Double.parseDouble(m.group(1) != null ? m.group(2) : m.group(3));
        });
        t = take(t, NICKELS, " qqnickel ", m -> s.noseG = 5 * Double.parseDouble(m.group(1)));
        t = take(t, GRAMS, " qqnickel ", m -> s.noseG = Double.parseDouble(m.group(1)));
        t = take(t, FAN, " qqfan ", m -> s.fanPct = Math.max(40, Math.min(100, Double.parseDouble(m.group(1)))));
        t = take(t, TEMP, " qqtemp ", m -> {
            double v = Double.parseDouble(m.group(1));
            s.tempC = m.group(2).toLowerCase(Locale.ROOT).startsWith("f") ? (v - 32) / 1.8 : v;
        });
        t = dates(t, s);
        t = take(t, NOW, " qqdate ", m -> s.live = true);
        t = take(t, BARE_FEET, " qqheight ", m -> {
            if (s.targetFt == null) s.targetFt = Double.parseDouble(m.group(1) == null ? m.group(2) : m.group(1));
        });
        boolean hour = s.hour == null && (s.date != null || s.live);
        t = take(t, BARE_AT, hour ? " qqhour " : " qqwind ", m -> {
            double v = Double.parseDouble(m.group(1));
            if (hour) s.hour = daytime((int) v);
            else for (double x : list(m.group(), 5)) if (x <= 30) add(s.windsMs, x * MPH);
        });
        t = take(t, MOTOR_PAIR, " qqmotor ", m -> {
            for (int i = 1; i <= 2; i++) add(s.motors, m.group(i).equals("42") ? "F42T" : "F20W");
        });
        t = take(t, BARE_MOTOR, " qqmotor ", m -> add(s.motors, m.group(1).equals("42") ? "F42T" : "F20W"));
        t = take(t, PERFECT, " ", m -> s.perfect = true);
        if (s.hour != null && s.hour > 23) s.hour = null;
        if (s.live && s.date == null && s.hour != null) {
            s.live = false;
            s.date = LocalDate.now(clock);
        }
        return t;
    }

    /** "At 2" is an afternoon, "at 10" a morning. */
    private static int daytime(int h) {
        return h >= 1 && h <= 6 ? h + 12 : h;
    }

    private static String dates(String t, Slots s) {
        LocalDate now = LocalDate.now(clock);
        java.util.function.BiFunction<MatchResult, int[], Boolean> set = (m, g) -> {
            try {
                String mo = m.group(g[0]);
                int month = Character.isDigit(mo.charAt(0)) ? Integer.parseInt(mo) : 1 + "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(mo.substring(0, 3).toLowerCase(Locale.ROOT)) / 3;
                String y = m.group(g[2]);
                LocalDate d = LocalDate.of(y == null ? now.getYear() : Integer.parseInt(y) % 2000 + 2000, month, Integer.parseInt(m.group(g[1])));
                if (y == null && d.isBefore(now)) d = d.plusYears(1);
                if (s.date == null) s.date = d;
                return true;
            } catch (java.time.DateTimeException e) {
                return false;
            }
        };
        t = take(t, SLASHED, " qqdate ", m -> set.apply(m, new int[]{1, 2, 3}));
        t = take(t, MONTH_DAY, " qqdate ", m -> set.apply(m, new int[]{1, 2, 3}));
        t = take(t, DAY_MONTH, " qqdate ", m -> set.apply(m, new int[]{2, 1, 3}));
        t = take(t, THE_DAY, " qqdate ", m -> {
            int d = Integer.parseInt(m.group(1));
            if (s.date != null || d < 1 || d > 31) return;
            LocalDate x = now;
            while (x.getDayOfMonth() != d) x = x.plusDays(1);
            s.date = x;
        });
        t = take(t, IN_MONTH, " qqdate ", m -> {
            if (s.date != null) return;
            int month = 1 + "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(m.group(1).substring(0, 3).toLowerCase(Locale.ROOT)) / 3;
            LocalDate d = LocalDate.of(now.getYear(), month, 15);
            s.date = d.isBefore(now) ? d.plusYears(1) : d;
        });
        t = take(t, TOMORROW, " qqdate ", m -> s.date = now.plusDays(m.group(1) == null ? 1 : 2));
        t = take(t, WEEKEND, " qqdate ", m -> {
            if (s.date == null) s.date = now.with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).plusWeeks(m.group(2) == null ? 0 : 1);
        });
        t = take(t, WEEKDAY, " qqdate ", m -> {
            if (s.date != null) return;
            int d = 1 + List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun").indexOf(m.group(2).substring(0, 3).toLowerCase(Locale.ROOT));
            // "Next Saturday" is the one after this week's.
            LocalDate x = now.with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.of(d)));
            s.date = m.group(1) != null && java.time.temporal.ChronoUnit.DAYS.between(now, x) < 7 - now.getDayOfWeek().getValue() + 1 ? x.plusWeeks(1) : x;
        });
        t = take(t, IN_DAYS, " qqdate ", m -> s.date = now.plusDays((long) Integer.parseInt(m.group(1)) * (m.group(2).equalsIgnoreCase("week") ? 7 : 1)));
        t = take(t, NEXT_WEEK, " qqdate ", m -> {
            if (s.date == null) s.date = now.plusWeeks(1);
        });
        return take(t, TODAY, " qqdate ", m -> {
            if (s.date != null) return;
            String w = m.group().toLowerCase(Locale.ROOT);
            if (w.endsWith("morning")) s.hour = 9;
            else if (w.endsWith("afternoon")) s.hour = 14;
            else if (w.endsWith("evening") || w.endsWith("tonight")) s.hour = 17;
            s.live = true;
        });
    }

    private static String print(String t, Slots s) {
        PrintProfile[] f = new PrintProfile[1];
        int[] walls = {0};
        double[] infill = {Double.NaN};
        t = take(t, WALLS, " qqprint ", m -> walls[0] = Math.max(1, Integer.parseInt(m.group(1))));
        t = take(t, INFILL, " qqprint ", m -> infill[0] = Math.min(100, Double.parseDouble(m.group(1))) / 100);
        Library lib = Library.get();
        t = take(t, PLA, " qqprint ", m -> {
            String base = m.group(1).toLowerCase(Locale.ROOT), kind = m.group(2) == null ? "" : m.group(2).toLowerCase(Locale.ROOT);
            if (kind.startsWith("foam") || kind.startsWith("l")) kind = "aero";
            String id = switch (base) {
                case "abs", "asa" -> base;
                case "tpu" -> "tpu-95a-hf";
                case "petg" -> kind.equals("basic") ? "petg-basic" : "petg-hf";
                default -> kind.isEmpty() || lib.filament("pla-" + kind) == null ? "pla-basic" : "pla-" + kind;
            };
            Filament fil = lib.filament(id);
            if (fil != null) f[0] = PrintProfile.of(fil, 2, 0.42, 0.15);
        });
        t = take(t, STANDARD_PRINT, " qqprint ", m -> {
            if (f[0] == null) f[0] = lib.defaultProfile();
        });
        if (f[0] != null || walls[0] > 0 || !Double.isNaN(infill[0])) {
            PrintProfile p = f[0] != null ? f[0] : lib.defaultProfile();
            s.print = walls[0] == 0 && Double.isNaN(infill[0]) ? p : PrintProfile.of(p.filament, walls[0] > 0 ? walls[0] : p.walls, p.lineWidthMm, Double.isNaN(infill[0]) ? p.infill : infill[0]);
        }
        return t;
    }

    /** {@code hint} is in every way of saying it, so most of the 260 fields are passed over without their pattern. */
    private record Place(String hint, Pattern said, LaunchSite site) {
    }

    private static List<Place> places;

    /** The team's fields by the names they get called, then every NAR club by its full name or its initials. */
    private static synchronized List<Place> places() {
        if (places != null) return places;
        List<Place> l = new ArrayList<>();
        l.add(new Place("higg", p("\\b(?:the )?(?:mdra(?:'s)? )?(?:@ )?higgs?(?: dairy)?(?: farms?| field)?\\b"), LaunchSite.MDRA_HIGGS_FARM));
        l.add(new Place("", p("\\b(?:the )?(?:mdra(?:'s)?(?: (?:central )?sod(?: farms?)?| (?:field|launch site))?|(?:central )?sod farms?|centreville)\\b"), LaunchSite.MDRA_SOD_FARM));
        l.add(new Place("", p("\\b(?:spaar(?:'s)?(?: (?:field|site|launch site))?|hambright(?: elementary)?|home field|our field|lancaster(?:,? pa)?)\\b"), LaunchSite.SPAAR_LANCASTER));
        java.util.Map<String, Integer> times = new java.util.HashMap<>();
        List<LaunchSite> clubs = LaunchSite.narClubs();
        for (LaunchSite c : clubs) times.merge(initials(clubName(c)), 1, Integer::sum);
        for (LaunchSite c : clubs) {
            String in = initials(clubName(c)), nar = c.id.substring(4);
            l.add(new Place(nar, p("\\bnar ?#? ?" + nar + "\\b"), c));
            for (String name : clubName(c).split(", ")) {
                if (name.contains(" ") || name.matches("[A-Z]{5,}")) l.add(new Place(name.toLowerCase(Locale.ROOT), p("\\b(?:the )?" + Pattern.quote(name) + "\\b"), c));
            }
            // Initials are only a name in capitals, or after "at": some spell words.
            if (in.length() >= 4 && times.get(in) == 1) l.add(new Place(in.toLowerCase(Locale.ROOT), Pattern.compile("\\b" + in + "\\b|(?<=\\bat )" + in.toLowerCase(Locale.ROOT) + "\\b"), c));
        }
        return places = l;
    }

    private static String clubName(LaunchSite c) {
        String n = c.label.substring(c.label.indexOf(" - ") + 3);
        // The town follows the last comma.
        return n.contains(", ") ? n.substring(0, n.lastIndexOf(", ")) : n;
    }

    private static String initials(String name) {
        StringBuilder b = new StringBuilder();
        for (String w : name.split("[ -]+")) if (!w.isEmpty() && Character.isUpperCase(w.charAt(0))) b.append(w.charAt(0));
        return b.toString();
    }

    private static String sites(String t, Slots s) {
        String low = t.toLowerCase(Locale.ROOT);
        for (Place p : places()) {
            if (low.contains(p.hint)) t = take(t, p.said, " qqsite ", m -> {
                if (s.site == null) s.site = p.site;
            });
        }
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
        String id = "MOD" + (m.group(1) == null ? m.group(3) : m.group(1)).replace(" ", "").toUpperCase(Locale.ROOT) + (m.group(2) == null && m.group(4) == null ? "" : "-CAD");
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
