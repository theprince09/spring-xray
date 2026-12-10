package dev.princeraj.springxray.cache;

import java.time.Instant;

/** A line in the "recently analyzed" list on the landing page. */
public record RecentRepo(
        String owner,
        String name,
        String branch,
        int controllers,
        int entities,
        int endpoints,
        int smells,
        String grade,      // health grade A–F, null for rows cached before scores existed
        int score,
        Instant analyzedAt) {
}
