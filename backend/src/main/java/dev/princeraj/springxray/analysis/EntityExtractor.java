package dev.princeraj.springxray.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.princeraj.springxray.analysis.EntityModel.Entity;
import dev.princeraj.springxray.analysis.EntityModel.EntityKind;
import dev.princeraj.springxray.analysis.EntityModel.Field;
import dev.princeraj.springxray.analysis.EntityModel.Relation;
import dev.princeraj.springxray.analysis.EntityModel.RelationKind;
import dev.princeraj.springxray.analysis.ParsedType.Annotations;
import dev.princeraj.springxray.analysis.ParsedType.FieldInfo;
import dev.princeraj.springxray.analysis.ParsedType.TypeRef;

/** Reads JPA / Spring Data mapping annotations into an {@link EntityModel}. */
final class EntityExtractor {

    private static final Map<String, RelationKind> RELATIONS = Map.of(
            "OneToOne", RelationKind.ONE_TO_ONE, "OneToMany", RelationKind.ONE_TO_MANY,
            "ManyToOne", RelationKind.MANY_TO_ONE, "ManyToMany", RelationKind.MANY_TO_MANY,
            "Embedded", RelationKind.EMBEDDED, "ElementCollection", RelationKind.ELEMENT_COLLECTION,
            "DBRef", RelationKind.MANY_TO_ONE, "DocumentReference", RelationKind.MANY_TO_ONE);

    private static final Set<String> NOT_NULL = Set.of("NotNull", "NotBlank", "NotEmpty", "NonNull");

    private EntityExtractor() {
    }

    static EntityModel extract(List<ParsedType> types, Map<String, ClassKind> kinds, TypeResolver resolver,
            Set<String> inferred) {
        List<Entity> entities = new ArrayList<>();
        List<Relation> relations = new ArrayList<>();

        for (ParsedType t : types) {
            if (kinds.get(t.fqn()) != ClassKind.ENTITY || inferred.contains(t.fqn())) {
                continue; // a class in a "model" package isn't a database table without JPA annotations
            }
            Annotations a = t.annotations();
            EntityKind kind = a.has("MappedSuperclass") ? EntityKind.MAPPED_SUPERCLASS
                    : a.has("Embeddable") ? EntityKind.EMBEDDABLE
                    : a.has("Document") ? EntityKind.DOCUMENT
                    : EntityKind.ENTITY;

            String table = a.first("Table", "name", "value");
            if (table == null) {
                table = a.first("Document", "collection", "value");
            }
            if (table == null) {
                table = a.first("Entity", "name", "value");
            }

            String parent = null;
            for (TypeRef r : t.extendedTypes()) {
                ParsedType p = resolver.resolve(r.name(), t);
                if (p != null && kinds.get(p.fqn()) == ClassKind.ENTITY && !inferred.contains(p.fqn())) {
                    parent = p.fqn();
                }
            }

            List<Field> fields = new ArrayList<>();
            for (FieldInfo f : t.fields()) {
                Annotations fa = f.annotations();
                if (f.isStatic() || fa.has("Transient")) {
                    continue;
                }
                RelationKind rel = null;
                for (var e : RELATIONS.entrySet()) {
                    if (fa.has(e.getKey())) {
                        rel = e.getValue();
                    }
                }
                ParsedType target = resolveTarget(f.type(), t, resolver);
                String targetId = target != null && kinds.get(target.fqn()) == ClassKind.ENTITY
                        && !inferred.contains(target.fqn()) ? target.fqn() : null;
                if (rel == null && targetId != null && target.has("Embeddable")) {
                    rel = RelationKind.EMBEDDED; // embedded without the optional @Embedded annotation
                }

                String relAnn = rel == null ? null : annotationFor(rel, fa);
                String mappedBy = relAnn == null ? null : fa.first(relAnn, "mappedBy");
                String column = firstNonNull(fa.first("Column", "name"), fa.first("JoinColumn", "name"),
                        fa.first("Field", "name", "value"));
                boolean required = "false".equals(fa.first("Column", "nullable"))
                        || "false".equals(fa.first("JoinColumn", "nullable"))
                        || (relAnn != null && "false".equals(fa.first(relAnn, "optional")))
                        || fa.hasAny(NOT_NULL);
                boolean unique = "true".equals(fa.first("Column", "unique"));
                boolean id = fa.has("Id") || fa.has("EmbeddedId");

                fields.add(new Field(f.name(), f.typeText(), column, id, required || id, unique, rel,
                        rel == null ? null : targetId, mappedBy, f.line()));

                if (rel != null && targetId != null) {
                    relations.add(new Relation(t.fqn(), f.name(), targetId, rel, mappedBy, mappedBy == null));
                }
            }
            entities.add(new Entity(t.fqn(), t.simpleName(), kind, table, parent, List.copyOf(fields), t.path(), t.line()));
        }
        return new EntityModel(List.copyOf(entities), List.copyOf(relations));
    }

    /** Set&lt;Pet&gt; → Pet, Map&lt;String, Visit&gt; → Visit, Owner → Owner. */
    private static ParsedType resolveTarget(TypeRef ref, ParsedType from, TypeResolver resolver) {
        if (!ref.args().isEmpty()) {
            return resolveTarget(ref.args().get(ref.args().size() - 1), from, resolver);
        }
        return resolver.resolve(ref.name(), from);
    }

    private static String annotationFor(RelationKind kind, Annotations fa) {
        for (var e : RELATIONS.entrySet()) {
            if (e.getValue() == kind && fa.has(e.getKey())) {
                return e.getKey();
            }
        }
        return null;
    }

    private static String firstNonNull(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }
}
