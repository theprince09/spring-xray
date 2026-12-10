package dev.princeraj.springxray.ai;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.princeraj.springxray.config.OpsProperties;
import dev.princeraj.springxray.error.AiUnavailableException;

/** Minimal Gemini generateContent client on the JDK HttpClient. The key travels in a header, never the URL. */
@Component
public class GeminiClient implements AiClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiClient.class);

    private final OpsProperties.Gemini cfg;
    private final ObjectMapper json;
    private final HttpClient http;

    public GeminiClient(OpsProperties.Gemini cfg, ObjectMapper json) {
        this.cfg = cfg;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(cfg.timeout()).build();
    }

    @Override
    public boolean enabled() {
        return cfg.enabled();
    }

    @Override
    public String generate(String systemPrompt, String userPrompt) {
        if (!enabled()) {
            throw new AiUnavailableException("AI explanations aren't switched on for this server.", false);
        }
        Map<String, Object> body = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", systemPrompt))),
                "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", userPrompt)))),
                "generationConfig", Map.of("maxOutputTokens", 1200));
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(cfg.baseUrl() + "/models/" + cfg.model() + ":generateContent"))
                    .timeout(cfg.timeout())
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", cfg.apiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 429) {
                throw new AiUnavailableException("The AI quota for today is used up. The fix notes still apply.", true);
            }
            if (res.statusCode() != 200) {
                log.warn("Gemini returned {}: {}", res.statusCode(), abbreviate(res.body()));
                throw new AiUnavailableException("The AI service didn't answer properly. Try again in a minute.", true);
            }
            String text = extractText(json.readTree(res.body()));
            if (text.isBlank()) {
                throw new AiUnavailableException("The AI service returned an empty answer. Try again.", true);
            }
            return text;
        } catch (IOException e) {
            log.warn("Gemini call failed: {}", e.getMessage());
            throw new AiUnavailableException("Couldn't reach the AI service. Try again in a minute.", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiUnavailableException("The AI request was interrupted.", true);
        }
    }

    /** Joins the answer parts, skipping any "thought" parts that thinking models may include. */
    static String extractText(JsonNode root) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode part : root.path("candidates").path(0).path("content").path("parts")) {
            if (!part.path("thought").asBoolean(false) && part.has("text")) {
                sb.append(part.get("text").asText());
            }
        }
        return sb.toString().trim();
    }

    private static String abbreviate(String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }
}
