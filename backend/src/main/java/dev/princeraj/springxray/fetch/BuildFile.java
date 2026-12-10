package dev.princeraj.springxray.fetch;

/** A pom.xml or build.gradle(.kts), kept as text for the overview (versions, starters, name). */
public record BuildFile(String path, String content) {

    /** Depth in the repo: the root build file is 0, a module's is 1, and so on. */
    public int depth() {
        return (int) path.chars().filter(c -> c == '/').count();
    }
}
