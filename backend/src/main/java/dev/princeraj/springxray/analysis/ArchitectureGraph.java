package dev.princeraj.springxray.analysis;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** What the frontend draws. Nodes are repo types; edges only ever connect two repo types. */
public record ArchitectureGraph(
        Mode mode,
        List<Node> nodes,
        List<Edge> edges,
        Map<ClassKind, Integer> kindCounts,
        List<String> unparsedFiles,
        long parseMs) {

    /**
     * SPRING: layers come from annotations and edges from dependency injection.
     * PLAIN_JAVA: no Spring found, so layers are guessed from names and edges show which classes use which.
     */
    public enum Mode { SPRING, PLAIN_JAVA }

    public record Node(
            String id,               // fully qualified name, unique
            String name,
            String packageName,
            ClassKind kind,
            int layer,
            ParsedType.TypeKind typeKind,
            String path,
            int line,
            int lines,
            Set<String> annotations,
            boolean inferred) {      // kind guessed from names, not read from annotations
    }

    public enum EdgeType {
        INJECTS,     // bean -> bean it depends on
        IMPLEMENTS,  // class -> interface
        EXTENDS,     // type -> supertype
        MANAGES,     // repository -> entity, from JpaRepository<Entity, Id>
        USES         // plain Java: the class mentions the other one (field, call, new, parameter…)
    }

    /** {@code via} is set for INJECTS only: FIELD, CONSTRUCTOR or SETTER. */
    public record Edge(String from, String to, EdgeType type, ParsedType.Via via) {
    }
}
