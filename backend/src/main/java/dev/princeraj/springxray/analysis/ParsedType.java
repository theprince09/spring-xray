package dev.princeraj.springxray.analysis;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Raw facts about one top-level type, straight from the AST. No Spring meaning yet:
 * {@link Classifier}, {@link GraphBuilder} and the extractors add that.
 */
public record ParsedType(
        String fqn,
        String simpleName,
        String packageName,
        String path,
        TypeKind typeKind,
        Annotations annotations,
        List<TypeRef> extendedTypes,
        List<TypeRef> implementedTypes,
        List<Dependency> dependencies,    // what this type gets injected with
        List<FieldInfo> fields,           // instance fields, for entities
        List<MethodInfo> methods,         // methods that carry at least one annotation
        List<MethodBody> bodies,          // every method's outgoing calls, for request-flow tracing
        List<String> imports,             // e.g. "com.acme.Order" or "com.acme.model.*"
        List<String> referencedNames,     // every type-like name used in the body, for plain-Java "uses" edges
        boolean hasMain,                  // declares public static void main
        int line,
        int lines) {

    public enum TypeKind { CLASS, INTERFACE, ENUM, RECORD, ANNOTATION }

    /** A type as written in source: name plus generic arguments, e.g. JpaRepository&lt;Owner, Integer&gt;. */
    public record TypeRef(String name, List<TypeRef> args) {

        public String simpleName() {
            int dot = name.lastIndexOf('.');
            return dot < 0 ? name : name.substring(dot + 1);
        }
    }

    public enum Via { FIELD, CONSTRUCTOR, SETTER }

    public record Dependency(TypeRef type, Via via, int line) {
    }

    /**
     * Annotations by simple name, each with its attribute values as strings.
     * {@code @GetMapping("/x")} becomes {"GetMapping": {"value": ["/x"]}}.
     */
    public record Annotations(Map<String, Map<String, List<String>>> values) {

        public boolean has(String name) {
            return values.containsKey(name);
        }

        public boolean hasAny(Set<String> names) {
            return names.stream().anyMatch(values::containsKey);
        }

        public Set<String> names() {
            return values.keySet();
        }

        /** First value of the first attribute found, e.g. first("Table", "name"). */
        public String first(String annotation, String... attributes) {
            List<String> v = all(annotation, attributes);
            return v.isEmpty() ? null : v.get(0);
        }

        public List<String> all(String annotation, String... attributes) {
            Map<String, List<String>> attrs = values.get(annotation);
            if (attrs == null) {
                return List.of();
            }
            for (String a : attributes) {
                List<String> v = attrs.get(a);
                if (v != null && !v.isEmpty()) {
                    return v;
                }
            }
            return List.of();
        }
    }

    public record FieldInfo(String name, TypeRef type, String typeText, Annotations annotations, boolean isStatic,
            int line) {
    }

    public record ParamInfo(String name, String typeText, Annotations annotations) {
    }

    public record MethodInfo(String name, String returnType, Annotations annotations, List<ParamInfo> params,
            boolean isPrivate, boolean isFinal, boolean isStatic, int line) {

        public boolean isMapping() {
            return annotations.hasAny(JavaSourceParser.MAPPING_ANNOTATIONS);
        }
    }

    /** A call made inside a method: {@code orders.save(o)} is scope "orders", method "save", 1 argument. */
    public record Call(String scope, String method, int args, int line) {
    }

    /**
     * What a method calls, plus the declared types of its parameters and local variables,
     * so a call on {@code repo} can be resolved even when {@code repo} isn't a field.
     */
    public record MethodBody(String name, int params, int line, Map<String, String> localTypes, List<Call> calls) {
    }

    public boolean has(String annotation) {
        return annotations.has(annotation);
    }
}
