package dev.princeraj.springxray.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.princeraj.springxray.analysis.Smell.Severity;

class HealthScorerTest {

    private static Smell smell(Smell.Rule rule, Severity sev) {
        return new Smell(rule, sev, "t", "d", "f", "c", "C", "C.java", 1, List.of(), 1, "");
    }

    private static SecurityFinding finding(SecurityFinding.Rule rule, Severity sev) {
        return new SecurityFinding(rule, sev, "t", "d", "f", "x", 1, null, null);
    }

    @Test
    void cleanRepoScoresAHundred() {
        HealthScore h = HealthScorer.score(List.of(), List.of());
        assertThat(h.score()).isEqualTo(100);
        assertThat(h.grade()).isEqualTo("A");
        assertThat(h.deductions()).isEmpty();
    }

    @Test
    void pointsFollowSeverityAndOneRuleIsCapped() {
        List<Smell> smells = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            smells.add(smell(Smell.Rule.FIELD_INJECTION, Severity.LOW));       // 30 × 1 → capped at 16
        }
        smells.add(smell(Smell.Rule.CIRCULAR_DEPENDENCY, Severity.HIGH));     // 8
        List<SecurityFinding> findings = List.of(
                finding(SecurityFinding.Rule.DDL_AUTO, Severity.MEDIUM),         // 3
                finding(SecurityFinding.Rule.CSRF_DISABLED, Severity.LOW));      // 1

        HealthScore h = HealthScorer.score(smells, findings);

        assertThat(h.codePoints()).isEqualTo(24);
        assertThat(h.securityPoints()).isEqualTo(4);
        assertThat(h.score()).isEqualTo(72);
        assertThat(h.grade()).isEqualTo("C");
        assertThat(h.deductions().get(0)).satisfies(d -> {
            assertThat(d.label()).isEqualTo("Field injection");
            assertThat(d.low()).isEqualTo(30);
            assertThat(d.points()).isEqualTo(16);
            assertThat(d.capped()).isTrue();
        });
        assertThat(h.deductions()).extracting(HealthScore.Deduction::category).contains("Code", "Config", "Security");
    }

    @Test
    void gradesHaveFixedBoundaries() {
        assertThat(HealthScore.gradeFor(90)).isEqualTo("A");
        assertThat(HealthScore.gradeFor(89)).isEqualTo("B");
        assertThat(HealthScore.gradeFor(70)).isEqualTo("C");
        assertThat(HealthScore.gradeFor(60)).isEqualTo("D");
        assertThat(HealthScore.gradeFor(59)).isEqualTo("F");
        assertThat(HealthScore.gradeFor(0)).isEqualTo("F");
    }
}
