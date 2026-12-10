package dev.princeraj.springxray.analysis;

import java.util.List;

/** The persistence model: entities with their columns, plus the relations between them (for the ER diagram). */
public record EntityModel(List<Entity> entities, List<Relation> relations) {

    public enum EntityKind { ENTITY, MAPPED_SUPERCLASS, EMBEDDABLE, DOCUMENT }

    public record Entity(
            String id,
            String name,
            EntityKind kind,
            String table,          // from @Table / @Document, or null when JPA's default applies
            String superEntity,    // fqn of a parent entity or mapped superclass, or null
            List<Field> fields,
            String file,
            int line) {
    }

    public enum RelationKind { ONE_TO_ONE, ONE_TO_MANY, MANY_TO_ONE, MANY_TO_MANY, EMBEDDED, ELEMENT_COLLECTION }

    public record Field(
            String name,
            String type,
            String column,         // @Column(name) / @JoinColumn(name), or null
            boolean id,
            boolean required,      // nullable = false, optional = false, or a @NotNull-style constraint
            boolean unique,
            RelationKind relation, // null for a plain column
            String target,         // related entity fqn, when it is in this repo
            String mappedBy,
            int line) {
    }

    /** {@code owning} is false on the mappedBy side, so the UI can draw each association once. */
    public record Relation(String from, String field, String to, RelationKind kind, String mappedBy, boolean owning) {
    }
}
