package dev.princeraj.springxray.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.princeraj.springxray.analysis.ArchitectureGraph.Edge;
import dev.princeraj.springxray.analysis.ArchitectureGraph.EdgeType;
import dev.princeraj.springxray.analysis.ParsedType.Call;
import dev.princeraj.springxray.analysis.ParsedType.FieldInfo;
import dev.princeraj.springxray.analysis.ParsedType.MethodBody;
import dev.princeraj.springxray.analysis.ParsedType.TypeRef;

/**
 * Follows a request from the controller method through the beans it calls, down to the repositories and
 * the tables they manage. Static: it reads which methods are called on which injected fields, it doesn't
 * run anything, so branches that never execute in practice still show up.
 */
final class FlowTracer {

    static final int MAX_DEPTH = 6;
    static final int MAX_STEPS = 40;
    private static final int MAX_IMPLEMENTATIONS = 3;
    private static final Set<ClassKind> FOLLOW = Set.of(ClassKind.SERVICE, ClassKind.COMPONENT, ClassKind.REPOSITORY);

    private final Map<String, ParsedType> byId = new HashMap<>();
    private final Map<String, ClassKind> kinds;
    private final TypeResolver resolver;
    private final Map<String, List<String>> implementations = new HashMap<>();
    private final Map<String, List<String>> managed = new HashMap<>();
    private final Map<String, String> tables = new HashMap<>();

    FlowTracer(List<ParsedType> types, Map<String, ClassKind> kinds, TypeResolver resolver, ArchitectureGraph graph,
            EntityModel entities) {
        this.kinds = kinds;
        this.resolver = resolver;
        types.forEach(t -> byId.put(t.fqn(), t));
        for (Edge e : graph.edges()) {
            if (e.type() == EdgeType.IMPLEMENTS || (e.type() == EdgeType.EXTENDS && kinds.get(e.from()).isBean())) {
                implementations.computeIfAbsent(e.to(), k -> new ArrayList<>()).add(e.from());
            } else if (e.type() == EdgeType.MANAGES) {
                managed.computeIfAbsent(e.from(), k -> new ArrayList<>()).add(e.to());
            }
        }
        entities.entities().forEach(e -> tables.put(e.id(), e.table() != null ? e.table() : e.name()));
    }

    List<FlowStep> trace(Endpoint endpoint) {
        ParsedType controller = byId.get(endpoint.controllerId());
        if (controller == null) {
            return List.of();
        }
        List<FlowStep> out = new ArrayList<>();
        // The handler may be declared on an API interface; its body lives in the controller either way.
        MethodBody handler = find(controller, endpoint.handler(), -1, endpoint.file().equals(controller.path()) ? endpoint.line() : -1);
        visit(controller, endpoint.handler(), handler, 0, out, new HashSet<>(), null);
        return List.copyOf(out);
    }

    private void visit(ParsedType t, String method, MethodBody body, int depth, List<FlowStep> out, Set<String> stack,
            String note) {
        if (out.size() >= MAX_STEPS) {
            return;
        }
        ClassKind kind = kinds.get(t.fqn());
        String key = t.fqn() + "#" + method;
        if (stack.contains(key)) {
            out.add(new FlowStep(t.fqn(), t.simpleName(), kind, method, depth, t.path(), lineOf(t, body), "calls itself"));
            return;
        }
        out.add(new FlowStep(t.fqn(), t.simpleName(), kind, method, depth, t.path(), lineOf(t, body), note));

        if (kind == ClassKind.REPOSITORY) {
            for (String entity : managed.getOrDefault(t.fqn(), List.of())) {
                ParsedType e = byId.get(entity);
                out.add(new FlowStep(entity, e.simpleName(), ClassKind.ENTITY, null, depth + 1, e.path(), e.line(),
                        "table " + tables.getOrDefault(entity, e.simpleName())));
            }
            if (body == null) {
                return; // Spring Data method: the query is generated, there's no body to follow
            }
        }
        if (body == null || depth >= MAX_DEPTH) {
            return;
        }

        stack.add(key);
        Set<String> seen = new LinkedHashSet<>();
        for (Call c : body.calls()) {
            ParsedType target = scopeType(t, body, c.scope());
            if (target == null || !seen.add(target.fqn() + "#" + c.method())) {
                continue;
            }
            if (target.fqn().equals(t.fqn())) {
                MethodBody own = find(t, c.method(), c.args(), -1);
                if (own != null) { // a helper in the same class: part of the flow, and where self-invocation bugs hide
                    visit(t, c.method(), own, depth + 1, out, stack, "same class");
                }
                continue;
            }
            if (!FOLLOW.contains(kinds.get(target.fqn())) && implementations.getOrDefault(target.fqn(), List.of()).isEmpty()) {
                continue; // entities, DTOs, utilities: not part of the request's architecture path
            }
            List<String> impls = beanImplementations(target);
            if (impls.isEmpty()) {
                visit(target, c.method(), find(target, c.method(), c.args(), -1), depth + 1, out, stack, null);
            } else {
                int i = 0;
                for (String id : impls.subList(0, Math.min(MAX_IMPLEMENTATIONS, impls.size()))) {
                    ParsedType impl = byId.get(id);
                    String n = impls.size() > 1 ? (++i) + " of " + impls.size() + " implementations" : null;
                    visit(impl, c.method(), find(impl, c.method(), c.args(), -1), depth + 1, out, stack, n);
                }
            }
        }
        stack.remove(key);
    }

    /** Spring injects the implementation, so a call on an interface really lands in one of these beans. */
    private List<String> beanImplementations(ParsedType type) {
        // A concrete bean is called directly; an interface or non-bean base class is called through a bean.
        if (type.typeKind() != ParsedType.TypeKind.INTERFACE && kinds.get(type.fqn()).isBean()) {
            return List.of();
        }
        return implementations.getOrDefault(type.fqn(), List.of()).stream()
                .filter(id -> kinds.get(id).isBean())
                .sorted()
                .toList();
    }

    /** What type is {@code scope}? A local or parameter first, then a field of the class or its superclasses. */
    private ParsedType scopeType(ParsedType t, MethodBody body, String scope) {
        if (scope == null) {
            return t;
        }
        String typeName = body.localTypes().get(scope);
        if (typeName == null) {
            FieldInfo f = field(t, scope, 0);
            if (f == null) {
                // Maybe a static call: Foo.bar()
                return Character.isUpperCase(scope.charAt(0)) ? resolver.resolve(scope, t) : null;
            }
            if (!f.type().args().isEmpty()) {
                return null; // List<Gateway> and friends: which element runs isn't knowable statically
            }
            return resolver.resolve(f.type().name(), t);
        }
        if (typeName.contains("<")) {
            return null;
        }
        return resolver.resolve(typeName, t);
    }

    private FieldInfo field(ParsedType t, String name, int depth) {
        for (FieldInfo f : t.fields()) {
            if (f.name().equals(name)) {
                return f;
            }
        }
        ParsedType parent = superclass(t);
        return parent != null && depth < 4 ? field(parent, name, depth + 1) : null;
    }

    /** Finds the method body: exact line if known, then name + argument count, then name only; walks superclasses. */
    private MethodBody find(ParsedType t, String name, int args, int line) {
        for (int depth = 0; t != null && depth < 4; depth++, t = superclass(t)) {
            MethodBody byName = null;
            for (MethodBody b : t.bodies()) {
                if (!b.name().equals(name)) {
                    continue;
                }
                if (b.line() == line || b.params() == args) {
                    return b;
                }
                if (byName == null) {
                    byName = b;
                }
            }
            if (byName != null) {
                return byName;
            }
        }
        return null;
    }

    private ParsedType superclass(ParsedType t) {
        if (t.typeKind() != ParsedType.TypeKind.CLASS) {
            return null;
        }
        for (TypeRef r : t.extendedTypes()) {
            ParsedType p = resolver.resolve(r.name(), t);
            if (p != null) {
                return p;
            }
        }
        return null;
    }

    private static int lineOf(ParsedType t, MethodBody body) {
        return body != null ? body.line() : t.line();
    }
}
