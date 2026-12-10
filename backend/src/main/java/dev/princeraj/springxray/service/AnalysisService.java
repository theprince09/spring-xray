package dev.princeraj.springxray.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import dev.princeraj.springxray.analysis.ArchitectureGraph;
import dev.princeraj.springxray.analysis.ClassKind;
import dev.princeraj.springxray.analysis.EntityModel;
import dev.princeraj.springxray.analysis.RepoAnalyzer;
import dev.princeraj.springxray.analysis.ScanListener;
import dev.princeraj.springxray.analysis.Smell;
import dev.princeraj.springxray.api.AnalyzeResponse;
import dev.princeraj.springxray.api.AnalyzeResponse.RepoInfo;
import dev.princeraj.springxray.api.AnalyzeResponse.Stats;
import dev.princeraj.springxray.cache.AnalysisCache;
import dev.princeraj.springxray.cache.RecentRepo;
import dev.princeraj.springxray.fetch.GitHubUrlParser;
import dev.princeraj.springxray.fetch.RepoFetchService;
import dev.princeraj.springxray.fetch.RepoFetchService.Resolved;
import dev.princeraj.springxray.fetch.RepoRef;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;
import dev.princeraj.springxray.web.Guard;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The request flow: resolve the commit, serve from cache if we've seen it, otherwise
 * (rate limit permitting, one of a few slots at a time) download, analyze and cache.
 */
@Service
public class AnalysisService {

    private static final Logger log = LoggerFactory.getLogger(AnalysisService.class);

    private final RepoFetchService fetcher;
    private final RepoAnalyzer analyzer;
    private final AnalysisCache cache;
    private final Guard guard;
    private final ObjectMapper json;
    /** Avoids asking GitHub "what's the latest commit?" on every refresh of a shared link. */
    private final Cache<RepoRef, Resolved> resolved = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(2)).maximumSize(5_000).build();

    public AnalysisService(RepoFetchService fetcher, RepoAnalyzer analyzer, AnalysisCache cache, Guard guard,
            ObjectMapper json) {
        this.fetcher = fetcher;
        this.analyzer = analyzer;
        this.cache = cache;
        this.guard = guard;
        this.json = json;
    }

    public AnalyzeResponse analyze(String repoUrl, HttpServletRequest http) {
        return analyze(repoUrl, guard.clientIp(http), ScanListener.NONE);
    }

    /** Same flow as {@link #analyze(String, HttpServletRequest)}, reporting progress to the live scan view. */
    public AnalyzeResponse analyze(String repoUrl, String clientIp, ScanListener listener) {
        long start = System.nanoTime();
        listener.stage(ScanListener.Stage.RESOLVE, "Finding the latest commit");
        RepoRef asked = GitHubUrlParser.parse(repoUrl);
        Resolved r = Optional.ofNullable(resolved.getIfPresent(asked)).orElseGet(() -> {
            Resolved fresh = fetcher.resolve(repoUrl);
            if (fresh.cacheable()) {
                resolved.put(asked, fresh);
            }
            return fresh;
        });

        String key = AnalysisCache.repoKey(r.ref().owner(), r.ref().name());
        if (r.cacheable()) {
            Optional<byte[]> hit = cache.get(key, r.sha());
            if (hit.isPresent()) {
                listener.stage(ScanListener.Stage.CACHED, "Seen this commit before: opening the saved scan");
                AnalyzeResponse res = read(hit.get()).asCached();
                log.info("analysis repo={} sha={} cache=hit ms={}", key, r.sha().substring(0, 7), ms(start));
                return res;
            }
        }

        guard.checkAnalysisQuota(clientIp);
        AnalyzeResponse res = guard.withAnalysisSlot(() -> build(r, start, listener));
        if (r.cacheable()) {
            cache.put(key, r.sha(), summary(res), write(res));
        }
        log.info("analysis repo={} sha={} cache=miss files={} classes={} smells={} ms={}", key,
                r.sha() == null ? "unknown" : r.sha().substring(0, 7), res.stats().javaFiles(),
                res.graph().nodes().size(), res.smells().size(), res.tookMs());
        return res;
    }

    private AnalyzeResponse build(Resolved r, long start, ScanListener listener) {
        listener.stage(ScanListener.Stage.DOWNLOAD, "Downloading " + r.ref().owner() + "/" + r.ref().name()
                + (r.sha() != null ? " at " + r.sha().substring(0, 7) : ""));
        RepoSnapshot snap = fetcher.download(r);
        RepoAnalyzer.Analysis a = analyzer.analyze(snap, listener);

        List<SourceFile> files = snap.files();
        int tests = (int) files.stream().filter(SourceFile::test).count();
        long lines = files.stream().mapToLong(SourceFile::lines).sum();
        int packages = (int) a.graph().nodes().stream().map(ArchitectureGraph.Node::packageName).distinct().count();
        int entityCount = (int) a.entities().entities().stream()
                .filter(e -> e.kind() == EntityModel.EntityKind.ENTITY || e.kind() == EntityModel.EntityKind.DOCUMENT)
                .count();
        Map<Smell.Severity, Integer> counts = new EnumMap<>(Smell.Severity.class);
        for (Smell.Severity s : Smell.Severity.values()) {
            counts.put(s, 0);
        }
        a.smells().forEach(s -> counts.merge(s.severity(), 1, Integer::sum));

        RepoRef ref = snap.repo();
        String pin = r.sha() != null ? r.sha() : ref.branch();
        return new AnalyzeResponse(
                new RepoInfo(ref.owner(), ref.name(), ref.branch(), r.sha(), snap.buildTool().name().toLowerCase(),
                        snap.springBoot(), "https://github.com/" + ref.owner() + "/" + ref.name() + "/blob/" + pin + "/"),
                new Stats(files.size(), files.size() - tests, tests, lines, packages, a.endpoints().size(),
                        entityCount, snap.skippedLargeFiles()),
                a.graph(), a.endpoints(), a.entities(), a.smells(), counts, a.security(), a.health(), a.overview(), Instant.now(),
                ms(start), false);
    }

    private static RecentRepo summary(AnalyzeResponse r) {
        Map<ClassKind, Integer> k = r.graph().kindCounts();
        return new RecentRepo(r.repo().owner(), r.repo().name(), r.repo().branch(),
                k.getOrDefault(ClassKind.CONTROLLER, 0), r.stats().entities(), r.stats().endpoints(),
                r.smells().size(), r.health().grade(), r.health().score(), r.analyzedAt());
    }

    private byte[] write(AnalyzeResponse res) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
            json.writeValue(gz, res);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bos.toByteArray();
    }

    private AnalyzeResponse read(byte[] gz) {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            return json.readValue(in, AnalyzeResponse.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static long ms(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
