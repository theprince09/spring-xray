package dev.princeraj.springxray.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

class RateLimiterTest {

    /** A clock the test can move forward. */
    static class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-09T10:00:00Z");

        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Test
    void slidingWindow() {
        TestClock clock = new TestClock();
        RateLimiter rl = new RateLimiter(3, Duration.ofMinutes(10), clock);

        assertThat(rl.tryAcquire("ip")).isEmpty();
        clock.now = clock.now.plusSeconds(60);
        assertThat(rl.tryAcquire("ip")).isEmpty();
        assertThat(rl.tryAcquire("ip")).isEmpty();
        assertThat(rl.tryAcquire("ip")).hasValueSatisfying(wait -> assertThat(wait).isEqualTo(Duration.ofMinutes(9)));
        assertThat(rl.tryAcquire("other")).isEmpty();

        clock.now = clock.now.plus(Duration.ofMinutes(9)); // the first hit leaves the window
        assertThat(rl.tryAcquire("ip")).isEmpty();
        assertThat(rl.tryAcquire("ip")).isPresent();
    }
}
