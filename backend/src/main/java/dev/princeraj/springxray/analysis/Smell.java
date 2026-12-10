package dev.princeraj.springxray.analysis;

import java.util.List;

/**
 * One finding from the smell radar. Every finding is backed by a rule over the AST,
 * never by a model's opinion, so the same code always gives the same findings.
 */
public record Smell(
        Rule rule,
        Severity severity,
        String title,
        String detail,          // what we found, in this repo's own names
        String fix,             // what to do about it, in general terms
        String classId,
        String className,
        String file,
        int line,
        List<String> related,   // other classes involved, e.g. the rest of a cycle
        int snippetStart,       // line number of the first snippet line
        String snippet) {

    public enum Severity { HIGH, MEDIUM, LOW }

    public enum Rule {
        CIRCULAR_DEPENDENCY,
        TRANSACTIONAL_IGNORED,
        FIELD_INJECTION,
        ENTITY_EXPOSED,
        EAGER_COLLECTION,
        TOO_MANY_DEPENDENCIES,
        MISSING_VALIDATION,
        CONTROLLER_USES_REPOSITORY,
        LARGE_CLASS
    }
}
