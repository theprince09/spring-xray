package dev.princeraj.springxray.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class GeminiClientTest {

    @Test
    void skipsThoughtPartsAndJoinsTheRest() throws Exception {
        String body = """
                {"candidates":[{"content":{"parts":[
                  {"text":"thinking about it","thought":true},
                  {"text":"Use constructor "},
                  {"text":"injection."}]}}]}
                """;
        assertThat(GeminiClient.extractText(new ObjectMapper().readTree(body))).isEqualTo("Use constructor injection.");
    }

    @Test
    void emptyWhenNoCandidates() throws Exception {
        assertThat(GeminiClient.extractText(new ObjectMapper().readTree("{\"promptFeedback\":{}}"))).isEmpty();
    }
}
