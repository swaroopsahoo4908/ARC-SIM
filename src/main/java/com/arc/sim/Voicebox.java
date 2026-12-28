package com.arc.sim;

import com.arc.sim.lib.Json;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns text into speech with Voicebox on this computer (voicebox.sh, its OpenAI-style audio routes). The app itself
 * needn't be open: {@link VoiceboxEngine} starts its engine. Only a loopback address is accepted: what is said never leaves the machine.
 */
final class Voicebox {

    static final String URL_SETTING = "voice.url", DEFAULT_URL = "http://127.0.0.1:17493", DEFAULT_VOICE = "kokoro:af_heart";

    /** @param slow the engine takes longer to speak than the speech lasts */
    record VoiceName(String id, String name, String engine, boolean own, boolean slow) {
        @Override
        public String toString() {
            return name.replaceFirst("(?i) fast$", "") + (own ? slow ? " (yours, slow to answer)" : " (yours)" : "");
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).version(HttpClient.Version.HTTP_1_1).build();

    private Voicebox() {
    }

    private static URI at(String path) throws IOException {
        String base = AppConfig.get().getField(URL_SETTING, DEFAULT_URL).trim().replaceAll("/+$", "");
        URI u;
        try {
            u = URI.create(base + path);
        } catch (IllegalArgumentException e) {
            throw new IOException("The Voicebox address isn't a web address: " + base);
        }
        if (!"http".equals(u.getScheme()) || u.getHost() == null || !u.getHost().matches("localhost|127\\.\\d+\\.\\d+\\.\\d+|\\[::1]") || !InetAddress.getByName(u.getHost()).isLoopbackAddress()) {
            throw new IOException("Voicebox has to be on this computer, like " + DEFAULT_URL + ".");
        }
        return u;
    }

    private static HttpResponse<byte[]> send(HttpRequest r) throws IOException, InterruptedException {
        try {
            return HTTP.send(r, HttpResponse.BodyHandlers.ofByteArray());
        } catch (java.net.ConnectException | java.net.http.HttpConnectTimeoutException e) {
            throw new IOException(VoiceboxEngine.installed() ? "Voicebox's engine isn't running." : "Voicebox isn't on this computer.");
        }
    }

    /** Starts the engine if nothing answers. */
    static void ready() throws IOException, InterruptedException {
        VoiceboxEngine.ready(at(""));
    }

    static boolean running() {
        try {
            return VoiceboxEngine.running(at(""));
        } catch (IOException e) {
            return false;
        }
    }

    /** Lets an engine Arc-Sim started outlive it, for the Voicebox app that is using it. */
    static void keepEngine() {
        try {
            send(HttpRequest.newBuilder(at("/watchdog/disable")).timeout(Duration.ofSeconds(2)).POST(HttpRequest.BodyPublishers.noBody()).build());
        } catch (IOException ignored) {
            // it has gone already
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Notes where the models are, in case they were moved, for the next time the engine is started from here. */
    private static void noteModels() throws InterruptedException {
        try {
            HttpResponse<byte[]> r = send(HttpRequest.newBuilder(at("/models/cache-dir")).timeout(Duration.ofSeconds(5)).GET().build());
            if (r.statusCode() == 200) AppConfig.get().setField("voice.models", Json.str(Json.obj(Json.parse(new String(r.body(), StandardCharsets.UTF_8))), "path", ""));
        } catch (IOException | RuntimeException ignored) {
            // an older Voicebox: its usual folder is used
        }
    }

    /** Names of Voicebox's models with {@code state} set: "downloaded" (on disk) or "loaded" (in memory). */
    static java.util.Set<String> models(String state) throws IOException, InterruptedException {
        HttpResponse<byte[]> r = send(HttpRequest.newBuilder(at("/models/status")).timeout(Duration.ofSeconds(15)).GET().build());
        java.util.Set<String> out = new java.util.HashSet<>();
        if (r.statusCode() != 200) return out;
        for (Object o : Json.arr(Json.obj(Json.parse(new String(r.body(), StandardCharsets.UTF_8))).get("models"))) {
            Map<String, Object> m = Json.obj(o);
            if (Json.bool(m, state, false)) out.add(Json.str(m, "model_name", ""));
        }
        return out;
    }

    /** Takes a model out of memory; it stays on disk. */
    static void unload(String model) throws IOException, InterruptedException {
        send(HttpRequest.newBuilder(at("/models/" + model + "/unload")).timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    /** The name Voicebox lists an engine's model under. */
    private static String modelOf(String engine) {
        return engine.equals("qwen_voice_design") ? "qwen-voice-design-1.7B" : engine;
    }

    /** One reply from the language model; {@code turns} are {them, her} pairs said before (eight at most). */
    static String chat(String size, String system, List<List<String>> turns, String prompt) throws IOException, InterruptedException {
        String body = Json.write(Json.map("prompt", prompt, "system", system, "model_size", size, "max_tokens", 70, "temperature", 0.6, "examples", turns));
        HttpResponse<byte[]> r = VoiceboxMemory.with("qwen3-" + size.toLowerCase(Locale.ROOT), VoiceboxMemory.chatIdleMs, () -> send(HttpRequest.newBuilder(at("/llm/generate")).timeout(Duration.ofSeconds(60)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build()));
        if (r.statusCode() != 200) throw new IOException("Voicebox's language model answered with an error (" + r.statusCode() + ").");
        return Json.str(Json.obj(Json.parse(new String(r.body(), StandardCharsets.UTF_8))), "text", "");
    }

    /** Your own voices, then Kokoro's English ones. */
    static List<VoiceName> voices() throws IOException, InterruptedException {
        ready();
        HttpResponse<byte[]> r = send(HttpRequest.newBuilder(at("/v1/audio/voices")).timeout(Duration.ofSeconds(8)).GET().build());
        if (r.statusCode() != 200) throw new IOException("Voicebox answered with an error (" + r.statusCode() + ").");
        noteModels();
        return read(new String(r.body(), StandardCharsets.UTF_8));
    }

    static List<VoiceName> read(String body) {
        Object root = Json.parse(body);
        Map<String, Object> m = root instanceof Map<?, ?> ? Json.obj(root) : Map.of();
        List<Object> all = root instanceof List<?> ? Json.arr(root) : m.get("voices") != null ? Json.arr(m.get("voices")) : Json.arr(m.get("data"));
        List<VoiceName> own = new ArrayList<>(), presets = new ArrayList<>();
        for (Object o : all) {
            Map<String, Object> v = Json.obj(o);
            String id = Json.str(v, "id", ""), engine = Json.str(v, "engine", ""), name = Json.str(v, "name", id);
            if (id.isEmpty()) continue;
            if (Json.str(v, "source", "").equals("profile")) own.add(new VoiceName(id, name, engine, true, engine.startsWith("qwen") || engine.startsWith("chatterbox")));
            else if (engine.equals("kokoro") && Json.str(v, "language", "en").toLowerCase(Locale.ROOT).startsWith("en")) presets.add(new VoiceName(id, name, engine, false, false));
        }
        own.addAll(presets);
        return own;
    }

    /** The voice with this id, else your own fast voice (Skye), else Kokoro's Heart, else the first one; null when there are none. */
    static VoiceName pick(List<VoiceName> all, String id) {
        return all.stream().filter(v -> v.id.equals(id)).findFirst()
                .orElse(all.stream().filter(v -> v.own && !v.slow).findFirst()
                        .orElse(all.stream().filter(v -> v.id.equals(DEFAULT_VOICE)).findFirst().orElse(all.isEmpty() ? null : all.get(0))));
    }

    /** @param format wav or mp3 */
    static byte[] speech(VoiceName voice, String text, String format) throws IOException, InterruptedException {
        try {
            return once(voice, text, format);
        } catch (Busy e) {
            // The GPU drops work when something else on the computer resets it; the next try goes through.
            Thread.sleep(500);
            return once(voice, text, format);
        }
    }

    private static final class Busy extends IOException {
        Busy(String m) {
            super(m);
        }
    }

    private static byte[] once(VoiceName voice, String text, String format) throws IOException, InterruptedException {
        ready();
        String body = Json.write(Json.map("model", voice.own ? "tts-1" : voice.engine, "voice", voice.id, "input", text, "response_format", format));
        HttpResponse<byte[]> r = VoiceboxMemory.with(modelOf(voice.engine), VoiceboxMemory.voiceIdleMs, () -> send(HttpRequest.newBuilder(at("/v1/audio/speech")).timeout(Duration.ofSeconds(180)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build()));
        if (r.statusCode() == 200 && r.body().length > 100) return r.body();
        String why = new String(r.body(), StandardCharsets.UTF_8);
        try {
            Map<String, Object> m = Json.obj(Json.parse(why));
            why = m.get("error") instanceof Map<?, ?> e ? Json.str(Json.obj(e), "message", why) : Json.str(m, "detail", why);
        } catch (RuntimeException ignored) {
            // not JSON: shown as it came
        }
        why = "Voicebox: " + (why.length() > 200 ? why.substring(0, 200) : why);
        throw r.statusCode() >= 500 ? new Busy(why) : new IOException(why);
    }
}
