package dev.princeraj.springxray.cache;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Long-lived cache on Postgres, keyed by repo and commit SHA, so a result stays valid until the repo changes.
 * Every failure is logged and treated as a cache miss: the database must never take the app down with it.
 */
class JdbcAnalysisStore {

    private static final Logger log = LoggerFactory.getLogger(JdbcAnalysisStore.class);

    private static final String SCHEMA = """
            create table if not exists analysis_cache (
                repo_key    text        not null,
                commit_sha  text        not null,
                owner       text        not null,
                name        text        not null,
                branch      text,
                controllers int         not null default 0,
                entities    int         not null default 0,
                endpoints   int         not null default 0,
                smells      int         not null default 0,
                payload     bytea       not null,
                created_at  timestamptz not null default now(),
                primary key (repo_key, commit_sha)
            );
            create index if not exists analysis_cache_created_idx on analysis_cache (created_at desc);
            alter table analysis_cache add column if not exists grade text;
            alter table analysis_cache add column if not exists score int;
            """;

    private final JdbcTemplate jdbc;
    private final int keepDays;
    private final AtomicBoolean schemaReady = new AtomicBoolean();

    JdbcAnalysisStore(DataSource ds, int keepDays) {
        this.jdbc = new JdbcTemplate(ds);
        this.jdbc.setQueryTimeout(5);
        this.keepDays = keepDays;
    }

    private boolean ensureSchema() {
        if (schemaReady.get()) {
            return true;
        }
        try {
            jdbc.execute(SCHEMA);
            schemaReady.set(true);
            return true;
        } catch (DataAccessException e) {
            log.warn("Cache database unavailable: {}", e.getMostSpecificCause().getMessage());
            return false;
        }
    }

    Optional<byte[]> get(String repoKey, String sha) {
        if (!ensureSchema()) {
            return Optional.empty();
        }
        try {
            List<byte[]> rows = jdbc.query(
                    "select payload from analysis_cache where repo_key = ? and commit_sha = ?",
                    (rs, i) -> rs.getBytes(1), repoKey, sha);
            return rows.stream().findFirst();
        } catch (DataAccessException e) {
            log.warn("Cache read failed: {}", e.getMostSpecificCause().getMessage());
            return Optional.empty();
        }
    }

    void put(String repoKey, String sha, RecentRepo summary, byte[] payload) {
        if (!ensureSchema()) {
            return;
        }
        try {
            jdbc.update("""
                    insert into analysis_cache
                        (repo_key, commit_sha, owner, name, branch, controllers, entities, endpoints, smells, grade,
                         score, payload)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    on conflict (repo_key, commit_sha) do update set payload = excluded.payload, created_at = now()
                    """, repoKey, sha, summary.owner(), summary.name(), summary.branch(), summary.controllers(),
                    summary.entities(), summary.endpoints(), summary.smells(), summary.grade(), summary.score(), payload);
            jdbc.update("delete from analysis_cache where created_at < now() - make_interval(days => ?)", keepDays);
        } catch (DataAccessException e) {
            log.warn("Cache write failed: {}", e.getMostSpecificCause().getMessage());
        }
    }

    private static final org.springframework.jdbc.core.RowMapper<RecentRepo> ROW = (rs, i) -> new RecentRepo(
            rs.getString("owner"), rs.getString("name"), rs.getString("branch"), rs.getInt("controllers"),
            rs.getInt("entities"), rs.getInt("endpoints"), rs.getInt("smells"), rs.getString("grade"),
            rs.getInt("score"), rs.getObject("created_at", Timestamp.class).toInstant());

    /** The newest analysis of one repo, for its README badge. */
    Optional<RecentRepo> latest(String repoKey) {
        if (!ensureSchema()) {
            return Optional.empty();
        }
        try {
            return jdbc.query("""
                    select owner, name, branch, controllers, entities, endpoints, smells, grade, score, created_at
                    from analysis_cache where repo_key = ? and grade is not null order by created_at desc limit 1
                    """, ROW, repoKey).stream().findFirst();
        } catch (DataAccessException e) {
            log.warn("Cache badge lookup failed: {}", e.getMostSpecificCause().getMessage());
            return Optional.empty();
        }
    }

    /** The latest analysis of each distinct repo. */
    List<RecentRepo> recent(String keyPrefix, int limit) {
        if (!ensureSchema()) {
            return List.of();
        }
        try {
            return jdbc.query("""
                    select * from (
                        select distinct on (repo_key) owner, name, branch, controllers, entities, endpoints, smells,
                               grade, score, created_at
                        from analysis_cache where repo_key like ? order by repo_key, created_at desc
                    ) latest order by created_at desc limit ?
                    """, ROW, keyPrefix + "%", limit);
        } catch (DataAccessException e) {
            log.warn("Cache recent-list failed: {}", e.getMostSpecificCause().getMessage());
            return List.of();
        }
    }
}
