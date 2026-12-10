package dev.princeraj.springxray.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.princeraj.springxray.analysis.Endpoint.Param;
import dev.princeraj.springxray.analysis.Endpoint.Source;
import dev.princeraj.springxray.analysis.ParsedType.Annotations;
import dev.princeraj.springxray.analysis.ParsedType.MethodInfo;
import dev.princeraj.springxray.analysis.ParsedType.ParamInfo;
import dev.princeraj.springxray.analysis.ParsedType.TypeRef;

/** Reads every request mapping off the controllers and joins class-level and method-level paths. */
final class EndpointExtractor {

    private static final Map<String, String> SHORTCUTS = Map.of(
            "GetMapping", "GET", "PostMapping", "POST", "PutMapping", "PUT",
            "DeleteMapping", "DELETE", "PatchMapping", "PATCH");

    /** Parameters Spring fills in itself; they are not part of the HTTP contract. */
    private static final Set<String> FRAMEWORK_PARAMS = Set.of(
            "Model", "ModelMap", "ModelAndView", "BindingResult", "Errors", "RedirectAttributes", "SessionStatus",
            "HttpServletRequest", "HttpServletResponse", "HttpSession", "ServerHttpRequest", "ServerHttpResponse",
            "ServerWebExchange", "WebRequest", "NativeWebRequest", "Principal", "Authentication", "Locale",
            "UriComponentsBuilder", "HttpEntity", "HttpHeaders", "Jwt", "OAuth2User", "UserDetails");

    private static final Set<String> SIMPLE_TYPES = Set.of(
            "String", "int", "long", "short", "byte", "double", "float", "boolean", "char",
            "Integer", "Long", "Short", "Byte", "Double", "Float", "Boolean", "Character",
            "BigDecimal", "BigInteger", "UUID", "LocalDate", "LocalDateTime", "Instant", "ZonedDateTime", "Pageable", "Sort");

    private EndpointExtractor() {
    }

    static List<Endpoint> extract(List<ParsedType> types, Map<String, ClassKind> kinds, TypeResolver resolver) {
        List<Endpoint> out = new ArrayList<>();
        for (ParsedType c : types) {
            // @ControllerAdvice classes hold exception handlers; Spring ignores @RequestMapping on them.
            if (kinds.get(c.fqn()) != ClassKind.CONTROLLER || c.has("ControllerAdvice") || c.has("RestControllerAdvice")) {
                continue;
            }
            List<String> basePaths = classPaths(c);
            Set<String> own = new HashSet<>();
            for (MethodInfo m : c.methods()) {
                if (!m.isMapping() || m.annotations().has("ExceptionHandler")) {
                    continue;
                }
                own.add(m.name());
                addRoutes(out, c, c, m, basePaths);
            }
            // OpenAPI-generated style: the controller implements an interface that carries the mappings.
            for (TypeRef r : c.implementedTypes()) {
                ParsedType api = resolver.resolve(r.name(), c);
                if (api == null) {
                    continue;
                }
                List<String> apiBase = c.has("RequestMapping") ? basePaths : classPaths(api);
                for (MethodInfo m : api.methods()) {
                    if (m.isMapping() && !own.contains(m.name())) {
                        addRoutes(out, c, api, m, apiBase);
                    }
                }
            }
        }
        out.sort(Comparator.comparing(Endpoint::path).thenComparing(Endpoint::httpMethod));
        return List.copyOf(out);
    }

    private static List<String> classPaths(ParsedType t) {
        List<String> p = t.annotations().all("RequestMapping", "value", "path");
        return p.isEmpty() ? List.of("") : p;
    }

    private static void addRoutes(List<Endpoint> out, ParsedType controller, ParsedType declaredIn,
            MethodInfo m, List<String> basePaths) {
        Annotations a = m.annotations();
        List<String> verbs = new ArrayList<>();
        List<String> paths = List.of();
        for (var e : SHORTCUTS.entrySet()) {
            if (a.has(e.getKey())) {
                verbs.add(e.getValue());
                paths = a.all(e.getKey(), "value", "path");
            }
        }
        if (verbs.isEmpty()) { // plain @RequestMapping on the method
            // method = POST via a static import arrives as "{POST}" (an unresolved name); keep just the verb.
            a.all("RequestMapping", "method").forEach(v -> verbs.add(v.replaceAll("[{}]", "").replace("RequestMethod.", "").strip()));
            if (verbs.isEmpty()) {
                verbs.add("ANY");
            }
            paths = a.all("RequestMapping", "value", "path");
        }
        if (paths.isEmpty()) {
            paths = List.of("");
        }

        List<Param> params = params(m);
        for (String base : basePaths) {
            for (String p : paths) {
                for (String verb : verbs) {
                    out.add(new Endpoint(verb, join(base, p), controller.fqn(), controller.simpleName(),
                            m.name(), params, m.returnType(), declaredIn.path(), m.line(), List.of(), null));
                }
            }
        }
    }

    private static List<Param> params(MethodInfo m) {
        List<Param> out = new ArrayList<>();
        for (ParamInfo p : m.params()) {
            Annotations a = p.annotations();
            String raw = rawType(p.typeText());
            boolean optional = raw.equals("Optional");

            Source src;
            String ann;
            if (a.has("PathVariable")) {
                src = Source.PATH;
                ann = "PathVariable";
            } else if (a.has("RequestParam")) {
                src = Source.QUERY;
                ann = "RequestParam";
            } else if (a.has("RequestBody")) {
                src = Source.BODY;
                ann = "RequestBody";
            } else if (a.has("RequestHeader")) {
                src = Source.HEADER;
                ann = "RequestHeader";
            } else if (a.has("CookieValue")) {
                src = Source.COOKIE;
                ann = "CookieValue";
            } else if (a.has("ModelAttribute")) {
                src = Source.FORM;
                ann = "ModelAttribute";
            } else if (FRAMEWORK_PARAMS.contains(raw) || a.has("AuthenticationPrincipal")) {
                continue;
            } else {
                // Spring's defaults: simple types bind like @RequestParam, objects like @ModelAttribute.
                src = SIMPLE_TYPES.contains(raw) ? Source.QUERY : Source.FORM;
                ann = null;
            }

            String name = ann == null ? p.name() : firstOr(a.all(ann, "value", "name"), p.name());
            // Unannotated parameters are optional in Spring; annotated ones are required unless told otherwise.
            boolean required = ann != null && !optional
                    && !"false".equals(a.first(ann, "required"))
                    && a.first(ann, "defaultValue") == null;
            out.add(new Param(name, p.typeText(), src, required));
        }
        return List.copyOf(out);
    }

    static String join(String base, String path) {
        String joined = "/" + base + "/" + path;
        joined = joined.replaceAll("/{2,}", "/");
        if (joined.length() > 1 && joined.endsWith("/")) {
            joined = joined.substring(0, joined.length() - 1);
        }
        return joined;
    }

    private static String rawType(String typeText) {
        int lt = typeText.indexOf('<');
        String t = lt < 0 ? typeText : typeText.substring(0, lt);
        return t.substring(t.lastIndexOf('.') + 1).trim();
    }

    private static String firstOr(List<String> v, String fallback) {
        return v.isEmpty() || v.get(0).isBlank() ? fallback : v.get(0);
    }
}
