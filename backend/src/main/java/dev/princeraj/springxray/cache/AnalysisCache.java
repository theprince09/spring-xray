package dev.princeraj.springxray.cache;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import dev.princeraj.springxray.config.OpsProperties;

/**
 * Two-level cache of finished analyses, stored as gzipped JSON:
 * memory first (fast, lost on restart), then Postgres if DATABASE_URL is set (survives Render's sleep).
 * Keys include the commit SHA, so a cached result is exactly as fresh as the repo.
 */
@Component
public class AnalysisCache implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(AnalysisCache.class);
    private static final int RECENT = 12;

    private final Cache<String, byte[]> memory;
    private final Deque<RecentRepo> recentInMemory = new ArrayDeque<>();
    /** Latest grade per repo for README badges. Badges are fetched a lot, so even "not analyzed" is remembered. */
    private final Cache<String, Optional<RecentRepo>> badges = Caffeine.newBuilder()
            .expireAfterWrite(java.time.Duration.ofMinutes(10)).maximumSize(20_000).build();
    private final JdbcAnalysisStore db;
    private final HikariDataSource dataSource;

    public AnalysisCache(OpsProperties.Cache cfg) {
        this.memory = Caffeine.newBuilder()
                .maximumWeight(cfg.memoryMb() * 1024L * 1024L)
                .weigher((String k, byte[] v) -> v.length)
                .expireAfterWrite(cfg.memoryTtl())
                .build();
        if (cfg.hasDatabase()) {
            DatabaseUrl url = DatabaseUrl.parse(cfg.databaseUrl());
            HikariConfig hc = new HikariConfig();
            hc.setJdbcUrl(url.jdbcUrl());
            hc.setUsername(url.username());
            hc.setPassword(url.password());
            hc.setMaximumPoolSize(3);
            hc.setMinimumIdle(0);                  // Neon scales to zero; don't hold connections open
            hc.setConnectionTimeout(5_000);
            hc.setInitializationFailTimeout(-1);   // start even if the database is down
            hc.setPoolName("xray-cache");
            this.dataSource = new HikariDataSource(hc);
            this.db = new JdbcAnalysisStore(dataSource, cfg.keepDays());
            log.info("Persistent cache on {}", url.jdbcUrl().replaceAll("\\?.*", ""));
        } else {
            this.dataSource = null;
            this.db = null;
            log.info("No DATABASE_URL: caching in memory only");
        }
    }

    /**
     * Bump whenever the analyzer's output changes, so results cached by an older version are never served.
     * The SHA says the code didn't change; this says the reading of it didn't either.
     */
    public static final String ANALYZER_VERSION = "v5";

    public static String repoKey(String owner, String name) {
        return ANALYZER_VERSION + ":" + (owner + "/" + name).toLowerCase(Locale.ROOT);
    }

    public Optional<byte[]> get(String repoKey, String sha) {
        String key = repoKey + "@" + sha;
        byte[] hit = memory.getIfPresent(key);
        if (hit != null) {
            return Optional.of(hit);
        }
        if (db == null) {
            return Optional.empty();
        }
        Optional<byte[]> fromDb = db.get(repoKey, sha);
        fromDb.ifPresent(b -> memory.put(key, b));
        return fromDb;
    }

    public void put(String repoKey, String sha, RecentRepo summary, byte[] payload) {
        memory.put(repoKey + "@" + sha, payload);
        badges.put(repoKey, Optional.of(summary));
        synchronized (recentInMemory) {
            recentInMemory.removeIf(r -> repoKey(r.owner(), r.name()).equals(repoKey));
            recentInMemory.addFirst(summary);
            while (recentInMemory.size() > RECENT) {
                recentInMemory.removeLast();
            }
        }
        if (db != null) {
            db.put(repoKey, sha, summary, payload);
        }
    }

    /** The newest analysis of a repo at any commit, or empty if nobody has analyzed it (with this version). */
    public Optional<RecentRepo> latest(String owner, String name) {
        String key = repoKey(owner, name);
        return badges.get(key, k -> {
            if (db != null) {
                Optional<RecentRepo> fromDb = db.latest(k);
                if (fromDb.isPresent()) {
                    return fromDb;
                }
            }
            synchronized (recentInMemory) {
                return recentInMemory.stream().filter(r -> repoKey(r.owner(), r.name()).equals(k)).findFirst();
            }
        });
    }

    public List<RecentRepo> recent() {
        if (db != null) {
            List<RecentRepo> fromDb = db.recent(ANALYZER_VERSION + ":", RECENT);
            if (!fromDb.isEmpty()) {
                return fromDb;
            }
        }
        synchronized (recentInMemory) {
            return new ArrayList<>(recentInMemory);
        }
    }

    @Override
    public void destroy() {
        if (dataSource != null) {
            dataSource.close();
        }
    }
}
