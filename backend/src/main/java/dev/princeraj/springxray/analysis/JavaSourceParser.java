package dev.princeraj.springxray.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.springframework.stereotype.Component;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;

import dev.princeraj.springxray.analysis.ParsedType.Annotations;
import dev.princeraj.springxray.analysis.ParsedType.Call;
import dev.princeraj.springxray.analysis.ParsedType.MethodBody;
import dev.princeraj.springxray.analysis.ParsedType.Dependency;
import dev.princeraj.springxray.analysis.ParsedType.FieldInfo;
import dev.princeraj.springxray.analysis.ParsedType.MethodInfo;
import dev.princeraj.springxray.analysis.ParsedType.ParamInfo;
import dev.princeraj.springxray.analysis.ParsedType.TypeKind;
import dev.princeraj.springxray.analysis.ParsedType.TypeRef;
import dev.princeraj.springxray.analysis.ParsedType.Via;
import dev.princeraj.springxray.fetch.SourceFile;

/**
 * Turns source text into {@link ParsedType}s. Pure syntax: we never compile or run the code.
 *
 * Files are parsed in parallel on Java 21 virtual threads. Parsing is CPU-bound, so the real
 * win is using every core with one cheap thread per file and no pool sizing to tune.
 */
@Component
public class JavaSourceParser {

    private static final Set<String> INJECT_ANNOTATIONS = Set.of("Autowired", "Inject", "Resource", "Value");
    private static final Set<String> LOMBOK_CONSTRUCTORS = Set.of("RequiredArgsConstructor", "AllArgsConstructor");
    static final Set<String> MAPPING_ANNOTATIONS = Set.of(
            "RequestMapping", "GetMapping", "PostMapping", "PutMapping", "DeleteMapping", "PatchMapping");

    public record Result(List<ParsedType> types, List<String> unparsedFiles) {
    }

    public Result parseAll(List<SourceFile> files) {
        return parseAll(files, ScanListener.NONE);
    }

    /** Parses in parallel on virtual threads and reports each file, in order, as its result comes in. */
    public Result parseAll(List<SourceFile> files, ScanListener listener) {
        List<ParsedType> types = new ArrayList<>();
        List<String> failed = new ArrayList<>();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<List<ParsedType>>> futures = new ArrayList<>(files.size());
            for (SourceFile f : files) {
                futures.add(pool.submit(() -> parse(f)));
            }
            for (int i = 0; i < futures.size(); i++) {
                try {
                    List<ParsedType> r = futures.get(i).get();
                    if (r == null) {
                        failed.add(files.get(i).path());
                        listener.parsed(files.get(i).path(), List.of(), true, i + 1, files.size());
                    } else {
                        types.addAll(r);
                        listener.parsed(files.get(i).path(), r.stream()
                                .map(t -> new ScanListener.Found(t.simpleName(), Classifier.quickKind(t))).toList(),
                                false, i + 1, files.size());
                    }
                } catch (ExecutionException e) {
                    failed.add(files.get(i).path());
                    listener.parsed(files.get(i).path(), List.of(), true, i + 1, files.size());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Parsing interrupted", e);
                }
            }
        }
        types.sort((a, b) -> a.fqn().compareTo(b.fqn()));
        return new Result(List.copyOf(types), List.copyOf(failed));
    }

    /** Returns null when the file has syntax we can't read; one bad file never sinks the whole repo. */
    List<ParsedType> parse(SourceFile file) {
        // JavaParser instances aren't thread-safe, so each file gets its own.
        JavaParser parser = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(LanguageLevel.BLEEDING_EDGE) // tolerate repos on Java 22+
                .setAttributeComments(false));
        ParseResult<CompilationUnit> res = parser.parse(file.content());
        if (!res.isSuccessful() || res.getResult().isEmpty()) {
            return null;
        }
        CompilationUnit cu = res.getResult().get();

        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        List<String> imports = cu.getImports().stream()
                .filter(i -> !i.isStatic())
                .map(i -> i.isAsterisk() ? i.getNameAsString() + ".*" : i.getNameAsString())
                .toList();

        List<ParsedType> out = new ArrayList<>();
        for (TypeDeclaration<?> td : cu.getTypes()) {
            out.add(toParsedType(td, pkg, imports, file.path()));
        }
        return out;
    }

    private ParsedType toParsedType(TypeDeclaration<?> td, String pkg, List<String> imports, String path) {
        String name = td.getNameAsString();
        String fqn = pkg.isEmpty() ? name : pkg + "." + name;
        Annotations annotations = annotations(td);

        TypeKind kind;
        List<TypeRef> ext = List.of();
        List<TypeRef> impl = List.of();
        if (td instanceof ClassOrInterfaceDeclaration c) {
            kind = c.isInterface() ? TypeKind.INTERFACE : TypeKind.CLASS;
            ext = refs(c.getExtendedTypes());
            impl = refs(c.getImplementedTypes());
        } else if (td instanceof RecordDeclaration r) {
            kind = TypeKind.RECORD;
            impl = refs(r.getImplementedTypes());
        } else if (td instanceof EnumDeclaration e) {
            kind = TypeKind.ENUM;
            impl = refs(e.getImplementedTypes());
        } else if (td instanceof AnnotationDeclaration) {
            kind = TypeKind.ANNOTATION;
        } else {
            kind = TypeKind.CLASS;
        }

        List<Dependency> deps = kind == TypeKind.CLASS ? dependencies(td, annotations) : List.of();
        List<FieldInfo> fields = kind == TypeKind.CLASS || kind == TypeKind.ENUM ? fields(td)
                : td instanceof RecordDeclaration r ? components(r) : List.of();
        List<MethodInfo> methods = annotatedMethods(td);

        List<MethodBody> bodies = kind == TypeKind.CLASS || kind == TypeKind.ENUM ? bodies(td) : List.of();
        return new ParsedType(fqn, name, pkg, path, kind, annotations, ext, impl, deps, fields, methods, bodies,
                imports, referencedNames(td), hasMain(td), line(td), td.getRange().map(r -> r.end.line - r.begin.line + 1).orElse(0));
    }

    /**
     * Names of every type the body mentions: declared types, generics, casts, `new X()`, and the X in
     * static calls like `X.getInstance()`. Comments are never parsed, so commented-out code doesn't count.
     */
    private static List<String> referencedNames(TypeDeclaration<?> td) {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        td.findAll(ClassOrInterfaceType.class).forEach(t -> names.add(t.getNameWithScope()));
        td.findAll(NameExpr.class).forEach(n -> {
            String s = n.getNameAsString();
            if (Character.isUpperCase(s.charAt(0)) && !s.equals(s.toUpperCase())) { // skip CONSTANTS
                names.add(s);
            }
        });
        return List.copyOf(names);
    }

    /** Calls on fields, parameters, locals or this, in source order. Anything fancier is left out on purpose. */
    private static List<MethodBody> bodies(TypeDeclaration<?> td) {
        List<MethodBody> out = new ArrayList<>();
        for (MethodDeclaration m : td.getMethods()) {
            if (m.getBody().isEmpty()) {
                continue;
            }
            Map<String, String> locals = new LinkedHashMap<>();
            m.getParameters().forEach(p -> locals.put(p.getNameAsString(), p.getType().asString()));
            m.getBody().get().findAll(com.github.javaparser.ast.body.VariableDeclarator.class).forEach(v -> {
                if (!v.getType().isVarType()) {
                    locals.put(v.getNameAsString(), v.getType().asString());
                }
            });
            List<Call> calls = new ArrayList<>();
            for (com.github.javaparser.ast.expr.MethodCallExpr c : m.getBody().get().findAll(com.github.javaparser.ast.expr.MethodCallExpr.class)) {
                String scope;
                if (c.getScope().isEmpty() || c.getScope().get().isThisExpr()) {
                    scope = null;
                } else if (c.getScope().get() instanceof NameExpr n) {
                    scope = n.getNameAsString();
                } else if (c.getScope().get() instanceof FieldAccessExpr fa && fa.getScope().isThisExpr()) {
                    scope = fa.getNameAsString();
                } else {
                    continue; // chained or computed receivers: the inner call is captured on its own
                }
                calls.add(new Call(scope, c.getNameAsString(), c.getArguments().size(), line(c)));
            }
            calls.sort(java.util.Comparator.comparingInt(Call::line));
            out.add(new MethodBody(m.getNameAsString(), m.getParameters().size(), line(m), locals, calls));
        }
        return out;
    }

    private static boolean hasMain(TypeDeclaration<?> td) {
        return td.getMethodsByName("main").stream().anyMatch(m -> m.isStatic() && m.isPublic()
                && m.getParameters().size() == 1 && m.getParameter(0).getType().asString().startsWith("String"));
    }

    /** A record's components, which are its fields (with their annotations, e.g. @NotBlank). */
    private static List<FieldInfo> components(RecordDeclaration r) {
        List<FieldInfo> out = new ArrayList<>();
        for (Parameter p : r.getParameters()) {
            Type t = p.getType();
            TypeRef ref = t.isClassOrInterfaceType() ? ref(t.asClassOrInterfaceType()) : new TypeRef(t.asString(), List.of());
            out.add(new FieldInfo(p.getNameAsString(), ref, t.asString(), annotations(p), false, line(p)));
        }
        return out;
    }

    private static List<FieldInfo> fields(TypeDeclaration<?> td) {
        List<FieldInfo> out = new ArrayList<>();
        for (FieldDeclaration f : td.getFields()) {
            boolean isStatic = f.isStatic();
            Annotations a = annotations(f);
            f.getVariables().forEach(v -> {
                Type t = v.getType();
                TypeRef ref = t.isClassOrInterfaceType() ? ref(t.asClassOrInterfaceType()) : new TypeRef(t.asString(), List.of());
                out.add(new FieldInfo(v.getNameAsString(), ref, t.asString(), a, isStatic, line(v)));
            });
        }
        return out;
    }

    /** Keeps only annotated methods: that's all the rules need, and it keeps memory flat on big repos. */
    private static List<MethodInfo> annotatedMethods(TypeDeclaration<?> td) {
        List<MethodInfo> out = new ArrayList<>();
        for (MethodDeclaration m : td.getMethods()) {
            if (m.getAnnotations().isEmpty()) {
                continue;
            }
            List<ParamInfo> params = m.getParameters().stream()
                    .map(p -> new ParamInfo(p.getNameAsString(), p.getType().asString(), annotations(p)))
                    .toList();
            out.add(new MethodInfo(m.getNameAsString(), m.getType().asString(), annotations(m), params,
                    m.isPrivate(), m.isFinal(), m.isStatic(), line(m)));
        }
        return out;
    }

    /** Finds field, constructor, setter and Lombok-style injection. */
    private List<Dependency> dependencies(TypeDeclaration<?> td, Annotations classAnnotations) {
        List<Dependency> deps = new ArrayList<>();

        // 1. Field injection: @Autowired private Foo foo;
        for (FieldDeclaration f : td.getFields()) {
            if (!f.isStatic() && hasAny(f, INJECT_ANNOTATIONS) && !f.isAnnotationPresent("Value")) {
                f.getVariables().forEach(v -> addDep(deps, v.getType(), Via.FIELD, line(v)));
            }
        }

        // 2. Constructor injection: the @Autowired constructor, or the only constructor.
        List<ConstructorDeclaration> ctors = td.getConstructors();
        Optional<ConstructorDeclaration> injectCtor = ctors.stream()
                .filter(c -> hasAny(c, INJECT_ANNOTATIONS)).findFirst();
        if (injectCtor.isEmpty() && ctors.size() == 1) {
            injectCtor = Optional.of(ctors.get(0));
        }
        injectCtor.ifPresent(c -> {
            for (Parameter p : c.getParameters()) {
                if (!p.isAnnotationPresent("Value")) {
                    addDep(deps, p.getType(), Via.CONSTRUCTOR, line(p));
                }
            }
        });

        // 3. Lombok: @RequiredArgsConstructor injects every final instance field without an initializer.
        if (ctors.isEmpty() && classAnnotations.hasAny(LOMBOK_CONSTRUCTORS)) {
            boolean all = classAnnotations.has("AllArgsConstructor");
            for (FieldDeclaration f : td.getFields()) {
                boolean candidate = !f.isStatic() && (all || f.hasModifier(Modifier.Keyword.FINAL));
                if (candidate && !hasAny(f, INJECT_ANNOTATIONS)) {
                    f.getVariables().stream()
                            .filter(v -> v.getInitializer().isEmpty())
                            .forEach(v -> addDep(deps, v.getType(), Via.CONSTRUCTOR, line(v)));
                }
            }
        }

        // 4. Setter injection: @Autowired void setFoo(Foo foo)
        for (MethodDeclaration m : td.getMethods()) {
            if (!m.isStatic() && m.isAnnotationPresent("Autowired")) {
                m.getParameters().forEach(p -> addDep(deps, p.getType(), Via.SETTER, line(p)));
            }
        }
        return deps;
    }

    private static void addDep(List<Dependency> deps, Type t, Via via, int line) {
        if (t.isClassOrInterfaceType()) {
            deps.add(new Dependency(ref(t.asClassOrInterfaceType()), via, line));
        }
    }

    private static List<TypeRef> refs(NodeList<ClassOrInterfaceType> types) {
        return types.stream().map(JavaSourceParser::ref).toList();
    }

    private static TypeRef ref(ClassOrInterfaceType t) {
        List<TypeRef> args = t.getTypeArguments()
                .map(a -> a.stream()
                        .filter(Type::isClassOrInterfaceType)
                        .map(x -> ref(x.asClassOrInterfaceType()))
                        .toList())
                .orElse(List.of());
        // getNameWithScope keeps "Map.Entry" / "com.acme.Foo" but drops generics.
        return new TypeRef(t.getNameWithScope(), args);
    }

    /** Every annotation with its attributes flattened to strings. */
    static Annotations annotations(NodeWithAnnotations<?> n) {
        Map<String, Map<String, List<String>>> out = new LinkedHashMap<>();
        for (AnnotationExpr a : n.getAnnotations()) {
            String s = a.getNameAsString();
            String simple = s.substring(s.lastIndexOf('.') + 1);
            Map<String, List<String>> attrs = new LinkedHashMap<>();
            if (a instanceof SingleMemberAnnotationExpr sm) {
                attrs.put("value", values(sm.getMemberValue()));
            } else if (a instanceof NormalAnnotationExpr na) {
                for (MemberValuePair p : na.getPairs()) {
                    attrs.put(p.getNameAsString(), values(p.getValue()));
                }
            }
            out.put(simple, attrs);
        }
        return new Annotations(out);
    }

    /** {"/a", "/b"} → [/a, /b]; RequestMethod.GET → [GET]; "/api" + "/x" → [/api/x]; Foo.class → [Foo]. */
    private static List<String> values(Expression e) {
        if (e instanceof ArrayInitializerExpr arr) {
            List<String> out = new ArrayList<>();
            arr.getValues().forEach(v -> out.addAll(values(v)));
            return out;
        }
        return List.of(scalar(e));
    }

    private static String scalar(Expression e) {
        if (e instanceof StringLiteralExpr s) {
            return s.asString();
        }
        if (e instanceof TextBlockLiteralExpr tb) {
            return tb.asString();
        }
        if (e instanceof FieldAccessExpr fa) {
            return fa.getNameAsString();
        }
        if (e instanceof NameExpr ne) {
            return "{" + ne.getNameAsString() + "}"; // a constant we can't see the value of
        }
        if (e instanceof ClassExpr ce) {
            return ce.getType().asString();
        }
        if (e instanceof BinaryExpr b && b.getOperator() == BinaryExpr.Operator.PLUS) {
            return scalar(b.getLeft()) + scalar(b.getRight());
        }
        return e.toString();
    }

    private static boolean hasAny(NodeWithAnnotations<?> n, Set<String> names) {
        return n.getAnnotations().stream().anyMatch(a -> {
            String s = a.getNameAsString();
            return names.contains(s.substring(s.lastIndexOf('.') + 1));
        });
    }

    private static int line(Node n) {
        return n.getBegin().map(p -> p.line).orElse(0);
    }
}
