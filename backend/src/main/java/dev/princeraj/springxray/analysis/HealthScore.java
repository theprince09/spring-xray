package dev.princeraj.springxray.analysis;

import java.util.List;

/**
 * One number for "how healthy is this codebase", with every point it lost accounted for.
 *
 * Formula: start at 100. Each finding costs points by severity (High 8, Medium 3, Low 1),
 * and one rule can cost at most 16 points in total, so a single pattern repeated across a big
 * repo can't sink the score on its own. Grade: A 90+, B 80+, C 70+, D 60+, F below 60.
 */
public record HealthScore(int score, String grade, int codePoints, int securityPoints, List<Deduction> deductions) {

    public static final int HIGH = 8;
    public static final int MEDIUM = 3;
    public static final int LOW = 1;
    public static final int RULE_CAP = 16;

    /** Points lost to one rule. {@code category} is Code, Security or Config. */
    public record Deduction(String category, String rule, String label, int high, int medium, int low, int points,
            boolean capped) {
    }

    public static String gradeFor(int score) {
        return score >= 90 ? "A" : score >= 80 ? "B" : score >= 70 ? "C" : score >= 60 ? "D" : "F";
    }
}
