package dev.princeraj.springxray.analysis;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.princeraj.springxray.fetch.BuildFile;

/**
 * Which build module each file belongs to, which modules are runnable apps, and which modules each app pulls in.
 * A multi-module repo often holds several apps (mall-admin, mall-portal, mall-demo) with their own security
 * setup, so a rule from one app must not be applied to another app's endpoints.
 */
final class Modules {

    private static final Pattern GRADLE_PROJECT = Pattern.compile("project\\(\\s*(?:path\\s*:\\s*)?['\"]:?([^'\"]+)['\"]");
    private static final Pattern ARTIFACT = Pattern.compile("<artifactId>\\s*([^<\\s]+)\\s*</artifactId>");
    private static final Pattern PARENT_BLOCK = Pattern.compile("(?s)<parent>.*?</parent>");
    private static final Pattern DEPENDENCIES_BLOCK = Pattern.compile("(?s)<dependencies>(.*?)</dependencies>");
    private static final Pattern BUILD_BLOCK = Pattern.compile("(?s)<build>.*?</build>|<dependencyManagement>.*?</dependencyManagement>");

    private final Set<String> apps = new LinkedHashSet<>();
    /** Module root → the module names its build file depends on. */
    private final Map<String, Set<String>> deps = new HashMap<>();
    /** A module's names (folder name and artifactId) → its root. */
    private final Map<String, String> rootByName = new HashMap<>();
    private final Map<String, String> buildText = new HashMap<>();
    private final Map<String, Set<String>> closure = new HashMap<>();

    Modules(List<ParsedType> types, List<BuildFile> buildFiles) {
        for (ParsedType t : types) {
            if (t.annotations().has("SpringBootApplication")) {
                apps.add(rootOf(t.path()));
            }
        }
        for (BuildFile b : buildFiles) {
            String file = b.path().substring(b.path().lastIndexOf('/') + 1);
            if (file.startsWith("settings.gradle")) {
                continue;
            }
            String root = b.path().substring(0, b.path().length() - file.length());
            String forSecurity = file.equals("pom.xml")
                    ? BUILD_BLOCK.matcher(PARENT_BLOCK.matcher(b.content()).replaceFirst("")).replaceAll("")
                    : b.content();
            buildText.merge(root, forSecurity, (a, c) -> a + "\n" + c);
            String folder = folderName(root);
            if (!folder.isEmpty()) {
                rootByName.putIfAbsent(folder, root);
            }
            Set<String> d = deps.computeIfAbsent(root, k -> new LinkedHashSet<>());
            if (file.equals("pom.xml")) {
                String noParent = PARENT_BLOCK.matcher(b.content()).replaceFirst("");
                Matcher own = ARTIFACT.matcher(noParent);
                if (own.find()) {
                    rootByName.putIfAbsent(own.group(1), root);
                }
                String body = BUILD_BLOCK.matcher(noParent).replaceAll("");
                Matcher block = DEPENDENCIES_BLOCK.matcher(body);
                while (block.find()) {
                    Matcher a = ARTIFACT.matcher(block.group(1));
                    while (a.find()) {
                        d.add(a.group(1));
                    }
                }
            } else {
                Matcher m = GRADLE_PROJECT.matcher(b.content());
                while (m.find()) {
                    String p = m.group(1);
                    d.add(p.substring(p.lastIndexOf(':') + 1));
                }
            }
        }
    }

    /** "mall-admin/src/main/java/com/x/A.java" → "mall-admin/"; files outside src/main/java belong to the root "". */
    static String rootOf(String path) {
        if (path == null) {
            return "";
        }
        int i = path.indexOf("src/main/");
        return i < 0 ? "" : path.substring(0, i);
    }

    private static String parentOf(String root) {
        String r = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        int i = r.lastIndexOf('/');
        return i < 0 ? "" : r.substring(0, i + 1);
    }

    private static String folderName(String root) {
        String r = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        return r.substring(r.lastIndexOf('/') + 1);
    }

    boolean multiApp() {
        return apps.size() > 1;
    }

    boolean isApp(String file) {
        return apps.contains(rootOf(file));
    }

    Set<String> apps() {
        return apps;
    }

    /** The module itself plus every module of this repo it depends on, directly or not. */
    Set<String> reach(String root) {
        return closure.computeIfAbsent(root, r -> {
            Set<String> out = new LinkedHashSet<>();
            Deque<String> todo = new ArrayDeque<>(List.of(r));
            while (!todo.isEmpty()) {
                String cur = todo.pop();
                if (!out.add(cur)) {
                    continue;
                }
                for (String name : deps.getOrDefault(cur, Set.of())) {
                    String dep = rootByName.get(name);
                    if (dep != null && !out.contains(dep)) {
                        todo.push(dep);
                    }
                }
            }
            return out;
        });
    }

    /** Whether code in {@code ruleFile} is part of the app that serves code in {@code endpointFile}. */
    boolean sameApp(String ruleFile, String endpointFile) {
        if (!multiApp()) {
            return true;
        }
        String rule = rootOf(ruleFile);
        String endpoint = rootOf(endpointFile);
        if (rule.equals(endpoint)) {
            return true;
        }
        if (apps.contains(rule)) {
            return false;   // another runnable app's own config
        }
        if (!deps.containsKey(endpoint)) {
            return true;    // no build file to tell; a shared module is usually on the classpath
        }
        return reach(endpoint).contains(rule);
    }

    /** False when the build files of the module and everything it pulls in are known and none mentions Spring Security. */
    boolean mayHaveSecurity(String file) {
        if (!multiApp()) {
            return true;
        }
        String root = rootOf(file);
        if (!deps.containsKey(root)) {
            return true;
        }
        Set<String> look = new LinkedHashSet<>();
        for (String r : reach(root)) {
            // A parent build file's dependencies are inherited by the modules under it.
            for (String up = r; ; up = parentOf(up)) {
                look.add(up);
                if (up.isEmpty()) {
                    break;
                }
            }
        }
        for (String r : look) {
            String text = buildText.get(r);
            if (text != null && (text.contains("spring-boot-starter-security") || text.contains("spring-security"))) {
                return true;
            }
        }
        return false;
    }
}
