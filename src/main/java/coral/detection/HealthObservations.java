package coral.detection;

import java.time.Clock;
import java.time.Instant;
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
        jdbc.sql("INSERT INTO health_check (checked_at, ok, detail) VALUES (?, ?, ?)")
                .params(clock.instant().toString(), ok ? 1 : 0, detail)
                .update();
    }

    public Optional<Observation> latest() {
        return jdbc.sql("SELECT checked_at, ok, detail FROM health_check ORDER BY id DESC LIMIT 1")
                .query((rs, n) -> new Observation(Db.instant(rs, "checked_at"), rs.getInt("ok") == 1, rs.getString("detail")))
                .optional();
    }
}
