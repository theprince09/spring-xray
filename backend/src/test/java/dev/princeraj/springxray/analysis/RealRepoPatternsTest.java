package dev.princeraj.springxray.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.analysis.EndpointAccess.Level;
import dev.princeraj.springxray.analysis.RepoAnalyzer.Analysis;
import dev.princeraj.springxray.fetch.BuildFile;
import dev.princeraj.springxray.fetch.ConfigFile;
import dev.princeraj.springxray.fetch.RepoRef;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;

/**
 * Patterns found while scanning 20 real repos (mall, eladmin, litemall, shopizer, halo, piggymetrics,
 * spring-boot-admin, petclinic-rest...). Each test pins a result that used to be wrong.
 */
class RealRepoPatternsTest {

    private static final class Repo {
        final List<SourceFile> files = new ArrayList<>();
        final List<ConfigFile> configs = new ArrayList<>();
        final List<BuildFile> builds = new ArrayList<>();
        boolean security = true;

        Repo java(String path, String code) {
            files.add(new SourceFile(path, code, (int) code.lines().count(), false));
            return this;
        }

        Repo config(String path, String content) {
            configs.add(new ConfigFile(path, content, false));
            return this;
        }

        Repo build(String path, String content) {
            builds.add(new BuildFile(path, content));
            return this;
        }

        Repo noSpringSecurity() {
            security = false;
            return this;
        }

        Analysis analyze() {
            RepoSnapshot snap = new RepoSnapshot(new RepoRef("o", "r", "main"), RepoSnapshot.BuildTool.MAVEN, true,
                    files, 0, configs, security, builds, List.of());
            return new RepoAnalyzer(new JavaSourceParser()).analyze(snap);
        }
    }

    private static Map<String, Endpoint> byRoute(Analysis a) {
        return a.endpoints().stream().collect(Collectors.toMap(e -> e.httpMethod() + " " + e.path(), Function.identity(),
                (x, y) -> x));
    }

    // ---- secrets -----------------------------------------------------------------------------

    @Test
    void lookupKeysAndSettingNamesAreNotSecrets() {
        assertThat(SecurityAnalyzer.isSecretName("JOB_KEY")).isFalse();
        assertThat(SecurityAnalyzer.isSecretName("LOGIN_TOKEN_KEY")).isFalse();
        assertThat(SecurityAnalyzer.isSecretName("login.online-key")).isFalse();
        assertThat(SecurityAnalyzer.isSecretName("PASSWORD_ANNOTATION")).isFalse();
        assertThat(SecurityAnalyzer.isSecretName("jwt.tokenHead")).isFalse();
        assertThat(SecurityAnalyzer.isSecretName("aliyun.accessKey")).isTrue();
        assertThat(SecurityAnalyzer.isSecretName("SECRET_KEY")).isTrue();
        assertThat(SecurityAnalyzer.isSecretName("jwt.key")).isTrue();
        assertThat(SecurityAnalyzer.isSecretName("API_KEY")).isTrue();

        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("EMAIL_ADMIN_PASSWORD")).isFalse();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("google_api_key")).isFalse();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("customerPassword")).isFalse();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("halo.security.oauth2.jwt.public-key-location")).isFalse();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("migration.halo.run/backup-password")).isFalse();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("X-Litemall-Token")).isTrue();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("password")).isTrue();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("changeit")).isTrue();
        assertThat(SecurityAnalyzer.looksLikeSecretLiteral("s3cr3t-Value!")).isTrue();

        assertThat(SecurityAnalyzer.secretValue("Bearer")).isNull();
        assertThat(SecurityAnalyzer.secretValue("online-token-")).isNull();
        assertThat(SecurityAnalyzer.secretValue("hunter2")).isEqualTo("hunter2");
    }

    @Test
    void frontendEnvFilesAreNotFlagged() {
        Analysis a = new Repo()
                .java("src/main/java/a/App.java", "package a;\n@SpringBootApplication public class App {}")
                .config("web/.env.development", "ENV = 'development'\nVUE_APP_BASE_API = '/api'\n")
                .config("server/.env", "DEBUG=true\n")
                .analyze();
        assertThat(a.security().findings()).filteredOn(f -> f.rule() == SecurityFinding.Rule.ENV_FILE_COMMITTED)
                .extracting(SecurityFinding::file).containsExactly("server/.env");
    }

    // ---- code smells -------------------------------------------------------------------------

    @Test
    void parametersFilledByAnArgumentResolverAreNotFormBinding() {
        Analysis a = new Repo()
                .java("src/main/java/a/Store.java", "package a;\n@Entity public class Store { @Id Long id; }")
                .java("src/main/java/a/StoreResolver.java", """
                        package a;
                        public class StoreResolver implements HandlerMethodArgumentResolver {
                            public boolean supportsParameter(MethodParameter p) { return p.getParameterType().equals(Store.class); }
                        }
                        """)
                .java("src/main/java/a/CatalogApi.java", """
                        package a;
                        @RestController
                        public class CatalogApi {
                            @GetMapping("/catalogs") public String list(Store store) { return ""; }
                        }
                        """)
                .analyze();
        assertThat(a.smells()).noneMatch(s -> s.rule() == Smell.Rule.ENTITY_EXPOSED);
    }

    @Test
    void missingValidIsOnlyReportedWhenTheBodyHasConstraints() {
        Analysis a = new Repo()
                .java("src/main/java/a/Plain.java", "package a;\npublic class Plain { private String name; }")
                .java("src/main/java/a/Checked.java", "package a;\npublic record Checked(@NotBlank String name) {}")
                .java("src/main/java/a/Api.java", """
                        package a;
                        @RestController
                        public class Api {
                            @PostMapping("/plain") public void plain(@RequestBody Plain p) {}
                            @PostMapping("/checked") public void checked(@RequestBody Checked c) {}
                        }
                        """)
                .analyze();
        assertThat(a.smells()).filteredOn(s -> s.rule() == Smell.Rule.MISSING_VALIDATION)
                .singleElement().satisfies(s -> assertThat(s.detail()).startsWith("Api.checked()"));
    }

    @Test
    void exceptionHandlersAreNotEndpoints() {
        Analysis a = new Repo()
                .java("src/main/java/a/Errors.java", """
                        package a;
                        @ControllerAdvice
                        public class Errors {
                            @RequestMapping(produces = "application/json")
                            @ExceptionHandler(Exception.class)
                            public @ResponseBody String handle(Exception e) { return ""; }
                        }
                        """)
                .java("src/main/java/a/Api.java", """
                        package a;
                        @RestController
                        public class Api {
                            @GetMapping("/x") public String x() { return ""; }
                            @ExceptionHandler(IllegalStateException.class) @RequestMapping public String oops() { return ""; }
                        }
                        """)
                .analyze();
        assertThat(byRoute(a)).containsOnlyKeys("GET /x");
    }

    // ---- layers ------------------------------------------------------------------------------

    @Test
    void myBatisMappersAreRepositoriesButMapStructMappersAreNot() {
        Analysis a = new Repo()
                .java("src/main/java/a/App.java", "package a;\n@SpringBootApplication @MapperScan(\"a.dao\") public class App {}")
                .java("src/main/java/a/dao/OrderDao.java", "package a.dao;\npublic interface OrderDao { }")
                .java("src/main/java/a/UserMapper.java",
                        "package a;\nimport org.apache.ibatis.annotations.Mapper;\n@Mapper public interface UserMapper { }")
                .java("src/main/java/a/PostMapper.java", "package a;\npublic interface PostMapper extends BaseMapper<Post> { }")
                .java("src/main/java/a/DtoMapper.java",
                        "package a;\nimport org.mapstruct.Mapper;\n@Mapper public interface DtoMapper { }")
                .analyze();
        Map<String, String> kinds = a.graph().nodes().stream()
                .collect(Collectors.toMap(ArchitectureGraph.Node::name, n -> n.kind().name()));
        assertThat(kinds).containsEntry("OrderDao", "REPOSITORY").containsEntry("UserMapper", "REPOSITORY")
                .containsEntry("PostMapper", "REPOSITORY").containsEntry("DtoMapper", "OTHER");
    }

    @Test
    void composedAnnotationsCountAsWhatTheyStandFor() {
        Analysis a = new Repo()
                .java("src/main/java/a/AnonymousAccess.java", "package a;\n@Target(ElementType.METHOD) public @interface AnonymousAccess {}")
                .java("src/main/java/a/AnonymousPostMapping.java", """
                        package a;
                        @AnonymousAccess
                        @Target(ElementType.METHOD)
                        @RequestMapping(method = RequestMethod.POST)
                        public @interface AnonymousPostMapping { String[] value() default {}; }
                        """)
                .java("src/main/java/a/ApiController.java", "package a;\n@RestController public @interface ApiController {}")
                .java("src/main/java/a/AuthController.java", """
                        package a;
                        @ApiController
                        @RequestMapping("/auth")
                        public class AuthController {
                            @AnonymousPostMapping("/login") public String login() { return ""; }
                            @GetMapping("/info") public String info() { return ""; }
                        }
                        """)
                .java("src/main/java/a/AnonUtils.java", """
                        package a;
                        public class AnonUtils { Object x = AnonymousAccess.class; }
                        """)
                .java("src/main/java/a/Security.java", """
                        package a;
                        @Configuration
                        public class Security {
                            @Bean SecurityFilterChain chain(HttpSecurity http) throws Exception {
                                http.authorizeHttpRequests(r -> r.requestMatchers(anonUrls).permitAll().anyRequest().authenticated());
                                return http.build();
                            }
                        }
                        """)
                .analyze();
        Map<String, Endpoint> routes = byRoute(a);
        assertThat(routes).containsKeys("POST /auth/login", "GET /auth/info");
        assertThat(routes.get("POST /auth/login").access().level()).isEqualTo(Level.PUBLIC);
        assertThat(routes.get("POST /auth/login").access().source()).startsWith("@AnonymousPostMapping");
        assertThat(routes.get("GET /auth/info").access().level()).isEqualTo(Level.AUTHENTICATED);
    }

    // ---- multi-module repos ------------------------------------------------------------------

    @Test
    void eachAppOnlyGetsItsOwnSecurityRules() {
        Analysis a = new Repo()
                .build("pom.xml", "<project><artifactId>shop</artifactId></project>")
                .build("demo/pom.xml", "<project><artifactId>demo</artifactId><dependencies>"
                        + "<dependency><artifactId>spring-boot-starter-security</artifactId></dependency></dependencies></project>")
                .build("admin/pom.xml", "<project><artifactId>admin</artifactId><dependencies>"
                        + "<dependency><artifactId>security</artifactId></dependency></dependencies></project>")
                .build("security/pom.xml", "<project><artifactId>security</artifactId><dependencies>"
                        + "<dependency><artifactId>spring-boot-starter-security</artifactId></dependency></dependencies></project>")
                .build("search/pom.xml", "<project><artifactId>search</artifactId><dependencies>"
                        + "<dependency><artifactId>spring-boot-starter-web</artifactId></dependency></dependencies></project>")
                .java("demo/src/main/java/d/DemoApp.java", "package d;\n@SpringBootApplication public class DemoApp {}")
                .java("demo/src/main/java/d/DemoSecurity.java", """
                        package d;
                        @Configuration public class DemoSecurity {
                            @Bean SecurityFilterChain c(HttpSecurity http) throws Exception {
                                http.authorizeHttpRequests(r -> r.requestMatchers("/**").permitAll()); return http.build(); }
                        }
                        """)
                .java("demo/src/main/java/d/DemoController.java",
                        "package d;\n@RestController public class DemoController { @PostMapping(\"/brand\") public void b() {} }")
                .java("admin/src/main/java/m/AdminApp.java", "package m;\n@SpringBootApplication public class AdminApp {}")
                .java("admin/src/main/java/m/BrandController.java",
                        "package m;\n@RestController public class BrandController { @PostMapping(\"/admin/brand\") public void b() {} }")
                .java("security/src/main/java/s/SecurityConfig.java", """
                        package s;
                        @Configuration public class SecurityConfig {
                            @Bean SecurityFilterChain c(HttpSecurity http) throws Exception {
                                http.authorizeHttpRequests(r -> r.anyRequest().authenticated()); return http.build(); }
                        }
                        """)
                .java("search/src/main/java/q/SearchApp.java", "package q;\n@SpringBootApplication public class SearchApp {}")
                .java("search/src/main/java/q/SearchController.java",
                        "package q;\n@RestController public class SearchController { @GetMapping(\"/search\") public void s() {} }")
                .analyze();
        Map<String, Endpoint> routes = byRoute(a);
        assertThat(routes.get("POST /brand").access().level()).isEqualTo(Level.PUBLIC);
        assertThat(routes.get("POST /admin/brand").access().level()).isEqualTo(Level.AUTHENTICATED);
        assertThat(routes.get("GET /search").access().level()).isEqualTo(Level.OPEN);
        assertThat(a.overview().name()).isEqualTo("shop");
        assertThat(a.overview().apps()).extracting(ProjectOverview.App::module).containsExactly("admin", "demo", "search");
        assertThat(a.overview().port()).isNull();
    }

    // ---- other security frameworks -----------------------------------------------------------

    @Test
    void apacheShiroRulesAndAnnotationsAreRead() {
        Analysis a = new Repo().noSpringSecurity()
                .java("src/main/java/a/App.java", "package a;\n@SpringBootApplication public class App {}")
                .java("src/main/java/a/ShiroConfig.java", """
                        package a;
                        import org.apache.shiro.spring.web.ShiroFilterFactoryBean;
                        @Configuration
                        public class ShiroConfig {
                            @Bean ShiroFilterFactoryBean f() {
                                Map<String, String> m = new LinkedHashMap<>();
                                m.put("/admin/auth/login", "anon");
                                m.put("/admin/**", "authc");
                                return null;
                            }
                        }
                        """)
                .java("src/main/java/a/GoodsController.java", """
                        package a;
                        import org.apache.shiro.authz.annotation.RequiresPermissions;
                        @RestController
                        @RequestMapping("/admin")
                        public class GoodsController {
                            @PostMapping("/auth/login") public void login() {}
                            @GetMapping("/goods") public void list() {}
                            @RequiresPermissions("admin:goods:delete") @PostMapping("/goods/delete") public void delete() {}
                        }
                        """)
                .analyze();
        Map<String, Endpoint> routes = byRoute(a);
        assertThat(routes.get("POST /admin/auth/login").access().level()).isEqualTo(Level.PUBLIC);
        assertThat(routes.get("GET /admin/goods").access().level()).isEqualTo(Level.AUTHENTICATED);
        assertThat(routes.get("POST /admin/goods/delete").access().level()).isEqualTo(Level.ROLE);
        assertThat(a.security().findings()).noneMatch(f -> f.rule() == SecurityFinding.Rule.NO_SPRING_SECURITY);
        assertThat(a.overview().auth().styles()).singleElement().asString().startsWith("Apache Shiro");
    }

    @Test
    void aLoginUserParameterMeansTheHandlerChecksTheLogin() {
        Analysis a = new Repo().noSpringSecurity()
                .java("src/main/java/a/LoginUser.java", "package a;\npublic @interface LoginUser {}")
                .java("src/main/java/a/CartController.java", """
                        package a;
                        @RestController
                        public class CartController {
                            @GetMapping("/cart") public Object cart(@LoginUser Integer userId) { return null; }
                            @GetMapping("/home") public Object home() { return null; }
                        }
                        """)
                .analyze();
        Map<String, Endpoint> routes = byRoute(a);
        assertThat(routes.get("GET /cart").access().level()).isEqualTo(Level.CUSTOM);
        assertThat(routes.get("GET /home").access().level()).isEqualTo(Level.OPEN);
    }

    // ---- overview ----------------------------------------------------------------------------

    @Test
    void overviewIsCarefulAboutWhatItClaims() {
        Analysis a = new Repo()
                .build("pom.xml", """
                        <project>
                          <artifactId>api</artifactId>
                          <name>${project.artifactId}</name>
                          <properties><spring-boot.version>3.3.1</spring-boot.version></properties>
                          <dependencies>
                            <dependency><artifactId>spring-boot-starter-data-jpa</artifactId></dependency>
                            <dependency><groupId>com.h2database</groupId><artifactId>h2</artifactId><scope>test</scope></dependency>
                          </dependencies>
                        </project>
                        """)
                .config("src/main/resources/application.yml",
                        "spring:\n  datasource:\n    url: jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:shop}\n")
                .java("src/main/java/a/App.java", "package a;\n@SpringBootApplication public class App {}")
                .java("src/main/java/a/OwnerController.java",
                        "package a;\n@RestController public class OwnerController implements OwnersApi { }")
                .analyze();
        ProjectOverview o = a.overview();
        assertThat(o.name()).isEqualTo("api");
        assertThat(o.springBootVersion()).isEqualTo("3.3.1");
        assertThat(o.dataStores()).extracting(ProjectOverview.DataStore::target)
                .containsExactly("localhost:3306/shop (parts set by environment variables)");
        assertThat(o.generatedApis()).containsExactly("OwnerController implements OwnersApi");
    }
}
