package dev.princeraj.springxray.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Typed view of the {@code xray.*} block in application.yml. */
@ConfigurationProperties(prefix = "xray")
public record XrayProperties(Github github, Limits limits, Cors cors) {

    public record Github(
            String apiBase,
            String codeloadBase,
            String token,
            Duration connectTimeout,
            Duration downloadTimeout) {

        public boolean hasToken() {
            return token != null && !token.isBlank();
        }
    }

    public record Limits(long maxZipBytes, int maxJavaFiles, long maxFileBytes) {
    }

    public record Cors(List<String> allowedOrigins) {
    }
}
