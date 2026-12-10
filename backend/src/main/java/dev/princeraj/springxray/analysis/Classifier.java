package dev.princeraj.springxray.analysis;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.princeraj.springxray.analysis.ParsedType.TypeKind;
import dev.princeraj.springxray.analysis.ParsedType.TypeRef;

/** Decides each type's {@link ClassKind} from its annotations and supertypes. */
final class Classifier {

    /** Spring Data base interfaces. Extending one makes an interface a repository, no annotation needed. */
    static final Set<String> SPRING_DATA_BASES = Set.of(
            "Repository", "CrudRepository", "ListCrudRepository", "PagingAndSortingRepository",
            "ListPagingAndSortingRepository", "JpaRepository", "JpaSpecificationExecutor", "MongoRepository",
            "ReactiveCrudRepository", "ReactiveMongoRepository", "R2dbcRepository", "ElasticsearchRepository",
            "Neo4jRepository", "CassandraRepository", "KeyValueRepository", "RevisionRepository");

    private static final Set<String> ENTITY = Set.of("Entity", "Document", "MappedSuperclass", "Embeddable", "Table", "Node", "TableName");
    private static final Set<String> MYBATIS_BASES = Set.of("BaseMapper", "MPJBaseMapper", "BaseMapperX", "Mapper");
    private static final Set<String> CONTROLLER = Set.of("RestController", "Controller", "ControllerAdvice", "RestControllerAdvice");
    private static final Set<String> CONFIG = Set.of("Configuration", "AutoConfiguration", "EnableWebSecurity");

    private Classifier() {
    }

    /**
     * A first guess from one type alone, for the live scan view while files are still being parsed.
     * The final graph uses {@link #classify}, which can also follow repository hierarchies across files.
     */
    static ClassKind quickKind(ParsedType t) {
        ClassKind k = byAnnotation(t);
        if (k == ClassKind.OTHER && t.typeKind() == TypeKind.INTERFACE
                && t.extendedTypes().stream().anyMatch(r -> SPRING_DATA_BASES.contains(simple(r.name())))) {
            return ClassKind.REPOSITORY;
        }
        return k;
    }

    private static String simple(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    static Map<String, ClassKind> classify(List<ParsedType> types, TypeResolver resolver) {
        Map<String, ClassKind> kinds = new HashMap<>();
        for (ParsedType t : types) {
            ClassKind k = byAnnotation(t);
            // A class with request mappings but no stereotype is registered some other way (a custom
            // HandlerMapping, a @Bean); it still serves HTTP. Interfaces with mappings are clients or API contracts.
            if (k == ClassKind.OTHER && t.typeKind() == TypeKind.CLASS
                    && t.methods().stream().anyMatch(ParsedType.MethodInfo::isMapping)
                    && (t.has("ResponseBody") || t.simpleName().endsWith("Controller") || t.has("RequestMapping"))) {
                k = ClassKind.CONTROLLER;
            }
            kinds.put(t.fqn(), k);
        }
        // MyBatis mappers are the data layer too: @Mapper from MyBatis (not MapStruct's), MyBatis-Plus BaseMapper,
        // or any interface in a package listed in @MapperScan.
        List<String> scanned = new java.util.ArrayList<>();
        for (ParsedType t : types) {
            scanned.addAll(t.annotations().all("MapperScan", "value", "basePackages"));
        }
        for (ParsedType t : types) {
            if (kinds.get(t.fqn()) != ClassKind.OTHER || t.typeKind() != TypeKind.INTERFACE) {
                continue;
            }
            boolean ibatisMapper = t.has("Mapper") && t.imports().stream().anyMatch(i -> i.startsWith("org.apache.ibatis"));
            boolean plus = t.extendedTypes().stream().anyMatch(r -> MYBATIS_BASES.contains(simple(r.name())));
            boolean inScan = scanned.stream().anyMatch(p -> {
                String pkg = p.replace(".**", "").replace("*", "");
                return !pkg.isBlank() && (t.packageName().equals(pkg) || t.packageName().startsWith(pkg + "."));
            });
            if (ibatisMapper || plus || inScan) {
                kinds.put(t.fqn(), ClassKind.REPOSITORY);
            }
        }
        // Repositories can extend other repo interfaces (e.g. BaseRepository<T> extends JpaRepository<T, Long>).
        // Propagate until nothing changes; depth is tiny in practice.
        boolean changed = true;
        while (changed) {
            changed = false;
            for (ParsedType t : types) {
                if (kinds.get(t.fqn()) == ClassKind.OTHER && t.typeKind() == TypeKind.INTERFACE
                        && extendsRepository(t, resolver, kinds)) {
                    kinds.put(t.fqn(), ClassKind.REPOSITORY);
                    changed = true;
                }
            }
        }
        return kinds;
    }

    private static final Set<String> WEB_PKG = Set.of(
            "controller", "controllers", "api", "web", "rest", "resource", "resources", "endpoint", "endpoints",
            "servlet", "servlets", "ui", "menu", "menus", "cli", "view", "views", "gui", "handler", "handlers");
    private static final Set<String> SERVICE_PKG = Set.of(
            "service", "services", "business", "usecase", "usecases", "logic", "manager", "managers", "core");
    private static final Set<String> DATA_PKG = Set.of(
            "repository", "repositories", "repo", "dao", "daos", "persistence", "store", "storage", "db", "database");
    private static final Set<String> MODEL_PKG = Set.of(
            "model", "models", "entity", "entities", "domain", "bean", "beans", "pojo", "pojos");

    /**
     * For code without Spring annotations: guess each class's layer from its class name, then its package.
     * Only fills in classes still marked OTHER, and returns which ones were guessed so the UI can say so.
     */
    static Set<String> inferByConvention(List<ParsedType> types, Map<String, ClassKind> kinds) {
        Set<String> inferred = new java.util.HashSet<>();
        for (ParsedType t : types) {
            if (kinds.get(t.fqn()) != ClassKind.OTHER || t.typeKind() == TypeKind.ANNOTATION) {
                continue;
            }
            ClassKind guess = byName(t.simpleName());
            if (guess == null) {
                guess = byPackage(t.packageName());
            }
            if (guess == null && t.hasMain()) {
                guess = ClassKind.APPLICATION;
            }
            if (guess != null) {
                kinds.put(t.fqn(), guess);
                inferred.add(t.fqn());
            }
        }
        return inferred;
    }

    private static ClassKind byName(String n) {
        if (n.endsWith("Controller") || n.endsWith("Resource") || n.endsWith("Servlet") || n.endsWith("Endpoint")
                || n.endsWith("Menu")) {
            return ClassKind.CONTROLLER;
        }
        if (n.endsWith("Service") || n.endsWith("ServiceImpl") || n.endsWith("Manager") || n.endsWith("Facade")) {
            return ClassKind.SERVICE;
        }
        if (n.endsWith("Repository") || n.endsWith("Dao") || n.endsWith("DAO") || n.endsWith("RepositoryImpl")) {
            return ClassKind.REPOSITORY;
        }
        return null;
    }

    /** Looks at the last two package segments, innermost first: com.acme.order.service → service. */
    private static ClassKind byPackage(String pkg) {
        if (pkg.isEmpty()) {
            return null;
        }
        String[] seg = pkg.toLowerCase(java.util.Locale.ROOT).split("\\.");
        for (int i = seg.length - 1; i >= Math.max(0, seg.length - 2); i--) {
            String s = seg[i];
            if (WEB_PKG.contains(s)) {
                return ClassKind.CONTROLLER;
            }
            if (SERVICE_PKG.contains(s)) {
                return ClassKind.SERVICE;
            }
            if (DATA_PKG.contains(s)) {
                return ClassKind.REPOSITORY;
            }
            if (MODEL_PKG.contains(s)) {
                return ClassKind.ENTITY;
            }
        }
        return null;
    }

    private static ClassKind byAnnotation(ParsedType t) {
        ParsedType.Annotations a = t.annotations();
        if (a.has("SpringBootApplication")) {
            return ClassKind.APPLICATION;
        }
        if (a.hasAny(CONTROLLER)) {
            return ClassKind.CONTROLLER;
        }
        if (a.has("Service")) {
            return ClassKind.SERVICE;
        }
        if (a.has("Repository")) {
            return ClassKind.REPOSITORY;
        }
        if (a.hasAny(ENTITY)) {
            return ClassKind.ENTITY;
        }
        if (a.hasAny(CONFIG)) {
            return ClassKind.CONFIG;
        }
        if (a.has("Component")) {
            return ClassKind.COMPONENT;
        }
        if (t.typeKind() == TypeKind.INTERFACE
                && t.extendedTypes().stream().anyMatch(r -> SPRING_DATA_BASES.contains(r.simpleName()))) {
            return ClassKind.REPOSITORY;
        }
        return ClassKind.OTHER;
    }

    private static boolean extendsRepository(ParsedType t, TypeResolver resolver, Map<String, ClassKind> kinds) {
        for (TypeRef r : t.extendedTypes()) {
            ParsedType parent = resolver.resolve(r.name(), t);
            if (parent != null && kinds.get(parent.fqn()) == ClassKind.REPOSITORY) {
                return true;
            }
        }
        return false;
    }
}
