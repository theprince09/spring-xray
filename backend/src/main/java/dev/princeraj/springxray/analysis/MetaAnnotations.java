package dev.princeraj.springxray.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.princeraj.springxray.analysis.ParsedType.Annotations;
import dev.princeraj.springxray.analysis.ParsedType.MethodInfo;
import dev.princeraj.springxray.analysis.ParsedType.ParamInfo;
import dev.princeraj.springxray.analysis.ParsedType.TypeKind;

/**
 * Spring treats an annotation that is itself annotated as if both were present: a project's own
 * {@code @AnonymousPostMapping("/login")} declared with {@code @RequestMapping(method = POST)} is a POST mapping,
 * and an {@code @ApiController} declared with {@code @RestController} makes a controller. This pass writes the
 * annotations an annotation stands for next to it, so every later step sees what Spring sees.
 */
final class MetaAnnotations {

    private static final Set<String> IGNORED = Set.of(
            "Target", "Retention", "Documented", "Inherited", "Repeatable", "AliasFor", "Indexed", "Reflective");
    /** Attributes of the composed annotation that Spring passes on (through @AliasFor) to the one it stands for. */
    private static final Set<String> PASSED_ON = Set.of("value", "path", "name", "produces", "consumes", "params", "headers");

    private MetaAnnotations() {
    }

    static List<ParsedType> expand(List<ParsedType> types) {
        Map<String, Annotations> declared = new HashMap<>();
        for (ParsedType t : types) {
            if (t.typeKind() == TypeKind.ANNOTATION) {
                declared.put(t.simpleName(), t.annotations());
            }
        }
        if (declared.isEmpty()) {
            return types;
        }
        Map<String, Map<String, Map<String, List<String>>>> metaOf = new HashMap<>();
        for (String name : declared.keySet()) {
            metaOf.put(name, collect(name, declared, new LinkedHashSet<>()));
        }
        if (metaOf.values().stream().allMatch(Map::isEmpty)) {
            return types;
        }
        List<ParsedType> out = new ArrayList<>(types.size());
        for (ParsedType t : types) {
            List<MethodInfo> methods = new ArrayList<>(t.methods().size());
            for (MethodInfo m : t.methods()) {
                List<ParamInfo> params = new ArrayList<>(m.params().size());
                for (ParamInfo p : m.params()) {
                    params.add(new ParamInfo(p.name(), p.typeText(), with(p.annotations(), metaOf)));
                }
                methods.add(new MethodInfo(m.name(), m.returnType(), with(m.annotations(), metaOf), params,
                        m.isPrivate(), m.isFinal(), m.isStatic(), m.line()));
            }
            out.add(new ParsedType(t.fqn(), t.simpleName(), t.packageName(), t.path(), t.typeKind(),
                    t.typeKind() == TypeKind.ANNOTATION ? t.annotations() : with(t.annotations(), metaOf),
                    t.extendedTypes(), t.implementedTypes(), t.dependencies(), t.fields(), methods, t.bodies(),
                    t.imports(), t.referencedNames(), t.hasMain(), t.line(), t.lines()));
        }
        return out;
    }

    /** Every annotation that {@code name} stands for, directly or through other project annotations. */
    private static Map<String, Map<String, List<String>>> collect(String name, Map<String, Annotations> declared,
            Set<String> visiting) {
        Map<String, Map<String, List<String>>> out = new LinkedHashMap<>();
        Annotations own = declared.get(name);
        if (own == null || !visiting.add(name)) {
            return out;
        }
        for (var e : own.values().entrySet()) {
            if (IGNORED.contains(e.getKey())) {
                continue;
            }
            out.putIfAbsent(e.getKey(), e.getValue());
            collect(e.getKey(), declared, visiting).forEach(out::putIfAbsent);
        }
        return out;
    }

    private static Annotations with(Annotations a, Map<String, Map<String, Map<String, List<String>>>> metaOf) {
        Map<String, Map<String, List<String>>> merged = null;
        for (var use : a.values().entrySet()) {
            Map<String, Map<String, List<String>>> metas = metaOf.get(use.getKey());
            if (metas == null || metas.isEmpty()) {
                continue;
            }
            if (merged == null) {
                merged = new LinkedHashMap<>(a.values());
            }
            for (var meta : metas.entrySet()) {
                if (merged.containsKey(meta.getKey())) {
                    continue;
                }
                Map<String, List<String>> attrs = new LinkedHashMap<>(meta.getValue());
                use.getValue().forEach((k, v) -> {
                    if (PASSED_ON.contains(k) && !v.isEmpty()) {
                        attrs.put(k, v);
                    }
                });
                merged.put(meta.getKey(), attrs);
            }
        }
        return merged == null ? a : new Annotations(merged);
    }
}
