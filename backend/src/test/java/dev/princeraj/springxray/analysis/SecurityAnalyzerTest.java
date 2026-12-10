package dev.princeraj.springxray.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.analysis.EndpointAccess.Level;
import dev.princeraj.springxray.analysis.SecurityFinding.Rule;
import dev.princeraj.springxray.analysis.Smell.Severity;
import dev.princeraj.springxray.fetch.ConfigFile;
import dev.princeraj.springxray.fetch.RepoRef;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;

class SecurityAnalyzerTest {

    private static final String JWT_SECRET = "s3cr3tKeyThatShouldNeverBeHere123";
    private static final String DB_PASSWORD = "hunter2-prod";

    private static SourceFile src(String name, String content) {
        return new SourceFile("src/main/java/com/shop/" + name, content, (int) content.lines().count(), false);
    }

    private static ConfigFile cfg(String name, String content) {
        return new ConfigFile("src/main/resources/" + name, content, false);
    }

    private static RepoAnalyzer.Analysis analyze(List<SourceFile> files, List<ConfigFile> configs, boolean security) {
        RepoSnapshot snap = new RepoSnapshot(new RepoRef("a", "shop", "main"), RepoSnapshot.BuildTool.MAVEN, true,
                files, 0, configs, security);
        return new RepoAnalyzer(new JavaSourceParser()).analyze(snap);
    }

    private static final List<SourceFile> SECURED_SHOP = List.of(
            src("ShopApplication.java", "package com.shop;\n@SpringBootApplication\npublic class ShopApplication {}\n"),
            src("SecurityConfig.java", """
                    package com.shop;
                    @Configuration
                    @EnableMethodSecurity
                    public class SecurityConfig {
                        private static final String[] PUBLIC_URLS = { "/api/auth/**", "/api/products/**" };
                        private static final String TOKEN_PREFIX = "Bearer ";
                        private static final String JWT_SECRET = "%s";

                        @Bean
                        SecurityFilterChain chain(HttpSecurity http) throws Exception {
                            http.csrf(AbstractHttpConfigurer::disable)
                                // .requestMatchers("/commented/**").permitAll()
                                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                                .authorizeHttpRequests(auth -> auth
                                    .requestMatchers(HttpMethod.GET, PUBLIC_URLS).permitAll()
                                    .requestMatchers(PUBLIC_URLS).permitAll()
                                    .requestMatchers("/api/admin/**").hasRole("ADMIN")
                                    .anyRequest().authenticated());
                            return http.build();
                        }
                    }
                    """.formatted(JWT_SECRET)),
            src("ProductController.java", """
                    package com.shop;
                    @RestController
                    @RequestMapping("/api/products")
                    public class ProductController {
                        @GetMapping public List<String> all() { return null; }
                        @PostMapping public String create(@Valid @RequestBody String p) { return p; }
                        @DeleteMapping("/{id}") @PreAuthorize("hasRole('ADMIN')") public void delete(@PathVariable Long id) { }
                    }
                    """),
            src("AdminController.java", """
                    package com.shop;
                    @RestController
                    @RequestMapping("/api/admin")
                    public class AdminController {
                        @GetMapping("/stats") public String stats() { return ""; }
                    }
                    """),
            src("OrderController.java", """
                    package com.shop;
                    @RestController
                    @RequestMapping("/api/orders")
                    public class OrderController {
                        @PostMapping public String place(@Valid @RequestBody String o) { return o; }
                    }
                    """),
            src("AuthController.java", """
                    package com.shop;
                    @RestController
                    @RequestMapping("/api/auth")
                    public class AuthController {
                        @PostMapping("/login") public String login(@Valid @RequestBody String body) { return ""; }
                    }
                    """));

    private static Endpoint endpoint(RepoAnalyzer.Analysis a, String method, String path) {
        return a.endpoints().stream().filter(e -> e.httpMethod().equals(method) && e.path().equals(path))
                .findFirst().orElseThrow();
    }

    private static List<SecurityFinding> findings(RepoAnalyzer.Analysis a, Rule rule) {
        return a.security().findings().stream().filter(f -> f.rule() == rule).toList();
    }

    @Test
    void readsTheFilterChainInOrderIncludingConstantArrays() {
        RepoAnalyzer.Analysis a = analyze(SECURED_SHOP, List.of(), true);
        SecurityReport r = a.security();

        assertThat(r.customChain()).isTrue();
        assertThat(r.rules()).extracting(SecurityReport.AccessRule::level)
                .containsExactly(Level.PUBLIC, Level.PUBLIC, Level.ROLE, Level.AUTHENTICATED);
        assertThat(r.rules().get(0).methods()).containsExactly("GET");
        assertThat(r.rules().get(0).patterns()).containsExactly("/api/auth/**", "/api/products/**");
        assertThat(r.rules().get(2).roles()).isEqualTo("ADMIN");
        assertThat(r.rules()).noneMatch(x -> x.patterns().contains("/commented/**"));
    }

    @Test
    void worksOutWhoCanCallEachEndpoint() {
        RepoAnalyzer.Analysis a = analyze(SECURED_SHOP, List.of(), true);

        assertThat(endpoint(a, "GET", "/api/products").access().level()).isEqualTo(Level.PUBLIC);
        assertThat(endpoint(a, "GET", "/api/admin/stats").access().level()).isEqualTo(Level.ROLE);
        assertThat(endpoint(a, "GET", "/api/admin/stats").access().roles()).isEqualTo("ADMIN");
        assertThat(endpoint(a, "POST", "/api/orders").access().level()).isEqualTo(Level.AUTHENTICATED);
        assertThat(endpoint(a, "POST", "/api/orders").access().source()).contains("SecurityConfig.java").contains("anyRequest()");

        // URL rule says public, @PreAuthorize is stricter and wins.
        EndpointAccess del = endpoint(a, "DELETE", "/api/products/{id}").access();
        assertThat(del.level()).isEqualTo(Level.ROLE);
        assertThat(del.source()).startsWith("@PreAuthorize");
    }

    @Test
    void flagsPublicWriteEndpointsButNotLogin() {
        RepoAnalyzer.Analysis a = analyze(SECURED_SHOP, List.of(), true);

        assertThat(findings(a, Rule.PUBLIC_WRITE_ENDPOINT)).extracting(SecurityFinding::title)
                .containsExactly("Anyone can call POST /api/products");
    }

    @Test
    void csrfOffIsLowForATokenApi() {
        RepoAnalyzer.Analysis a = analyze(SECURED_SHOP, List.of(), true);

        assertThat(findings(a, Rule.CSRF_DISABLED)).singleElement()
                .satisfies(f -> assertThat(f.severity()).isEqualTo(Severity.LOW));
    }

    @Test
    void findsHardcodedSecretsInCodeAndNeverShowsTheValue() {
        RepoAnalyzer.Analysis a = analyze(SECURED_SHOP, List.of(), true);

        List<SecurityFinding> secrets = findings(a, Rule.HARDCODED_SECRET);
        assertThat(secrets).singleElement().satisfies(f -> {
            assertThat(f.detail()).contains("JWT_SECRET");
            assertThat(f.snippet()).contains("JWT_SECRET").contains(SecurityAnalyzer.MASK).doesNotContain(JWT_SECRET);
            assertThat(f.detail() + f.title() + f.fix()).doesNotContain(JWT_SECRET);
        });
    }

    @Test
    void configRulesRespectProfilesAndMaskSecrets() {
        List<ConfigFile> configs = List.of(
                cfg("application.yml", """
                        spring:
                          datasource:
                            url: jdbc:postgresql://db:5432/shop
                            username: shop
                            password: %s
                          jpa:
                            hibernate:
                              ddl-auto: create-drop
                            show-sql: true
                          h2:
                            console:
                              enabled: true
                        management:
                          endpoints:
                            web:
                              exposure:
                                include: "*"
                        jwt:
                          secret: ${JWT_SECRET}
                          expiration: 86400000
                        """.formatted(DB_PASSWORD)),
                cfg("application-dev.properties", """
                        spring.jpa.hibernate.ddl-auto=create
                        spring.datasource.password=devpass
                        """),
                cfg("application-prod.properties", """
                        spring.jpa.hibernate.ddl-auto=update
                        app.mail.password=${MAIL_PASSWORD:fallback-mail-pw}
                        """));
        RepoAnalyzer.Analysis a = analyze(SECURED_SHOP, configs, true);

        assertThat(findings(a, Rule.DDL_AUTO)).extracting(SecurityFinding::severity, SecurityFinding::file)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(Severity.HIGH, "src/main/resources/application.yml"),
                        org.assertj.core.groups.Tuple.tuple(Severity.MEDIUM, "src/main/resources/application-prod.properties"));
        assertThat(findings(a, Rule.ACTUATOR_EXPOSED)).singleElement()
                .satisfies(f -> assertThat(f.severity()).isEqualTo(Severity.HIGH));
        assertThat(findings(a, Rule.H2_CONSOLE)).hasSize(1);
        assertThat(findings(a, Rule.SQL_LOGGING)).hasSize(1);

        List<SecurityFinding> secrets = findings(a, Rule.HARDCODED_SECRET).stream()
                .filter(f -> f.file().endsWith(".yml") || f.file().endsWith(".properties")).toList();
        assertThat(secrets).extracting(SecurityFinding::severity).containsExactlyInAnyOrder(
                Severity.HIGH, Severity.LOW, Severity.MEDIUM);
        assertThat(secrets).extracting(SecurityFinding::title).containsExactlyInAnyOrder(
                "A secret is written into application.yml",
                "A secret is written into application-dev.properties",
                "A secret has a built-in fallback value");
        SecurityFinding db = secrets.stream().filter(f -> f.file().endsWith("application.yml")).findFirst().orElseThrow();
        assertThat(db.line()).isEqualTo(5);
        assertThat(db.snippet()).isEqualTo("    password: " + SecurityAnalyzer.MASK);
        SecurityFinding dev = secrets.stream().filter(f -> f.file().endsWith("dev.properties")).findFirst().orElseThrow();
        assertThat(dev.severity()).isEqualTo(Severity.LOW);
        assertThat(dev.profile()).isEqualTo("dev");
        assertThat(a.security().findings()).allSatisfy(f -> assertThat(String.valueOf(f.snippet()) + f.detail())
                .doesNotContain(DB_PASSWORD).doesNotContain("fallback-mail-pw").doesNotContain("devpass"));
    }

    @Test
    void committedEnvFileListsKeyNamesOnly() {
        List<ConfigFile> configs = List.of(new ConfigFile(".env",
                "DB_PASSWORD=supersecret99\nAPI_URL=https://x.dev\nJWT_EXPIRATION=3600\n", false));
        RepoAnalyzer.Analysis a = analyze(SECURED_SHOP, configs, true);

        assertThat(findings(a, Rule.ENV_FILE_COMMITTED)).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.HIGH);
            assertThat(f.detail()).contains("DB_PASSWORD").doesNotContain("JWT_EXPIRATION").doesNotContain("supersecret99");
            assertThat(f.snippet()).isEqualTo("DB_PASSWORD=" + SecurityAnalyzer.MASK);
        });
    }

    @Test
    void appWithoutSpringSecurityIsOpenEverywhere() {
        List<SourceFile> files = List.of(
                src("PetController.java", """
                        package com.shop;
                        @RestController
                        @CrossOrigin
                        public class PetController {
                            @GetMapping("/pets") public List<String> pets() { return null; }
                            @PostMapping("/pets") public String add(@Valid @RequestBody String p) { return p; }
                        }
                        """),
                src("WebConfig.java", """
                        package com.shop;
                        @Configuration
                        public class WebConfig implements WebMvcConfigurer {
                            public void addCorsMappings(CorsRegistry r) {
                                r.addMapping("/**").allowedOriginPatterns("*").allowCredentials(true);
                            }
                        }
                        """));
        RepoAnalyzer.Analysis a = analyze(files, List.of(), false);

        assertThat(a.endpoints()).allSatisfy(e -> assertThat(e.access().level()).isEqualTo(Level.OPEN));
        assertThat(findings(a, Rule.NO_SPRING_SECURITY)).singleElement()
                .satisfies(f -> assertThat(f.title()).isEqualTo("No Spring Security: all 2 endpoints are open"));
        assertThat(findings(a, Rule.CORS_ANY_ORIGIN)).extracting(SecurityFinding::severity)
                .containsExactlyInAnyOrder(Severity.HIGH, Severity.MEDIUM);
        assertThat(a.security().access()).containsEntry(Level.OPEN, 2);
    }

    @Test
    void permitAllForAnyRequestAndPlainTextPasswordsAreHigh() {
        List<SourceFile> files = List.of(
                src("Security.java", """
                        package com.shop;
                        import org.springframework.security.crypto.password.NoOpPasswordEncoder;
                        @Configuration
                        public class Security {
                            @Bean SecurityFilterChain chain(HttpSecurity http) throws Exception {
                                http.csrf().disable().formLogin(withDefaults())
                                    .authorizeHttpRequests(a -> a.requestMatchers("/admin/**").authenticated().anyRequest().permitAll());
                                return http.build();
                            }
                            @Bean PasswordEncoder encoder() { return NoOpPasswordEncoder.getInstance(); }
                            @Bean UserDetailsService users() {
                                return new InMemoryUserDetailsManager(User.withUsername("admin").password("{noop}admin123").roles("ADMIN").build());
                            }
                        }
                        """),
                src("NoteController.java", """
                        package com.shop;
                        @Controller
                        public class NoteController {
                            @PostMapping("/notes") public String save(@Valid @ModelAttribute Note n) { return "x"; }
                        }
                        """));
        RepoAnalyzer.Analysis a = analyze(files, List.of(), true);

        assertThat(findings(a, Rule.ANY_REQUEST_PERMIT_ALL)).singleElement()
                .satisfies(f -> assertThat(f.severity()).isEqualTo(Severity.HIGH));
        assertThat(findings(a, Rule.WEAK_PASSWORD_ENCODER)).singleElement()
                .satisfies(f -> assertThat(f.snippet()).doesNotStartWith("import"));
        assertThat(findings(a, Rule.CSRF_DISABLED)).singleElement()
                .satisfies(f -> assertThat(f.severity()).isEqualTo(Severity.MEDIUM));
        assertThat(findings(a, Rule.HARDCODED_SECRET)).singleElement()
                .satisfies(f -> assertThat(f.snippet()).doesNotContain("admin123"));
        assertThat(endpoint(a, "POST", "/notes").access().level()).isEqualTo(Level.PUBLIC);
    }

    @Test
    void springBootDefaultLocksEverythingWhenThereIsNoCustomChain() {
        List<SourceFile> files = List.of(src("HiController.java", """
                package com.shop;
                @RestController
                public class HiController { @GetMapping("/hi") public String hi() { return "hi"; } }
                """));
        RepoAnalyzer.Analysis a = analyze(files, List.of(), true);

        assertThat(endpoint(a, "GET", "/hi").access().level()).isEqualTo(Level.AUTHENTICATED);
        assertThat(a.security().findings()).isEmpty();
    }

    @Test
    void ignoresMessagesPathsAndPlaceholdersThatOnlyLookLikeSecrets() {
        assertThat(SecurityAnalyzer.isSecretName("spring.datasource.password")).isTrue();
        assertThat(SecurityAnalyzer.isSecretName("jwt.secret-key")).isTrue();
        assertThat(SecurityAnalyzer.isSecretName("GEMINI_API_KEY")).isTrue();
        assertThat(SecurityAnalyzer.isSecretName("jwt.token-validity-seconds")).isFalse();
        assertThat(SecurityAnalyzer.isSecretName("TOKEN_PREFIX")).isFalse();
        assertThat(SecurityAnalyzer.isSecretName("PASSWORD_MIN_LENGTH")).isFalse();

        assertThat(SecurityAnalyzer.secretValue("${DB_PASSWORD}")).isNull();
        assertThat(SecurityAnalyzer.secretValue("${DB_PASSWORD:}")).isNull();
        assertThat(SecurityAnalyzer.secretValue("<your-secret-here>")).isNull();
        assertThat(SecurityAnalyzer.secretValue("${DB_PASSWORD:root}")).isEqualTo("root");

        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("Password must be 8 characters")).isFalse();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("/api/auth/token")).isFalse();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("app.jwt.secret")).isFalse();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("aGVsbG8tc2VjcmV0")).isTrue();
    }

    @Test
    void maskKeepsTheKeyWhenKeyAndValueAreTheSameWord() {
        assertThat(SecurityAnalyzer.mask("    password: password", "password")).isEqualTo("    password: " + SecurityAnalyzer.MASK);
        assertThat(SecurityAnalyzer.mask("String SECRET = \"abc123xyz\";", "abc123xyz"))
                .isEqualTo("String SECRET = \"" + SecurityAnalyzer.MASK + "\";");
    }

    @Test
    void stripsCommentsButKeepsStringsAndLines() {
        String code = "a(\"http://x\"); // b()\n/* c()\n d() */ e();";
        String s = SecurityAnalyzer.stripComments(code);
        assertThat(s).contains("\"http://x\"").doesNotContain("b()").doesNotContain("c()").contains("e();");
        assertThat(s.lines().count()).isEqualTo(code.lines().count());
    }
}
