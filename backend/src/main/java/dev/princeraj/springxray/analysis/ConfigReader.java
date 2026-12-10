package dev.princeraj.springxray.analysis;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import dev.princeraj.springxray.fetch.ConfigFile;

/**
 * Flattens Spring config files into key/value/line triples, the way Spring itself reads them:
 * "spring.jpa.hibernate.ddl-auto" whether it was written nested in YAML or flat in .properties.
 *
 * YAML is only composed into a node tree, never constructed into objects, so a hostile file can't
 * instantiate anything; aliases and document size are capped too.
 */
final class ConfigReader {

    /** One setting. {@code profile} is null for the default profile. */
    record Prop(String file, String profile, String key, String value, int line) {

        /** Relaxed-binding form: lower case, no dashes or underscores, so ddl-auto == ddlAuto == ddl_auto. */
        String norm() {
            return normalize(key);
        }

        boolean is(String springKey) {
            return norm().equals(normalize(springKey));
        }

        /** The last segment of the key, e.g. "password" for spring.datasource.password. */
        String leaf() {
            String n = key.replaceAll("\\[\\d+]$", "");
            return n.substring(n.lastIndexOf('.') + 1);
        }
    }

    private static final Pattern PROFILE_IN_NAME = Pattern.compile("(?:application|bootstrap)-([A-Za-z0-9_.-]+)\\.(?:yml|yaml|properties)");

    private ConfigReader() {
    }

    static String normalize(String key) {
        return key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
    }

    static List<Prop> read(ConfigFile f) {
        String name = f.fileName();
        if (f.isEnvFile()) {
            return readEnv(f);
        }
        Matcher m = PROFILE_IN_NAME.matcher(name);
        String profile = m.matches() ? m.group(1) : null;
        if (name.endsWith(".properties")) {
            return readProperties(f, profile);
        }
        return readYaml(f, profile);
    }

    // ---- .properties -------------------------------------------------------------------------

    private static List<Prop> readProperties(ConfigFile f, String profile) {
        List<Prop> out = new ArrayList<>();
        String[] lines = f.content().split("\r?\n", -1);
        String docProfile = profile;
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            String line = raw.strip();
            if (line.equals("#---") || line.equals("!---")) {      // Spring Boot multi-document .properties
                docProfile = profile;
                continue;
            }
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            int start = i;
            StringBuilder full = new StringBuilder(line);
            while (full.toString().endsWith("\\") && i + 1 < lines.length) {    // continuation lines
                full.setLength(full.length() - 1);
                full.append(lines[++i].strip());
            }
            String text = full.toString();
            int sep = separator(text);
            String key = (sep < 0 ? text : text.substring(0, sep)).strip();
            String value = sep < 0 ? "" : text.substring(sep + 1).strip();
            if (key.isEmpty()) {
                continue;
            }
            Prop p = new Prop(f.path(), docProfile, key, value, start + 1);
            if (p.is("spring.config.activate.on-profile") || p.is("spring.profiles")) {
                docProfile = value;
            }
            out.add(p);
        }
        return out;
    }

    private static int separator(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '=' || c == ':') {
                return i;
            }
        }
        return -1;
    }

    // ---- .env --------------------------------------------------------------------------------

    private static List<Prop> readEnv(ConfigFile f) {
        List<Prop> out = new ArrayList<>();
        String[] lines = f.content().split("\r?\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.startsWith("export ")) {
                line = line.substring(7).strip();
            }
            int eq = line.indexOf('=');
            if (line.isEmpty() || line.startsWith("#") || eq <= 0) {
                continue;
            }
            out.add(new Prop(f.path(), null, line.substring(0, eq).strip(), line.substring(eq + 1).strip(), i + 1));
        }
        return out;
    }

    // ---- YAML --------------------------------------------------------------------------------

    private static List<Prop> readYaml(ConfigFile f, String profile) {
        LoaderOptions opts = new LoaderOptions();
        opts.setMaxAliasesForCollections(20);
        opts.setAllowRecursiveKeys(false);
        opts.setCodePointLimit(400_000);
        opts.setNestingDepthLimit(40);
        List<Prop> out = new ArrayList<>();
        try {
            for (Node doc : new Yaml(opts).composeAll(new StringReader(f.content()))) {
                List<Prop> props = new ArrayList<>();
                flatten(f.path(), "", doc, props);
                String docProfile = profile;
                for (Prop p : props) {
                    if (p.is("spring.config.activate.on-profile") || p.is("spring.profiles")) {
                        docProfile = p.value();
                    }
                }
                for (Prop p : props) {
                    out.add(new Prop(p.file(), docProfile, p.key(), p.value(), p.line()));
                }
            }
        } catch (RuntimeException e) {
            // A broken or exotic YAML file: keep whatever we flattened before the error, skip the rest.
        }
        return out;
    }

    private static void flatten(String file, String prefix, Node node, List<Prop> out) {
        if (node instanceof MappingNode map) {
            for (NodeTuple t : map.getValue()) {
                if (!(t.getKeyNode() instanceof ScalarNode k)) {
                    continue;
                }
                String key = prefix.isEmpty() ? k.getValue() : prefix + "." + k.getValue();
                Node v = t.getValueNode();
                if (v instanceof ScalarNode s) {
                    out.add(new Prop(file, null, key, s.getValue(), k.getStartMark().getLine() + 1));
                } else if (v instanceof SequenceNode seq && seq.getValue().stream().allMatch(ScalarNode.class::isInstance)) {
                    // "include: [health, info]" and "include:\n  - '*'" both read as "health,info" / "*".
                    String joined = String.join(",", seq.getValue().stream().map(n -> ((ScalarNode) n).getValue()).toList());
                    out.add(new Prop(file, null, key, joined, k.getStartMark().getLine() + 1));
                } else {
                    flatten(file, key, v, out);
                }
            }
        } else if (node instanceof SequenceNode seq) {
            for (int i = 0; i < seq.getValue().size(); i++) {
                flatten(file, prefix + "[" + i + "]", seq.getValue().get(i), out);
            }
        }
    }
}
