package dev.princeraj.springxray.web;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

/**
 * Sliding-window limiter per key (client IP): at most {@code limit} hits in any {@code window}.
 * In memory on purpose: one instance on Render, and a restart forgiving everyone is fine.
 */
public class RateLimiter {

    private final int limit;
    private final Duration window;
    private final Clock clock;
    private final Cache<String, Deque<Long>> hits;

    public RateLimiter(int limit, Duration window, Clock clock) {
        this.limit = limit;
        this.window = window;
        this.clock = clock;
        this.hits = Caffeine.newBuilder()
                .expireAfterAccess(window)
                .maximumSize(50_000)
                .build();
    }

    /** Records a hit, or returns how long to wait if the key is over its limit. */
    public Optional<Duration> tryAcquire(String key) {
        long now = clock.millis();
        Deque<Long> q = hits.get(key, k -> new ArrayDeque<>());
        synchronized (q) {
            long cutoff = now - window.toMillis();
            while (!q.isEmpty() && q.peekFirst() <= cutoff) {
                q.pollFirst();
            }
            if (q.size() >= limit) {
                long waitMs = q.peekFirst() + window.toMillis() - now;
                return Optional.of(Duration.ofMillis(Math.max(1000, waitMs)));
            }
            q.addLast(now);
            return Optional.empty();
        }
    }
}
