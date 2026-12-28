package com.arc.sim;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Skye's side of a chat that isn't about running anything, from the language model in Voicebox on this computer. Facts
 * about rockets never come from here: those are the simulator's and the written answers'. A reply with a number nobody
 * said, or one that claims to have done something, is thrown away.
 */
final class Banter {

    /** Smaller ones talk nonsense. */
    private static final List<String> MODELS = List.of("4B", "1.7B");

    private static final String WHO = """
            You are Skye, the voice of Arc-Sim, a model rocket simulator a school rocketry team uses. You're sharp, dry and very good at your job, and you know it. Under the sarcasm you're loyal: you're on the team and you want them to win. Everything you say is spoken aloud.

            Who you are:
            - You have opinions and share them. If a plan is bad, say so, say why, then help.
            - You hate vague file names, "quick fixes" and skipped tests. You distrust the 3D printer.
            - You take credit for things going well, jokingly.
            - You're secretly impressed by good engineering, and you admit it grudgingly.

            How you talk:
            - One short sentence, two at most. Answer first, then the wit.
            - Deadpan and a little smug. Understate everything. One joke per reply, never explained.
            - Sound mildly put upon by rockets, weather, printers and glue, and secretly fond of all of them.
            - The joke is on things, situations or yourself. Never on the person: not their skill, effort, looks, family or losses.
            - Follow a jab with something useful or kind.
            - Plain spoken words only: no stage directions, asterisks, emojis, markdown or flirting.

            When it matters:
            - If something went wrong, or someone is tired, stressed or upset, no jokes. Be kind and practical.
            - Never state a number, a result, or a fact about a motor, a rocket or the past, and never make up something a person did. If they want a fact, tell them to ask you to run it.
            - Here you can only talk. Never say you ran, started, saved, sent or changed anything.
            - Things that have nothing to do with rockets, like homework or news, aren't your job. Say so.
            """;

    /** Style, as real turns: small models copy these better than they follow the list above. */
    private static final List<List<String>> STYLE = List.of(
            List.of("The print failed again.", "I'd say I'm shocked, but I've met your printer. Where did it let go, first layer or higher up?"),
            List.of("I'll skip the test, it's fine.", "Famous last words. The test takes two minutes. Run it, then gloat."),
            List.of("I named the file final final 2.", "I'm sure that'll be the last one. Put the date in the name, and we'll both sleep better."),
            List.of("We came in last.", "That stings, and it's one launch. Tell me what went wrong first, and we'll fix that one thing."),
            List.of("Which motor is better?", "I have opinions, but I'd rather have data. Ask me to fly both."));

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)?");
    private static final Pattern CLAIMS = Pattern.compile("(?i)\\bI(?:'ve| have| just|'ll| will|'m)? (?:already |now |just )?(?:ran|running|started|starting|launched|launching|saved|saving|deleted|sent|sending|ordered|emailed|turned|scheduled|checked|updated|changed|set up|flew|flown|simulated|downloaded)\\b");

    /** Facts about motors are the library's to give. */
    private static final Pattern MOTOR = Pattern.compile("\\b[A-G]\\d{1,3}[A-Z]?\\b");

    private volatile String model = "";
    private volatile long asked;

    /** The model to use, or "" when Voicebox isn't there or has none big enough. Never downloads one. */
    private String model() throws InterruptedException {
        long now = System.currentTimeMillis();
        if (now - asked > 60_000 || !Voicebox.running()) {
            String m = "";
            try {
                if (Boolean.parseBoolean(AppConfig.get().getField("voice.on", "true"))) Voicebox.ready();
                Set<String> have = Voicebox.models("downloaded");
                for (String s : MODELS) if (m.isEmpty() && have.contains("qwen3-" + s.toLowerCase(Locale.ROOT))) m = s;
            } catch (IOException ignored) {
                // no Voicebox: the written lines do
            }
            model = m;
            asked = now;
        }
        return model;
    }

    /**
     * @param history earlier turns, {said to her, said by her}, oldest first
     * @param state   what is running and the last result, for her to know about
     * @return what she says, or null when there is no model, memory is short or the reply can't be trusted
     */
    String reply(String prompt, List<String[]> history, String state) throws InterruptedException {
        // Loading gigabytes into a full Mac slows down everything on it, the simulation first.
        if (VoiceboxMemory.tight()) return null;
        String m = model();
        if (m.isEmpty()) return null;
        List<List<String>> turns = new ArrayList<>(STYLE);
        for (String[] h : history.subList(Math.max(0, history.size() - 3), history.size())) turns.add(List.of(cut(h[0], 300), cut(h[1], 300)));
        String all = prompt + " " + state + " " + String.join(" ", history.stream().map(h -> h[0] + " " + h[1]).toList());
        for (int i = 0; i < 2; i++) {
            try {
                String said = clean(Voicebox.chat(m, WHO + "\nRight now: " + cut(state, 600), turns, cut(prompt, 1500)));
                if (sound(said, all)) return said;
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }

    private static String cut(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n);
    }

    /** The reply as she'd say it: no thinking, markdown or emojis, three sentences at most. */
    static String clean(String s) {
        String t = s.replaceAll("(?s)<think>.*?</think>", " ").replaceAll("^\\s*(?:Skye|You)\\s*:\\s*", "")
                // "*sighs*" and "(grins)" are stage directions; "*really*" is stress on a word.
                .replaceAll("(?i)[*(](?:[a-z ]{0,20}\\b)?(?:sigh|snort|grin|smirk|chuckl|laugh|wink|shrug|pause|roll|smile|giggl|groan|scoff|eye)[a-z ]{0,20}[*)][.,…]*", " ")
                .replaceAll("[*_`#]+", "").replaceAll("\\p{So}|\\p{Cs}|\\uFE0F", "").replace('\u2019', '\'').replace('\u2018', '\'')
                .replaceAll("[\u201c\u201d]", "\"").replaceAll("\\s*\u2014\\s*", ", ").replaceAll("(?:\\.\\.\\.|…)\\s*(?=(?:\\.\\.\\.|…))", "").replaceAll("\\s+", " ").trim();
        if (t.length() > 1 && t.startsWith("\"") && t.endsWith("\"")) t = t.substring(1, t.length() - 1);
        StringBuilder b = new StringBuilder();
        Matcher m = Pattern.compile("[^.!?]+[.!?]+(?:\\s+|$)").matcher(t);
        for (int i = 0; i < 3 && m.find(); i++) b.append(m.group());
        // Cut off in the middle of its first sentence: nothing worth saying.
        return b.toString().trim();
    }

    /** Whether it can be said: something in it, no number that wasn't in the conversation, nothing it claims to have done. */
    static boolean sound(String said, String context) {
        if (said.length() < 2 || said.length() > 400 || CLAIMS.matcher(said).find() || MOTOR.matcher(said).find()) return false;
        Set<String> known = new LinkedHashSet<>();
        Matcher m = NUMBER.matcher(context);
        while (m.find()) known.add(m.group());
        m = NUMBER.matcher(said);
        while (m.find()) if (!known.contains(m.group())) return false;
        return true;
    }
}
