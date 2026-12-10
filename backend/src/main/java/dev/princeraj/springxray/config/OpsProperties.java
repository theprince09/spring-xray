package dev.princeraj.springxray.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Operational settings: rate limits, the AI provider and caching. All overridable through env vars. */
public final class OpsProperties {

    private OpsProperties() {
    }

    @ConfigurationProperties(prefix = "xray.rate")
    public record Rate(
            Duration window,
            int analysesPerWindow,
            int explainsPerWindow,
            int maxConcurrentAnalyses,
            boolean trustForwardedFor) {
    }

    @ConfigurationProperties(prefix = "xray.gemini")
    public record Gemini(String apiKey, String model, String baseUrl, Duration timeout) {

        public boolean enabled() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    @ConfigurationProperties(prefix = "xray.cache")
    public record Cache(int memoryMb, Duration memoryTtl, String databaseUrl, int keepDays) {

        public boolean hasDatabase() {
            return databaseUrl != null && !databaseUrl.isBlank();
        }
    }
}
