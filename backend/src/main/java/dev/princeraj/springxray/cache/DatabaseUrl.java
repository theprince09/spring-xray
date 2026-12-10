package dev.princeraj.springxray.cache;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Neon and Render hand out URLs like {@code postgres://user:pass@host/db?sslmode=require};
 * JDBC wants {@code jdbc:postgresql://host/db?sslmode=require} with the credentials separate.
 */
public record DatabaseUrl(String jdbcUrl, String username, String password) {

    public static DatabaseUrl parse(String raw) {
        String s = raw.trim();
        if (s.startsWith("jdbc:")) {
            return new DatabaseUrl(s, null, null); // credentials already in the query string
        }
        if (!s.startsWith("postgres://") && !s.startsWith("postgresql://")) {
            throw new IllegalArgumentException("DATABASE_URL must start with postgres:// or jdbc:postgresql://");
        }
        URI u = URI.create(s);
        String user = null;
        String pass = null;
        if (u.getRawUserInfo() != null) {
            String[] parts = u.getRawUserInfo().split(":", 2);
            user = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
            pass = parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : null;
        }
        String query = u.getRawQuery() == null ? "sslmode=require" : u.getRawQuery();
        if (!query.contains("sslmode=")) {
            query += "&sslmode=require";
        }
        // Neon adds channel_binding=require; the JDBC driver doesn't know that parameter.
        query = query.replaceAll("(^|&)channel_binding=[^&]*", "").replaceFirst("^&", "");
        String port = u.getPort() > 0 ? ":" + u.getPort() : "";
        return new DatabaseUrl("jdbc:postgresql://" + u.getHost() + port + u.getRawPath() + "?" + query, user, pass);
    }
}
