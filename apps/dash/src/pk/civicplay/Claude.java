package pk.civicplay;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * The Claude API, called directly over HTTPS (one small request type, so the 60 MB Java SDK would cost
 * more than it saves on a head unit). One conversation per drive: it is kept, append-only, for five
 * minutes after the last question so follow-ups work.
 *
 * Claude can search the web (weather, news, scores, opening hours) and use two tools that act on the
 * car: start navigation, and open an app.
 */
final class Claude {
    interface Actions {
        /** Runs a tool call; returns what to tell Claude. */
        String navigate(String destination);
        String openApp(String app);
    }

    static String URL_MESSAGES = "https://api.anthropic.com/v1/messages";   // not final: tests point it at a local server
    static final String MODEL = "claude-opus-5-5";
    static final long FORGET_AFTER_MS = 5 * 60 * 1000;

    private final String key;
    private final Actions actions;
    private JSONArray history = new JSONArray();
    private long lastAt;

    Claude(String key, Actions actions) {
        this.key = key;
        this.actions = actions;
    }

    static String system(boolean devanagari) {
        return "You are Claude, a voice assistant built into the owner's car, a 2023 Honda Civic in Pakistan. "
            + "The owner speaks Urdu while driving. Their words reach you through speech recognition, so expect "
            + "misheard words and answer what they most likely meant.\n"
            + (devanagari
                ? "Reply in spoken Urdu, written in Devanagari script (the car's voice can only read Devanagari): "
                + "use the same everyday Urdu words a Pakistani speaker would say, not formal Hindi.\n"
                : "Reply in Urdu, written in Urdu script.\n")
            + "Your reply is read aloud by the car while they drive, so: keep it short, one to three sentences unless "
            + "they ask for more; no lists, headings, markdown, emojis or links; write numbers, times and distances "
            + "the way they are spoken.\n"
            + "Use web search for anything current: weather, news, cricket scores, prices, traffic, opening hours. "
            + "To start Google Maps navigation, use navigate: the destination \"Home\" and \"Work\" are the places saved "
            + "in the owner's Google Maps; anything else is searched like an address or place name. To open YouTube, "
            + "Netflix, YouTube Music or Google Maps, use open_app. You cannot control anything else in the car.";
    }

    private static JSONArray tools(JSONObject location) throws JSONException {
        JSONObject search = new JSONObject().put("type", "web_search_20260318").put("name", "web_search").put("max_uses", 3);
        if (location != null) search.put("user_location", location);
        JSONObject navProps = new JSONObject().put("destination", new JSONObject().put("type", "string")
            .put("description", "\"Home\", \"Work\", or an address or place name"));
        JSONObject nav = new JSONObject().put("name", "navigate")
            .put("description", "Start Google Maps turn-by-turn navigation to a destination.")
            .put("strict", true)
            .put("input_schema", new JSONObject().put("type", "object").put("properties", navProps)
                .put("required", new JSONArray().put("destination")).put("additionalProperties", false));
        JSONObject appProps = new JSONObject().put("app", new JSONObject().put("type", "string")
            .put("enum", new JSONArray().put("youtube").put("netflix").put("youtube_music").put("maps")));
        JSONObject open = new JSONObject().put("name", "open_app")
            .put("description", "Open an app on the car's screen.")
            .put("strict", true)
            .put("input_schema", new JSONObject().put("type", "object").put("properties", appProps)
                .put("required", new JSONArray().put("app")).put("additionalProperties", false));
        return new JSONArray().put(search).put(nav).put(open);
    }

    /**
     * Asks one question and returns the text to speak. Blocking: call off the main thread.
     * @param context short facts for this question (time, place), sent with it rather than in the system prompt
     */
    String ask(String question, String context, JSONObject location, boolean devanagari) throws Exception {
        long now = System.currentTimeMillis();
        if (now - lastAt > FORGET_AFTER_MS) history = new JSONArray();
        lastAt = now;
        String text = (context == null || context.isEmpty()) ? question : "[" + context + "]\n" + question;
        history.put(new JSONObject().put("role", "user").put("content", text));

        StringBuilder spoken = new StringBuilder();
        for (int round = 0; round < 6; round++) {
            JSONObject body = new JSONObject()
                .put("model", MODEL)
                .put("max_tokens", 4096)
                .put("output_config", new JSONObject().put("effort", "low"))   // quick spoken answers
                .put("fallbacks", "default")                                   // a policy decline is retried on another model
                .put("system", system(devanagari))
                .put("tools", tools(location))
                .put("messages", history);
            JSONObject res;
            try { res = post(body); }
            catch (ApiError e) {
                if (e.code != 400 || location == null || !String.valueOf(e.getMessage()).contains("web_search")) throw e;
                location = null;   // the search tool refused the place: ask again without it
                body.put("tools", tools(null));
                res = post(body);
            }
            JSONArray content = res.optJSONArray("content");
            if (content == null) content = new JSONArray();
            // Keep Claude's turn exactly as returned (thinking blocks included): the history stays append-only.
            history.put(new JSONObject().put("role", "assistant").put("content", content));
            JSONArray results = new JSONArray();
            for (int i = 0; i < content.length(); i++) {
                JSONObject b = content.getJSONObject(i);
                String type = b.optString("type");
                if ("text".equals(type)) spoken.append(b.optString("text"));
                else if ("tool_use".equals(type)) {
                    JSONObject in = b.optJSONObject("input");
                    String out;
                    try {
                        if ("navigate".equals(b.optString("name"))) out = actions.navigate(in == null ? "" : in.optString("destination"));
                        else if ("open_app".equals(b.optString("name"))) out = actions.openApp(in == null ? "" : in.optString("app"));
                        else out = "Unknown tool";
                    } catch (Throwable t) { out = "Failed: " + t.getMessage(); }
                    results.put(new JSONObject().put("type", "tool_result").put("tool_use_id", b.optString("id")).put("content", out));
                }
            }
            String stop = res.optString("stop_reason");
            if ("tool_use".equals(stop) && results.length() > 0) {
                history.put(new JSONObject().put("role", "user").put("content", results));
                continue;
            }
            if ("pause_turn".equals(stop)) continue;               // a long web search: let it carry on
            if ("refusal".equals(stop) && spoken.length() == 0) return devanagari ? "माफ़ कीजिए, इसमें मैं मदद नहीं कर सकता।" : "معاف کیجیے، اس میں میں مدد نہیں کر سکتا۔";
            break;
        }
        return speakable(spoken.toString());
    }

    void forget() { history = new JSONArray(); }

    private JSONObject post(JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(URL_MESSAGES).openConnection();
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(10000);
            c.setReadTimeout(90000);
            c.setDoOutput(true);
            c.setRequestProperty("content-type", "application/json");
            c.setRequestProperty("x-api-key", key);
            c.setRequestProperty("anthropic-version", "2026-10-21");
            c.setRequestProperty("anthropic-beta", "server-side-fallback-2026-07-01");
            OutputStream o = c.getOutputStream();
            o.write(body.toString().getBytes(StandardCharsets.UTF_8));
            o.close();
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = read(in);
            if (code >= 400) {
                String msg = text;
                try { msg = new JSONObject(text).getJSONObject("error").optString("message", text); } catch (Throwable ignored) { }
                throw new ApiError(code, msg);
            }
            return new JSONObject(text);
        } finally {
            c.disconnect();
        }
    }

    static final class ApiError extends Exception {
        final int code;
        ApiError(int code, String msg) { super(msg); this.code = code; }
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Removes what a voice should not read: markdown, links, citation marks. */
    static String speakable(String s) {
        s = s.replaceAll("https?://\\S+", "");
        s = s.replaceAll("[*_#`>|~\\[\\]]", "");
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }
}
