package dev.princeraj.springxray.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.analysis.Smell.Rule;
import dev.princeraj.springxray.analysis.Smell.Severity;
import dev.princeraj.springxray.fetch.RepoRef;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;

class SmellDetectorTest {

    private static final String B = "src/main/java/com/app/";
    private static List<Smell> smells;

    private static SourceFile src(String path, String content) {
        return new SourceFile(B + path, content, (int) content.lines().count(), false);
    }

    @BeforeAll
    static void analyze() {
        List<SourceFile> files = new ArrayList<>(List.of(
                // A two-way field-injection cycle
                src("OrderService.java", """
                        package com.app;
                        @Service
                        public class OrderService {
                            @Autowired private NotificationService notifications;
                            @Autowired private OrderRepository orders;

                            @Transactional
                            public void place() { }

                            @Transactional
                            private void refund() { }

                            @Transactional
                            public final void archive() { }
                        }
                        """),
                src("NotificationService.java", """
                        package com.app;
                        @Service
                        public class NotificationService {
                            @Autowired private OrderService orders;
                        }
                        """),
                // A three-way constructor cycle
                src("A.java", "package com.app;\n@Component\npublic class A { public A(B b) { } }\n"),
                src("B.java", "package com.app;\n@Component\npublic class B { public B(C c) { } }\n"),
                src("C.java", "package com.app;\n@Component\npublic class C { public C(A a) { } }\n"),
                // Clean service: constructor injection, nothing to report
                src("CleanService.java", """
                        package com.app;
                        @Service
                        @RequiredArgsConstructor
                        public class CleanService { private final OrderRepository orders; }
                        """),
                src("OrderRepository.java", "package com.app;\npublic interface OrderRepository extends JpaRepository<Order, Long> { }\n"),
                src("Order.java", """
                        package com.app;
                        @Entity
                        public class Order {
                            @Id private Long id;
                            @NotBlank private String note;
                            @OneToMany(mappedBy = "order", fetch = FetchType.EAGER) private List<OrderLine> lines;
                            @ManyToMany(fetch = FetchType.LAZY) private Set<Tag> tags;
                            @ManyToOne(fetch = FetchType.EAGER) private Customer customer;
                        }
                        """),
                src("OrderDto.java", "package com.app;\npublic record OrderDto(@NotNull Long id) { }\n"),
                src("OrderController.java", """
                        package com.app;
                        @RestController
                        @RequestMapping("/orders")
                        public class OrderController {
                            private final OrderRepository orders;
                            public OrderController(OrderRepository orders) { this.orders = orders; }

                            @GetMapping
                            public ResponseEntity<List<Order>> all() { return null; }

                            @PostMapping
                            public Order create(@RequestBody Order order) { return null; }

                            @PutMapping("/{id}")
                            public OrderDto update(@PathVariable Long id, @Valid @RequestBody OrderDto dto) { return null; }

                            @PostMapping("/form")
                            public String submit(@Valid Order order, BindingResult result) { return "x"; }

                            @PostMapping("/raw")
                            public OrderDto raw(@RequestBody OrderDto dto) { return null; }
                        }
                        """)));

        // A bean with eight collaborators
        StringBuilder hub = new StringBuilder("package com.app;\n@Service\npublic class Hub {\n    public Hub(");
        for (int i = 0; i < 8; i++) {
            files.add(src("Dep" + i + ".java", "package com.app;\n@Component\npublic class Dep" + i + " { }\n"));
            hub.append(i > 0 ? ", " : "").append("Dep").append(i).append(" d").append(i);
        }
        hub.append(") { }\n}\n");
        files.add(src("Hub.java", hub.toString()));

        // A 650-line service
        files.add(src("Huge.java", "package com.app;\n@Service\npublic class Huge {\n" + "    // line\n".repeat(650) + "}\n"));

        RepoSnapshot snap = new RepoSnapshot(new RepoRef("a", "b", "main"), RepoSnapshot.BuildTool.MAVEN, true, files, 0);
        smells = new RepoAnalyzer(new JavaSourceParser()).analyze(snap).smells();
    }

    private static List<Smell> of(Rule rule) {
        return smells.stream().filter(s -> s.rule() == rule).toList();
    }

    private static List<Smell> of(Rule rule, String className) {
        return of(rule).stream().filter(s -> s.className().equals(className)).toList();
    }

    @Test
    void findsBothCycles() {
        List<Smell> cycles = of(Rule.CIRCULAR_DEPENDENCY);
        assertThat(cycles).hasSize(2).allMatch(s -> s.severity() == Severity.HIGH);
        assertThat(cycles).anySatisfy(s -> {
            assertThat(s.detail()).startsWith("NotificationService → OrderService → NotificationService");
            assertThat(s.related()).containsExactly("com.app.OrderService");
        });
        assertThat(cycles).anySatisfy(s -> {
            assertThat(s.detail()).startsWith("A → B → C → A");
            assertThat(s.detail()).contains("constructor injection can't resolve them");
        });
    }

    @Test
    void fieldInjectionPointsAtTheFirstField() {
        Smell s = of(Rule.FIELD_INJECTION, "OrderService").get(0);
        assertThat(s.detail()).contains("2 dependencies").contains("NotificationService, OrderRepository");
        assertThat(s.line()).isEqualTo(4);
        assertThat(s.snippet()).contains("@Autowired private NotificationService notifications;");
        assertThat(of(Rule.FIELD_INJECTION, "CleanService")).isEmpty();
    }

    @Test
    void transactionalOnPrivateAndFinalOnly() {
        List<Smell> tx = of(Rule.TRANSACTIONAL_IGNORED);
        assertThat(tx).extracting(Smell::detail)
                .anyMatch(d -> d.startsWith("OrderService.refund() is private"))
                .anyMatch(d -> d.startsWith("OrderService.archive() is final"))
                .noneMatch(d -> d.contains("place()"));
    }

    @Test
    void entitiesInTheApiContract() {
        List<String> details = of(Rule.ENTITY_EXPOSED).stream().map(Smell::detail).toList();
        assertThat(details).hasSize(3);
        assertThat(details).anyMatch(d -> d.startsWith("OrderController.all() returns the JPA entity Order"));
        assertThat(details).anyMatch(d -> d.startsWith("OrderController.create() binds Order straight from request body"));
        assertThat(details).anyMatch(d -> d.startsWith("OrderController.submit() binds Order from form fields"));
        assertThat(of(Rule.ENTITY_EXPOSED)).filteredOn(s -> s.detail().contains("submit()"))
                .singleElement().satisfies(s -> assertThat(s.severity()).isEqualTo(Severity.LOW));
    }

    @Test
    void missingValidationOnlyWithoutValid() {
        assertThat(of(Rule.MISSING_VALIDATION)).extracting(Smell::detail)
                .anyMatch(d -> d.startsWith("OrderController.create()"))
                .anyMatch(d -> d.startsWith("OrderController.raw()"))
                .noneMatch(d -> d.startsWith("OrderController.update()"));
    }

    @Test
    void onlyEagerCollectionsAreFlagged() {
        assertThat(of(Rule.EAGER_COLLECTION)).singleElement()
                .satisfies(s -> assertThat(s.detail()).startsWith("Order.lines is @OneToMany(fetch = EAGER)"));
    }

    @Test
    void controllerUsingRepository() {
        assertThat(of(Rule.CONTROLLER_USES_REPOSITORY)).singleElement()
                .satisfies(s -> assertThat(s.related()).containsExactly("com.app.OrderRepository"));
    }

    @Test
    void tooManyDependenciesAndLargeClass() {
        assertThat(of(Rule.TOO_MANY_DEPENDENCIES)).singleElement()
                .satisfies(s -> assertThat(s.className()).isEqualTo("Hub"));
        assertThat(of(Rule.LARGE_CLASS)).singleElement()
                .satisfies(s -> assertThat(s.className()).isEqualTo("Huge"));
    }

    @Test
    void sortedBySeverity() {
        List<Severity> order = smells.stream().map(Smell::severity).toList();
        assertThat(order).isSortedAccordingTo(Enum::compareTo);
    }
}
