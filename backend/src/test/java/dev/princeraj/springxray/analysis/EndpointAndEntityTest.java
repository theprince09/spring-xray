package dev.princeraj.springxray.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.analysis.Endpoint.Param;
import dev.princeraj.springxray.analysis.Endpoint.Source;
import dev.princeraj.springxray.analysis.EntityModel.Entity;
import dev.princeraj.springxray.analysis.EntityModel.EntityKind;
import dev.princeraj.springxray.analysis.EntityModel.Field;
import dev.princeraj.springxray.analysis.EntityModel.RelationKind;
import dev.princeraj.springxray.fetch.RepoRef;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;

/** A small vet-clinic app covering the mapping styles real Spring repos use. */
class EndpointAndEntityTest {

    private static final String B = "src/main/java/com/clinic/";
    private static RepoAnalyzer.Analysis analysis;

    private static SourceFile src(String path, String content) {
        return new SourceFile(B + path, content, (int) content.lines().count(), false);
    }

    @BeforeAll
    static void analyze() {
        List<SourceFile> files = List.of(
                src("web/OwnerController.java", """
                        package com.clinic.web;
                        import com.clinic.model.Owner;
                        import org.springframework.web.bind.annotation.*;
                        @RestController
                        @RequestMapping("/api/owners")
                        public class OwnerController {
                            static final String SEARCH = "/search";

                            @GetMapping
                            public List<Owner> list(@RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(name = "q", required = false) String query) { return null; }

                            @GetMapping("/{ownerId}")
                            public Owner get(@PathVariable("ownerId") int id) { return null; }

                            @PostMapping({"", "/new"})
                            public ResponseEntity<Owner> create(@Valid @RequestBody OwnerForm form, BindingResult result) { return null; }

                            @RequestMapping(value = "/legacy", method = {RequestMethod.GET, RequestMethod.HEAD})
                            public String legacy(Model model, Owner owner, @RequestHeader("X-Trace") String trace) { return "x"; }

                            @GetMapping(SEARCH + "/by-name")
                            public List<Owner> search(Optional<String> name) { return null; }

                            public void notAnEndpoint() { }
                        }
                        """),
                src("api/PetApi.java", """
                        package com.clinic.api;
                        @RequestMapping("/api/v2")
                        public interface PetApi {
                            @GetMapping("/pets/{id}")
                            Pet byId(@PathVariable Long id);
                            @DeleteMapping("/pets/{id}")
                            void delete(@PathVariable Long id);
                        }
                        """),
                src("api/PetApiController.java", """
                        package com.clinic.api;
                        @RestController
                        public class PetApiController implements PetApi {
                            public Pet byId(Long id) { return null; }
                            public void delete(Long id) { }
                        }
                        """),
                src("model/BaseEntity.java", """
                        package com.clinic.model;
                        @MappedSuperclass
                        public class BaseEntity {
                            @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
                            private Integer id;
                        }
                        """),
                src("model/Person.java", """
                        package com.clinic.model;
                        @MappedSuperclass
                        public class Person extends BaseEntity {
                            @Column(name = "first_name") @NotBlank private String firstName;
                        }
                        """),
                src("model/Address.java", """
                        package com.clinic.model;
                        @Embeddable
                        public class Address { private String city; }
                        """),
                src("model/Owner.java", """
                        package com.clinic.model;
                        import java.util.*;
                        @Entity
                        @Table(name = "owners")
                        public class Owner extends Person {
                            @Column(nullable = false, unique = true) private String telephone;
                            @OneToMany(mappedBy = "owner", cascade = CascadeType.ALL)
                            private Set<Pet> pets = new HashSet<>();
                            private Address home;
                            @Transient private int cachedAge;
                            private static final long serialVersionUID = 1L;
                        }
                        """),
                src("model/Pet.java", """
                        package com.clinic.model;
                        @Entity
                        @Table(name = "pets")
                        public class Pet extends BaseEntity {
                            @ManyToOne
                            @JoinColumn(name = "owner_id")
                            private Owner owner;
                            @ManyToOne(optional = false)
                            private PetType type;
                            @ManyToMany
                            private List<Vet> vets;
                        }
                        """),
                src("model/PetType.java", "package com.clinic.model;\n@Entity\npublic class PetType extends BaseEntity { }\n"),
                src("model/Vet.java", "package com.clinic.model;\n@Entity(name = \"veterinarian\")\npublic class Vet extends Person { }\n"));

        RepoSnapshot snap = new RepoSnapshot(new RepoRef("acme", "clinic", "main"), RepoSnapshot.BuildTool.MAVEN,
                true, files, 0);
        analysis = new RepoAnalyzer(new JavaSourceParser()).analyze(snap);
    }

    private static Endpoint route(String method, String path) {
        return analysis.endpoints().stream()
                .filter(e -> e.httpMethod().equals(method) && e.path().equals(path))
                .findFirst().orElseThrow(() -> new AssertionError("missing " + method + " " + path
                        + " in " + analysis.endpoints().stream().map(e -> e.httpMethod() + " " + e.path()).toList()));
    }

    private static Param param(Endpoint e, String name) {
        return e.params().stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow();
    }

    private static Entity entity(String name) {
        return analysis.entities().entities().stream().filter(e -> e.name().equals(name)).findFirst().orElseThrow();
    }

    private static Field field(String entity, String field) {
        return entity(entity).fields().stream().filter(f -> f.name().equals(field)).findFirst().orElseThrow();
    }

    // ---------- endpoints ----------

    @Test
    void joinsClassAndMethodPaths() {
        assertThat(route("GET", "/api/owners").handler()).isEqualTo("list");
        assertThat(route("GET", "/api/owners/{ownerId}").controllerName()).isEqualTo("OwnerController");
    }

    @Test
    void multiplePathsAndMethodsFanOut() {
        route("POST", "/api/owners");
        route("POST", "/api/owners/new");
        route("GET", "/api/owners/legacy");
        route("HEAD", "/api/owners/legacy");
    }

    @Test
    void readsParameterSourcesAndRequiredness() {
        Endpoint list = route("GET", "/api/owners");
        assertThat(param(list, "page")).isEqualTo(new Param("page", "int", Source.QUERY, false)); // has defaultValue
        assertThat(param(list, "q").required()).isFalse();

        assertThat(param(route("GET", "/api/owners/{ownerId}"), "ownerId"))
                .isEqualTo(new Param("ownerId", "int", Source.PATH, true));

        Endpoint create = route("POST", "/api/owners/new");
        assertThat(create.params()).extracting(Param::source).containsExactly(Source.BODY); // BindingResult skipped
        assertThat(create.returnType()).isEqualTo("ResponseEntity<Owner>");
    }

    @Test
    void unannotatedParamsFollowSpringDefaults() {
        Endpoint legacy = route("GET", "/api/owners/legacy");
        assertThat(legacy.params()).extracting(Param::name).containsExactly("owner", "X-Trace"); // Model skipped
        assertThat(param(legacy, "owner").source()).isEqualTo(Source.FORM);
        assertThat(param(legacy, "X-Trace").source()).isEqualTo(Source.HEADER);
    }

    @Test
    void constantsInPathsAreShownAsPlaceholders() {
        assertThat(route("GET", "/api/owners/{SEARCH}/by-name").params().get(0).required()).isFalse();
    }

    @Test
    void mappingsInheritedFromApiInterface() {
        Endpoint e = route("GET", "/api/v2/pets/{id}");
        assertThat(e.controllerName()).isEqualTo("PetApiController");
        assertThat(e.file()).endsWith("api/PetApi.java");
        route("DELETE", "/api/v2/pets/{id}");
    }

    @Test
    void onlyMappedMethodsCount() {
        assertThat(analysis.endpoints()).noneMatch(e -> e.handler().equals("notAnEndpoint"));
        assertThat(analysis.endpoints()).hasSize(9);
    }

    @Test
    void pathJoiningIsClean() {
        assertThat(EndpointExtractor.join("", "")).isEqualTo("/");
        assertThat(EndpointExtractor.join("/api/", "/x/")).isEqualTo("/api/x");
        assertThat(EndpointExtractor.join("api", "x")).isEqualTo("/api/x");
    }

    // ---------- entities ----------

    @Test
    void entityKindsAndTables() {
        assertThat(entity("Owner").kind()).isEqualTo(EntityKind.ENTITY);
        assertThat(entity("Owner").table()).isEqualTo("owners");
        assertThat(entity("Vet").table()).isEqualTo("veterinarian");
        assertThat(entity("PetType").table()).isNull();
        assertThat(entity("BaseEntity").kind()).isEqualTo(EntityKind.MAPPED_SUPERCLASS);
        assertThat(entity("Address").kind()).isEqualTo(EntityKind.EMBEDDABLE);
    }

    @Test
    void inheritanceChain() {
        assertThat(entity("Owner").superEntity()).isEqualTo("com.clinic.model.Person");
        assertThat(entity("Person").superEntity()).isEqualTo("com.clinic.model.BaseEntity");
    }

    @Test
    void columnsIdsAndConstraints() {
        assertThat(field("BaseEntity", "id").id()).isTrue();
        assertThat(field("Person", "firstName").column()).isEqualTo("first_name");
        assertThat(field("Person", "firstName").required()).isTrue();
        assertThat(field("Owner", "telephone").required()).isTrue();
        assertThat(field("Owner", "telephone").unique()).isTrue();
    }

    @Test
    void transientAndStaticFieldsAreSkipped() {
        assertThat(entity("Owner").fields()).extracting(Field::name).containsExactly("telephone", "pets", "home");
    }

    @Test
    void relationsWithOwningSide() {
        Field pets = field("Owner", "pets");
        assertThat(pets.relation()).isEqualTo(RelationKind.ONE_TO_MANY);
        assertThat(pets.target()).isEqualTo("com.clinic.model.Pet");
        assertThat(pets.mappedBy()).isEqualTo("owner");

        Field owner = field("Pet", "owner");
        assertThat(owner.relation()).isEqualTo(RelationKind.MANY_TO_ONE);
        assertThat(owner.column()).isEqualTo("owner_id");
        assertThat(field("Pet", "type").required()).isTrue(); // optional = false

        assertThat(analysis.entities().relations())
                .anyMatch(r -> r.field().equals("pets") && !r.owning())
                .anyMatch(r -> r.field().equals("owner") && r.owning())
                .anyMatch(r -> r.field().equals("vets") && r.kind() == RelationKind.MANY_TO_MANY);
    }

    @Test
    void embeddableWithoutAnnotationIsDetected() {
        assertThat(field("Owner", "home").relation()).isEqualTo(RelationKind.EMBEDDED);
        assertThat(field("Owner", "home").target()).isEqualTo("com.clinic.model.Address");
    }
}
