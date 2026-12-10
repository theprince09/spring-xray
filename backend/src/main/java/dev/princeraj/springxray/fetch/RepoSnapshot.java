package dev.princeraj.springxray.fetch;

import java.util.List;

/** Everything the analyzer needs: the Java sources, config files and a little build-file context. */
public record RepoSnapshot(
        RepoRef repo,
        BuildTool buildTool,
        boolean springBoot,
        List<SourceFile> files,
        int skippedLargeFiles,
        List<ConfigFile> configs,
        boolean springSecurity,     // spring-boot-starter-security (or Spring Security imports) present
        List<BuildFile> buildFiles,
        List<String> migrations) {  // Flyway / Liquibase files (paths only)

    public enum BuildTool { MAVEN, GRADLE, UNKNOWN }

    public RepoSnapshot(RepoRef repo, BuildTool buildTool, boolean springBoot, List<SourceFile> files,
            int skippedLargeFiles) {
        this(repo, buildTool, springBoot, files, skippedLargeFiles, List.of(), false);
    }

    public RepoSnapshot(RepoRef repo, BuildTool buildTool, boolean springBoot, List<SourceFile> files,
            int skippedLargeFiles, List<ConfigFile> configs, boolean springSecurity) {
        this(repo, buildTool, springBoot, files, skippedLargeFiles, configs, springSecurity, List.of(), List.of());
    }

    public List<SourceFile> mainFiles() {
        return files.stream().filter(f -> !f.test()).toList();
    }

    public List<ConfigFile> mainConfigs() {
        return configs.stream().filter(c -> !c.test()).toList();
    }
}
