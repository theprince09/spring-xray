package dev.princeraj.springxray.analysis;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import dev.princeraj.springxray.fetch.RepoSnapshot;

/** One parse, several views of the same code: architecture, endpoints, persistence, smells, security, health. */
@Service
public class RepoAnalyzer {

    public record Analysis(ArchitectureGraph graph, List<Endpoint> endpoints, EntityModel entities, List<Smell> smells,
            SecurityReport security, HealthScore health, ProjectOverview overview) {
    }

    private final JavaSourceParser parser;

    public RepoAnalyzer(JavaSourceParser parser) {
        this.parser = parser;
    }

    public Analysis analyze(RepoSnapshot snapshot) {
        return analyze(snapshot, ScanListener.NONE);
    }

    public Analysis analyze(RepoSnapshot snapshot, ScanListener listener) {
        long start = System.nanoTime();
        listener.stage(ScanListener.Stage.PARSE, "Parsing " + snapshot.mainFiles().size() + " Java files");
        JavaSourceParser.Result parsed = parser.parseAll(snapshot.mainFiles(), listener);
        listener.stage(ScanListener.Stage.ANALYZE, "Tracing requests, reading security and config, running rules");
        List<ParsedType> types = MetaAnnotations.expand(parsed.types().stream()
                .filter(t -> !t.simpleName().equals("package-info"))
                .toList());

        TypeResolver resolver = new TypeResolver(types);
        Map<String, ClassKind> kinds = Classifier.classify(types, resolver);

        // No Spring annotation anywhere: switch to plain-Java mode and guess layers from names instead.
        boolean anySpring = kinds.values().stream().anyMatch(k -> k != ClassKind.OTHER);
        ArchitectureGraph.Mode mode = anySpring ? ArchitectureGraph.Mode.SPRING : ArchitectureGraph.Mode.PLAIN_JAVA;
        Set<String> inferred = anySpring ? Set.of() : Classifier.inferByConvention(types, kinds);

        List<Endpoint> endpoints = EndpointExtractor.extract(types, kinds, resolver);
        EntityModel entities = EntityExtractor.extract(types, kinds, resolver, inferred);
        long ms = (System.nanoTime() - start) / 1_000_000;
        ArchitectureGraph graph = GraphBuilder.build(mode, types, kinds, inferred, resolver, parsed.unparsedFiles(), ms);
        FlowTracer tracer = new FlowTracer(types, kinds, resolver, graph, entities);
        endpoints = endpoints.stream().map(e -> e.withFlow(tracer.trace(e))).toList();

        Map<String, String> sources = new java.util.HashMap<>();
        snapshot.mainFiles().forEach(f -> sources.put(f.path(), f.content()));
        List<Smell> smells = SmellDetector.detect(types, kinds, resolver, graph, sources);

        Modules modules = new Modules(types, snapshot.buildFiles());
        SecurityAnalyzer.Result sec = SecurityAnalyzer.analyze(types, kinds, endpoints, snapshot.mainFiles(),
                snapshot.mainConfigs(), snapshot.springSecurity(), mode, modules);
        HealthScore health = HealthScorer.score(smells, sec.report().findings());
        ProjectOverview overview = OverviewExtractor.extract(snapshot, types, kinds, sec.report(), sec.endpoints(), mode, modules);
        return new Analysis(graph, sec.endpoints(), entities, smells, sec.report(), health, overview);
    }
}
