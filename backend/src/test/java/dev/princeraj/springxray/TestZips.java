package dev.princeraj.springxray;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds GitHub-style zips (everything under "repo-branch/") in memory for tests. */
public final class TestZips {

    private final String root;
    private final Map<String, String> files = new LinkedHashMap<>();

    private TestZips(String root) {
        this.root = root;
    }

    public static TestZips repo(String root) {
        return new TestZips(root);
    }

    public TestZips file(String path, String content) {
        files.put(path, content);
        return this;
    }

    public byte[] zip() {
        try (ByteArrayOutputStream bos = new ByteArrayOutputStream();
             ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.putNextEntry(new ZipEntry(root + "/"));
            zos.closeEntry();
            for (var e : files.entrySet()) {
                zos.putNextEntry(new ZipEntry(root + "/" + e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            zos.finish();
            return bos.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A tiny but realistic Spring Boot app, reused across tests. */
    public static byte[] miniShop() {
        return repo("mini-shop-main")
                .file("pom.xml", "<project><parent><artifactId>spring-boot-starter-parent</artifactId></parent></project>")
                .file("README.md", "# mini shop")
                .file("src/main/java/com/shop/ShopApplication.java", """
                        package com.shop;
                        @SpringBootApplication
                        public class ShopApplication {}
                        """)
                .file("src/main/java/com/shop/order/OrderController.java", """
                        package com.shop.order;
                        @RestController
                        public class OrderController {
                            private final OrderService service;
                        }
                        """)
                .file("src/main/java/com/shop/order/OrderService.java", "package com.shop.order;\n@Service\nclass OrderService {}\n")
                .file("src/test/java/com/shop/order/OrderControllerTest.java", "package com.shop.order;\nclass OrderControllerTest {}\n")
                .file("frontend/node_modules/x/Junk.java", "class Junk {}")
                .zip();
    }
}
