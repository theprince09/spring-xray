package dev.princeraj.springxray.fetch;

/**
 * One .java file from the repo, held in memory. We never write repo contents to disk
 * and never execute anything from it.
 *
 * @param path repo-relative, e.g. "src/main/java/com/acme/OrderController.java"
 */
public record SourceFile(String path, String content, int lines, boolean test) {
}
