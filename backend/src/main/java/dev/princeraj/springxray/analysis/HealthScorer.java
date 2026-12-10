package dev.princeraj.springxray.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.princeraj.springxray.analysis.HealthScore.Deduction;

/** Turns smells and security findings into a {@link HealthScore}. Pure arithmetic, no opinions. */
final class HealthScorer {

    private static final Map<Smell.Rule, String> SMELL_LABELS = Map.of(
            Smell.Rule.CIRCULAR_DEPENDENCY, "Circular dependencies",
            Smell.Rule.TRANSACTIONAL_IGNORED, "@Transactional that has no effect",
            Smell.Rule.FIELD_INJECTION, "Field injection",
            Smell.Rule.ENTITY_EXPOSED, "Entities returned straight from controllers",
            Smell.Rule.EAGER_COLLECTION, "Eagerly loaded collections",
            Smell.Rule.TOO_MANY_DEPENDENCIES, "Classes with too many dependencies",
            Smell.Rule.MISSING_VALIDATION, "Request bodies without @Valid",
            Smell.Rule.CONTROLLER_USES_REPOSITORY, "Controllers calling repositories directly",
            Smell.Rule.LARGE_CLASS, "Very large classes");

    private HealthScorer() {
    }

    static HealthScore score(List<Smell> smells, List<SecurityFinding> findings) {
        Map<String, int[]> counts = new LinkedHashMap<>();     // key → [high, medium, low]
        Map<String, String[]> meta = new LinkedHashMap<>();    // key → [category, rule, label]
        for (Smell s : smells) {
            String key = "Code:" + s.rule();
            meta.putIfAbsent(key, new String[] {"Code", s.rule().name(), SMELL_LABELS.getOrDefault(s.rule(), s.rule().name())});
            counts.computeIfAbsent(key, k -> new int[3])[s.severity().ordinal()]++;
        }
        for (SecurityFinding f : findings) {
            String cat = f.rule().category() == SecurityFinding.Category.SECURITY ? "Security" : "Config";
            String key = cat + ":" + f.rule();
            meta.putIfAbsent(key, new String[] {cat, f.rule().name(), f.rule().label()});
            counts.computeIfAbsent(key, k -> new int[3])[f.severity().ordinal()]++;
        }

        List<Deduction> out = new ArrayList<>();
        int code = 0;
        int security = 0;
        for (Map.Entry<String, int[]> e : counts.entrySet()) {
            int[] c = e.getValue();
            int raw = c[0] * HealthScore.HIGH + c[1] * HealthScore.MEDIUM + c[2] * HealthScore.LOW;
            int pts = Math.min(raw, HealthScore.RULE_CAP);
            String[] m = meta.get(e.getKey());
            out.add(new Deduction(m[0], m[1], m[2], c[0], c[1], c[2], pts, raw > pts));
            if (m[0].equals("Code")) {
                code += pts;
            } else {
                security += pts;
            }
        }
        out.sort(Comparator.comparingInt(Deduction::points).reversed().thenComparing(Deduction::label));
        int score = Math.max(0, 100 - code - security);
        return new HealthScore(score, HealthScore.gradeFor(score), code, security, List.copyOf(out));
    }
}
