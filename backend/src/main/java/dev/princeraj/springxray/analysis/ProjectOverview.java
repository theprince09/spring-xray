package dev.princeraj.springxray.analysis;

import java.util.List;

/**
 * The "Start here" facts about a repo: what it is, how it starts, how it is secured and where its data lives.
 * Every field comes from the build file, the config files or the parsed code; a field we can't find is null
 * (or empty) rather than guessed.
 */
public record ProjectOverview(
        String name,                 // spring.application.name, else the build file's artifactId / project name
        String nameSource,           // where the name came from, e.g. "spring.application.name"
        String description,          // <description> in the pom, if any
        String springBootVersion,
        String javaVersion,
        List<String> stack,          // e.g. "Spring MVC", "Spring Data JPA", "Spring Security", "Flyway"
        Entry entry,
        String port,                 // server.port, or "8080 (default)"
        String contextPath,          // server.servlet.context-path, or null
        List<String> profiles,       // profiles that have their own config
        String activeProfile,        // spring.profiles.active in the default config, or null
        List<Hook> startupHooks,     // code that runs at startup or on a schedule
        List<DataStore> dataStores,
        List<String> schemaManagement,
        Auth auth,
        int migrationFiles,
        List<App> apps,
        List<String> generatedApis,
        int functionalRoutes) {      // GET("/x") style routes in RouterFunction beans, which the Endpoints list doesn't cover // "OwnerRestController implements OwnersApi": routes come from code generated at build time             // every @SpringBootApplication when the repo holds more than one; else empty

    /** One runnable app in a multi-module repo: its module folder, spring.application.name and server.port. */
    public record App(String className, String file, int line, String module, String name, String port) {
    }

    /** The class with main(), usually the @SpringBootApplication one. */
    public record Entry(String className, String file, int line, boolean springBootApplication) {
    }

    /** Something that runs without a request: a runner, a scheduled method, a startup listener. */
    public record Hook(String kind, String className, String method, String file, int line) {
    }

    /**
     * Where the app keeps data, per profile. {@code target} is host/port/database with any user name and
     * password removed, or "from the environment variable X" when the config only names a variable.
     */
    public record DataStore(String kind, String profile, String target, String file, int line) {
    }

    /** How callers prove who they are, in plain words, plus the roles the code checks for. */
    public record Auth(List<String> styles, List<String> roles) {
    }
}
