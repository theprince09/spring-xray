package dev.princeraj.springxray.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.TestZips;
import dev.princeraj.springxray.config.XrayProperties;
import dev.princeraj.springxray.error.RepoTooLargeException;
import dev.princeraj.springxray.fetch.RepoSnapshot.BuildTool;

class ZipJavaExtractorTest {

    private static final RepoRef REPO = new RepoRef("acme", "mini-shop", "main");

    private static ZipJavaExtractor extractor(int maxFiles, long maxFileBytes) {
        return new ZipJavaExtractor(new XrayProperties(
                new XrayProperties.Github("", "", "", Duration.ofSeconds(1), Duration.ofSeconds(1)),
                new XrayProperties.Limits(10_000_000, maxFiles, maxFileBytes),
                new XrayProperties.Cors(List.of())));
    }

    @Test
    void keepsOnlyJavaFilesWithRepoRelativePaths() {
        RepoSnapshot snap = extractor(100, 100_000).extract(REPO, TestZips.miniShop());

        assertThat(snap.files()).extracting(SourceFile::path).containsExactly(
                "src/main/java/com/shop/ShopApplication.java",
                "src/main/java/com/shop/order/OrderController.java",
                "src/main/java/com/shop/order/OrderService.java",
                "src/test/java/com/shop/order/OrderControllerTest.java");
    }

    @Test
    void detectsMavenSpringBootAndTests() {
        RepoSnapshot snap = extractor(100, 100_000).extract(REPO, TestZips.miniShop());

        assertThat(snap.buildTool()).isEqualTo(BuildTool.MAVEN);
        assertThat(snap.springBoot()).isTrue();
        assertThat(snap.mainFiles()).hasSize(3);
        assertThat(snap.files()).filteredOn(SourceFile::test).hasSize(1);
    }

    @Test
    void countsLines() {
        RepoSnapshot snap = extractor(100, 100_000).extract(REPO, TestZips.miniShop());
        SourceFile controller = snap.files().get(1);
        assertThat(controller.lines()).isEqualTo(5);
    }

    @Test
    void fallsBackToAnnotationWhenBuildFileIsSilent() {
        byte[] zip = TestZips.repo("x-main")
                .file("build.gradle", "plugins { id 'java' }")
                .file("src/main/java/App.java", "@SpringBootApplication class App {}")
                .zip();
        RepoSnapshot snap = extractor(100, 100_000).extract(REPO, zip);
        assertThat(snap.buildTool()).isEqualTo(BuildTool.GRADLE);
        assertThat(snap.springBoot()).isTrue();
    }

    @Test
    void plainJavaRepoIsNotSpringBoot() {
        byte[] zip = TestZips.repo("x-main").file("src/Main.java", "class Main {}").zip();
        RepoSnapshot snap = extractor(100, 100_000).extract(REPO, zip);
        assertThat(snap.springBoot()).isFalse();
        assertThat(snap.buildTool()).isEqualTo(BuildTool.UNKNOWN);
    }

    @Test
    void keepsSpringConfigAndEnvFilesButNotTemplates() {
        byte[] zip = TestZips.repo("x-main")
                .file("pom.xml", "<artifactId>spring-boot-starter-security</artifactId>")
                .file("src/main/resources/application.yml", "server:\n  port: 8080\n")
                .file("src/main/resources/application-prod.properties", "a=b")
                .file("src/test/resources/application-test.yml", "x: y")
                .file(".env", "DB_PASSWORD=x")
                .file(".env.example", "DB_PASSWORD=")
                .file("src/main/resources/messages.properties", "hello=Hi")
                .file("src/main/java/App.java", "class App {}")
                .zip();
        RepoSnapshot snap = extractor(100, 100_000).extract(REPO, zip);

        assertThat(snap.springSecurity()).isTrue();
        assertThat(snap.configs()).extracting(c -> c.path()).containsExactly(
                ".env",
                "src/main/resources/application-prod.properties",
                "src/main/resources/application.yml",
                "src/test/resources/application-test.yml");
        assertThat(snap.mainConfigs()).hasSize(3);
    }

    @Test
    void refusesARepoWithoutJavaAndSaysWhy() {
        byte[] kotlin = TestZips.repo("x-main")
                .file("build.gradle.kts", "plugins { id(\"org.springframework.boot\") }")
                .file("src/main/kotlin/App.kt", "fun main() {}")
                .file("src/main/kotlin/Blog.kt", "class Blog")
                .zip();
        assertThatThrownBy(() -> extractor(100, 100_000).extract(REPO, kotlin))
                .isInstanceOf(dev.princeraj.springxray.error.NotJavaException.class)
                .hasMessageContaining("Kotlin (2 .kt files)");

        byte[] empty = TestZips.repo("x-main").file("README.md", "# hi").zip();
        assertThatThrownBy(() -> extractor(100, 100_000).extract(REPO, empty))
                .hasMessageContaining("No Java source files");
    }

    @Test
    void storesBuildFilesAndMigrationPaths() {
        byte[] zip = TestZips.repo("x-main")
                .file("pom.xml", "<project/>")
                .file("api/pom.xml", "<project/>")
                .file("settings.gradle", "rootProject.name = 'x'")
                .file("api/src/main/java/A.java", "class A {}")
                .file("api/src/main/resources/db/migration/V1__init.sql", "create table a();")
                .file("api/src/main/resources/db/changelog/master.yaml", "databaseChangeLog: []")
                .file("api/src/test/resources/db/migration/V9__test.sql", "x")
                .zip();
        RepoSnapshot snap = extractor(100, 100_000).extract(REPO, zip);
        assertThat(snap.buildFiles()).extracting(b -> b.path()).containsExactly("pom.xml", "settings.gradle", "api/pom.xml");
        assertThat(snap.migrations()).containsExactlyInAnyOrder(
                "api/src/main/resources/db/migration/V1__init.sql", "api/src/main/resources/db/changelog/master.yaml");
    }

    @Test
    void skipsOversizedFilesInsteadOfFailing() {
        byte[] zip = TestZips.repo("x-main")
                .file("src/Small.java", "class Small {}")
                .file("src/Huge.java", "x".repeat(5_000))
                .zip();
        RepoSnapshot snap = extractor(100, 1_000).extract(REPO, zip);
        assertThat(snap.files()).extracting(SourceFile::path).containsExactly("src/Small.java");
        assertThat(snap.skippedLargeFiles()).isEqualTo(1);
    }

    @Test
    void refusesReposOverTheFileLimit() {
        TestZips z = TestZips.repo("x-main");
        for (int i = 0; i < 6; i++) {
            z.file("src/C" + i + ".java", "class C" + i + " {}");
        }
        assertThatThrownBy(() -> extractor(5, 100_000).extract(REPO, z.zip()))
                .isInstanceOf(RepoTooLargeException.class);
    }

    @Test
    void stripsGitHubRootFolder() {
        assertThat(ZipJavaExtractor.stripRootFolder("shop-main/src/A.java")).isEqualTo("src/A.java");
        assertThat(ZipJavaExtractor.stripRootFolder("shop-main/")).isNull();
        assertThat(ZipJavaExtractor.stripRootFolder("shop-main/../../etc/passwd")).isNull();
    }
}
