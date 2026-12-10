package dev.princeraj.springxray.analysis;

import java.util.List;

/**
 * Progress callbacks for the live scan view. Every method has a no-op default, and implementations must be
 * cheap: they run on the analysis thread.
 */
public interface ScanListener {

    ScanListener NONE = new ScanListener() {
    };

    enum Stage { RESOLVE, CACHED, DOWNLOAD, PARSE, ANALYZE, DONE }

    /** One class found in a file, with a first guess at its layer. */
    record Found(String name, ClassKind kind) {
    }

    default void stage(Stage stage, String message) {
    }

    /** A file was parsed. {@code found} is empty for files without top-level types or that failed to parse. */
    default void parsed(String path, List<Found> found, boolean failed, int done, int total) {
    }
}
