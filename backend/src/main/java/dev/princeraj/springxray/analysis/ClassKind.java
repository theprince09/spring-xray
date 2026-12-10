package dev.princeraj.springxray.analysis;

/** The architectural role of a type. Layer numbers drive top-to-bottom layout in the UI. */
public enum ClassKind {
    APPLICATION(0),
    CONTROLLER(1),
    SERVICE(2),
    COMPONENT(2),
    CONFIG(2),
    REPOSITORY(3),
    ENTITY(4),
    OTHER(5);

    public final int layer;

    ClassKind(int layer) {
        this.layer = layer;
    }

    /** Spring-managed beans: only these get "injects" edges. */
    public boolean isBean() {
        return this != ENTITY && this != OTHER;
    }
}
