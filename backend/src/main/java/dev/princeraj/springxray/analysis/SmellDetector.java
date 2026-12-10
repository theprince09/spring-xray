package dev.princeraj.springxray.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.princeraj.springxray.analysis.ArchitectureGraph.Edge;
import dev.princeraj.springxray.analysis.ArchitectureGraph.EdgeType;
import dev.princeraj.springxray.analysis.ParsedType.Dependency;
import dev.princeraj.springxray.analysis.ParsedType.FieldInfo;
import dev.princeraj.springxray.analysis.ParsedType.MethodInfo;
import dev.princeraj.springxray.analysis.ParsedType.ParamInfo;
import dev.princeraj.springxray.analysis.ParsedType.Via;
import dev.princeraj.springxray.analysis.Smell.Rule;
import dev.princeraj.springxray.analysis.Smell.Severity;

/** The smell radar: deterministic rules over the parsed code and the graph built from it. */
final class SmellDetector {

    static final int MANY_DEPENDENCIES = 8;
    static final int LARGE_CLASS_LINES = 600;
    private static final int SNIPPET_BEFORE = 2;
    private static final int SNIPPET_AFTER = 9;

    private static final Pattern TYPE_NAME = Pattern.compile("\\b[A-Z][A-Za-z0-9_]*\\b");
    private static final Set<String> VALID = Set.of("Valid", "Validated");
    private static final Pattern CLASS_LITERAL = Pattern.compile("\\b([A-Z][A-Za-z0-9_]*)\\.class\\b");
    private static final Set<String> BINDING = Set.of(
            "RequestBody", "PathVariable", "RequestParam", "RequestHeader", "CookieValue", "RequestPart",
            "AuthenticationPrincipal", "SessionAttribute", "RequestAttribute");
    private static final Set<String> COLLECTION_RELATIONS = Set.of("OneToMany", "ManyToMany", "ElementCollection");

    private final List<ParsedType> types;
    private final Map<String, ParsedType> byId = new HashMap<>();
    private final Map<String, ClassKind> kinds;
    private final TypeResolver resolver;
    private final ArchitectureGraph graph;
    private final Map<String, String[]> sourceLines;
    private final List<Smell> out = new ArrayList<>();
    /** Types and annotations that a custom HandlerMethodArgumentResolver fills in, so they never come from the request. */
    private final Set<String> resolvedByApp = new HashSet<>();

    private SmellDetector(List<ParsedType> types, Map<String, ClassKind> kinds, TypeResolver resolver,
            ArchitectureGraph graph, Map<String, String> sources) {
        this.types = types;
        this.kinds = kinds;
        this.resolver = resolver;
        this.graph = graph;
        types.forEach(t -> byId.put(t.fqn(), t));
        this.sourceLines = new HashMap<>();
        sources.forEach((path, content) -> sourceLines.put(path, content.split("\n", -1)));
        for (ParsedType t : types) {
            boolean argResolver = t.implementedTypes().stream().anyMatch(r -> r.name().endsWith("HandlerMethodArgumentResolver"));
            String code = argResolver ? sources.get(t.path()) : null;
            if (code != null) {
                Matcher m = CLASS_LITERAL.matcher(code);
                while (m.find()) {
                    resolvedByApp.add(m.group(1));
                }
            }
        }
    }

    static List<Smell> detect(List<ParsedType> types, Map<String, ClassKind> kinds, TypeResolver resolver,
            ArchitectureGraph graph, Map<String, String> sources) {
        SmellDetector d = new SmellDetector(types, kinds, resolver, graph, sources);
        d.circularDependencies();
        for (ParsedType t : types) {
            ClassKind k = kinds.get(t.fqn());
            if (k.isBean()) {
                d.fieldInjection(t);
                d.tooManyDependencies(t);
                d.transactionalIgnored(t);
            }
            if (k == ClassKind.CONTROLLER) {
                d.controllerEndpoints(t);
                d.controllerUsesRepository(t);
            }
            if (k == ClassKind.ENTITY) {
                d.eagerCollections(t);
            }
            if (k == ClassKind.CONTROLLER || k == ClassKind.SERVICE || k == ClassKind.COMPONENT) {
                d.largeClass(t);
            }
        }
        d.out.sort(Comparator.comparing(Smell::severity)
                .thenComparing(Smell::rule)
                .thenComparing(Smell::className));
        return List.copyOf(d.out);
    }

    // ---------------------------------------------------------------- rules

    /** Beans that need each other, directly or through a chain. Strongly connected components over INJECTS. */
    private void circularDependencies() {
        Map<String, List<String>> adj = new LinkedHashMap<>();
        for (Edge e : graph.edges()) {
            if (e.type() == EdgeType.INJECTS) {
                adj.computeIfAbsent(e.from(), k -> new ArrayList<>()).add(e.to());
            }
        }
        for (List<String> scc : stronglyConnected(adj)) {
            if (scc.size() < 2) {
                continue;
            }
            List<String> cycle = scc.stream().sorted().toList();
            String path = describeCycle(cycle, adj);
            ParsedType first = byId.get(cycle.get(0));
            boolean anyConstructor = cycle.stream().map(byId::get)
                    .flatMap(t -> t.dependencies().stream())
                    .anyMatch(d -> d.via() == Via.CONSTRUCTOR);
            add(Rule.CIRCULAR_DEPENDENCY, Severity.HIGH, "Circular dependency",
                    path + ". Since Spring Boot 2.6 circular references stop the app from starting unless they're "
                            + "explicitly allowed" + (anyConstructor ? ", and constructor injection can't resolve them at all." : "."),
                    "Break the loop. Usually one side only needs a small piece of the other: move that piece into a "
                            + "new class both can depend on, or replace the direct call with an application event.",
                    first, first.line(), cycle.subList(1, cycle.size()));
        }
    }

    private void fieldInjection(ParsedType t) {
        List<Dependency> fields = t.dependencies().stream().filter(d -> d.via() == Via.FIELD).toList();
        if (fields.isEmpty()) {
            return;
        }
        String names = String.join(", ", fields.stream().map(d -> displayName(d.type())).distinct().toList());
        add(Rule.FIELD_INJECTION, Severity.MEDIUM, "Field injection",
                t.simpleName() + " gets " + plural(fields.size(), "dependency", "dependencies")
                        + " through @Autowired fields: " + names + ".",
                "Make the fields final and take them in a constructor (or add Lombok's @RequiredArgsConstructor). "
                        + "Dependencies become visible in one place, the object can't exist half-built, and unit "
                        + "tests can pass mocks without starting Spring.",
                t, fields.get(0).line(), List.of());
    }

    private void tooManyDependencies(ParsedType t) {
        List<String> deps = graph.edges().stream()
                .filter(e -> e.type() == EdgeType.INJECTS && e.from().equals(t.fqn()))
                .map(Edge::to).distinct().toList();
        if (deps.size() < MANY_DEPENDENCIES) {
            return;
        }
        add(Rule.TOO_MANY_DEPENDENCIES, Severity.MEDIUM, "Too many dependencies",
                t.simpleName() + " depends on " + deps.size() + " other beans from this repo. A class that needs "
                        + "this many collaborators is usually doing several jobs.",
                "Group the methods by which dependencies they use; each group is a candidate for its own class.",
                t, t.line(), deps);
    }

    /** @Transactional only works through the Spring proxy, which can't intercept these methods. */
    private void transactionalIgnored(ParsedType t) {
        for (MethodInfo m : t.methods()) {
            if (!m.annotations().has("Transactional")) {
                continue;
            }
            String why = m.isPrivate() ? "private" : m.isFinal() ? "final" : m.isStatic() ? "static" : null;
            if (why == null) {
                continue;
            }
            add(Rule.TRANSACTIONAL_IGNORED, Severity.HIGH, "@Transactional that never runs",
                    t.simpleName() + "." + m.name() + "() is " + why + ", so Spring's proxy can't wrap it. "
                            + "No transaction starts and nothing rolls back on failure.",
                    "Make the method public and non-final, and call it from another bean. Calls from inside the "
                            + "same class skip the proxy too.",
                    t, m.line(), List.of());
        }
    }

    private void controllerEndpoints(ParsedType t) {
        for (MethodInfo m : t.methods()) {
            if (!m.isMapping()) {
                continue;
            }
            // Entity in the API contract: returned, or bound straight from the request.
            List<String> exposed = new ArrayList<>(entitiesIn(m.returnType(), t));
            String boundFrom = null;
            for (ParamInfo p : m.params()) {
                boolean body = p.annotations().has("RequestBody");
                boolean resolved = resolvedByApp.contains(rawName(p.typeText()))
                        || p.annotations().names().stream().anyMatch(resolvedByApp::contains);
                boolean form = !resolved && (p.annotations().has("ModelAttribute") || !p.annotations().hasAny(BINDING));
                if (body || form) {
                    List<String> e = entitiesIn(p.typeText(), t);
                    if (!e.isEmpty()) {
                        exposed.addAll(e);
                        boundFrom = body ? "request body" : "form fields";
                    }
                }
                if (body && p.annotations().names().stream().noneMatch(VALID::contains) && isRepoType(p.typeText(), t)
                        && hasConstraints(p.typeText(), t)) {
                    add(Rule.MISSING_VALIDATION, Severity.LOW, "Request body isn't validated",
                            t.simpleName() + "." + m.name() + "() accepts " + rawName(p.typeText())
                                    + " without @Valid, so constraints like @NotBlank on it are never checked.",
                            "Add @Valid before @RequestBody, and handle MethodArgumentNotValidException once in a "
                                    + "@RestControllerAdvice so clients get a clear 400.",
                            t, m.line(), List.of());
                }
            }
            if (!exposed.isEmpty()) {
                List<String> names = exposed.stream().distinct().map(id -> byId.get(id).simpleName()).toList();
                boolean formOnly = "form fields".equals(boundFrom) && entitiesIn(m.returnType(), t).isEmpty();
                if (formOnly) {
                    // Classic Spring MVC form handling. Only risky without a binder allow/deny list.
                    if (!limitsBinding(t)) {
                        add(Rule.ENTITY_EXPOSED, Severity.LOW, "Form binds straight onto an entity",
                                t.simpleName() + "." + m.name() + "() binds " + String.join(", ", names)
                                        + " from form fields, and the controller has no @InitBinder field list. A crafted "
                                        + "request can set fields the form never shows, such as the id (mass assignment).",
                                "Add an @InitBinder that calls setAllowedFields(...) or setDisallowedFields(\"id\"), "
                                        + "or bind to a form DTO.",
                                t, m.line(), exposed.stream().distinct().toList());
                    }
                    continue;
                }
                boolean jpa = exposed.stream().map(byId::get).anyMatch(e -> e != null && e.annotations().has("Entity"));
                String how = boundFrom == null
                        ? "returns the " + (jpa ? "JPA entity " : "database model ") + String.join(", ", names) + " directly"
                        : "binds " + String.join(", ", names) + " straight from " + boundFrom;
                add(Rule.ENTITY_EXPOSED, Severity.MEDIUM, "Entity used as API model",
                        t.simpleName() + "." + m.name() + "() " + how + ". Database fields become the public API, "
                                + (jpa ? "lazy relations can blow up during JSON serialization, " : "")
                                + "and clients may set fields they shouldn't (mass assignment).",
                        "Use request and response DTOs (Java records work well) and map to the entity in the service.",
                        t, m.line(), exposed.stream().distinct().toList());
            }
        }
    }

    private static final Set<String> CONSTRAINTS = Set.of(
            "NotNull", "NotBlank", "NotEmpty", "Size", "Min", "Max", "Email", "Pattern", "Positive", "PositiveOrZero",
            "Negative", "Past", "Future", "PastOrPresent", "FutureOrPresent", "DecimalMin", "DecimalMax", "Digits",
            "Length", "Range", "URL", "Valid");

    /** The body type declares Bean Validation constraints, so a missing @Valid really skips them. */
    private boolean hasConstraints(String typeText, ParsedType from) {
        ParsedType type = resolver.resolve(rawName(typeText), from);
        if (type == null) {
            return false;
        }
        return type.fields().stream().anyMatch(f -> f.annotations().hasAny(CONSTRAINTS));
    }

    /** An @InitBinder that restricts which fields a form may set. */
    private boolean limitsBinding(ParsedType t) {
        String[] lines = sourceLines.get(t.path());
        if (lines == null || t.methods().stream().noneMatch(m -> m.annotations().has("InitBinder"))) {
            return false;
        }
        for (String l : lines) {
            if (l.contains("setDisallowedFields") || l.contains("setAllowedFields")) {
                return true;
            }
        }
        return false;
    }

    private void controllerUsesRepository(ParsedType t) {
        List<String> repos = graph.edges().stream()
                .filter(e -> e.type() == EdgeType.INJECTS && e.from().equals(t.fqn())
                        && kinds.get(e.to()) == ClassKind.REPOSITORY)
                .map(Edge::to).distinct().toList();
        if (repos.isEmpty()) {
            return;
        }
        add(Rule.CONTROLLER_USES_REPOSITORY, Severity.LOW, "Controller talks to the database directly",
                t.simpleName() + " injects " + String.join(", ", repos.stream().map(id -> byId.get(id).simpleName()).toList())
                        + ". Fine for small CRUD apps; as rules grow they end up in the controller.",
                "Put a service between them once there's logic beyond load-and-save, so transactions and business "
                        + "rules live in one testable layer.",
                t, t.line(), repos);
    }

    private void eagerCollections(ParsedType t) {
        for (FieldInfo f : t.fields()) {
            for (String rel : COLLECTION_RELATIONS) {
                if (f.annotations().has(rel) && "EAGER".equals(f.annotations().first(rel, "fetch"))) {
                    add(Rule.EAGER_COLLECTION, Severity.MEDIUM, "Eagerly loaded collection",
                            t.simpleName() + "." + f.name() + " is @" + rel + "(fetch = EAGER), so every "
                                    + t.simpleName() + " loaded also loads all its " + f.name()
                                    + ", even on list pages. That's the classic N+1 query trap.",
                            "Leave collections LAZY and fetch them where they're needed with a JOIN FETCH query "
                                    + "or an @EntityGraph on the repository method.",
                            t, f.line(), List.of());
                }
            }
        }
    }

    private void largeClass(ParsedType t) {
        if (t.lines() < LARGE_CLASS_LINES) {
            return;
        }
        add(Rule.LARGE_CLASS, Severity.LOW, "Very large class",
                t.simpleName() + " is " + t.lines() + " lines long.",
                "Look for groups of methods that share fields or dependencies and move each group into its own class.",
                t, t.line(), List.of());
    }

    // ---------------------------------------------------------------- helpers

    private void add(Rule rule, Severity sev, String title, String detail, String fix, ParsedType t, int line,
            List<String> related) {
        int start = Math.max(1, line - SNIPPET_BEFORE);
        out.add(new Smell(rule, sev, title, detail, fix, t.fqn(), t.simpleName(), t.path(), line,
                List.copyOf(related), start, snippet(t.path(), start, line + SNIPPET_AFTER)));
    }

    private String snippet(String path, int from, int to) {
        String[] lines = sourceLines.get(path);
        if (lines == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = from; i <= Math.min(to, lines.length); i++) {
            sb.append(lines[i - 1]).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** Every repo entity named anywhere in a type like ResponseEntity&lt;List&lt;Owner&gt;&gt;. */
    private List<String> entitiesIn(String typeText, ParsedType from) {
        List<String> found = new ArrayList<>();
        Matcher m = TYPE_NAME.matcher(typeText);
        while (m.find()) {
            ParsedType t = resolver.resolve(m.group(), from);
            if (t != null && kinds.get(t.fqn()) == ClassKind.ENTITY
                    && (t.has("Entity") || t.has("Document"))) {
                found.add(t.fqn());
            }
        }
        return found;
    }

    private boolean isRepoType(String typeText, ParsedType from) {
        Matcher m = TYPE_NAME.matcher(typeText);
        while (m.find()) {
            if (resolver.resolve(m.group(), from) != null) {
                return true;
            }
        }
        return false;
    }

    /** List&lt;PaymentGateway&gt; reads better as "List<PaymentGateway>" than as "List". */
    private static String displayName(ParsedType.TypeRef t) {
        if (t.args().isEmpty()) {
            return t.simpleName();
        }
        return t.simpleName() + "<" + String.join(", ", t.args().stream().map(SmellDetector::displayName).toList()) + ">";
    }

    private static String rawName(String typeText) {
        int lt = typeText.indexOf('<');
        return lt < 0 ? typeText : typeText.substring(0, lt);
    }

    private static String plural(int n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }

    /** "A → B → C → A": the shortest loop through the first member, following real edges. */
    private String describeCycle(List<String> members, Map<String, List<String>> adj) {
        Set<String> inCycle = new HashSet<>(members);
        String start = members.get(0);
        Map<String, String> parent = new HashMap<>();
        Deque<String> queue = new ArrayDeque<>(List.of(start));
        String last = null;
        while (!queue.isEmpty() && last == null) {
            String n = queue.poll();
            for (String m : adj.getOrDefault(n, List.of())) {
                if (m.equals(start)) {
                    last = n;
                    break;
                }
                if (inCycle.contains(m) && !parent.containsKey(m)) {
                    parent.put(m, n);
                    queue.add(m);
                }
            }
        }
        List<String> path = new ArrayList<>();
        for (String n = last; n != null && !n.equals(start); n = parent.get(n)) {
            path.add(0, byId.get(n).simpleName());
        }
        path.add(0, byId.get(start).simpleName());
        path.add(byId.get(start).simpleName());
        return String.join(" → ", path);
    }

    /** Kosaraju with explicit stacks: no recursion, so a 3,000-class repo can't overflow the stack. */
    private static List<List<String>> stronglyConnected(Map<String, List<String>> adj) {
        Set<String> nodes = new LinkedHashSet<>(adj.keySet());
        adj.values().forEach(nodes::addAll);

        Deque<String> order = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        for (String start : nodes) {
            if (visited.contains(start)) {
                continue;
            }
            Deque<Object[]> stack = new ArrayDeque<>();
            stack.push(new Object[] { start, 0 });
            visited.add(start);
            while (!stack.isEmpty()) {
                Object[] top = stack.peek();
                String n = (String) top[0];
                List<String> next = adj.getOrDefault(n, List.of());
                int i = (int) top[1];
                if (i < next.size()) {
                    top[1] = i + 1;
                    String m = next.get(i);
                    if (visited.add(m)) {
                        stack.push(new Object[] { m, 0 });
                    }
                } else {
                    stack.pop();
                    order.push(n);
                }
            }
        }

        Map<String, List<String>> reverse = new HashMap<>();
        adj.forEach((from, tos) -> tos.forEach(to -> reverse.computeIfAbsent(to, k -> new ArrayList<>()).add(from)));

        List<List<String>> components = new ArrayList<>();
        Set<String> assigned = new HashSet<>();
        for (String start : order) {
            if (!assigned.add(start)) {
                continue;
            }
            List<String> comp = new ArrayList<>();
            Deque<String> stack = new ArrayDeque<>();
            stack.push(start);
            while (!stack.isEmpty()) {
                String n = stack.pop();
                comp.add(n);
                for (String m : reverse.getOrDefault(n, List.of())) {
                    if (assigned.add(m)) {
                        stack.push(m);
                    }
                }
            }
            components.add(comp);
        }
        return components;
    }
}
