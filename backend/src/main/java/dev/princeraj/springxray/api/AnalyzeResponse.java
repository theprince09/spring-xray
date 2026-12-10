package dev.princeraj.springxray.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.princeraj.springxray.analysis.ArchitectureGraph;
import dev.princeraj.springxray.analysis.Endpoint;
import dev.princeraj.springxray.analysis.EntityModel;
import dev.princeraj.springxray.analysis.HealthScore;
import dev.princeraj.springxray.analysis.ProjectOverview;
import dev.princeraj.springxray.analysis.SecurityReport;
import dev.princeraj.springxray.analysis.Smell;

/** Everything the frontend shows for one repo at one commit. Also the cached payload. */
public record AnalyzeResponse(
        RepoInfo repo,
        Stats stats,
        ArchitectureGraph graph,
        List<Endpoint> endpoints,
        EntityModel entities,
        List<Smell> smells,
        Map<Smell.Severity, Integer> smellCounts,
        SecurityReport security,
        HealthScore health,
        ProjectOverview overview,
        Instant analyzedAt,
        long tookMs,
        boolean cached) {

    /** {@code blobUrl} + a file path + "#L" + line links straight to the source on GitHub, pinned to the commit. */
    public record RepoInfo(String owner, String name, String branch, String commitSha, String buildTool,
            boolean springBoot, String blobUrl) {
    }

    public record Stats(int javaFiles, int mainFiles, int testFiles, long totalLines, int packages,
            int endpoints, int entities, int skippedLargeFiles) {
    }

    public AnalyzeResponse asCached() {
        return new AnalyzeResponse(repo, stats, graph, endpoints, entities, smells, smellCounts, security, health, overview, analyzedAt, tookMs,
                true);
    }
}
