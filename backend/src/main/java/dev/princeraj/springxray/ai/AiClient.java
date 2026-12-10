package dev.princeraj.springxray.ai;

/** Seam for tests: the real implementation calls Gemini. */
public interface AiClient {

    boolean enabled();

    String generate(String systemPrompt, String userPrompt);
}
