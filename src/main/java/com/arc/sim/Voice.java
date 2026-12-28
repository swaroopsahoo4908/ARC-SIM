package com.arc.sim;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;

/**
 * Says the Ask tab's answers. A sentence is made while the one before it plays, lines said before come from
 * {@code OpenRocket/Voice}, and a new prompt cuts off what is left of the old answer.
 */
final class Voice {

    /** Where the sound goes: this computer's speakers, or the page of whoever is hosting. */
    interface Out {
        String format();

        /** Plays it; on this computer, returns when it is over or {@link #stop} is called. */
        void play(byte[] audio) throws Exception;

        void stop();
    }

    private static final long MOST_BYTES = 60L << 20;
    private static final int LONGEST = 600;

    private final Out out;
    private final Consumer<String> trouble;
    private final ExecutorService maker = thread("Ask voice"), player = thread("Ask sound");
    /** Goes up when what's queued should no longer be said. */
    private final AtomicInteger turn = new AtomicInteger();
    private volatile Voicebox.VoiceName voice;

    /** @param trouble told when a line can't be said, and with an empty text when the next one works again */
    Voice(Out out, Consumer<String> trouble) {
        this.out = out;
        this.trouble = trouble;
    }

    static ExecutorService thread(String name) {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    void use(Voicebox.VoiceName v) {
        voice = v;
    }

    Voicebox.VoiceName using() {
        return voice;
    }

    /** @param aside a line that is only worth saying right away, like "okay": slow voices leave it out */
    void say(String text, boolean aside) {
        say(text, aside, true);
    }

    /** @param keep whether the sound is worth keeping for the next time; chat isn't */
    void say(String text, boolean aside, boolean keep) {
        Voicebox.VoiceName v = voice;
        if (v == null || text == null || text.isBlank()) return;
        List<String> parts = sentences(aloud(text));
        if (v.slow()) {
            if (aside) return;
            // The first sentence is the answer; the rest would come long after it was read.
            parts = parts.subList(0, Math.min(1, parts.size()));
        }
        int mine = turn.get();
        for (String p : parts) {
            maker.execute(() -> {
                if (turn.get() != mine) return;
                byte[] sound;
                try {
                    sound = keep ? make(v, p) : Voicebox.speech(v, p, out.format());
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    // One notice, not one a sentence.
                    if (turn.compareAndSet(mine, mine + 1)) trouble.accept(e.getMessage() == null ? e.toString() : e.getMessage());
                    return;
                }
                trouble.accept("");
                player.execute(() -> {
                    if (turn.get() != mine) return;
                    try {
                        out.play(sound);
                    } catch (Exception e) {
                        trouble.accept("Couldn't play the sound: " + e.getMessage());
                    }
                });
            });
        }
    }

    void hush() {
        turn.incrementAndGet();
        out.stop();
    }

    // ------------------------------------------------------------------ the sound

    private static File folder() {
        return new File(new File(AppConfig.appDir(), OutputNaming.OPENROCKET_ROOT_FOLDER), "Voice");
    }

    private byte[] make(Voicebox.VoiceName v, String text) throws Exception {
        String key = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((v.id() + "\n" + text).getBytes(StandardCharsets.UTF_8))).substring(0, 24);
        File f = new File(folder(), key + "." + out.format());
        if (f.isFile() && f.length() > 100) {
            f.setLastModified(System.currentTimeMillis());
            return Files.readAllBytes(f.toPath());
        }
        byte[] b = Voicebox.speech(v, text, out.format());
        try {
            f.getParentFile().mkdirs();
            Files.write(f.toPath(), b);
            sweep(f.getParentFile());
        } catch (IOException ignored) {
            // a full disk only costs the copy
        }
        return b;
    }

    /** Deletes the kept lines. */
    static void forget() {
        File[] all = folder().listFiles((d, n) -> n.endsWith(".wav") || n.endsWith(".mp3"));
        if (all != null) for (File f : all) f.delete();
    }

    /** Drops the lines not said for longest once the folder is over its limit. */
    private static void sweep(File dir) {
        File[] all = dir.listFiles((d, n) -> n.endsWith(".wav") || n.endsWith(".mp3"));
        if (all == null) return;
        long sum = Arrays.stream(all).mapToLong(File::length).sum();
        Arrays.sort(all, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < all.length && sum > MOST_BYTES; i++) {
            sum -= all[i].length();
            all[i].delete();
        }
    }

    /** This computer's speakers. */
    static final class Speakers implements Out {
        private volatile SourceDataLine line;
        private volatile boolean cut;

        @Override
        public String format() {
            return "wav";
        }

        @Override
        public void play(byte[] audio) throws Exception {
            cut = false;
            try (AudioInputStream raw = AudioSystem.getAudioInputStream(new ByteArrayInputStream(audio))) {
                AudioFormat a = raw.getFormat(), pcm = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, a.getSampleRate(), 16, a.getChannels(), 2 * a.getChannels(), a.getSampleRate(), false);
                try (AudioInputStream in = AudioSystem.getAudioInputStream(pcm, raw); SourceDataLine l = AudioSystem.getSourceDataLine(pcm)) {
                    l.open(pcm);
                    line = l;
                    l.start();
                    byte[] b = new byte[8192];
                    for (int n; !cut && (n = in.read(b)) > 0; ) l.write(b, 0, n);
                    if (!cut) l.drain();
                } finally {
                    line = null;
                }
            }
        }

        @Override
        public void stop() {
            cut = true;
            SourceDataLine l = line;
            if (l != null) {
                l.stop();
                l.flush();
            }
        }
    }

    // ------------------------------------------------------------------ the words

    private static final Object[][] WORDS = {
            {"\\s*\\([^)]*\\)", ""},
            // F42T-4 is read letter by letter with its delay; MOD3C-CAD is "mod 3 C".
            {"\\b([A-GO])(\\d{1,3})([A-Z]{0,2})(?:/L)?-(\\d{1,2})\\b", "$1 $2 $3, $4,"},
            {"\\b([A-GO])(\\d{2,3})([A-Z]{0,2})\\b", "$1 $2 $3"},
            {"\\b(?:CSWARC)?MOD ?(\\d)([A-Z])(?:[- ]CAD)?\\b", "mod $1 $2"},
            {"\\+/-", "plus or minus"}, {"\\bmph\\b", "miles an hour"}, {"\\bm/s\\b", "meters a second"}, {"\\bN-s\\b", "newton seconds"}, {"\\bN\\b", "newtons"},
            {"(?<=\\d) ?ft\\b", " feet"}, {"(?<=\\d) ?mm\\b", " millimeters"}, {"(?<=\\d) in chute", " inch chute"}, {"(?<=\\d) ?g\\b", " grams"}, {"(?<=\\d) ?s\\b(?!')", " seconds"}, {"(?<=\\d) ?m\\b", " meters"},
            {"(?<=\\d) ?cal\\b", " calibers"}, {"(?<=\\d) ?%", " percent"}, {"(?<=\\d) ?F\\b", " degrees"}, {"\\bARC\\b", "ark"}, {"\\bNAR\\b", "N A R"}, {"\\bSPAAR\\b", "spar"}, {"\\bMDRA\\b", "M D R A"},
            {"\\bCd\\b", "drag coefficient"}};
    private static final List<Pattern> FIND = Arrays.stream(WORDS).map(w -> Pattern.compile((String) w[0])).toList();

    /** The text as it should be heard: units and motor names spelled out, no brackets. */
    static String aloud(String text) {
        String t = text.replace('\n', ' ');
        for (int i = 0; i < WORDS.length; i++) t = FIND.get(i).matcher(t).replaceAll((String) WORDS[i][1]);
        t = Pattern.compile("\\b1 (nickel|gram|point|mile|meter|second)s\\b").matcher(t).replaceAll("1 $1").replaceAll("\\b1 feet\\b", "1 foot");
        t = t.replaceAll(" +", " ").replaceAll(" ([.,])", "$1").replaceAll(",([.,])", "$1").trim();
        return t.length() <= LONGEST ? t : t.substring(0, t.lastIndexOf(' ', LONGEST)) + ".";
    }

    /** Split after a full stop, but not inside "0.9"; very short ones ride with the next. */
    static List<String> sentences(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("[^.!?]*(?:[.!?](?!\\s|$)[^.!?]*)*[.!?]*(?:\\s+|$)").matcher(text);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            if (m.group().isBlank()) continue;
            b.append(m.group());
            if (b.toString().strip().length() < 25) continue;
            out.add(b.toString().strip());
            b.setLength(0);
        }
        if (!b.toString().isBlank()) out.add(b.toString().strip());
        return out;
    }

    static String start(List<AskParser.Task> tasks) {
        String k = tasks.get(0).kind;
        boolean slow = tasks.stream().anyMatch(t -> List.of("setup", "days", "hours", "design", "weather", "sweep", "fins", "card", "motors").contains(t.kind));
        return AskText.reply(tasks.size() > 2 ? "start many" : slow ? "start long" : k.equals("fly") ? "start fly" : k.equals("tunnel") || k.equals("speeds") ? "start tunnel" : "start");
    }
}
