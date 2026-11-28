package coral.detection;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/**
 * Health-check results for the target application (FR-02), written by {@link HealthMonitor}.
 * Until the first one exists the dashboard shows "Awaiting first check".
 */
@Repository
public class HealthObservations {

    public record Observation(Instant checkedAt, boolean ok, String detail) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    public HealthObservations(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void record(boolean ok, String detail) {
        record(clock.instant(), ok, detail);
    }

    /** Records a check made at {@code checkedAt} (when it was sent). */
    public void record(Instant checkedAt, boolean ok, String detail) {
        jdbc.sql("INSERT INTO health_check (checked_at, ok, detail) VALUES (?, ?, ?)")
                .params(checkedAt.toString(), ok ? 1 : 0, detail)
                .update();
    }

    public Instant now() {
        return clock.instant();
    }

    /** Checks sent after {@code since} (a check sent at that very instant may predate it), oldest first. */
    public List<Observation> since(Instant since) {
        return jdbc.sql("""
                SELECT checked_at, ok, detail FROM health_check
                WHERE julianday(checked_at) >= julianday(?) - 0.00001 ORDER BY id""")
                .param(since.toString())
                .query((rs, n) -> new Observation(Db.instant(rs, "checked_at"), rs.getInt("ok") == 1, rs.getString("detail")))
                .list().stream().filter(o -> o.checkedAt().isAfter(since)).toList();
    }

    /** The latest {@code limit} checks, newest first. */
    public List<Observation> recent(int limit) {
        return jdbc.sql("SELECT checked_at, ok, detail FROM health_check ORDER BY id DESC LIMIT ?").param(limit)
                .query((rs, n) -> new Observation(Db.instant(rs, "checked_at"), rs.getInt("ok") == 1, rs.getString("detail")))
                .list();
    }

    public Optional<Observation> latest() {
        return jdbc.sql("SELECT checked_at, ok, detail FROM health_check ORDER BY id DESC LIMIT 1")
                .query((rs, n) -> new Observation(Db.instant(rs, "checked_at"), rs.getInt("ok") == 1, rs.getString("detail")))
                .optional();
    }
}
