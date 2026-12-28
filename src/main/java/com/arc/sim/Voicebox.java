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
 * Turns text into speech with the Voicebox app on this computer (voicebox.sh, its OpenAI-style audio routes). Only a
 * loopback address is accepted: what is said never leaves the machine.
 */
final class Voicebox {

    static final String URL_SETTING = "voice.url", DEFAULT_URL = "http://127.0.0.1:17493", DEFAULT_VOICE = "kokoro:af_heart";

    /** @param slow the engine takes longer to speak than the speech lasts */
    record VoiceName(String id, String name, String engine, boolean own, boolean slow) {
        @Override
        public String toString() {
            return name + (own ? slow ? " (yours, slow to answer)" : " (yours)" : "");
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
            throw new IOException("Voicebox isn't open.");
        }
    }

    /** Your own voices, then Kokoro's English ones. */
    static List<VoiceName> voices() throws IOException, InterruptedException {
        HttpResponse<byte[]> r = send(HttpRequest.newBuilder(at("/v1/audio/voices")).timeout(Duration.ofSeconds(8)).GET().build());
        if (r.statusCode() != 200) throw new IOException("Voicebox answered with an error (" + r.statusCode() + ").");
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

    /** @param format wav or mp3 */
    static byte[] speech(VoiceName voice, String text, String format) throws IOException, InterruptedException {
        String body = Json.write(Json.map("model", voice.own ? "tts-1" : voice.engine, "voice", voice.id, "input", text, "response_format", format));
        HttpResponse<byte[]> r = send(HttpRequest.newBuilder(at("/v1/audio/speech")).timeout(Duration.ofSeconds(180)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
        if (r.statusCode() == 200 && r.body().length > 100) return r.body();
        String why = new String(r.body(), StandardCharsets.UTF_8);
        try {
            Map<String, Object> m = Json.obj(Json.parse(why));
            why = m.get("error") instanceof Map<?, ?> e ? Json.str(Json.obj(e), "message", why) : Json.str(m, "detail", why);
        } catch (RuntimeException ignored) {
            // not JSON: shown as it came
        }
        throw new IOException("Voicebox: " + (why.length() > 200 ? why.substring(0, 200) : why));
    }
}
