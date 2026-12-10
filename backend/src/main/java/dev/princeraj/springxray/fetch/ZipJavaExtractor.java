package dev.princeraj.springxray.fetch;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.springframework.stereotype.Component;

import dev.princeraj.springxray.config.XrayProperties;
import dev.princeraj.springxray.error.NotJavaException;
import dev.princeraj.springxray.error.RepoTooLargeException;
import dev.princeraj.springxray.error.UpstreamException;
import dev.princeraj.springxray.fetch.RepoSnapshot.BuildTool;

/**
 * Streams through the GitHub zip in memory and keeps only what we analyse:
 * .java sources, Spring config files (application*.yml/.properties, bootstrap*, committed .env files)
 * plus pom.xml / build.gradle(.kts) to detect Spring Boot and Spring Security.
 *
 * Safety: nothing touches disk (so no zip-slip), every entry is read with a byte cap
 * (so no zip bombs), and total entries and files are capped.
 */
@Component
public class ZipJavaExtractor {

    private static final int MAX_ENTRIES = 100_000;
    private static final int MAX_BUILD_FILE_BYTES = 200_000;
    private static final int MAX_CONFIG_FILES = 80;
    private static final int MAX_BUILD_FILES = 40;
    private static final int MAX_MIGRATIONS = 2_000;
    private static final int MAX_CONFIG_BYTES = 200_000;
    private static final java.util.regex.Pattern SPRING_CONFIG = java.util.regex.Pattern.compile(
            "(application|bootstrap)(-[A-Za-z0-9_.-]+)?\\.(yml|yaml|properties)");
    /** .env, .env.local, .env.production... but not the templates people commit on purpose. */
    private static final java.util.regex.Pattern ENV_FILE = java.util.regex.Pattern.compile(
            "\\.env(\\.(?!example$|sample$|template$|dist$|defaults$)[A-Za-z0-9_-]+)?");

    private final XrayProperties.Limits limits;

    public ZipJavaExtractor(XrayProperties props) {
        this.limits = props.limits();
    }

    public RepoSnapshot extract(RepoRef repo, byte[] zip) {
        List<SourceFile> files = new ArrayList<>();
        List<ConfigFile> configs = new ArrayList<>();
        List<BuildFile> buildFiles = new ArrayList<>();
        List<String> migrations = new ArrayList<>();
        boolean springSecurity = false;
        boolean maven = false;
        boolean gradle = false;
        boolean springBoot = false;
        int skippedLarge = 0;
        int entries = 0;
        int kotlin = 0;
        int otherJvm = 0;

        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) {
                    throw RepoTooLargeException.entries(MAX_ENTRIES);
                }
                if (e.isDirectory()) {
                    continue;
                }
                String path = stripRootFolder(e.getName());
                if (path == null || isIgnored(path)) {
                    continue;
                }
                String fileName = path.substring(path.lastIndexOf('/') + 1);

                if (fileName.endsWith(".kt") && !isTestPath(path)) {
                    kotlin++;
                } else if ((fileName.endsWith(".groovy") || fileName.endsWith(".scala")) && !isTestPath(path)) {
                    otherJvm++;
                }
                if (fileName.endsWith(".java")) {
                    byte[] bytes = readCapped(zin, limits.maxFileBytes());
                    if (bytes == null) {
                        skippedLarge++;
                        continue;
                    }
                    if (files.size() >= limits.maxJavaFiles()) {
                        throw RepoTooLargeException.files(limits.maxJavaFiles());
                    }
                    String content = new String(bytes, StandardCharsets.UTF_8);
                    files.add(new SourceFile(path, content, countLines(content), isTestPath(path)));

                } else if (fileName.equals("pom.xml") || fileName.equals("build.gradle")
                        || fileName.equals("build.gradle.kts") || fileName.equals("settings.gradle")
                        || fileName.equals("settings.gradle.kts")) {
                    if (fileName.equals("pom.xml")) {
                        maven = true;
                    } else {
                        gradle = true;
                    }
                    byte[] bytes = readCapped(zin, MAX_BUILD_FILE_BYTES);
                    if (bytes != null) {
                        String build = new String(bytes, StandardCharsets.UTF_8);
                        if (buildFiles.size() < MAX_BUILD_FILES) {
                            buildFiles.add(new BuildFile(path, build));
                        }
                        springBoot |= mentionsSpringBoot(build);
                        springSecurity |= build.contains("spring-boot-starter-security")
                                || build.contains("spring-security-");
                    }

                } else if (isMigration(path)) {
                    if (migrations.size() < MAX_MIGRATIONS) {
                        migrations.add(path);
                    }

                } else if ((SPRING_CONFIG.matcher(fileName).matches() || ENV_FILE.matcher(fileName).matches())
                        && configs.size() < MAX_CONFIG_FILES) {
                    byte[] bytes = readCapped(zin, MAX_CONFIG_BYTES);
                    if (bytes != null) {
                        configs.add(new ConfigFile(path, new String(bytes, StandardCharsets.UTF_8), isTestPath(path)));
                    }
                }
            }
        } catch (IOException ex) {
            throw new UpstreamException("Couldn't read the repo archive: " + ex.getMessage());
        }

        if (files.stream().noneMatch(f -> !f.test())) {
            throw NotJavaException.of(kotlin, otherJvm);
        }

        if (!springBoot) {
            // Some repos pull Boot in through a parent BOM we can't see; annotations are a good fallback.
            springBoot = files.stream().anyMatch(f -> f.content().contains("@SpringBootApplication"));
        }

        if (!springSecurity) {
            springSecurity = files.stream().anyMatch(f -> !f.test()
                    && f.content().contains("org.springframework.security."));
        }

        BuildTool tool = maven ? BuildTool.MAVEN : gradle ? BuildTool.GRADLE : BuildTool.UNKNOWN;
        files.sort((a, b) -> a.path().compareTo(b.path()));
        configs.sort((a, b) -> a.path().compareTo(b.path()));
        buildFiles.sort((a, b) -> a.depth() != b.depth() ? a.depth() - b.depth() : a.path().compareTo(b.path()));
        migrations.sort(null);
        return new RepoSnapshot(repo, tool, springBoot, List.copyOf(files), skippedLarge, List.copyOf(configs),
                springSecurity, List.copyOf(buildFiles), List.copyOf(migrations));
    }

    /** GitHub zips wrap everything in "repo-branch/". Drop that first segment. */
    static String stripRootFolder(String name) {
        String n = name.replace('\\', '/');
        int slash = n.indexOf('/');
        if (slash < 0 || slash == n.length() - 1) {
            return null;
        }
        String rest = n.substring(slash + 1);
        // Defensive: we never write to disk, but keep paths clean for display anyway.
        if (rest.startsWith("/") || rest.contains("../")) {
            return null;
        }
        return rest;
    }

    /** Flyway (db/migration/V1__x.sql) and Liquibase (db/changelog/...) files, by their usual places. */
    static boolean isMigration(String path) {
        if (isTestPath(path)) {
            return false;
        }
        return path.contains("/db/migration/") && (path.endsWith(".sql") || path.endsWith(".java"))
                || path.contains("/db/changelog/") && (path.endsWith(".xml") || path.endsWith(".yaml")
                        || path.endsWith(".yml") || path.endsWith(".sql") || path.endsWith(".json"));
    }

    private static boolean isIgnored(String path) {
        return path.contains("node_modules/") || path.contains("/target/") || path.startsWith("target/")
                || path.contains("/build/generated") || path.contains("/.mvn/") || path.startsWith(".mvn/");
    }

    static boolean isTestPath(String path) {
        return path.startsWith("src/test/") || path.contains("/src/test/")
                || path.startsWith("test/") || path.contains("/src/it/");
    }

    private static boolean mentionsSpringBoot(String buildFile) {
        return buildFile.contains("spring-boot") || buildFile.contains("org.springframework.boot");
    }

    /** Returns the entry bytes, or null if it is bigger than {@code max} (decompressed). */
    private static byte[] readCapped(InputStream in, long max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > max) {
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static int countLines(String s) {
        if (s.isEmpty()) {
            return 0;
        }
        int lines = 1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') {
                lines++;
            }
        }
        return s.endsWith("\n") ? lines - 1 : lines;
    }
}
