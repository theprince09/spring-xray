package dev.princeraj.springxray.analysis;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.princeraj.springxray.analysis.ArchitectureGraph.Edge;
import dev.princeraj.springxray.analysis.ArchitectureGraph.EdgeType;
import dev.princeraj.springxray.analysis.ArchitectureGraph.Node;
import dev.princeraj.springxray.analysis.ParsedType.Dependency;
import dev.princeraj.springxray.analysis.ParsedType.TypeRef;

/** Parsed types in, architecture graph out. All deterministic: same repo, same graph, every time. */
final class GraphBuilder {

    /** Injecting List&lt;PaymentGateway&gt; means "all PaymentGateway beans": look inside the wrapper. */
    private static final Set<String> WRAPPERS = Set.of(
            "List", "Set", "Collection", "Iterable", "Map", "Optional", "ObjectProvider", "Provider", "Lazy");

    private GraphBuilder() {
    }

    static ArchitectureGraph build(ArchitectureGraph.Mode mode, List<ParsedType> types, Map<String, ClassKind> kinds,
            Set<String> inferred, TypeResolver resolver, List<String> unparsedFiles, long parseMs) {
        boolean plain = mode == ArchitectureGraph.Mode.PLAIN_JAVA;
        List<Node> nodes = new ArrayList<>(types.size());
        Map<ClassKind, Integer> counts = new EnumMap<>(ClassKind.class);
        for (ParsedType t : types) {
            ClassKind k = kinds.get(t.fqn());
            counts.merge(k, 1, Integer::sum);
            nodes.add(new Node(t.fqn(), t.simpleName(), t.packageName(), k, k.layer, t.typeKind(),
                    t.path(), t.line(), t.lines(), t.annotations().names(), inferred.contains(t.fqn())));
        }

        Set<Edge> edges = new LinkedHashSet<>(); // dedupes e.g. a field and constructor naming the same bean
        for (ParsedType t : types) {
            ClassKind kind = kinds.get(t.fqn());

            if (!plain && kind.isBean()) { // without Spring there's no injection, only plain usage
                for (Dependency d : t.dependencies()) {
                    ParsedType target = resolveUnwrapped(d.type(), t, resolver);
                    if (target != null && !target.fqn().equals(t.fqn())) {
                        edges.add(new Edge(t.fqn(), target.fqn(), EdgeType.INJECTS, d.via()));
                    }
                }
            }

            for (TypeRef r : t.implementedTypes()) {
                link(edges, t, resolver.resolve(r.name(), t), EdgeType.IMPLEMENTS);
            }

            for (TypeRef r : t.extendedTypes()) {
                ParsedType parent = resolver.resolve(r.name(), t);
                link(edges, t, parent, EdgeType.EXTENDS);

                // JpaRepository<Owner, Integer> or a custom BaseRepository<Owner>: the first type
                // argument is the managed entity, as long as it really is one of our entities.
                if (!plain && kind == ClassKind.REPOSITORY && !r.args().isEmpty()) {
                    ParsedType entity = resolver.resolve(r.args().get(0).name(), t);
                    if (entity != null && kinds.get(entity.fqn()) == ClassKind.ENTITY) {
                        link(edges, t, entity, EdgeType.MANAGES);
                    }
                }
            }
        }

        if (plain) {
            addUsesEdges(types, resolver, edges);
        }

        return new ArchitectureGraph(mode, List.copyOf(nodes), List.copyOf(edges), counts, unparsedFiles, parseMs);
    }

    /** One USES edge per pair of classes, unless they're already linked by extends/implements. */
    private static void addUsesEdges(List<ParsedType> types, TypeResolver resolver, Set<Edge> edges) {
        Set<String> linked = new java.util.HashSet<>();
        edges.forEach(e -> linked.add(e.from() + "|" + e.to()));
        for (ParsedType t : types) {
            for (String name : t.referencedNames()) {
                ParsedType target = resolver.resolve(name, t);
                if (target != null && !target.fqn().equals(t.fqn()) && linked.add(t.fqn() + "|" + target.fqn())) {
                    edges.add(new Edge(t.fqn(), target.fqn(), EdgeType.USES, null));
                }
            }
        }
    }

    private static ParsedType resolveUnwrapped(TypeRef ref, ParsedType from, TypeResolver resolver) {
        if (WRAPPERS.contains(ref.simpleName()) && !ref.args().isEmpty()) {
            return resolveUnwrapped(ref.args().get(ref.args().size() - 1), from, resolver);
        }
        return resolver.resolve(ref.name(), from);
    }

    private static void link(Set<Edge> edges, ParsedType from, ParsedType to, EdgeType type) {
        if (to != null && !to.fqn().equals(from.fqn())) {
            edges.add(new Edge(from.fqn(), to.fqn(), type, null));
        }
    }
}
