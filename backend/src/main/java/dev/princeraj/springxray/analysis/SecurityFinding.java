package dev.princeraj.springxray.analysis;

/**
 * One finding from the Security & Config X-Ray. Like smells, every finding comes from a fixed rule,
 * never from a model. Secret values are never included: {@code snippet} has them replaced with dots.
 *
 * @param profile the Spring profile a config finding applies to, or null for the default profile
 */
public record SecurityFinding(
        Rule rule,
        Smell.Severity severity,
        String title,
        String detail,
        String fix,
        String file,
        int line,
        String profile,
        String snippet) {

    public enum Category { SECURITY, CONFIG }

    public enum Rule {
        HARDCODED_SECRET(Category.CONFIG, "Secrets written into the code or config"),
        ENV_FILE_COMMITTED(Category.CONFIG, "Committed .env files"),
        DDL_AUTO(Category.CONFIG, "Hibernate managing the database schema"),
        ACTUATOR_EXPOSED(Category.CONFIG, "Actuator endpoints open over HTTP"),
        H2_CONSOLE(Category.CONFIG, "H2 web console switched on"),
        ERROR_DETAILS(Category.CONFIG, "Error responses that show internals"),
        SQL_LOGGING(Category.CONFIG, "SQL printed to the log"),
        DEBUG_LOGGING(Category.CONFIG, "Debug logging outside development"),
        NO_SPRING_SECURITY(Category.SECURITY, "No Spring Security"),
        ANY_REQUEST_PERMIT_ALL(Category.SECURITY, "Every unlisted request is public"),
        PUBLIC_WRITE_ENDPOINT(Category.SECURITY, "Write endpoints anyone can call"),
        CSRF_DISABLED(Category.SECURITY, "CSRF protection turned off"),
        CORS_ANY_ORIGIN(Category.SECURITY, "CORS open to every website"),
        WEAK_PASSWORD_ENCODER(Category.SECURITY, "Passwords stored without a strong hash"),
        FRAME_OPTIONS_DISABLED(Category.SECURITY, "Clickjacking protection turned off");

        private final Category category;
        private final String label;

        Rule(Category category, String label) {
            this.category = category;
            this.label = label;
        }

        public Category category() {
            return category;
        }

        public String label() {
            return label;
        }
    }
}
