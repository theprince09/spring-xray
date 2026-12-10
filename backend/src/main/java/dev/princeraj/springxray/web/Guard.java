package dev.princeraj.springxray.web;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import dev.princeraj.springxray.config.OpsProperties;
import dev.princeraj.springxray.error.RateLimitedException;
import dev.princeraj.springxray.error.ServerBusyException;
import jakarta.servlet.http.HttpServletRequest;

/** Abuse protection: per-IP rate limits and a cap on analyses running at the same time. */
@Component
public class Guard {

    private static final Duration BUSY_WAIT = Duration.ofSeconds(20);

    private final RateLimiter analyses;
    private final RateLimiter explains;
    private final Semaphore running;
    private final boolean trustForwardedFor;

    public Guard(OpsProperties.Rate rate) {
        this.analyses = new RateLimiter(rate.analysesPerWindow(), rate.window(), Clock.systemUTC());
        this.explains = new RateLimiter(rate.explainsPerWindow(), rate.window(), Clock.systemUTC());
        this.running = new Semaphore(Math.max(1, rate.maxConcurrentAnalyses()), true);
        this.trustForwardedFor = rate.trustForwardedFor();
    }

    public void checkAnalysisQuota(HttpServletRequest req) {
        checkAnalysisQuota(clientIp(req));
    }

    /** For work that outlives the request (the streaming endpoint): read the IP first, check later. */
    public void checkAnalysisQuota(String ip) {
        analyses.tryAcquire(ip).ifPresent(wait -> {
            throw new RateLimitedException("You've run a lot of analyses in a short time. Try again in "
                    + minutes(wait) + ". Repos analyzed before still open instantly.", wait);
        });
    }

    public void checkExplainQuota(HttpServletRequest req) {
        explains.tryAcquire(clientIp(req)).ifPresent(wait -> {
            throw new RateLimitedException("That's a lot of AI explanations in a short time. Try again in "
                    + minutes(wait) + ".", wait);
        });
    }

    /** Runs heavy work once a slot is free; a 512 MB instance can only parse a couple of big repos at once. */
    public <T> T withAnalysisSlot(java.util.function.Supplier<T> work) {
        boolean acquired;
        try {
            acquired = running.tryAcquire(BUSY_WAIT.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServerBusyException();
        }
        if (!acquired) {
            throw new ServerBusyException();
        }
        try {
            return work.get();
        } finally {
            running.release();
        }
    }

    /** Behind Render's proxy the caller is the first X-Forwarded-For entry; otherwise the socket address. */
    public String clientIp(HttpServletRequest req) {
        if (trustForwardedFor) {
            String xff = req.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                return xff.split(",")[0].trim();
            }
        }
        return req.getRemoteAddr();
    }

    private static String minutes(Duration d) {
        long m = Math.max(1, (d.toSeconds() + 59) / 60);
        return m == 1 ? "a minute" : m + " minutes";
    }
}
