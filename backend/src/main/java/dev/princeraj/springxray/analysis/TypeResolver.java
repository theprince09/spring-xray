package dev.princeraj.springxray.analysis;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Answers "which class in this repo does the name {@code Foo}, written inside {@code from}, refer to?"
 * the same way javac would for source-only code: fully qualified name, then single-type imports,
 * then the same package, then wildcard imports, then (as a last resort) a unique simple name.
 * Names that point outside the repo (String, List, JpaRepository...) resolve to null.
 */
final class TypeResolver {

    private final Map<String, ParsedType> byFqn = new HashMap<>();
    private final Map<String, List<ParsedType>> bySimple = new HashMap<>();

    TypeResolver(List<ParsedType> types) {
        for (ParsedType t : types) {
            byFqn.put(t.fqn(), t);
            bySimple.computeIfAbsent(t.simpleName(), k -> new java.util.ArrayList<>()).add(t);
        }
    }

    ParsedType byFqn(String fqn) {
        return byFqn.get(fqn);
    }

    ParsedType resolve(String rawName, ParsedType from) {
        String name = rawName;
        if (name.contains(".")) {
            ParsedType exact = byFqn.get(name);
            if (exact != null) {
                return exact;
            }
            // "Outer.Inner" or a qualified name we don't own: try the outer part, which is what we index.
            name = name.substring(0, name.indexOf('.'));
            if (Character.isLowerCase(name.charAt(0))) {
                return null; // looked like a package-qualified name outside the repo
            }
        }

        for (String imp : from.imports()) {
            if (!imp.endsWith(".*") && imp.endsWith("." + name)) {
                return byFqn.get(imp); // null if the import points outside the repo, which is correct
            }
        }

        String samePkg = from.packageName().isEmpty() ? name : from.packageName() + "." + name;
        ParsedType t = byFqn.get(samePkg);
        if (t != null) {
            return t;
        }

        for (String imp : from.imports()) {
            if (imp.endsWith(".*")) {
                t = byFqn.get(imp.substring(0, imp.length() - 1) + name);
                if (t != null) {
                    return t;
                }
            }
        }

        if (JDK_NAMES.contains(name)) {
            return null;
        }
        List<ParsedType> candidates = bySimple.get(name);
        return candidates != null && candidates.size() == 1 ? candidates.get(0) : null;
    }

    /** java.lang and common JDK names are implicitly in scope; never match them to a repo class by simple name. */
    private static final java.util.Set<String> JDK_NAMES = java.util.Set.of(
            "String", "Object", "Integer", "Long", "Double", "Float", "Boolean", "Short", "Byte", "Character",
            "Number", "Math", "System", "Thread", "Runnable", "Exception", "RuntimeException", "Record", "Enum",
            "Iterable", "Comparable", "Class", "Void");
}
