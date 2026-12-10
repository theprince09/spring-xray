package dev.princeraj.springxray.analysis;

/**
 * Who may call an endpoint, as far as the code says.
 *
 * @param roles  e.g. "ADMIN" or "ADMIN, MANAGER" when the level is ROLE
 * @param source where the decision comes from, e.g. "SecurityConfig.java:42" or "@PreAuthorize"
 */
public record EndpointAccess(Level level, String roles, String source, String file, int line) {

    public enum Level {
        OPEN,           // the app has no Spring Security at all
        PUBLIC,         // permitAll()
        AUTHENTICATED,  // any logged-in user
        ROLE,           // a specific role or authority
        CUSTOM,         // access(...) or a @PreAuthorize expression we don't model
        DENIED,         // denyAll()
        UNMATCHED       // a security config exists, but no rule in it matches this path
    }

    int strictness() {
        return switch (level) {
            case OPEN, PUBLIC -> 0;
            case UNMATCHED -> 1;
            case AUTHENTICATED -> 2;
            case ROLE, CUSTOM -> 3;
            case DENIED -> 4;
        };
    }

    boolean isPublic() {
        return level == Level.OPEN || level == Level.PUBLIC;
    }
}
