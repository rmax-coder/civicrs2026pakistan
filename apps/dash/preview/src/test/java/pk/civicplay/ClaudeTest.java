package pk.civicplay;

import com.sun.net.httpserver.HttpServer;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The Hey Claude conversation against a fake Messages API: request shape, tool loop, append-only history. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = App.class)
public class ClaudeTest {
    @Test public void navigateHomeToolLoop() throws Exception {
        final List<JSONObject> bodies = new ArrayList<>();
        final List<String> headers = new ArrayList<>();
        final String[] replies = {
            // 1: Claude thinks, then calls navigate(Home)
            "{\"id\":\"m1\",\"type\":\"message\",\"role\":\"assistant\",\"stop_reason\":\"tool_use\",\"content\":["
                + "{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"sig1\"},"
                + "{\"type\":\"tool_use\",\"id\":\"tu1\",\"name\":\"navigate\",\"input\":{\"destination\":\"Home\"}}]}",
            // 2: the spoken answer, with markdown and a link to strip
            "{\"id\":\"m2\",\"type\":\"message\",\"role\":\"assistant\",\"stop_reason\":\"end_turn\",\"content\":["
                + "{\"type\":\"text\",\"text\":\"**ٹھیک ہے**، گھر کا راستہ شروع کر دیا۔ https://maps.example\"}]}"};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", ex -> {
            byte[] in = ex.getRequestBody().readAllBytes();
            synchronized (bodies) {
                try { bodies.add(new JSONObject(new String(in, StandardCharsets.UTF_8))); } catch (Exception e) { throw new RuntimeException(e); }
                headers.add(ex.getRequestHeaders().getFirst("x-api-key") + "|" + ex.getRequestHeaders().getFirst("anthropic-version")
                    + "|" + ex.getRequestHeaders().getFirst("anthropic-beta"));
            }
            byte[] out = replies[Math.min(bodies.size(), replies.length) - 1].getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("content-type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            try (OutputStream o = ex.getResponseBody()) { o.write(out); }
        });
        server.start();
        Claude.URL_MESSAGES = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/messages";
        final List<String> navigated = new ArrayList<>();
        Claude c = new Claude("sk-ant-test", new Claude.Actions() {
            @Override public String navigate(String d) { navigated.add(d); return "Navigation to " + d + " started"; }
            @Override public String openApp(String a) { return "opened"; }
        });
        String spoken = c.ask("مجھے گھر لے چلو", "Now: Tuesday", null, false);
        server.stop(0);

        assertEquals(List.of("Home"), navigated);
        assertEquals(2, bodies.size());
        assertEquals("sk-ant-test|2026-10-21|server-side-fallback-2026-07-01", headers.get(0));
        JSONObject first = bodies.get(0), second = bodies.get(1);
        assertEquals("claude-opus-5-5", first.getString("model"));
        assertEquals("low", first.getJSONObject("output_config").getString("effort"));
        assertEquals("default", first.getString("fallbacks"));
        assertFalse(first.has("thinking"));
        JSONArray tools = first.getJSONArray("tools");
        assertEquals("web_search_20260318", tools.getJSONObject(0).getString("type"));
        assertEquals("navigate", tools.getJSONObject(1).getString("name"));
        assertTrue(tools.getJSONObject(1).getBoolean("strict"));
        assertEquals("open_app", tools.getJSONObject(2).getString("name"));
        // Second request: the first two messages unchanged, Claude's turn exactly as returned, then the tool result.
        JSONArray m = second.getJSONArray("messages");
        assertEquals(3, m.length());
        assertEquals(first.getJSONArray("messages").getJSONObject(0).toString(), m.getJSONObject(0).toString());
        assertEquals("sig1", m.getJSONObject(1).getJSONArray("content").getJSONObject(0).getString("signature"));
        JSONObject result = m.getJSONObject(2).getJSONArray("content").getJSONObject(0);
        assertEquals("tool_result", result.getString("type"));
        assertEquals("tu1", result.getString("tool_use_id"));
        assertTrue(m.getJSONObject(0).getString("content").startsWith("[Now: Tuesday]\n"));
        // Spoken text: markdown and links removed.
        assertFalse(spoken.contains("*"));
        assertFalse(spoken.contains("http"));
        assertTrue(spoken.startsWith("ٹھیک ہے"));
        System.out.println("claude loop ok: spoken = " + spoken);
    }

    @Test public void wakePhraseParsing() {
        assertTrue(VoiceService.isWake("{\"result\":[{\"word\":\"hey\",\"conf\":1},{\"word\":\"claude\",\"conf\":0.97}],\"text\":\"hey claude\"}"));
        assertFalse(VoiceService.isWake("{\"result\":[{\"word\":\"hey\",\"conf\":1},{\"word\":\"cloud\",\"conf\":1}],\"text\":\"hey cloud\"}"));
        assertFalse(VoiceService.isWake("{\"result\":[{\"word\":\"claude\",\"conf\":1}],\"text\":\"claude\"}"));
        assertFalse(VoiceService.isWake("{\"text\":\"\"}"));
    }
}
