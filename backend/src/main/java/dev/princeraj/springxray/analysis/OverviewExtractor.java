package dev.princeraj.springxray.analysis;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import dev.princeraj.springxray.analysis.ParsedType.MethodInfo;
import dev.princeraj.springxray.analysis.ParsedType.ParamInfo;
import dev.princeraj.springxray.analysis.ParsedType.TypeRef;
import dev.princeraj.springxray.analysis.ProjectOverview.App;
import dev.princeraj.springxray.analysis.ProjectOverview.Auth;
import dev.princeraj.springxray.analysis.ProjectOverview.DataStore;
import dev.princeraj.springxray.analysis.ProjectOverview.Entry;
import dev.princeraj.springxray.analysis.ProjectOverview.Hook;
import dev.princeraj.springxray.fetch.BuildFile;
import dev.princeraj.springxray.fetch.ConfigFile;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;

/** Builds the "Start here" facts from the build file, the config files and the parsed code. */
final class OverviewExtractor {

    private static final int MAX_HOOKS = 30;

    /** Build-file markers → the name people know the piece of the stack by. Order is the order shown. */
    private static final String[][] STACK = {
            {"spring-boot-starter-webflux", "Spring WebFlux"},
            {"spring-boot-starter-web", "Spring MVC"},
            {"spring-boot-starter-graphql", "GraphQL"},
            {"graphql-java", "GraphQL"},
            {"spring-boot-starter-thymeleaf", "Thymeleaf"},
            {"spring-boot-starter-data-jpa", "Spring Data JPA"},
            {"spring-boot-starter-jdbc", "JDBC"},
            {"mybatis", "MyBatis"},
            {"spring-boot-starter-data-mongodb", "MongoDB"},
            {"spring-boot-starter-data-redis", "Redis"},
            {"spring-boot-starter-data-elasticsearch", "Elasticsearch"},
            {"spring-boot-starter-security", "Spring Security"},
            {"spring-boot-starter-oauth2-resource-server", "OAuth2 resource server"},
            {"spring-boot-starter-oauth2-client", "OAuth2 login"},
            {"jjwt", "JWT (jjwt)"},
            {"java-jwt", "JWT (auth0)"},
            {"spring-boot-starter-validation", "Bean Validation"},
            {"spring-boot-starter-actuator", "Actuator"},
            {"spring-boot-starter-cache", "Cache"},
            {"spring-boot-starter-mail", "Mail"},
            {"spring-kafka", "Kafka"},
            {"spring-boot-starter-amqp", "RabbitMQ"},
            {"flyway", "Flyway"},
            {"liquibase", "Liquibase"},
            {"springdoc-openapi", "springdoc OpenAPI"},
            {"springfox", "Springfox Swagger"},
            {"lombok", "Lombok"},
            {"mapstruct", "MapStruct"},
            {"postgresql", "PostgreSQL driver"},
            {"mysql-connector", "MySQL driver"},
            {"mariadb", "MariaDB driver"},
            {"com.h2database", "H2"},
            {"testcontainers", "Testcontainers"},
    };

    private static final Pattern GRADLE_BOOT = Pattern.compile(
            "org\\.springframework\\.boot['\"]\\)?\\s+version\\s+['\"]([^'\"]+)['\"]");
    private static final Pattern GRADLE_JAVA = Pattern.compile(
            "(?:JavaLanguageVersion\\.of\\(\\s*['\"]?(\\d+)|sourceCompatibility\\s*=\\s*(?:JavaVersion\\.VERSION_)?['\"]?(\\d+(?:\\.\\d+)?)|jvmTarget\\s*=?\\s*['\"](\\d+))");
    private static final Pattern GRADLE_ROOT_NAME = Pattern.compile("rootProject\\.name\\s*=\\s*['\"]([^'\"]+)['\"]");
    private static final Pattern URL_USER = Pattern.compile("//[^/@\\s]+@");

    private OverviewExtractor() {
    }

    static ProjectOverview extract(RepoSnapshot snap, List<ParsedType> types, Map<String, ClassKind> kinds,
            SecurityReport security, List<Endpoint> endpoints, ArchitectureGraph.Mode mode, Modules modules) {
        boolean spring = mode == ArchitectureGraph.Mode.SPRING;
        List<ConfigReader.Prop> props = new ArrayList<>();
        Set<String> profiles = new TreeSet<>();
        for (ConfigFile c : snap.mainConfigs()) {
            if (c.isEnvFile()) {
                continue;
            }
            for (ConfigReader.Prop p : ConfigReader.read(c)) {
                props.add(p);
                if (p.profile() != null && !p.profile().isBlank()) {
                    for (String one : p.profile().split("[,&|!() ]+")) {
                        if (!one.isBlank()) {
                            profiles.add(one.strip());
                        }
                    }
                }
            }
        }

        Pom pom = rootPom(snap.buildFiles());
        String gradle = String.join("\n", snap.buildFiles().stream()
                .filter(b -> !b.path().endsWith("pom.xml")).map(BuildFile::content).toList());
        String allBuild = String.join("\n", snap.buildFiles().stream().map(BuildFile::content).toList());
        String lowerBuild = allBuild.toLowerCase(Locale.ROOT);

        // name
        String name = null;
        String nameSource = null;
        String appName = modules.multiApp() ? null : defaultValue(props, "spring.application.name");
        if (appName != null) {
            name = appName;
            nameSource = "spring.application.name";
        } else if (pom != null && (pom.name != null || pom.artifactId != null)) {
            name = pom.name != null && !pom.name.contains("${") ? pom.name : pom.artifactId;
            nameSource = "pom.xml";
        } else {
            Matcher m = GRADLE_ROOT_NAME.matcher(gradle);
            if (m.find()) {
                name = m.group(1);
                nameSource = "settings.gradle";
            }
        }

        // versions
        String boot = pom != null ? pom.bootVersion : null;
        String java = pom != null ? pom.javaVersion : null;
        if (boot == null) {
            Matcher m = GRADLE_BOOT.matcher(gradle);
            if (m.find()) {
                boot = m.group(1);
            }
        }
        if (java == null) {
            Matcher m = GRADLE_JAVA.matcher(gradle);
            if (m.find()) {
                java = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
            }
        }
        if (java != null && java.startsWith("1.")) {
            java = java.substring(2);   // 1.8 → 8
        }

        // stack
        Set<String> stack = new LinkedHashSet<>();
        for (String[] s : STACK) {
            if (lowerBuild.contains(s[0])) {
                stack.add(s[1]);
            }
        }
        if (stack.contains("Spring WebFlux")) {
            stack.remove("Spring MVC");
        }

        List<App> apps = new ArrayList<>();
        if (modules.multiApp()) {
            for (ParsedType t : types) {
                if (t.annotations().has("SpringBootApplication")) {
                    String module = Modules.rootOf(t.path());
                    List<ConfigReader.Prop> own = props.stream().filter(p -> Modules.rootOf(p.file()).equals(module)).toList();
                    String label = module.isEmpty() ? "(root)" : module.substring(0, module.length() - 1);
                    apps.add(new App(t.simpleName(), t.path(), t.line(), label,
                            defaultValue(own, "spring.application.name"), defaultValue(own, "server.port")));
                }
            }
            apps.sort((a, b) -> a.module().compareTo(b.module()));
        }
        String port = modules.multiApp() ? null : defaultValue(props, "server.port");
        String contextPath = modules.multiApp() ? null : defaultValue(props, "server.servlet.context-path");
        String active = modules.multiApp() ? null : defaultValue(props, "spring.profiles.active");

        int migrationCount = snap.migrations().size();
        // A plain Java app has no web server or Spring Security to describe, so those stay empty.
        return new ProjectOverview(name, nameSource, pom != null ? pom.description : null, boot, java,
                List.copyOf(stack), entry(types),
                spring && !modules.multiApp() ? (port != null ? port : "8080 (default)") : null,
                contextPath, List.copyOf(profiles), active, hooks(types),
                dataStores(props, lowerBuild, h2AtRuntime(snap.buildFiles()) && active == null && !modules.multiApp()),
                schema(props, lowerBuild, snap.migrations()),
                spring ? auth(snap, security, endpoints, modules) : new Auth(List.of(), List.of()), migrationCount, List.copyOf(apps),
                generatedApis(types, kinds), functionalRoutes(snap));
    }

    private static final Pattern ROUTE_CALL = Pattern.compile("\\b(GET|POST|PUT|PATCH|DELETE)\\(\\s*\"");

    /** Routes declared in code with RouterFunction instead of @GetMapping and friends. */
    private static int functionalRoutes(RepoSnapshot snap) {
        int n = 0;
        for (SourceFile f : snap.mainFiles()) {
            if (!f.content().contains("RouterFunction")) {
                continue;
            }
            Matcher m = ROUTE_CALL.matcher(f.content());
            while (m.find()) {
                n++;
            }
        }
        return n;
    }

    /** Controllers whose mappings live on an interface that isn't in the repo, usually generated from an OpenAPI file. */
    private static List<String> generatedApis(List<ParsedType> types, Map<String, ClassKind> kinds) {
        Set<String> known = new java.util.HashSet<>();
        types.forEach(t -> known.add(t.simpleName()));
        List<String> out = new ArrayList<>();
        for (ParsedType t : types) {
            if (kinds.get(t.fqn()) != ClassKind.CONTROLLER || t.methods().stream().anyMatch(MethodInfo::isMapping)) {
                continue;
            }
            List<String> missing = t.implementedTypes().stream().map(r -> simple(r.name()))
                    .filter(n -> !known.contains(n) && (n.endsWith("Api") || n.endsWith("Controller") || n.endsWith("Resource")))
                    .toList();
            if (!missing.isEmpty()) {
                out.add(t.simpleName() + " implements " + String.join(", ", missing));
            }
        }
        return out;
    }

    // ---- entry point and startup -------------------------------------------------------------

    private static Entry entry(List<ParsedType> types) {
        ParsedType best = null;
        for (ParsedType t : types) {
            if (t.hasMain() && t.annotations().has("SpringBootApplication")) {
                return new Entry(t.simpleName(), t.path(), t.line(), true);
            }
            if (t.hasMain() && best == null) {
                best = t;
            }
        }
        return best == null ? null : new Entry(best.simpleName(), best.path(), best.line(), false);
    }

    private static List<Hook> hooks(List<ParsedType> types) {
        List<Hook> out = new ArrayList<>();
        for (ParsedType t : types) {
            for (TypeRef r : t.implementedTypes()) {
                String n = simple(r.name());
                if (n.equals("CommandLineRunner") || n.equals("ApplicationRunner")) {
                    out.add(new Hook("Runs once at startup (" + n + ")", t.simpleName(), "run", t.path(), t.line()));
                }
            }
            for (MethodInfo m : t.methods()) {
                String ret = simple(m.returnType());
                if (m.annotations().has("Bean") && (ret.equals("CommandLineRunner") || ret.equals("ApplicationRunner"))) {
                    out.add(new Hook("Runs once at startup (@Bean " + ret + ")", t.simpleName(), m.name(), t.path(), m.line()));
                }
                if (m.annotations().has("Scheduled")) {
                    String when = describeSchedule(m);
                    out.add(new Hook("Scheduled" + (when == null ? "" : ", " + when), t.simpleName(), m.name(), t.path(), m.line()));
                }
                if (m.annotations().has("EventListener")) {
                    String event = m.params().stream().map(ParamInfo::typeText).map(OverviewExtractor::simple)
                            .findFirst().orElse(m.annotations().first("EventListener", "value", "classes"));
                    if (event != null && (event.contains("ApplicationReady") || event.contains("ContextRefreshed")
                            || event.contains("ApplicationStarted"))) {
                        out.add(new Hook("Runs at startup (" + event + ")", t.simpleName(), m.name(), t.path(), m.line()));
                    }
                }
                for (String listener : List.of("KafkaListener", "RabbitListener", "JmsListener", "SqsListener")) {
                    if (m.annotations().has(listener)) {
                        String topic = m.annotations().first(listener, "topics", "queues", "destination", "value");
                        out.add(new Hook("Message listener (@" + listener + (topic == null ? "" : " " + topic) + ")",
                                t.simpleName(), m.name(), t.path(), m.line()));
                    }
                }
                if (out.size() >= MAX_HOOKS) {
                    return out;
                }
            }
        }
        return out;
    }

    private static String describeSchedule(MethodInfo m) {
        String cron = m.annotations().first("Scheduled", "cron");
        if (cron != null) {
            // "${app.cleanup-cron:0 0 3 * * ?}" → the default, and say that it can be changed.
            Matcher p = Pattern.compile("^\\$\\{([^:}]+)(?::(.*))?}$").matcher(cron.strip());
            if (p.matches()) {
                return p.group(2) != null && !p.group(2).isBlank()
                        ? "cron " + p.group(2) + " (set by " + p.group(1) + ")"
                        : "cron from " + p.group(1);
            }
            return "cron " + cron;
        }
        for (String k : List.of("fixedRate", "fixedDelay", "fixedRateString", "fixedDelayString")) {
            String v = m.annotations().first("Scheduled", k);
            if (v != null) {
                return k.replace("String", "") + " " + v;
            }
        }
        return null;
    }

    // ---- data ---------------------------------------------------------------------------------

    private static List<DataStore> dataStores(List<ConfigReader.Prop> props, String lowerBuild, boolean embeddedH2) {
        List<DataStore> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ConfigReader.Prop p : props) {
            String key = null;
            if (p.is("spring.datasource.url") || p.is("spring.r2dbc.url") || p.is("spring.data.mongodb.uri")
                    || p.is("spring.datasource.jdbc-url") || p.is("spring.datasource.druid.url")
                    || p.is("spring.datasource.hikari.jdbc-url") || p.is("spring.datasource.druid.master.url")
                    || p.is("spring.datasource.dynamic.datasource.master.url")) {
                key = "url";
            } else if (p.is("spring.data.redis.host") || p.is("spring.redis.host")) {
                key = "redis";
            } else if (p.is("spring.data.mongodb.host")) {
                key = "mongohost";
            }
            if (key == null) {
                continue;
            }
            String raw = SecurityAnalyzer.unquote(p.value());
            String kind;
            String target;
            Matcher env = Pattern.compile("^\\$\\{([^:}]+)(?::(.*))?}$").matcher(raw.strip());
            String value = raw;
            String envName = null;
            if (env.matches()) {
                envName = env.group(1);
                value = env.group(2) == null ? "" : env.group(2);
            }
            switch (key) {
                case "redis" -> {
                    kind = "Redis";
                    target = value.isBlank() ? null : value;
                }
                case "mongohost" -> {
                    kind = "MongoDB";
                    target = value.isBlank() ? null : value;
                }
                default -> {
                    kind = value.isBlank() ? kindFromBuild(lowerBuild) : kindFromUrl(value);
                    target = value.isBlank() ? null : cleanTarget(value);
                }
            }
            if (target == null && envName != null) {
                target = "from the environment variable " + envName;
            } else if (target != null && envName != null) {
                target = target + " (unless " + envName + " is set)";
            }
            if (target == null) {
                continue;
            }
            String profile = p.profile();
            if (seen.add(kind + "|" + profile + "|" + target)) {
                out.add(new DataStore(kind, profile, target, p.file(), p.line()));
            }
        }
        boolean defaultStore = out.stream().anyMatch(d -> d.profile() == null);
        if (!defaultStore) {
            // Without a URL in the default profile, Spring Boot starts an embedded database if one is on the classpath.
            if (embeddedH2 && (lowerBuild.contains("data-jpa") || lowerBuild.contains("jdbc"))) {
                out.add(0, new DataStore("H2", null, "in memory, set up by Spring Boot (no URL in the default config)", null, 0));
            } else if (out.isEmpty() && lowerBuild.contains("spring-boot-starter-data-mongodb")) {
                out.add(new DataStore("MongoDB", null, "localhost:27017, Spring Boot's default (no URI in the config)", null, 0));
            }
        }
        return out;
    }

    static String kindFromUrl(String url) {
        String u = url.toLowerCase(Locale.ROOT).replace(":log4jdbc:", ":").replace(":p6spy:", ":");
        if (u.contains(":postgresql:") || u.startsWith("postgres")) return "PostgreSQL";
        if (u.contains(":mysql:")) return "MySQL";
        if (u.contains(":mariadb:")) return "MariaDB";
        if (u.contains(":h2:mem:")) return "H2 (in memory)";
        if (u.contains(":h2:")) return "H2";
        if (u.contains(":oracle:")) return "Oracle";
        if (u.contains(":sqlserver:")) return "SQL Server";
        if (u.contains(":sqlite:")) return "SQLite";
        if (u.startsWith("mongodb")) return "MongoDB";
        if (u.contains(":hsqldb:")) return "HSQLDB";
        return "Database";
    }

    private static String kindFromBuild(String lowerBuild) {
        if (lowerBuild.contains("postgresql")) return "PostgreSQL";
        if (lowerBuild.contains("mysql-connector")) return "MySQL";
        if (lowerBuild.contains("mariadb")) return "MariaDB";
        if (lowerBuild.contains("spring-boot-starter-data-mongodb")) return "MongoDB";
        return "Database";
    }

    /** jdbc:postgresql://user:pw@db:5432/shop?ssl=true → db:5432/shop. Never keeps a user name or password. */
    private static final Pattern INNER_ENV = Pattern.compile("\\$\\{([^:}]+)(?::([^}]*))?}");

    static String cleanTarget(String url) {
        String u = url.strip();
        Matcher env = INNER_ENV.matcher(u);
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        while (env.find()) {
            any = true;
            env.appendReplacement(sb, Matcher.quoteReplacement(env.group(2) != null ? env.group(2) : "<" + env.group(1) + ">"));
        }
        if (any) {
            env.appendTail(sb);
            return cleanTarget(sb.toString()) + " (parts set by environment variables)";
        }
        u = u.replaceFirst("^jdbc:", "").replaceFirst("^r2dbc:", "").replaceFirst("^(log4jdbc|p6spy):", "");
        u = URL_USER.matcher(u).replaceFirst("//");
        int q = u.indexOf('?');
        if (q >= 0) {
            u = u.substring(0, q);
        }
        if (u.startsWith("h2:")) {
            int semi = u.indexOf(';');
            return semi >= 0 ? u.substring(0, semi) : u;
        }
        int scheme = u.indexOf("://");
        return scheme >= 0 ? u.substring(scheme + 3) : u.replaceFirst("^[a-z0-9+]+:", "");
    }

    private static List<String> schema(List<ConfigReader.Prop> props, String lowerBuild, List<String> migrations) {
        List<String> out = new ArrayList<>();
        long flyway = migrations.stream().filter(m -> m.contains("/db/migration/")).count();
        long liquibase = migrations.stream().filter(m -> m.contains("/db/changelog/")).count();
        if (lowerBuild.contains("flyway") || flyway > 0) {
            out.add("Flyway" + (flyway > 0 ? ", " + flyway + " migration file" + (flyway == 1 ? "" : "s") : ""));
        }
        if (lowerBuild.contains("liquibase") || liquibase > 0) {
            out.add("Liquibase" + (liquibase > 0 ? ", " + liquibase + " changelog file" + (liquibase == 1 ? "" : "s") : ""));
        }
        Map<String, String> ddl = new LinkedHashMap<>();
        for (ConfigReader.Prop p : props) {
            if (p.is("spring.jpa.hibernate.ddl-auto") || p.is("spring.jpa.properties.hibernate.hbm2ddl.auto")) {
                String v = SecurityAnalyzer.effective(p.value());
                if (v != null) {
                    ddl.put(p.profile() == null ? "default" : p.profile(), v);
                }
            }
        }
        props.stream().filter(p -> p.is("spring.sql.init.schema-locations") || p.is("spring.datasource.schema"))
                .findFirst().ifPresent(p -> out.add("SQL scripts run at startup (" + p.key() + ")"));
        ddl.forEach((profile, v) -> out.add("Hibernate ddl-auto=" + v + " (" + profile + (profile.equals("default") ? " profile)" : ")")));
        if (out.isEmpty() && lowerBuild.contains("data-jpa")) {
            out.add("Spring Boot default: tables are created for an embedded database, left alone otherwise");
        }
        return out;
    }

    private static final Pattern POM_DEPENDENCY = Pattern.compile("(?s)<dependency>(.*?)</dependency>");

    /** H2 is on the app's runtime classpath, not only in tests. */
    static boolean h2AtRuntime(List<BuildFile> files) {
        for (BuildFile b : files) {
            if (b.path().endsWith("pom.xml")) {
                Matcher m = POM_DEPENDENCY.matcher(b.content());
                while (m.find()) {
                    String d = m.group(1);
                    if (d.contains("com.h2database") && !d.contains("<scope>test</scope>")) {
                        return true;
                    }
                }
            } else {
                for (String line : b.content().split("\n")) {
                    String l = line.strip();
                    if (l.contains("com.h2database") || l.contains("libs.h2")) {
                        if (!l.startsWith("test") && !l.startsWith("//")) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    // ---- auth ---------------------------------------------------------------------------------

    private static Auth auth(RepoSnapshot snap, SecurityReport security, List<Endpoint> endpoints, Modules modules) {
        List<String> styles;
        if (!modules.multiApp()) {
            String code = String.join("\n", snap.mainFiles().stream().map(SourceFile::content).toList());
            styles = styles(code, security.springSecurity(), security.customChain());
        } else {
            // Several apps: say which app uses which style, unless they all share it.
            Map<String, List<String>> byStyle = new LinkedHashMap<>();
            List<String> apps = new ArrayList<>(modules.apps());
            for (String app : apps) {
                Set<String> reach = modules.reach(app);
                List<SourceFile> files = snap.mainFiles().stream().filter(f -> reach.contains(Modules.rootOf(f.path()))).toList();
                String code = String.join("\n", files.stream().map(SourceFile::content).toList());
                boolean sec = security.springSecurity() && modules.mayHaveSecurity(app + "src/main/java/App.java");
                boolean chain = code.contains("SecurityFilterChain") || code.contains("WebSecurityConfigurerAdapter")
                        || code.contains("HttpSecurity");
                String label = app.isEmpty() ? "(root)" : app.substring(0, app.length() - 1);
                label = label.substring(label.lastIndexOf('/') + 1);
                for (String st : styles(code, sec, chain)) {
                    List<String> who = byStyle.computeIfAbsent(st, k -> new ArrayList<>());
                    if (!who.contains(label)) {
                        who.add(label);
                    }
                }
            }
            styles = new ArrayList<>();
            for (var e : byStyle.entrySet()) {
                List<String> who = e.getValue();
                if (who.size() == byStyle.values().stream().flatMap(List::stream).distinct().count()) {
                    styles.add(e.getKey());
                } else {
                    String names = who.size() <= 3 ? String.join(", ", who)
                            : String.join(", ", who.subList(0, 3)) + " and " + (who.size() - 3) + " more";
                    styles.add(e.getKey() + " (in " + names + ")");
                }
            }
        }
        Set<String> roles = new TreeSet<>();
        for (SecurityReport.AccessRule r : security.rules()) {
            if (r.level() == EndpointAccess.Level.ROLE) {
                addRoles(roles, r.roles());
            }
        }
        for (Endpoint e : endpoints) {
            if (e.access() != null && e.access().level() == EndpointAccess.Level.ROLE && e.access().roles() != null) {
                addRoles(roles, e.access().roles());
            }
        }
        return new Auth(List.copyOf(styles), List.copyOf(roles));
    }

    private static List<String> styles(String code, boolean springSecurity, boolean customChain) {
        List<String> styles = new ArrayList<>();
        if (!springSecurity && code.contains("org.apache.shiro")) {
            styles.add("Apache Shiro: a filter map in the config and @RequiresPermissions on handlers decide access");
        } else if (!springSecurity && code.contains("cn.dev33.satoken")) {
            styles.add("Sa-Token: login and permission checks with @SaCheckLogin, @SaCheckPermission and its interceptor");
        } else if (!springSecurity) {
            styles.add("None: no Spring Security, so every endpoint is open");
        } else {
            if (code.contains("oauth2ResourceServer")) {
                styles.add("OAuth2 resource server: callers send a bearer token that is checked against an issuer");
            }
            if (code.contains("oauth2Login")) {
                styles.add("Sign-in with an OAuth2 provider such as Google or GitHub");
            }
            boolean jwtLib = code.contains("io.jsonwebtoken") || code.contains("com.auth0.jwt")
                    || code.contains("com.nimbusds.jwt");
            if (jwtLib && code.contains("OncePerRequestFilter")) {
                styles.add("Its own JWTs: the app signs tokens at login and a filter checks them on each request");
            } else if (jwtLib && !code.contains("oauth2ResourceServer")) {
                styles.add("JWTs issued and checked by the app's own code");
            }
            if (code.contains("formLogin")) {
                styles.add("Form login with a session cookie");
            }
            if (code.contains("httpBasic")) {
                styles.add("HTTP Basic (user name and password on each request)");
            }
            if (!customChain) {
                styles.add("Spring Boot's default: one generated user, every endpoint needs a login");
            } else if (styles.isEmpty()) {
                styles.add("A custom security filter chain");
            }
            if (code.contains("SessionCreationPolicy.STATELESS")) {
                styles.add("Stateless: no server session is kept");
            }
        }
        return styles;
    }

    static void addRoles(Set<String> roles, String text) {
        if (text == null) {
            return;
        }
        for (String r : text.split(",\\s*")) {
            // Role.ADMIN.name() and ADMIN.name() are enum constants: keep the constant's name.
            String clean = r.strip().replaceAll("\\.name\\(\\)$", "").replaceAll("^.*\\.", "");
            if (clean.startsWith("ROLE_")) {
                clean = clean.substring(5);
            }
            if (!clean.isEmpty() && clean.matches("[A-Za-z0-9_:.-]+")) {
                roles.add(clean);
            }
        }
    }

    // ---- build files --------------------------------------------------------------------------

    private record Pom(String artifactId, String name, String description, String bootVersion, String javaVersion) {
    }

    /** The top-most pom.xml, read with external entities and DOCTYPEs switched off. */
    private static Pom rootPom(List<BuildFile> files) {
        BuildFile root = files.stream().filter(b -> b.path().endsWith("pom.xml")).findFirst().orElse(null);
        if (root == null) {
            return null;
        }
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            Document d = f.newDocumentBuilder().parse(new InputSource(new StringReader(root.content())));
            Element project = d.getDocumentElement();
            Map<String, String> properties = new LinkedHashMap<>();
            Element propsEl = child(project, "properties");
            if (propsEl != null) {
                NodeList list = propsEl.getChildNodes();
                for (int i = 0; i < list.getLength(); i++) {
                    if (list.item(i) instanceof Element e) {
                        properties.put(e.getTagName(), e.getTextContent().strip());
                    }
                }
            }
            String boot = null;
            Element parent = child(project, "parent");
            if (parent != null && "spring-boot-starter-parent".equals(text(parent, "artifactId"))) {
                boot = text(parent, "version");
            }
            if (boot == null) {
                NodeList deps = project.getElementsByTagName("dependency");
                for (int i = 0; i < deps.getLength(); i++) {
                    Element dep = (Element) deps.item(i);
                    if ("spring-boot-dependencies".equals(text(dep, "artifactId"))) {
                        boot = text(dep, "version");
                    }
                }
            }
            if (boot == null) {
                boot = first(properties, "spring-boot.version", "spring.boot.version", "springboot.version", "spring-boot-dependencies.version");
            }
            String java = first(properties, "java.version", "maven.compiler.release", "maven.compiler.source",
                    "maven.compiler.target");
            return new Pom(text(project, "artifactId"), text(project, "name"), text(project, "description"),
                    resolve(boot, properties), resolve(java, properties));
        } catch (Exception e) {
            return null;   // a pom we can't read: the overview just has fewer facts
        }
    }

    private static String resolve(String v, Map<String, String> props) {
        if (v == null) {
            return null;
        }
        Matcher m = Pattern.compile("^\\$\\{([^}]+)}$").matcher(v);
        if (m.matches()) {
            return props.get(m.group(1));
        }
        return v;
    }

    private static String first(Map<String, String> m, String... keys) {
        for (String k : keys) {
            if (m.get(k) != null && !m.get(k).isBlank()) {
                return m.get(k);
            }
        }
        return null;
    }

    private static Element child(Element parent, String tag) {
        NodeList list = parent.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            if (n instanceof Element e && e.getTagName().equals(tag)) {
                return e;
            }
        }
        return null;
    }

    private static String text(Element parent, String tag) {
        Element e = child(parent, tag);
        if (e == null) {
            return null;
        }
        String t = e.getTextContent().strip().replaceAll("\\s+", " ");
        return t.isEmpty() ? null : t;
    }

    private static String defaultValue(List<ConfigReader.Prop> props, String key) {
        for (ConfigReader.Prop p : props) {
            if (p.profile() == null && p.is(key)) {
                String v = SecurityAnalyzer.effective(p.value());
                if (v != null && !v.isBlank()) {
                    return v;
                }
            }
        }
        return null;
    }

    private static String simple(String name) {
        if (name == null) {
            return "";
        }
        String n = name.replaceAll("<.*$", "");
        return n.substring(n.lastIndexOf('.') + 1);
    }
}
