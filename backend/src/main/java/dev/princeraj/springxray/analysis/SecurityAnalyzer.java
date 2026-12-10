package dev.princeraj.springxray.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.util.AntPathMatcher;

import dev.princeraj.springxray.analysis.EndpointAccess.Level;
import dev.princeraj.springxray.analysis.ParsedType.Annotations;
import dev.princeraj.springxray.analysis.ParsedType.MethodInfo;
import dev.princeraj.springxray.analysis.SecurityFinding.Rule;
import dev.princeraj.springxray.analysis.SecurityReport.AccessRule;
import dev.princeraj.springxray.analysis.Smell.Severity;
import dev.princeraj.springxray.fetch.ConfigFile;
import dev.princeraj.springxray.fetch.SourceFile;

/**
 * Security & Config X-Ray: reads the Spring Security filter chain, method-security annotations and the
 * application config, and works out who can call each endpoint plus a list of risky settings.
 *
 * Everything is a fixed rule over text and AST facts, so results are repeatable. Secret values are
 * never copied into a finding: titles and details name the key, snippets show dots instead of the value.
 */
final class SecurityAnalyzer {

    record Result(SecurityReport report, List<Endpoint> endpoints) {
    }

    static final String MASK = "••••••••";
    static final int MAX_PUBLIC_WRITE_FINDINGS = 8;

    // ---- names and values ---------------------------------------------------------------------

    private static final Pattern DEV_PROFILE = Pattern.compile(
            "(?i)(^|[-_,. ])(dev|develop|development|local|test|tests|testing|h2|demo|debug|ci|it|embedded|sandbox)($|[-_,. ])");
    private static final Pattern SECRET_NAME = Pattern.compile(
            "(?i)(password|passwd|secret|token|api[_.-]?key|private[_.-]?key|access[_.-]?key|credential|signing[_.-]?key"
                    + "|encryption[_.-]?key|(^|[_.-])pwd$|(^|[_.-])key$)");
    private static final Pattern NOT_SECRET_NAME = Pattern.compile(
            "(?i)(expir|validity|ttl|header|prefix|type|name|uri|url|enabled|length|lifetime|duration|timeout|issuer"
                    + "|audience|path|endpoint|param|regex|pattern|message|msg|label|field|column|attribute|cookie|policy"
                    + "|strategy|size|seconds|millis|days|hours|minutes|algorithm|location|file|reset|forgot|encoder"
                    + "|generator|service|repository|request|response|dto|count|attempt|hint|placeholder|error|invalid"
                    + "|mismatch|required|public|format|template|subject|storage|cache|claim|annotation|head$|start)");
    /** A name ending in "key": group 1 is the word before it ("LOGIN_TOKEN" in LOGIN_TOKEN_KEY, "online" in online-key). */
    private static final Pattern KEY_SUFFIX = Pattern.compile("(?i)^(?:(.*?)[_.-]?)?key$");
    private static final Pattern SECRET_KEY_WORD = Pattern.compile(
            "(?i).*(^|[_.-]|[a-z])(api|private|access|secret|signing|sign|encryption|encrypt|crypt|crypto|jwt|hmac|aes|master"
                    + "|license|app|client)$");
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?i)^(<.*>|.*your.*|x{3,}|\\*{3,}|\\.{3,}|todo|tbd|.*replace.*|.*placeholder.*|.*example.*|dummy|null|none"
                    + "|empty|true|false|-|\\?+)$");
    /** "Bearer", a key prefix like "online-token-" or "captcha:", or a lookup path like "migration.halo.run/backup-password". */
    private static final Pattern NOT_A_SECRET_VALUE = Pattern.compile(
            "(?i)^(bearer\\s*|basic\\s*|[a-z][a-z0-9_.-]*[-_:]|[a-z0-9-]+(\\.[a-z0-9-]+)+/[a-z0-9/._-]+)$");
    /** Build settings of a web frontend (Vue, Vite, React, Next): public by design, so the file holds nothing private. */
    private static final Pattern FRONTEND_ENV_KEY = Pattern.compile(
            "^(VUE_APP_\\w*|VUE_CLI_\\w*|VITE_\\w*|REACT_APP_\\w*|NEXT_PUBLIC_\\w*|NUXT_PUBLIC_\\w*|NODE_ENV|ENV|BASE_URL|PUBLIC_URL|PORT|BROWSER)$");
    /** "EMAIL_ADMIN_PASSWORD", "google_api_key", "customerPassword": the name of a setting or message, not its value. */
    private static final Pattern NAMES_A_SECRET = Pattern.compile(
            "^(?=.*(?i:password|passwd|token|secret|key))([A-Z][A-Z0-9]*(_[A-Z0-9]+)+|[a-z][a-z0-9]*(_[a-z0-9]+)+|[a-z]+([A-Z][a-z0-9]*)+)$");
    private static final Pattern ENV_ONLY = Pattern.compile("^\\$\\{[^:}]+}$");
    private static final Pattern ENV_WITH_DEFAULT = Pattern.compile("^\\$\\{[^:}]+:(.*)}$");
    private static final Pattern URL_CREDENTIALS = Pattern.compile("://[^/\\s:@]+:([^@\\s/]+)@");

    /** Well-known key formats that are secret wherever they appear. */
    private static final Map<String, Pattern> TOKEN_FORMATS = new java.util.LinkedHashMap<>();
    static {
        TOKEN_FORMATS.put("An AWS access key", Pattern.compile("AKIA[0-9A-Z]{16}"));
        TOKEN_FORMATS.put("A GitHub token", Pattern.compile("(ghp|gho|ghs|ghu)_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{60,}"));
        TOKEN_FORMATS.put("A Google API key", Pattern.compile("AIza[0-9A-Za-z_-]{35}"));
        TOKEN_FORMATS.put("A Stripe secret key", Pattern.compile("sk_live_[0-9A-Za-z]{20,}"));
        TOKEN_FORMATS.put("An OpenAI-style API key", Pattern.compile("sk-(proj-)?[A-Za-z0-9_-]{32,}"));
        TOKEN_FORMATS.put("A Slack token", Pattern.compile("xox[abprs]-[0-9A-Za-z-]{10,}"));
        TOKEN_FORMATS.put("A private key", Pattern.compile("-----BEGIN (RSA |EC |DSA |OPENSSH )?PRIVATE KEY-----"));
    }

    // ---- Java patterns --------------------------------------------------------------------------

    private static final Pattern PUBLIC_MARKER_NAME = Pattern.compile("(?i)anon|permitall|public|ignoreauth|nologin|skipauth");
    private static final Pattern CLASS_REF = Pattern.compile("\\b([A-Z]\\w*)\\.class\\b");
    private static final Pattern SHIRO_PUT = Pattern.compile("\\.put\\(\\s*\"([^\"]+)\"\\s*,\\s*\"([^\"]+)\"\\s*\\)");
    private static final Pattern STRING = Pattern.compile("\"((?:[^\"\\\\\\n]|\\\\.)*)\"");
    private static final Pattern JAVA_SECRET_CONST = Pattern.compile(
            "\\bString\\s+(\\w+)\\s*=\\s*\"((?:[^\"\\\\\\n]|\\\\.){6,})\"");
    private static final Pattern VALUE_DEFAULT = Pattern.compile(
            "@Value\\s*\\(\\s*\"\\$\\{([^}:\"]+):([^}\"]+)}\"\\s*\\)");
    private static final Pattern INLINE_PASSWORD = Pattern.compile(
            "\\.password\\s*\\(\\s*(?:[\\w.]+\\.encode\\s*\\(\\s*)?\"([^\"\\n]+)\"");
    private static final Pattern NOOP = Pattern.compile("\\bNoOpPasswordEncoder\\b|\"\\{noop}");
    private static final Pattern WEAK_HASH = Pattern.compile(
            "\\b(Md5PasswordEncoder|ShaPasswordEncoder|StandardPasswordEncoder|LdapShaPasswordEncoder|MessageDigestPasswordEncoder)\\b");
    private static final Pattern DEFAULT_ENCODER = Pattern.compile("\\bwithDefaultPasswordEncoder\\s*\\(");
    private static final Pattern CORS_STAR = Pattern.compile(
            "\\b(allowedOrigins|allowedOriginPatterns|addAllowedOrigin|addAllowedOriginPattern)\\s*\\(\\s*\"\\*\""
                    + "|\\b(setAllowedOrigins|setAllowedOriginPatterns)\\s*\\(\\s*(?:List\\.of|Arrays\\.asList|Collections\\.singletonList)\\s*\\(\\s*\"\\*\"");
    private static final Pattern CORS_CREDENTIALS = Pattern.compile("\\b(allowCredentials|setAllowCredentials)\\s*\\(\\s*true");
    private static final Pattern CSRF_OFF = Pattern.compile(
            "\\bcsrf\\s*\\(\\s*\\)\\s*\\.\\s*disable\\s*\\(|\\bcsrf\\s*\\(\\s*[\\w.]+::disable\\s*\\)"
                    + "|\\bcsrf\\s*\\(\\s*(\\w+)\\s*->\\s*\\1\\s*\\.\\s*disable\\s*\\(\\s*\\)\\s*\\)");
    private static final Pattern FRAMES_OFF = Pattern.compile(
            "\\bframeOptions\\s*\\(\\s*\\)\\s*\\.\\s*disable\\s*\\(|\\bframeOptions\\s*\\(\\s*[\\w.]+::disable\\s*\\)"
                    + "|\\bframeOptions\\s*\\(\\s*(\\w+)\\s*->\\s*\\1\\s*\\.\\s*disable\\s*\\(\\s*\\)\\s*\\)");
    private static final Pattern MATCHER_CALL = Pattern.compile(
            "\\b(requestMatchers|antMatchers|mvcMatchers|regexMatchers|pathMatchers|anyRequest|anyExchange)\\s*\\(");
    private static final Pattern ACCESS_VERB = Pattern.compile(
            "\\s*\\.\\s*(permitAll|authenticated|fullyAuthenticated|rememberMe|anonymous|denyAll|hasRole|hasAnyRole"
                    + "|hasAuthority|hasAnyAuthority|access|hasIpAddress)\\s*\\(");
    private static final Pattern HTTP_METHOD = Pattern.compile("HttpMethod\\.(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS)");
    private static final Set<String> VERBS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    private static final Pattern IDENT = Pattern.compile("\\b([A-Za-z_]\\w*)\\b");
    private static final Pattern ARRAY_CONST = Pattern.compile(
            "\\b(?:String\\s*\\[\\s*]|List<String>|Set<String>)\\s+(\\w+)\\s*=\\s*(?:new\\s+String\\s*\\[\\s*]\\s*)?"
                    + "(?:\\{|List\\.of\\s*\\(|Set\\.of\\s*\\(|Arrays\\.asList\\s*\\()([^;]*?)[})]\\s*;");
    private static final Pattern STRING_CONST = Pattern.compile("\\bString\\s+(\\w+)\\s*=\\s*\"([^\"\\n]*)\"\\s*;");
    private static final Pattern QUOTED_ROLE = Pattern.compile("'([^']+)'");
    private static final Pattern AUTH_PATH = Pattern.compile(
            "(?i)(login|logout|signin|sign-in|signup|sign-up|register|auth|token|refresh|password|forgot|reset|verify"
                    + "|confirm|webhook|oauth|callback|otp|activate)");
    /** POST /users, POST /api/v1/accounts: creating an account, i.e. sign-up, which is public on purpose. */
    private static final Pattern SIGN_UP = Pattern.compile("(?i).*/(users?|accounts?|members?|customers?)/?$");
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final List<ParsedType> types;
    private final Map<String, ClassKind> kinds;
    private final List<Src> sources = new ArrayList<>();
    private final Map<String, Src> byPath = new HashMap<>();
    private final List<ConfigFile> configs;
    private final boolean springSecurity;
    private final ArchitectureGraph.Mode mode;

    private final List<SecurityFinding> findings = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();
    private final List<AccessRule> rules = new ArrayList<>();
    private final Map<String, List<String>> constants = new HashMap<>();
    private boolean customChain;
    private final List<String> chainFiles = new ArrayList<>();
    /** Project annotations the security config turns into permitAll() paths, e.g. eladmin's @AnonymousAccess. */
    private final Set<String> publicMarkers = new HashSet<>();
    /** Apache Shiro or Sa-Token instead of Spring Security, or null. */
    private String otherFramework;
    private final Map<String, String> frameworkFiles = new HashMap<>();
    private final List<AccessRule> shiroRules = new ArrayList<>();
    private final Modules modules;
    private boolean tokenAuth;
    private boolean methodSecurity;

    private SecurityAnalyzer(List<ParsedType> types, Map<String, ClassKind> kinds, List<SourceFile> files,
            List<ConfigFile> configs, boolean springSecurity, ArchitectureGraph.Mode mode, Modules modules) {
        this.types = types;
        this.modules = modules;
        this.kinds = kinds;
        for (SourceFile f : files) {
            Src s = new Src(f.path(), f.content(), stripComments(f.content()));
            sources.add(s);
            byPath.put(f.path(), s);
        }
        this.configs = configs;
        this.springSecurity = springSecurity;
        this.mode = mode;
    }

    static Result analyze(List<ParsedType> types, Map<String, ClassKind> kinds, List<Endpoint> endpoints,
            List<SourceFile> mainFiles, List<ConfigFile> mainConfigs, boolean springSecurity,
            ArchitectureGraph.Mode mode, Modules modules) {
        SecurityAnalyzer a = new SecurityAnalyzer(types, kinds, mainFiles, mainConfigs, springSecurity, mode, modules);
        return a.run(endpoints);
    }

    private Result run(List<Endpoint> endpoints) {
        for (ConfigFile c : configs) {
            List<ConfigReader.Prop> props = ConfigReader.read(c);
            if (c.isEnvFile()) {
                envFile(c, props);
            } else {
                configRules(c, props);
            }
        }

        for (Src s : sources) {
            collectConstants(s);
            String code = s.code;
            boolean chain = code.contains("SecurityFilterChain") || code.contains("SecurityWebFilterChain")
                    || code.contains("WebSecurityConfigurerAdapter")
                    || code.contains("HttpSecurity") && (code.contains("authorizeRequests") || code.contains("authorizeHttpRequests"));
            customChain |= chain;
            if (chain) {
                chainFiles.add(s.path);
            }
            tokenAuth |= code.contains("SessionCreationPolicy.STATELESS") || code.contains("oauth2ResourceServer")
                    || code.contains("io.jsonwebtoken") || code.contains("com.auth0.jwt")
                    || code.contains("BearerTokenAuthenticationFilter");
            methodSecurity |= code.contains("EnableMethodSecurity") || code.contains("EnableGlobalMethodSecurity")
                    || code.contains("EnableReactiveMethodSecurity");
        }
        Set<String> annotationTypes = new HashSet<>();
        types.stream().filter(t -> t.typeKind() == ParsedType.TypeKind.ANNOTATION).forEach(t -> annotationTypes.add(t.simpleName()));
        boolean anyPermitAll = sources.stream().anyMatch(s -> s.code.contains("permitAll"));
        for (Src s : sources) {
            // e.g. eladmin: AnonTagUtils collects handlers carrying @AnonymousAccess and the chain permits them.
            if (anyPermitAll) {
                Matcher m = CLASS_REF.matcher(s.code);
                while (m.find()) {
                    String n = m.group(1);
                    if (annotationTypes.contains(n) && PUBLIC_MARKER_NAME.matcher(n).find()) {
                        publicMarkers.add(n);
                    }
                }
            }
            if (s.code.contains("org.apache.shiro")) {
                otherFramework = "Apache Shiro";
                frameworkFiles.put(s.path, otherFramework);
                if (s.code.contains("ShiroFilterFactoryBean") || s.code.contains("FilterChainDefinition")) {
                    shiroChain(s);
                }
            } else if (s.code.contains("cn.dev33.satoken")) {
                otherFramework = otherFramework == null ? "Sa-Token" : otherFramework;
                frameworkFiles.put(s.path, "Sa-Token");
            }
        }
        for (Src s : sources) {
            javaSecrets(s);
            passwordEncoders(s);
            corsConfig(s);
            if (s.code.contains("HttpSecurity") || s.code.contains("WebSecurityConfigurerAdapter")) {
                securityChain(s);
            }
        }
        crossOriginAnnotations();

        List<Endpoint> withAccess = endpoints.stream().map(e -> e.withAccess(accessOf(e))).toList();
        endpointFindings(withAccess);

        findings.sort(Comparator.comparing(SecurityFinding::severity)
                .thenComparing(SecurityFinding::rule)
                .thenComparing(f -> f.file() == null ? "" : f.file())
                .thenComparingInt(SecurityFinding::line));

        Map<Level, Integer> access = new EnumMap<>(Level.class);
        withAccess.forEach(e -> access.merge(e.access().level(), 1, Integer::sum));
        Map<Severity, Integer> counts = new EnumMap<>(Severity.class);
        for (Severity s : Severity.values()) {
            counts.put(s, 0);
        }
        findings.forEach(f -> counts.merge(f.severity(), 1, Integer::sum));

        List<String> configNames = configs.stream().map(c -> {
            Matcher m = Pattern.compile("(?:application|bootstrap)-([A-Za-z0-9_.-]+)\\.").matcher(c.fileName());
            return m.find() ? c.path() + " (" + m.group(1) + ")" : c.path();
        }).toList();

        List<AccessRule> allRules = new ArrayList<>(rules);
        allRules.addAll(shiroRules);
        SecurityReport report = new SecurityReport(springSecurity, customChain, List.copyOf(allRules), access,
                List.copyOf(findings), configNames, counts);
        return new Result(report, withAccess);
    }

    // ---- config files ---------------------------------------------------------------------------

    private void configRules(ConfigFile c, List<ConfigReader.Prop> props) {
        String[] lines = c.content().split("\r?\n", -1);
        for (ConfigReader.Prop p : props) {
            boolean dev = isDev(p.profile());
            String value = effective(p.value());
            String where = "`" + c.fileName() + "`" + (p.profile() != null && !c.fileName().contains(p.profile())
                    ? " (profile " + p.profile() + ")" : "");
            String line = rawLine(lines, p.line());

            if (value != null && (p.is("spring.jpa.hibernate.ddl-auto") || p.is("spring.jpa.properties.hibernate.hbm2ddl.auto")
                    || p.is("hibernate.hbm2ddl.auto"))) {
                String v = value.toLowerCase(Locale.ROOT);
                if (!dev && (v.equals("create") || v.equals("create-drop"))) {
                    add(Rule.DDL_AUTO, Severity.HIGH, "Database tables are dropped on every start",
                            "`" + p.key() + "=" + v + "` in " + where + " makes Hibernate drop and recreate every table "
                                    + "when the app starts. Whatever was stored in that database is gone after a restart.",
                            "Use `validate` (or `none`) outside development and change the schema with Flyway or Liquibase.",
                            c, p, line);
                } else if (!dev && v.equals("update")) {
                    add(Rule.DDL_AUTO, Severity.MEDIUM, "Hibernate changes the database schema by itself",
                            "`" + p.key() + "=update` in " + where + " lets Hibernate alter tables at startup. It adds "
                                    + "columns but never removes or renames them, so the real schema drifts away from the code.",
                            "Use `validate` outside development and change the schema with Flyway or Liquibase.",
                            c, p, line);
                }
            }

            if (value != null && p.is("management.endpoints.web.exposure.include")) {
                List<String> parts = List.of(value.toLowerCase(Locale.ROOT).replace(" ", "").split(","));
                List<String> risky = parts.stream()
                        .filter(Set.of("env", "heapdump", "threaddump", "configprops", "shutdown", "loggers", "beans",
                                "mappings", "httpexchanges", "logfile")::contains)
                        .toList();
                if (parts.contains("*")) {
                    add(Rule.ACTUATOR_EXPOSED, dev ? Severity.LOW : Severity.HIGH, "Every actuator endpoint is reachable over HTTP",
                            "`exposure.include=*` in " + where + " publishes all actuator endpoints, including /actuator/env "
                                    + "and /actuator/heapdump. They can reveal config values, memory contents and internal URLs.",
                            "Expose only what you need, usually `health` and `info`, and put the rest behind Spring Security.",
                            c, p, line);
                } else if (!risky.isEmpty()) {
                    add(Rule.ACTUATOR_EXPOSED, dev ? Severity.LOW : Severity.HIGH,
                            "Sensitive actuator endpoints are exposed: " + String.join(", ", risky),
                            where + " exposes " + String.join(", ", risky) + " over HTTP. These show internal settings, "
                                    + "logs or memory, and some can change the running app.",
                            "Keep these off the web, or require an admin role for /actuator/**.", c, p, line);
                }
            }
            if (value != null && !dev && (p.is("management.endpoint.shutdown.enabled") && value.equalsIgnoreCase("true")
                    || p.is("management.endpoint.shutdown.access") && value.equalsIgnoreCase("unrestricted"))) {
                add(Rule.ACTUATOR_EXPOSED, Severity.HIGH, "The shutdown endpoint is switched on",
                        where + " enables /actuator/shutdown. If it is reachable, one POST request stops the app.",
                        "Remove this setting unless an operator really needs it, and protect /actuator/** if you keep it.",
                        c, p, line);
            }
            if (value != null && !dev && p.is("management.endpoint.env.show-values") && value.equalsIgnoreCase("always")) {
                add(Rule.ACTUATOR_EXPOSED, Severity.MEDIUM, "Actuator shows config values unmasked",
                        "`env.show-values=always` in " + where + " makes /actuator/env and /actuator/configprops print "
                                + "real values, passwords included, instead of stars.",
                        "Use `when-authorized` with a role, or leave the default (`never`).", c, p, line);
            }

            if (value != null && p.is("spring.h2.console.enabled") && value.equalsIgnoreCase("true") && !dev) {
                boolean others = props.stream().anyMatch(o -> o.is("spring.h2.console.settings.web-allow-others")
                        && "true".equalsIgnoreCase(effective(o.value())));
                add(Rule.H2_CONSOLE, others ? Severity.HIGH : Severity.MEDIUM, "The H2 database console is on",
                        "`spring.h2.console.enabled=true` in " + where + " serves a web page that runs any SQL against the "
                                + "database" + (others ? ", and `web-allow-others=true` lets other machines open it." : "."),
                        "Turn it on only in a dev profile, e.g. in application-dev.yml.", c, p, line);
            }

            if (value != null && !dev && p.is("server.error.include-stacktrace") && value.equalsIgnoreCase("always")) {
                add(Rule.ERROR_DETAILS, Severity.MEDIUM, "Error responses include the stack trace",
                        "`include-stacktrace=always` in " + where + " sends the Java stack trace to whoever caused the "
                                + "error, which maps out your classes, libraries and versions for an attacker.",
                        "Use `never` (the default) or `on-param` and log the trace on the server instead.", c, p, line);
            }
            if (value != null && !dev && p.is("server.error.include-exception") && value.equalsIgnoreCase("true")) {
                add(Rule.ERROR_DETAILS, Severity.LOW, "Error responses name the exception class",
                        "`include-exception=true` in " + where + " tells callers which exception was thrown.",
                        "Leave it off and log the exception on the server.", c, p, line);
            }

            if (value != null && !dev && (p.is("spring.jpa.show-sql") || p.is("spring.jpa.properties.hibernate.show_sql"))
                    && value.equalsIgnoreCase("true")) {
                add(Rule.SQL_LOGGING, Severity.LOW, "Every SQL statement is printed",
                        "`show-sql=true` in " + where + " writes each query to standard output. It slows the app down "
                                + "and can put personal data into the logs.",
                        "Turn it on only in a dev profile, or use `logging.level.org.hibernate.SQL=debug` there.",
                        c, p, line);
            }
            if (value != null && !dev && (p.is("logging.level.root") || p.is("logging.level.org.springframework.security"))
                    && (value.equalsIgnoreCase("debug") || value.equalsIgnoreCase("trace"))) {
                add(Rule.DEBUG_LOGGING, Severity.LOW, "Debug logging is on for " + p.key().substring("logging.level.".length()),
                        "`" + p.key() + "=" + value.toLowerCase(Locale.ROOT) + "` in " + where + " logs request details "
                                + (p.key().toLowerCase(Locale.ROOT).contains("security") ? "and authentication decisions " : "")
                                + "outside a dev profile, which fills the logs and can leak user data.",
                        "Use `info` by default and raise the level only in a dev profile.", c, p, line);
            }

            secretInConfig(c, p, dev, where, line);
        }
    }

    private void secretInConfig(ConfigFile c, ConfigReader.Prop p, boolean dev, String where, String line) {
        String raw = unquote(p.value());
        for (Map.Entry<String, Pattern> fmt : TOKEN_FORMATS.entrySet()) {
            Matcher m = fmt.getValue().matcher(raw);
            if (m.find()) {
                add(Rule.HARDCODED_SECRET, Severity.HIGH, fmt.getKey() + " is in " + c.fileName(),
                        "`" + p.key() + "` in " + where + " holds what looks like " + lower(fmt.getKey())
                                + ". Anyone who can read the repo can use it, and it stays in git history.",
                        "Revoke this key now, then read it from an environment variable instead.",
                        c, p, mask(line, m.group()));
                return;
            }
        }
        Matcher url = URL_CREDENTIALS.matcher(raw);
        if (url.find() && !url.group(1).startsWith("${")) {
            add(Rule.HARDCODED_SECRET, dev ? Severity.LOW : Severity.HIGH, "A password is written into a connection URL",
                    "`" + p.key() + "` in " + where + " has a user name and password inside the URL.",
                    "Put the password in an environment variable and keep only `${DB_PASSWORD}` in the file.",
                    c, p, mask(line, url.group(1)));
            return;
        }
        if (!isSecretName(p.key())) {
            return;
        }
        boolean fallback = ENV_WITH_DEFAULT.matcher(raw).matches();
        String secret = secretValue(raw);
        if (secret == null) {
            return;
        }
        add(Rule.HARDCODED_SECRET, dev ? Severity.LOW : fallback ? Severity.MEDIUM : Severity.HIGH,
                fallback ? "A secret has a built-in fallback value" : "A secret is written into " + c.fileName(),
                "`" + p.key() + "` in " + where + (fallback
                        ? " reads an environment variable but falls back to a fixed value when it isn't set, so the "
                                + "app quietly runs with the value from git."
                        : " is a literal value. Anyone who can read the repo can use it, and it stays in git history."),
                "Use `${ENV_VAR}` with no default, set the real value on the server, and change the one that was committed.",
                c, p, mask(line, secret));
    }

    private void envFile(ConfigFile c, List<ConfigReader.Prop> props) {
        String[] lines = c.content().split("\r?\n", -1);
        List<ConfigReader.Prop> secrets = props.stream()
                .filter(p -> isSecretName(p.key()) && secretValue(unquote(p.value())) != null
                        || TOKEN_FORMATS.values().stream().anyMatch(t -> t.matcher(p.value()).find()))
                .toList();
        if (!secrets.isEmpty()) {
            ConfigReader.Prop first = secrets.get(0);
            List<String> names = secrets.stream().map(ConfigReader.Prop::key).distinct().limit(6).toList();
            add(Rule.ENV_FILE_COMMITTED, Severity.HIGH,
                    "A .env file with " + secrets.size() + (secrets.size() == 1 ? " secret is" : " secrets is") + " in the repo",
                    "`" + c.path() + "` is committed with values for " + String.join(", ", names)
                            + (secrets.size() > names.size() ? " and more" : "")
                            + ". Anyone who can see the repo can read them, and they stay in git history after you delete the file.",
                    "Change these secrets now, delete the file, add `.env` to .gitignore and commit a `.env.example` with empty values.",
                    c, first, mask(rawLine(lines, first.line()), secretValue(unquote(first.value())) != null
                            ? secretValue(unquote(first.value())) : first.value()));
        } else if (!props.isEmpty() && !props.stream().allMatch(p -> FRONTEND_ENV_KEY.matcher(p.key()).matches())) {
            add(Rule.ENV_FILE_COMMITTED, Severity.LOW, "A .env file is in the repo",
                    "`" + c.path() + "` is committed. None of its " + props.size() + " settings look like secrets, but "
                            + "teams usually keep .env out of git so local values never get pushed by accident.",
                    "Add `.env` to .gitignore and commit a `.env.example` instead.", c, props.get(0), null);
        }
    }

    // ---- Java sources --------------------------------------------------------------------------

    private void javaSecrets(Src s) {
        Matcher m = JAVA_SECRET_CONST.matcher(s.code);
        while (m.find()) {
            String name = m.group(1);
            String value = m.group(2);
            if (isSecretName(name) && looksLikeSecretLiteral(value)) {
                addJava(Rule.HARDCODED_SECRET, Severity.HIGH, "A secret is written into the code",
                        "`" + name + "` in " + s.fileName() + " holds a literal value. Anyone who can read the repo can use "
                                + "it, for example to sign their own login tokens, and it stays in git history.",
                        "Read it from configuration with `@Value(\"${...}\")` and an environment variable, and change the "
                                + "value that was committed.",
                        s, m.start(), value);
            }
        }
        m = VALUE_DEFAULT.matcher(s.code);
        while (m.find()) {
            String key = m.group(1);
            String def = m.group(2);
            if (isSecretName(key) && secretValue(def) != null) {
                addJava(Rule.HARDCODED_SECRET, Severity.MEDIUM, "A secret has a built-in fallback value",
                        "`@Value` for `" + key + "` in " + s.fileName() + " falls back to a fixed value when the setting is "
                                + "missing, so the app quietly runs with the value from git.",
                        "Drop the default after the colon so startup fails loudly when the secret isn't set.",
                        s, m.start(), def);
            }
        }
        if (s.code.contains("withUsername") || s.code.contains("InMemoryUserDetailsManager")
                || s.code.contains("User.builder") || s.code.contains("withDefaultPasswordEncoder")) {
            m = INLINE_PASSWORD.matcher(s.code);
            while (m.find()) {
                String pw = m.group(1);
                if (pw.startsWith("{bcrypt}") || pw.startsWith("$2") || pw.startsWith("{argon") || pw.startsWith("{scrypt}")
                        || pw.startsWith("{pbkdf2}")) {
                    continue;
                }
                addJava(Rule.HARDCODED_SECRET, Severity.HIGH, "A login password is written into the code",
                        "An in-memory user in " + s.fileName() + " gets a fixed password. Anyone who reads the repo can log "
                                + "in as that user wherever this code runs.",
                        "Load users from a database or identity provider, or read the password from an environment variable.",
                        s, m.start(), pw);
            }
        }
        for (Map.Entry<String, Pattern> fmt : TOKEN_FORMATS.entrySet()) {
            Matcher t = fmt.getValue().matcher(s.code);
            if (t.find()) {
                addJava(Rule.HARDCODED_SECRET, Severity.HIGH, fmt.getKey() + " is in the code",
                        s.fileName() + " contains what looks like " + lower(fmt.getKey())
                                + ". Anyone who can read the repo can use it, and it stays in git history.",
                        "Revoke this key now, then read it from an environment variable instead.", s, t.start(), t.group());
            }
        }
    }

    private void passwordEncoders(Src s) {
        int at = firstNonImport(s, NOOP);
        if (at >= 0) {
            addJava(Rule.WEAK_PASSWORD_ENCODER, Severity.HIGH, "Passwords are stored as plain text",
                    s.fileName() + " uses NoOpPasswordEncoder or {noop}, so passwords are saved and compared as typed. "
                            + "One database leak exposes every user's password.",
                    "Use `PasswordEncoderFactories.createDelegatingPasswordEncoder()` or `new BCryptPasswordEncoder()`.",
                    s, at, null);
        }
        Matcher weak = WEAK_HASH.matcher(s.code);
        while (weak.find()) {
            if (!s.rawLineAt(weak.start()).strip().startsWith("import")) {
                addJava(Rule.WEAK_PASSWORD_ENCODER, Severity.HIGH, "Passwords use a weak, fast hash",
                        s.fileName() + " uses " + weak.group(1) + ". Fast hashes like MD5 and SHA can be cracked by the "
                                + "billion per second once a database leaks.",
                        "Switch to BCrypt or Argon2 through `createDelegatingPasswordEncoder()`, which can still read old hashes.",
                        s, weak.start(), null);
                break;
            }
        }
        at = firstNonImport(s, DEFAULT_ENCODER);
        if (at >= 0) {
            addJava(Rule.WEAK_PASSWORD_ENCODER, Severity.MEDIUM, "Users are built with withDefaultPasswordEncoder()",
                    s.fileName() + " uses a helper that Spring marks as for demos only: the plain password sits in the "
                            + "code and is hashed when the app starts.",
                    "Store users with already-hashed passwords, or load them from a database.", s, at, null);
        }
    }

    private void corsConfig(Src s) {
        Matcher m = CORS_STAR.matcher(s.code);
        if (!m.find()) {
            return;
        }
        String call = m.group(1) != null ? m.group(1) : m.group(2);
        boolean patterns = call.toLowerCase(Locale.ROOT).contains("pattern");
        boolean credentials = CORS_CREDENTIALS.matcher(s.code).find();
        if (patterns && credentials) {
            addJava(Rule.CORS_ANY_ORIGIN, Severity.HIGH, "CORS lets any website call the API with the user's cookies",
                    "`" + call + "(\"*\")` together with `allowCredentials(true)` in " + s.fileName() + " lets JavaScript "
                            + "on any website send logged-in requests from a visitor's browser and read the answers.",
                    "List the exact frontends you serve, e.g. `allowedOrigins(\"https://app.example.com\")`, read from config.",
                    s, m.start(), null);
        } else {
            addJava(Rule.CORS_ANY_ORIGIN, Severity.MEDIUM, "CORS lets any website call the API",
                    "`" + call + "(\"*\")` in " + s.fileName() + " lets JavaScript on any website call this API from a "
                            + "visitor's browser. Fine for a truly public API, rarely what an app with logins wants.",
                    "List the exact frontends you serve, e.g. `allowedOrigins(\"https://app.example.com\")`, read from config.",
                    s, m.start(), null);
        }
    }

    private void crossOriginAnnotations() {
        for (ParsedType t : types) {
            Src s = byPath.get(t.path());
            if (s == null) {
                continue;
            }
            int line = -1;
            boolean creds = false;
            if (anyOrigin(t.annotations())) {
                line = t.line();
                creds = "true".equals(t.annotations().first("CrossOrigin", "allowCredentials"));
            } else {
                for (MethodInfo m : t.methods()) {
                    if (anyOrigin(m.annotations())) {
                        line = m.line();
                        creds = "true".equals(m.annotations().first("CrossOrigin", "allowCredentials"));
                        break;
                    }
                }
            }
            if (line < 0) {
                continue;
            }
            int at = findLine(s, line, "@CrossOrigin");
            add(new SecurityFinding(Rule.CORS_ANY_ORIGIN, creds ? Severity.HIGH : Severity.MEDIUM,
                    "@CrossOrigin lets any website call " + t.simpleName(),
                    "`@CrossOrigin` without `origins` in " + t.simpleName() + " allows every origin" + (creds
                            ? ", and `allowCredentials = \"true\"` sends the user's cookies along."
                            : ". JavaScript on any website can call these endpoints from a visitor's browser."),
                    "Name the allowed frontends: `@CrossOrigin(origins = \"https://app.example.com\")`, or configure CORS once globally.",
                    t.path(), at, null, s.rawLine(at)));
        }
    }

    private static boolean anyOrigin(Annotations a) {
        if (!a.has("CrossOrigin")) {
            return false;
        }
        List<String> origins = new ArrayList<>(a.all("CrossOrigin", "origins", "value", "originPatterns"));
        return origins.isEmpty() || origins.contains("*");
    }

    // ---- the filter chain ----------------------------------------------------------------------

    private void securityChain(Src s) {
        String code = s.code;
        Matcher csrf = CSRF_OFF.matcher(code);
        if (csrf.find()) {
            if (tokenAuth) {
                addJava(Rule.CSRF_DISABLED, Severity.LOW, "CSRF protection is turned off",
                        "CSRF is disabled in " + s.fileName() + ". This app looks like a token-based API (JWT or OAuth2 "
                                + "resource server), where that is normal because browsers don't attach tokens by themselves.",
                        "Keep it off only while no endpoint relies on a session cookie for login.", s, csrf.start(), null);
            } else {
                addJava(Rule.CSRF_DISABLED, Severity.MEDIUM, "CSRF protection is turned off",
                        "CSRF is disabled in " + s.fileName() + ", and the app seems to log users in with sessions or cookies. "
                                + "Then any website a logged-in user visits can send requests in their name.",
                        "Leave CSRF on for session login (Spring's default), or move the API to token auth before turning it off.",
                        s, csrf.start(), null);
            }
        }
        Matcher frames = FRAMES_OFF.matcher(code);
        if (frames.find()) {
            addJava(Rule.FRAME_OPTIONS_DISABLED, Severity.LOW, "Clickjacking protection is turned off",
                    "`frameOptions().disable()` in " + s.fileName() + " lets any site show your pages inside an iframe. "
                            + "It is often done just to make the H2 console work.",
                    "Use `frameOptions().sameOrigin()` instead, and only in development.", s, frames.start(), null);
        }

        Matcher m = MATCHER_CALL.matcher(code);
        while (m.find()) {
            int open = m.end() - 1;
            int close = closing(code, open);
            if (close < 0) {
                continue;
            }
            Matcher v = ACCESS_VERB.matcher(code).region(close + 1, code.length());
            if (!v.lookingAt()) {
                continue;
            }
            int vOpen = v.end() - 1;
            int vClose = closing(code, vOpen);
            if (vClose < 0) {
                continue;
            }
            String args = code.substring(open + 1, close);
            String vArgs = code.substring(vOpen + 1, vClose);
            boolean any = m.group(1).equals("anyRequest") || m.group(1).equals("anyExchange");
            List<String> patterns = any ? List.of() : patterns(args, s);
            if (!any && patterns.isEmpty()) {
                continue;
            }
            List<String> methods = new ArrayList<>();
            Matcher hm = HTTP_METHOD.matcher(args);
            while (hm.find()) {
                methods.add(hm.group(1));
            }
            Matcher strs = STRING.matcher(args);
            while (strs.find()) {
                if (VERBS.contains(strs.group(1))) {
                    methods.add(strs.group(1));
                }
            }
            String verb = v.group(1);
            Level level = switch (verb) {
                case "permitAll", "anonymous" -> Level.PUBLIC;
                case "authenticated", "fullyAuthenticated", "rememberMe" -> Level.AUTHENTICATED;
                case "denyAll" -> Level.DENIED;
                case "hasRole", "hasAnyRole", "hasAuthority", "hasAnyAuthority" -> Level.ROLE;
                case "access" -> vArgs.matches("(?s).*has(Any)?(Role|Authority).*") ? Level.ROLE : Level.CUSTOM;
                default -> Level.CUSTOM;
            };
            String roles = level == Level.ROLE ? roles(vArgs) : level == Level.CUSTOM ? verb + "(…)" : null;
            rules.add(new AccessRule(List.copyOf(methods), patterns, any, level, roles, s.path, s.lineOf(m.start())));
        }
    }

    private List<String> patterns(String args, Src s) {
        Set<String> out = new LinkedHashSet<>();
        Matcher str = STRING.matcher(args);
        while (str.find()) {
            String v = str.group(1);
            if (!VERBS.contains(v) && !v.isEmpty()) {
                out.add(v);
            }
        }
        if (args.contains("toH2Console")) {
            out.add("/h2-console/**");
        }
        if (args.contains("EndpointRequest")) {
            out.add("/actuator/**");
        }
        String withoutStrings = STRING.matcher(args).replaceAll("\"\"");
        Matcher id = IDENT.matcher(withoutStrings);
        while (id.find()) {
            List<String> c = constants.get(s.path + "#" + id.group(1));
            if (c == null) {
                c = constants.get(id.group(1));
            }
            if (c != null) {
                out.addAll(c);
            }
        }
        return List.copyOf(out);
    }

    /** String and String[] constants, so requestMatchers(PUBLIC_URLS).permitAll() can be read. */
    private void collectConstants(Src s) {
        Matcher m = ARRAY_CONST.matcher(s.code);
        while (m.find()) {
            List<String> vals = new ArrayList<>();
            Matcher str = STRING.matcher(m.group(2));
            while (str.find()) {
                vals.add(str.group(1));
            }
            constants.put(s.path + "#" + m.group(1), vals);
            constants.putIfAbsent(m.group(1), vals);
        }
        m = STRING_CONST.matcher(s.code);
        while (m.find()) {
            if (m.group(2).startsWith("/")) {
                constants.put(s.path + "#" + m.group(1), List.of(m.group(2)));
                constants.putIfAbsent(m.group(1), List.of(m.group(2)));
            }
        }
    }

    private static String roles(String args) {
        Set<String> out = new LinkedHashSet<>();
        Matcher q = QUOTED_ROLE.matcher(args);
        while (q.find()) {
            out.add(stripRolePrefix(q.group(1)));
        }
        Matcher str = STRING.matcher(args);
        while (str.find()) {
            Matcher inner = QUOTED_ROLE.matcher(str.group(1));
            if (!inner.find()) {
                out.add(stripRolePrefix(str.group(1)));
            }
        }
        if (out.isEmpty()) {
            String plain = args.replaceAll("\\s+", " ").strip();
            return plain.length() > 40 ? plain.substring(0, 40) + "…" : plain;
        }
        return String.join(", ", out);
    }

    private static String stripRolePrefix(String r) {
        return r.startsWith("ROLE_") ? r.substring(5) : r;
    }

    // ---- who can call each endpoint ------------------------------------------------------------

    private EndpointAccess accessOf(Endpoint e) {
        if (!springSecurity && otherFramework != null) {
            String framework = frameworkFiles.entrySet().stream().filter(f -> modules.sameApp(f.getKey(), e.file()))
                    .map(Map.Entry::getValue).findFirst().orElse(null);
            if (framework != null) {
                return otherFrameworkAccess(e, framework);
            }
        }
        if (!springSecurity) {
            EndpointAccess inCode = loginParam(e);
            return inCode != null ? inCode : new EndpointAccess(Level.OPEN, null, "No Spring Security in this app", null, 0);
        }
        if (!modules.mayHaveSecurity(e.file())) {
            return new EndpointAccess(Level.OPEN, null, "No Spring Security in the module that serves it", null, 0);
        }
        EndpointAccess marked = publicMarker(e);
        if (marked != null) {
            return marked;
        }
        EndpointAccess url = urlAccess(e);
        EndpointAccess method = methodAccess(e);
        if (method != null && (url == null || method.strictness() >= url.strictness())) {
            return method;
        }
        return url;
    }

    private EndpointAccess urlAccess(Endpoint e) {
        if (customChain && modules.multiApp() && !modules.isApp(e.file())
                && chainFiles.stream().noneMatch(f -> modules.sameApp(f, e.file()))) {
            return new EndpointAccess(Level.CUSTOM, null,
                    "Served by a shared module; the app that includes it decides who can call it", null, 0);
        }
        if (!customChain || chainFiles.stream().noneMatch(f -> modules.sameApp(f, e.file()))) {
            return new EndpointAccess(Level.AUTHENTICATED, null, "Spring Boot default: login required for everything",
                    null, 0);
        }
        AntPathMatcher ant = new AntPathMatcher();
        String path = e.path().startsWith("/") ? e.path() : "/" + e.path();
        for (AccessRule r : rules) {
            if (!modules.sameApp(r.file(), e.file())) {
                continue;
            }
            boolean methodOk = r.methods().isEmpty() || r.methods().contains(e.httpMethod());
            if (!methodOk) {
                continue;
            }
            boolean match = r.anyRequest() || r.patterns().stream().anyMatch(p -> {
                String pat = p.startsWith("/") ? p : "/" + p;
                try {
                    return ant.match(pat, path) || ant.match(pat, path + "/");
                } catch (RuntimeException ex) {
                    return false;
                }
            });
            if (match) {
                String rule = r.anyRequest() ? "anyRequest()" : String.join(", ", r.patterns());
                return new EndpointAccess(r.level(), r.roles(),
                        fileName(r.file()) + ":" + r.line() + " (" + rule + ")", r.file(), r.line());
            }
        }
        return new EndpointAccess(Level.UNMATCHED, null,
                rules.isEmpty() ? "Couldn't read the URL rules in the security config" : "No URL rule matches this path",
                null, 0);
    }

    private EndpointAccess methodAccess(Endpoint e) {
        ParsedType controller = types.stream().filter(t -> t.fqn().equals(e.controllerId())).findFirst().orElse(null);
        if (controller == null) {
            return null;
        }
        MethodInfo handler = null;
        for (ParsedType t : types) {
            if (!t.path().equals(e.file())) {
                continue;
            }
            for (MethodInfo m : t.methods()) {
                if (m.name().equals(e.handler()) && (handler == null || m.line() == e.line())) {
                    handler = m;
                }
            }
        }
        EndpointAccess a = handler == null ? null : fromAnnotations(handler.annotations(), e.file(), handler.line(),
                e.controllerName() + "#" + e.handler());
        if (a == null) {
            a = fromAnnotations(controller.annotations(), controller.path(), controller.line(), e.controllerName());
        }
        return a;
    }

    private static EndpointAccess fromAnnotations(Annotations a, String file, int line, String where) {
        String expr = a.first("PreAuthorize", "value");
        if (expr != null) {
            String l = expr.toLowerCase(Locale.ROOT).replace(" ", "");
            String src = "@PreAuthorize on " + where;
            if (l.contains("denyall")) {
                return new EndpointAccess(Level.DENIED, null, src, file, line);
            }
            if (l.contains("hasrole") || l.contains("hasanyrole") || l.contains("hasauthority") || l.contains("hasanyauthority")) {
                return new EndpointAccess(Level.ROLE, roles(expr), src, file, line);
            }
            if (l.contains("isauthenticated") || l.contains("isfullyauthenticated")) {
                return new EndpointAccess(Level.AUTHENTICATED, null, src, file, line);
            }
            if (l.contains("permitall") || l.contains("isanonymous")) {
                return new EndpointAccess(Level.PUBLIC, null, src, file, line);
            }
            return new EndpointAccess(Level.CUSTOM, expr.length() > 60 ? expr.substring(0, 60) + "…" : expr, src, file, line);
        }
        for (String ann : List.of("Secured", "RolesAllowed")) {
            if (a.has(ann)) {
                List<String> r = a.all(ann, "value").stream().map(SecurityAnalyzer::stripRolePrefix).toList();
                return new EndpointAccess(Level.ROLE, String.join(", ", r), "@" + ann + " on " + where, file, line);
            }
        }
        if (a.has("DenyAll")) {
            return new EndpointAccess(Level.DENIED, null, "@DenyAll on " + where, file, line);
        }
        if (a.has("PermitAll")) {
            return new EndpointAccess(Level.PUBLIC, null, "@PermitAll on " + where, file, line);
        }
        return null;
    }

    /** Reads Shiro's filter chain map: {@code map.put("/admin/**", "authc")}, first match wins. */
    private void shiroChain(Src s) {
        Matcher m = SHIRO_PUT.matcher(s.code);
        while (m.find()) {
            String pattern = m.group(1);
            String filters = m.group(2).toLowerCase(Locale.ROOT);
            if (!pattern.startsWith("/")) {
                continue;
            }
            Level level;
            String roles = null;
            if (filters.equals("anon")) {
                level = Level.PUBLIC;
            } else if (filters.contains("roles[") || filters.contains("perms[")) {
                level = Level.ROLE;
                Matcher r = Pattern.compile("(?:roles|perms)\\[([^\\]]+)]").matcher(m.group(2));
                roles = r.find() ? r.group(1) : null;
            } else if (filters.matches("(authc|user|authcbasic|authc,.*|user,.*)")) {
                level = Level.AUTHENTICATED;
            } else {
                level = Level.CUSTOM;
                roles = m.group(2);
            }
            shiroRules.add(new AccessRule(List.of(), List.of(pattern), false, level, roles, s.path, s.lineOf(m.start())));
        }
    }

    /** Apache Shiro or Sa-Token: method annotations first, then Shiro's URL filter map. */
    private EndpointAccess otherFrameworkAccess(Endpoint e, String framework) {
        MethodInfo handler = handlerOf(e);
        ParsedType controller = types.stream().filter(t -> t.fqn().equals(e.controllerId())).findFirst().orElse(null);
        for (Annotations a : new Annotations[] {
                handler == null ? null : handler.annotations(), controller == null ? null : controller.annotations()}) {
            if (a == null) {
                continue;
            }
            String where = "on " + e.controllerName() + (a == (handler == null ? null : handler.annotations()) ? "#" + e.handler() : "");
            for (String ann : List.of("RequiresRoles", "SaCheckRole")) {
                if (a.has(ann)) {
                    return new EndpointAccess(Level.ROLE, String.join(", ", a.all(ann, "value")), "@" + ann + " " + where, e.file(), e.line());
                }
            }
            for (String ann : List.of("RequiresPermissions", "SaCheckPermission")) {
                if (a.has(ann)) {
                    return new EndpointAccess(Level.ROLE, String.join(", ", a.all(ann, "value")), "@" + ann + " " + where, e.file(), e.line());
                }
            }
            for (String ann : List.of("RequiresAuthentication", "RequiresUser", "SaCheckLogin")) {
                if (a.has(ann)) {
                    return new EndpointAccess(Level.AUTHENTICATED, null, "@" + ann + " " + where, e.file(), e.line());
                }
            }
            for (String ann : List.of("RequiresGuest", "SaIgnore")) {
                if (a.has(ann)) {
                    return new EndpointAccess(Level.PUBLIC, null, "@" + ann + " " + where, e.file(), e.line());
                }
            }
        }
        AntPathMatcher ant = new AntPathMatcher();
        String path = e.path().startsWith("/") ? e.path() : "/" + e.path();
        boolean anyRuleHere = false;
        for (AccessRule r : shiroRules) {
            if (!modules.sameApp(r.file(), e.file())) {
                continue;
            }
            anyRuleHere = true;
            String pat = r.patterns().get(0);
            boolean match;
            try {
                match = ant.match(pat, path) || ant.match(pat, path + "/");
            } catch (RuntimeException ex) {
                match = false;
            }
            if (match) {
                return new EndpointAccess(r.level(), r.roles(), fileName(r.file()) + ":" + r.line() + " (Shiro: " + pat + ")",
                        r.file(), r.line());
            }
        }
        if (anyRuleHere) {
            return new EndpointAccess(Level.UNMATCHED, null, "No Shiro filter rule matches this path", null, 0);
        }
        return new EndpointAccess(Level.CUSTOM, framework, "Checked in code by " + framework
                + " or the app's own interceptor; no rule for this path could be read", null, 0);
    }

    /** A handler carrying one of the project's "make this public" annotations. */
    private EndpointAccess publicMarker(Endpoint e) {
        if (publicMarkers.isEmpty()) {
            return null;
        }
        MethodInfo handler = handlerOf(e);
        if (handler == null) {
            return null;
        }
        for (String marker : publicMarkers) {
            if (handler.annotations().has(marker)) {
                // Show the annotation as written (@AnonymousPostMapping), not the one it stands for.
                String shown = handler.annotations().names().stream()
                        .filter(n -> !n.equals(marker) && PUBLIC_MARKER_NAME.matcher(n).find()).findFirst().orElse(marker);
                return new EndpointAccess(Level.PUBLIC, null, "@" + shown + " on " + e.controllerName() + "#"
                        + e.handler() + " (the security config makes these paths public)", e.file(), handler.line());
            }
        }
        return null;
    }

    private static final Pattern LOGIN_PARAM = Pattern.compile("(?i)^(login|current|auth)\\w*(user|member|account|id)$|^LoginUser$");

    /** litemall-style {@code @LoginUser Integer userId}: no framework, the handler checks the login itself. */
    private EndpointAccess loginParam(Endpoint e) {
        MethodInfo handler = handlerOf(e);
        if (handler == null) {
            return null;
        }
        for (ParsedType.ParamInfo p : handler.params()) {
            for (String a : p.annotations().names()) {
                if (LOGIN_PARAM.matcher(a).matches()) {
                    return new EndpointAccess(Level.CUSTOM, null, "@" + a + " on " + e.controllerName() + "#" + e.handler()
                            + ": the handler checks the login in its own code", e.file(), handler.line());
                }
            }
        }
        return null;
    }

    private MethodInfo handlerOf(Endpoint e) {
        MethodInfo handler = null;
        for (ParsedType t : types) {
            if (!t.path().equals(e.file())) {
                continue;
            }
            for (MethodInfo m : t.methods()) {
                if (m.name().equals(e.handler()) && (handler == null || m.line() == e.line())) {
                    handler = m;
                }
            }
        }
        return handler;
    }

    private void endpointFindings(List<Endpoint> endpoints) {
        if (mode == ArchitectureGraph.Mode.SPRING && !springSecurity && otherFramework != null) {
            publicWriteFindings(endpoints);
            return;
        }
        if (mode == ArchitectureGraph.Mode.SPRING && !springSecurity && !endpoints.isEmpty()) {
            findings.add(new SecurityFinding(Rule.NO_SPRING_SECURITY, Severity.MEDIUM,
                    "No Spring Security: all " + endpoints.size() + " endpoints are open",
                    "The build has no spring-boot-starter-security, so anyone can call every endpoint without logging in. "
                            + "That is fine for a demo, or for a service behind a gateway that checks users; risky for anything else.",
                    "Add spring-boot-starter-security and a SecurityFilterChain bean that lists which paths are public.",
                    null, 0, null, null));
            return;
        }
        if (!customChain) {
            return;
        }
        for (AccessRule r : rules) {
            if (r.anyRequest() && r.level() == Level.PUBLIC) {
                Src s = byPath.get(r.file());
                findings.add(new SecurityFinding(Rule.ANY_REQUEST_PERMIT_ALL, methodSecurity ? Severity.MEDIUM : Severity.HIGH,
                        "Every request not listed above is public",
                        "`anyRequest().permitAll()` in " + fileName(r.file()) + " means an endpoint without its own rule needs "
                                + "no login, so each new endpoint starts out public."
                                + (methodSecurity ? " The app does use method security (@PreAuthorize), which helps if every handler has it." : ""),
                        "End the chain with `anyRequest().authenticated()` and mark public paths with permitAll() one by one.",
                        r.file(), r.line(), null, s == null ? null : s.rawLine(r.line())));
            }
        }
        publicWriteFindings(endpoints);
    }

    private void publicWriteFindings(List<Endpoint> endpoints) {
        List<Endpoint> publicWrites = endpoints.stream()
                .filter(e -> e.access() != null && e.access().level() == Level.PUBLIC)
                .filter(e -> WRITE_METHODS.contains(e.httpMethod()))
                .filter(e -> !AUTH_PATH.matcher(e.path()).find())
                .filter(e -> !(e.httpMethod().equals("POST") && SIGN_UP.matcher(e.path()).matches()))
                .toList();
        for (int i = 0; i < publicWrites.size() && i < MAX_PUBLIC_WRITE_FINDINGS; i++) {
            Endpoint e = publicWrites.get(i);
            Src s = byPath.get(e.file());
            findings.add(new SecurityFinding(Rule.PUBLIC_WRITE_ENDPOINT, Severity.MEDIUM,
                    "Anyone can call " + e.httpMethod() + " " + e.path(),
                    "The rule at " + e.access().source() + " lets " + e.controllerName() + "#" + e.handler()
                            + " run without a login, so anyone on the internet can change data through it.",
                    "Require a login or a role for this path, and keep permitAll() for login, sign-up and read-only pages.",
                    e.file(), e.line(), null, s == null ? null : s.rawLine(e.line())));
        }
        if (publicWrites.size() > MAX_PUBLIC_WRITE_FINDINGS) {
            int more = publicWrites.size() - MAX_PUBLIC_WRITE_FINDINGS;
            findings.add(new SecurityFinding(Rule.PUBLIC_WRITE_ENDPOINT, Severity.MEDIUM,
                    more + " more write endpoints are public",
                    "Besides the ones listed, " + more + " more POST/PUT/PATCH/DELETE endpoints need no login. "
                            + "The Endpoints tab shows each one with its access level.",
                    "Tighten the permitAll() rules so they cover only login, sign-up and read-only paths.",
                    null, 0, null, null));
        }
    }

    // ---- helpers -------------------------------------------------------------------------------

    private void add(Rule rule, Severity sev, String title, String detail, String fix, ConfigFile c,
            ConfigReader.Prop p, String snippet) {
        add(new SecurityFinding(rule, sev, title, detail, fix, c.path(), p.line(), p.profile(), snippet));
    }

    private void addJava(Rule rule, Severity sev, String title, String detail, String fix, Src s, int offset,
            String secret) {
        String line = s.rawLineAt(offset);
        add(new SecurityFinding(rule, sev, title, detail, fix, s.path, s.lineOf(offset), null,
                secret == null ? line : mask(line, secret)));
    }

    private void add(SecurityFinding f) {
        if (seen.add(f.rule() + "|" + f.file() + "|" + f.line())) {
            findings.add(f);
        }
    }

    static boolean isDev(String profile) {
        return profile != null && DEV_PROFILE.matcher(profile).find();
    }

    static boolean isSecretName(String key) {
        String leaf = key.contains(".") ? key.substring(key.lastIndexOf('.') + 1) : key;
        if (!SECRET_NAME.matcher(leaf).find() || NOT_SECRET_NAME.matcher(leaf).find()) {
            return false;
        }
        // JOB_KEY, LOGIN_TOKEN_KEY, online-key: names of a lookup key (a map key, header or cache prefix), not a secret.
        Matcher k = KEY_SUFFIX.matcher(leaf);
        if (k.matches()) {
            String before = k.group(1);
            return before == null || before.isEmpty() || SECRET_KEY_WORD.matcher(before).matches();
        }
        return true;
    }

    /** The secret part of a config value, or null when there is nothing secret in it. */
    static String secretValue(String raw) {
        String v = raw.strip();
        if (v.isEmpty() || ENV_ONLY.matcher(v).matches()) {
            return null;
        }
        Matcher d = ENV_WITH_DEFAULT.matcher(v);
        if (d.matches()) {
            v = d.group(1).strip();
            if (v.isEmpty()) {
                return null;
            }
        }
        if (v.contains("${") || PLACEHOLDER.matcher(v).matches() || NOT_A_SECRET_VALUE.matcher(v).matches()) {
            return null;
        }
        return v;
    }

    /** A Java string literal that could be a real secret, not a message, a path or a property key. */
    static boolean looksLikeSecretLiteral(String v) {
        return !NOT_A_SECRET_VALUE.matcher(v).matches() && !NAMES_A_SECRET.matcher(v).matches()
                && !v.matches("[a-z][a-z0-9]*([.-][a-z0-9]+){2,}") && !v.matches(".*\\s.*") && !v.startsWith("/") && !v.startsWith("${") && !v.startsWith("http")
                && !v.matches("[a-z]+([.-][a-z]+)+") && !PLACEHOLDER.matcher(v).matches()
                && !v.equalsIgnoreCase("Bearer");
    }

    static String effective(String value) {
        String v = unquote(value).strip();
        if (ENV_ONLY.matcher(v).matches()) {
            return null;
        }
        Matcher d = ENV_WITH_DEFAULT.matcher(v);
        return d.matches() ? d.group(1).strip() : v;
    }

    static String unquote(String v) {
        String s = v.strip();
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    /**
     * Replaces the secret in the line with dots: the quoted literal if there is one, otherwise the last copy
     * (the value comes after the key, so "password: password" keeps its key). Never returns the secret.
     */
    static String mask(String line, String secret) {
        if (line == null) {
            return null;
        }
        if (secret == null || secret.isEmpty()) {
            return line;
        }
        String masked;
        if (line.contains("\"" + secret + "\"")) {
            masked = line.replace("\"" + secret + "\"", "\"" + MASK + "\"");
        } else {
            int at = line.lastIndexOf(secret);
            masked = at < 0 ? line : line.substring(0, at) + MASK + line.substring(at + secret.length());
        }
        if (masked.equals(line)) {
            // The value spans lines or was escaped differently: show only the key part.
            int sep = Math.max(line.indexOf('='), line.indexOf(':'));
            return sep > 0 ? line.substring(0, sep + 1) + " " + MASK : MASK;
        }
        return masked;
    }

    private static String rawLine(String[] lines, int line) {
        return line >= 1 && line <= lines.length ? lines[line - 1].stripTrailing() : null;
    }

    private static String lower(String s) {
        return Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    private static String fileName(String path) {
        return path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
    }

    private static int firstNonImport(Src s, Pattern p) {
        Matcher m = p.matcher(s.code);
        while (m.find()) {
            if (!s.rawLineAt(m.start()).strip().startsWith("import")) {
                return m.start();
            }
        }
        return -1;
    }

    /** The line near {@code fromLine} that contains {@code needle}, or {@code fromLine} itself. */
    private static int findLine(Src s, int fromLine, String needle) {
        for (int l = Math.max(1, fromLine - 3); l <= fromLine + 3; l++) {
            String raw = s.rawLine(l);
            if (raw != null && raw.contains(needle)) {
                return l;
            }
        }
        return fromLine;
    }

    /** Index of the ')' that closes the '(' at {@code open}, skipping string literals; -1 if none. */
    static int closing(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') {
                i++;
                while (i < s.length() && s.charAt(i) != '"' && s.charAt(i) != '\n') {
                    if (s.charAt(i) == '\\') {
                        i++;
                    }
                    i++;
                }
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /** Blanks out comments (keeping line breaks and string contents) so rules don't fire on commented-out code. */
    static String stripComments(String s) {
        StringBuilder b = new StringBuilder(s.length());
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '"') {
                int end;
                if (s.startsWith("\"\"\"", i)) {
                    end = s.indexOf("\"\"\"", i + 3);
                    end = end < 0 ? n : end + 3;
                } else {
                    end = i + 1;
                    while (end < n && s.charAt(end) != '"' && s.charAt(end) != '\n') {
                        if (s.charAt(end) == '\\') {
                            end++;
                        }
                        end++;
                    }
                    end = Math.min(end + 1, n);
                }
                b.append(s, i, end);
                i = end;
            } else if (c == '\'') {
                int end = i + 1;
                while (end < n && s.charAt(end) != '\'' && s.charAt(end) != '\n') {
                    if (s.charAt(end) == '\\') {
                        end++;
                    }
                    end++;
                }
                end = Math.min(end + 1, n);
                b.append(s, i, end);
                i = end;
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                while (i < n && s.charAt(i) != '\n') {
                    b.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                for (int k = i; k < end; k++) {
                    b.append(s.charAt(k) == '\n' ? '\n' : ' ');
                }
                i = end;
            } else {
                b.append(c);
                i++;
            }
        }
        return b.toString();
    }

    /** A source file with comments blanked out and a line index, for offset → line lookups. */
    private static final class Src {
        final String path;
        final String code;
        final String[] lines;
        final int[] starts;

        Src(String path, String content, String code) {
            this.path = path;
            this.code = code;
            this.lines = content.split("\n", -1);
            this.starts = new int[lines.length];
            int off = 0;
            for (int i = 0; i < lines.length; i++) {
                starts[i] = off;
                off += lines[i].length() + 1;
            }
        }

        String fileName() {
            return SecurityAnalyzer.fileName(path);
        }

        int lineOf(int offset) {
            int idx = java.util.Arrays.binarySearch(starts, offset);
            return (idx >= 0 ? idx : -idx - 2) + 1;
        }

        String rawLine(int line) {
            return line >= 1 && line <= lines.length ? lines[line - 1].replace("\r", "").stripTrailing() : null;
        }

        String rawLineAt(int offset) {
            return rawLine(lineOf(offset));
        }
    }
}
