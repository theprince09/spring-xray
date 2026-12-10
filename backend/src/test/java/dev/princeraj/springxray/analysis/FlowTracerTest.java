package dev.princeraj.springxray.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.fetch.RepoRef;
import dev.princeraj.springxray.fetch.RepoSnapshot;
import dev.princeraj.springxray.fetch.SourceFile;

class FlowTracerTest {

    private static List<Endpoint> endpoints;

    private static SourceFile src(String path, String content) {
        return new SourceFile("src/main/java/com/shop/" + path, content, (int) content.lines().count(), false);
    }

    @BeforeAll
    static void analyze() {
        List<SourceFile> files = List.of(
                src("OrderController.java", """
                        package com.shop;
                        @RestController
                        @RequestMapping("/orders")
                        @RequiredArgsConstructor
                        public class OrderController {
                            private final OrderService orders;

                            @PostMapping
                            public OrderDto checkout(@RequestBody CheckoutRequest req) {
                                var order = orders.placeOrder(req.userId());
                                return OrderDto.from(order);
                            }

                            @GetMapping("/{id}")
                            public Order get(@PathVariable Long id) {
                                return orders.find(id);
                            }

                            @GetMapping("/ping")
                            public String ping() { return "ok"; }
                        }
                        """),
                src("OrderService.java", """
                        package com.shop;
                        @Service
                        public class OrderService {
                            @Autowired private OrderRepository repo;
                            @Autowired private PaymentGateway payments;
                            @Autowired private Notifier notifier;

                            @Transactional
                            public Order placeOrder(Long userId) {
                                Order o = new Order();
                                reserveStock(o);
                                payments.charge(o.total());
                                notifier.orderPlaced(o);
                                return repo.save(o);
                            }

                            public Order find(Long id) {
                                return repo.findById(id).orElseThrow();
                            }

                            private void reserveStock(Order o) {
                                o.lines().forEach(l -> l.reserve());
                            }
                        }
                        """),
                src("Notifier.java", """
                        package com.shop;
                        @Component
                        public class Notifier {
                            private final EmailSender email;
                            public Notifier(EmailSender email) { this.email = email; }
                            public void orderPlaced(Order o) { this.email.send(o.toString()); }
                        }
                        """),
                src("EmailSender.java", "package com.shop;\n@Component\npublic class EmailSender { public void send(String s) { } }\n"),
                src("PaymentGateway.java", "package com.shop;\npublic interface PaymentGateway { void charge(long amount); }\n"),
                src("UpiGateway.java", "package com.shop;\n@Component\npublic class UpiGateway implements PaymentGateway { public void charge(long a) { } }\n"),
                src("CardGateway.java", "package com.shop;\n@Component\npublic class CardGateway implements PaymentGateway { public void charge(long a) { } }\n"),
                src("OrderRepository.java", "package com.shop;\npublic interface OrderRepository extends JpaRepository<Order, Long> { }\n"),
                src("Order.java", """
                        package com.shop;
                        @Entity @Table(name = "orders")
                        public class Order { @Id Long id; public long total() { return 0; } public List<Line> lines() { return null; } }
                        """),
                src("OrderDto.java", "package com.shop;\npublic record OrderDto(Long id) { static OrderDto from(Order o) { return null; } }\n"));

        RepoSnapshot snap = new RepoSnapshot(new RepoRef("a", "shop", "main"), RepoSnapshot.BuildTool.MAVEN, true, files, 0);
        endpoints = new RepoAnalyzer(new JavaSourceParser()).analyze(snap).endpoints();
    }

    private static List<String> flow(String method, String path) {
        Endpoint e = endpoints.stream().filter(x -> x.httpMethod().equals(method) && x.path().equals(path)).findFirst().orElseThrow();
        return e.flow().stream()
                .map(s -> "  ".repeat(s.depth()) + s.className() + (s.method() != null ? "." + s.method() : "")
                        + (s.note() != null ? " [" + s.note() + "]" : ""))
                .toList();
    }

    @Test
    void tracesTheFullCheckoutPath() {
        assertThat(flow("POST", "/orders")).containsExactly(
                "OrderController.checkout",
                "  OrderService.placeOrder",
                "    OrderService.reserveStock [same class]",
                "    CardGateway.charge [1 of 2 implementations]",
                "    UpiGateway.charge [2 of 2 implementations]",
                "    Notifier.orderPlaced",
                "      EmailSender.send",
                "    OrderRepository.save",
                "      Order [table orders]");
    }

    @Test
    void localVarCallsAndSpringDataMethods() {
        assertThat(flow("GET", "/orders/{id}")).containsExactly(
                "OrderController.get",
                "  OrderService.find",
                "    OrderRepository.findById",
                "      Order [table orders]");
    }

    @Test
    void endpointWithNoCallsIsJustTheHandler() {
        assertThat(flow("GET", "/orders/ping")).containsExactly("OrderController.ping");
    }

    @Test
    void entitiesDtosAndLibrariesAreNotSteps() {
        assertThat(flow("POST", "/orders")).noneMatch(s -> s.contains("OrderDto") || s.contains("Order.total"));
    }
}
