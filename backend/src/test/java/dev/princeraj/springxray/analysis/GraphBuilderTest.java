package dev.princeraj.springxray.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.analysis.ArchitectureGraph.Edge;
import dev.princeraj.springxray.analysis.ArchitectureGraph.EdgeType;
import dev.princeraj.springxray.analysis.ArchitectureGraph.Node;
import dev.princeraj.springxray.analysis.ParsedType.Via;
import dev.princeraj.springxray.fetch.RepoRef;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;

/** A small shop app that exercises every way Spring code wires itself together. */
class GraphBuilderTest {

    private static final String B = "src/main/java/com/shop/";
    private static ArchitectureGraph graph;
    private static Map<String, Node> nodes;

    private static SourceFile src(String path, String content) {
        return new SourceFile(B + path, content, (int) content.lines().count(), false);
    }

    @BeforeAll
    static void build() {
        List<SourceFile> files = new ArrayList<>(List.of(
                src("ShopApplication.java", """
                        package com.shop;
                        import org.springframework.boot.autoconfigure.SpringBootApplication;
                        @SpringBootApplication
                        public class ShopApplication { }
                        """),
                // Entities: inheritance chain through a @MappedSuperclass
                src("model/BaseEntity.java", """
                        package com.shop.model;
                        @jakarta.persistence.MappedSuperclass
                        public class BaseEntity { protected Long id; }
                        """),
                src("model/Product.java", """
                        package com.shop.model;
                        import jakarta.persistence.*;
                        @Entity
                        public class Product extends BaseEntity { private String name; }
                        """),
                src("model/Order.java", """
                        package com.shop.model;
                        @Entity @Table(name = "orders")
                        public class Order extends BaseEntity { }
                        """),
                // Repositories: Spring Data with no annotation, and a custom generic base
                src("repo/OrderRepository.java", """
                        package com.shop.repo;
                        import com.shop.model.Order;
                        import org.springframework.data.jpa.repository.JpaRepository;
                        public interface OrderRepository extends JpaRepository<Order, Long> { }
                        """),
                src("repo/BaseRepository.java", """
                        package com.shop.repo;
                        @NoRepositoryBean
                        public interface BaseRepository<T> extends org.springframework.data.repository.Repository<T, Long> { }
                        """),
                src("repo/ProductRepository.java", """
                        package com.shop.repo;
                        import com.shop.model.*;
                        public interface ProductRepository extends BaseRepository<Product> { }
                        """),
                // Services: field injection, Lombok constructor, list of strategy beans
                src("service/OrderService.java", """
                        package com.shop.service;
                        import com.shop.repo.OrderRepository;
                        import com.shop.payment.PaymentGateway;
                        import java.util.List;
                        @Service
                        public class OrderService {
                            @Autowired private OrderRepository orders;
                            @Autowired private List<PaymentGateway> gateways;
                            @Value("${shop.currency}") private String currency;
                            private static final int MAX = 5;
                        }
                        """),
                src("service/CatalogService.java", """
                        package com.shop.service;
                        import com.shop.repo.ProductRepository;
                        import com.shop.mapper.ProductMapper;
                        @Service
                        @RequiredArgsConstructor
                        public class CatalogService {
                            private final ProductRepository products;
                            private final ProductMapper mapper;
                            private final java.time.Clock clock = java.time.Clock.systemUTC();
                            private int cacheHits;
                        }
                        """),
                src("payment/PaymentGateway.java", "package com.shop.payment;\npublic interface PaymentGateway { }\n"),
                src("payment/UpiGateway.java", """
                        package com.shop.payment;
                        @Component
                        public class UpiGateway implements PaymentGateway { }
                        """),
                src("payment/CardGateway.java", """
                        package com.shop.payment;
                        @Component
                        public class CardGateway implements PaymentGateway { }
                        """),
                // Two classes with the same simple name: the import must decide
                src("mapper/ProductMapper.java", "package com.shop.mapper;\n@Component\npublic class ProductMapper { }\n"),
                src("legacy/ProductMapper.java", "package com.shop.legacy;\npublic class ProductMapper { }\n"),
                // Controller: single constructor, no @Autowired needed
                src("web/OrderController.java", """
                        package com.shop.web;
                        import com.shop.service.*;
                        import org.springframework.web.bind.annotation.*;
                        @RestController
                        @RequestMapping("/api/orders")
                        public class OrderController {
                            private final OrderService orderService;
                            private final CatalogService catalog;
                            public OrderController(OrderService orderService, CatalogService catalog) {
                                this.orderService = orderService;
                                this.catalog = catalog;
                            }
                        }
                        """),
                src("web/OrderDto.java", "package com.shop.web;\npublic record OrderDto(Long id, String status) { }\n"),
                src("config/AppConfig.java", """
                        package com.shop.config;
                        @Configuration
                        public class AppConfig {
                            @Autowired
                            public void setGateway(com.shop.payment.PaymentGateway gateway) { }
                        }
                        """),
                src("package-info.java", "package com.shop;\n"),
                src("broken/Broken.java", "package com.shop.broken; public class Broken { void x( { }")));

        RepoSnapshot snap = new RepoSnapshot(new RepoRef("acme", "shop", "main"),
                RepoSnapshot.BuildTool.MAVEN, true, files, 0);
        graph = new RepoAnalyzer(new JavaSourceParser()).analyze(snap).graph();
        nodes = graph.nodes().stream().collect(Collectors.toMap(Node::name, n -> n, (a, b) -> a));
    }

    private static ClassKind kind(String fqn) {
        return graph.nodes().stream().filter(n -> n.id().equals(fqn)).findFirst().orElseThrow().kind();
    }

    private static boolean edge(String from, String to, EdgeType type) {
        return graph.edges().stream().anyMatch(e -> e.from().equals(from) && e.to().equals(to) && e.type() == type);
    }

    private static Via via(String from, String to) {
        return graph.edges().stream()
                .filter(e -> e.from().equals(from) && e.to().equals(to) && e.type() == EdgeType.INJECTS)
                .map(Edge::via).findFirst().orElse(null);
    }

    @Test
    void springProjectStaysInSpringMode() {
        assertThat(graph.mode()).isEqualTo(ArchitectureGraph.Mode.SPRING);
        assertThat(graph.nodes()).noneMatch(Node::inferred);
        assertThat(graph.edges()).noneMatch(e -> e.type() == EdgeType.USES);
    }

    @Test
    void classifiesEveryLayer() {
        assertThat(kind("com.shop.ShopApplication")).isEqualTo(ClassKind.APPLICATION);
        assertThat(kind("com.shop.web.OrderController")).isEqualTo(ClassKind.CONTROLLER);
        assertThat(kind("com.shop.service.OrderService")).isEqualTo(ClassKind.SERVICE);
        assertThat(kind("com.shop.payment.UpiGateway")).isEqualTo(ClassKind.COMPONENT);
        assertThat(kind("com.shop.config.AppConfig")).isEqualTo(ClassKind.CONFIG);
        assertThat(kind("com.shop.model.Order")).isEqualTo(ClassKind.ENTITY);
        assertThat(kind("com.shop.model.BaseEntity")).isEqualTo(ClassKind.ENTITY);
        assertThat(kind("com.shop.web.OrderDto")).isEqualTo(ClassKind.OTHER);
    }

    @Test
    void springDataInterfacesAreRepositoriesWithoutAnnotation() {
        assertThat(kind("com.shop.repo.OrderRepository")).isEqualTo(ClassKind.REPOSITORY);
        assertThat(kind("com.shop.repo.BaseRepository")).isEqualTo(ClassKind.REPOSITORY);
        assertThat(kind("com.shop.repo.ProductRepository")).isEqualTo(ClassKind.REPOSITORY);
    }

    @Test
    void constructorInjectionWithoutAutowired() {
        assertThat(via("com.shop.web.OrderController", "com.shop.service.OrderService")).isEqualTo(Via.CONSTRUCTOR);
        assertThat(via("com.shop.web.OrderController", "com.shop.service.CatalogService")).isEqualTo(Via.CONSTRUCTOR);
    }

    @Test
    void fieldInjectionIsMarkedAsField() {
        assertThat(via("com.shop.service.OrderService", "com.shop.repo.OrderRepository")).isEqualTo(Via.FIELD);
    }

    @Test
    void listOfBeansPointsAtTheInterface() {
        assertThat(via("com.shop.service.OrderService", "com.shop.payment.PaymentGateway")).isEqualTo(Via.FIELD);
        assertThat(edge("com.shop.payment.UpiGateway", "com.shop.payment.PaymentGateway", EdgeType.IMPLEMENTS)).isTrue();
        assertThat(edge("com.shop.payment.CardGateway", "com.shop.payment.PaymentGateway", EdgeType.IMPLEMENTS)).isTrue();
    }

    @Test
    void lombokRequiredArgsConstructorUsesFinalFieldsWithoutInitializer() {
        assertThat(via("com.shop.service.CatalogService", "com.shop.repo.ProductRepository")).isEqualTo(Via.CONSTRUCTOR);
        long deps = graph.edges().stream()
                .filter(e -> e.from().equals("com.shop.service.CatalogService") && e.type() == EdgeType.INJECTS)
                .count();
        assertThat(deps).isEqualTo(2); // products + mapper; not clock (initialized), not cacheHits (not final)
    }

    @Test
    void importDecidesBetweenSameNamedClasses() {
        assertThat(edge("com.shop.service.CatalogService", "com.shop.mapper.ProductMapper", EdgeType.INJECTS)).isTrue();
        assertThat(edge("com.shop.service.CatalogService", "com.shop.legacy.ProductMapper", EdgeType.INJECTS)).isFalse();
    }

    @Test
    void setterInjectionWithQualifiedType() {
        assertThat(via("com.shop.config.AppConfig", "com.shop.payment.PaymentGateway")).isEqualTo(Via.SETTER);
    }

    @Test
    void repositoriesManageTheirEntities() {
        assertThat(edge("com.shop.repo.OrderRepository", "com.shop.model.Order", EdgeType.MANAGES)).isTrue();
        // through a custom base repository and a wildcard import
        assertThat(edge("com.shop.repo.ProductRepository", "com.shop.model.Product", EdgeType.MANAGES)).isTrue();
    }

    @Test
    void entityInheritanceIsKept() {
        assertThat(edge("com.shop.model.Product", "com.shop.model.BaseEntity", EdgeType.EXTENDS)).isTrue();
        assertThat(edge("com.shop.repo.ProductRepository", "com.shop.repo.BaseRepository", EdgeType.EXTENDS)).isTrue();
    }

    @Test
    void noEdgesToJdkOrLibraryTypes() {
        assertThat(graph.edges()).allSatisfy(e -> {
            assertThat(graph.nodes()).anyMatch(n -> n.id().equals(e.from()));
            assertThat(graph.nodes()).anyMatch(n -> n.id().equals(e.to()));
        });
        // @Value String and static constants never become edges
        assertThat(graph.edges().stream().filter(e -> e.from().equals("com.shop.service.OrderService"))).hasSize(2);
    }

    @Test
    void brokenFilesAreReportedNotFatal() {
        assertThat(graph.unparsedFiles()).containsExactly(B + "broken/Broken.java");
        assertThat(nodes).doesNotContainKey("package-info");
    }

    @Test
    void countsKinds() {
        assertThat(graph.kindCounts().get(ClassKind.REPOSITORY)).isEqualTo(3);
        assertThat(graph.kindCounts().get(ClassKind.ENTITY)).isEqualTo(3);
        assertThat(graph.kindCounts().get(ClassKind.COMPONENT)).isEqualTo(3);
    }
}
