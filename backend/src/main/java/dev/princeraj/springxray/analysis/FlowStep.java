package dev.princeraj.springxray.analysis;

/**
 * One step of a request's path through the code, in call order. {@code depth} 0 is the controller method;
 * a step's caller is the nearest earlier step with depth - 1. Entity steps (method null) mark the tables touched.
 */
public record FlowStep(
        String classId,
        String className,
        ClassKind kind,
        String method,
        int depth,
        String file,
        int line,
        String note) {    // e.g. "table orders", "1 of 2 implementations", "calls itself"
}
