package dev.princeraj.springxray.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.fetch.BuildFile;
import dev.princeraj.springxray.fetch.ConfigFile;
import dev.princeraj.springxray.fetch.RepoRef;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;

class OverviewExtractorTest {

    private static SourceFile src(String name, String content) {
        return new SourceFile("src/main/java/com/shop/" + name, content, (int) content.lines().count(), false);
    }

    private static final String POM = """
            <?xml version="1.0"?>
            <project>
              <parent>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-starter-parent</artifactId>
                <version>3.3.4</version>
              </parent>
              <artifactId>shop-api</artifactId>
              <description>Online shop backend</description>
              <properties><java.version>21</java.version></properties>
              <dependencies>
                <dependency><artifactId>spring-boot-starter-web</artifactId></dependency>
                <dependency><artifactId>spring-boot-starter-data-jpa</artifactId></dependency>
                <dependency><artifactId>spring-boot-starter-security</artifactId></dependency>
                <dependency><groupId>io.jsonwebtoken</groupId><artifactId>jjwt-api</artifactId></dependency>
                <dependency><artifactId>flyway-core</artifactId></dependency>
                <dependency><artifactId>postgresql</artifactId></dependency>
              </dependencies>
            </project>
            """;

    private static ProjectOverview overview() {
        List<SourceFile> files = List.of(
                src("ShopApplication.java", """
                        package com.shop;
                        @SpringBootApplication
                        @EnableScheduling
                        public class ShopApplication {
                            public static void main(String[] args) { SpringApplication.run(ShopApplication.class, args); }
                            @Bean CommandLineRunner seed(ProductRepository repo) { return args -> {}; }
                        }
                        """),
                src("Cleanup.java", """
                        package com.shop;
                        @Component
                        public class Cleanup {
                            @Scheduled(cron = "0 0 3 * * *") public void purge() { }
                            @EventListener public void ready(ApplicationReadyEvent e) { }
                        }
                        """),
                src("JwtFilter.java", """
                        package com.shop;
                        import io.jsonwebtoken.Jwts;
                        @Component
                        public class JwtFilter extends OncePerRequestFilter { }
                        """),
                src("Security.java", """
                        package com.shop;
                        @Configuration
                        public class Security {
                            @Bean SecurityFilterChain chain(HttpSecurity http) throws Exception {
                                http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                                    .authorizeHttpRequests(a -> a.requestMatchers("/admin/**").hasRole("ADMIN").anyRequest().authenticated());
                                return http.build();
                            }
                        }
                        """));
        List<ConfigFile> configs = List.of(
                new ConfigFile("src/main/resources/application.yml", """
                        spring:
                          application:
                            name: shop
                          datasource:
                            url: ${DB_URL:jdbc:postgresql://admin:pw@db:5432/shop?ssl=true}
                          jpa:
                            hibernate:
                              ddl-auto: validate
                        server:
                          port: 9090
                        """, false),
                new ConfigFile("src/main/resources/application-dev.properties",
                        "spring.datasource.url=jdbc:h2:mem:shop;DB_CLOSE_DELAY=-1\n", false));
        RepoSnapshot snap = new RepoSnapshot(new RepoRef("a", "shop", "main"), RepoSnapshot.BuildTool.MAVEN, true,
                files, 0, configs, true, List.of(new BuildFile("pom.xml", POM)),
                List.of("src/main/resources/db/migration/V1__init.sql", "src/main/resources/db/migration/V2__orders.sql"));
        return new RepoAnalyzer(new JavaSourceParser()).analyze(snap).overview();
    }

    @Test
    void readsIdentityAndVersionsFromBuildAndConfig() {
        ProjectOverview o = overview();
        assertThat(o.name()).isEqualTo("shop");
        assertThat(o.nameSource()).isEqualTo("spring.application.name");
        assertThat(o.description()).isEqualTo("Online shop backend");
        assertThat(o.springBootVersion()).isEqualTo("3.3.4");
        assertThat(o.javaVersion()).isEqualTo("21");
        assertThat(o.stack()).containsSubsequence("Spring MVC", "Spring Data JPA", "Spring Security", "JWT (jjwt)", "Flyway", "PostgreSQL driver");
        assertThat(o.port()).isEqualTo("9090");
        assertThat(o.profiles()).containsExactly("dev");
    }

    @Test
    void findsTheEntryPointAndWhatRunsWithoutARequest() {
        ProjectOverview o = overview();
        assertThat(o.entry().className()).isEqualTo("ShopApplication");
        assertThat(o.entry().springBootApplication()).isTrue();
        assertThat(o.startupHooks()).extracting(ProjectOverview.Hook::kind).containsExactlyInAnyOrder(
                "Runs once at startup (@Bean CommandLineRunner)",
                "Scheduled, cron 0 0 3 * * *",
                "Runs at startup (ApplicationReadyEvent)");
    }

    @Test
    void describesDataStoresWithoutCredentials() {
        ProjectOverview o = overview();
        assertThat(o.dataStores()).extracting(ProjectOverview.DataStore::kind, ProjectOverview.DataStore::target)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("PostgreSQL", "db:5432/shop (unless DB_URL is set)"),
                        org.assertj.core.groups.Tuple.tuple("H2 (in memory)", "h2:mem:shop"));
        assertThat(o.dataStores().toString()).doesNotContain("admin").doesNotContain("pw@");
        assertThat(o.schemaManagement()).containsExactly("Flyway, 2 migration files", "Hibernate ddl-auto=validate (default profile)");
        assertThat(o.migrationFiles()).isEqualTo(2);
    }

    @Test
    void explainsHowCallersAreAuthenticated() {
        ProjectOverview o = overview();
        assertThat(o.auth().styles()).containsExactly(
                "Its own JWTs: the app signs tokens at login and a filter checks them on each request",
                "Stateless: no server session is kept");
        assertThat(o.auth().roles()).containsExactly("ADMIN");
    }

    @Test
    void readsRolesFromEnumConstantsAndPrefixes() {
        java.util.Set<String> roles = new java.util.TreeSet<>();
        OverviewExtractor.addRoles(roles, "Role.ADMIN.name(), MANAGER.name()");
        OverviewExtractor.addRoles(roles, "ROLE_USER, admin:read");
        assertThat(roles).containsExactly("ADMIN", "MANAGER", "USER", "admin:read");
    }

    @Test
    void cleansConnectionUrls() {
        assertThat(OverviewExtractor.cleanTarget("jdbc:mysql://root:secret@localhost:3306/app?useSSL=false")).isEqualTo("localhost:3306/app");
        assertThat(OverviewExtractor.cleanTarget("mongodb+srv://u:p@cluster0.x.mongodb.net/shop")).isEqualTo("cluster0.x.mongodb.net/shop");
        assertThat(OverviewExtractor.kindFromUrl("jdbc:postgresql://x/y")).isEqualTo("PostgreSQL");
    }
}
