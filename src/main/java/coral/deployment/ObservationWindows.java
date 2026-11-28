package coral.deployment;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/**
 * When a cycle's observation period started (FR-19, D-10): when the new version first answered healthy, and again
 * after a CORAL restart during observation (D-02). Append-only; the latest window is the one that counts.
 */
@Repository
public class ObservationWindows {

    public record Window(long id, long cycleId, Instant startedAt, String reason) {
    }

    private final JdbcClient jdbc;

    public ObservationWindows(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void start(long cycleId, Instant at, String reason) {
        jdbc.sql("INSERT INTO observation_window (cycle_id, started_at, reason) VALUES (?, ?, ?)")
                .params(cycleId, at.toString(), reason).update();
    }

    public List<Window> forCycle(long cycleId) {
        return jdbc.sql("SELECT * FROM observation_window WHERE cycle_id = ? ORDER BY id").param(cycleId)
                .query((rs, n) -> new Window(rs.getLong("id"), rs.getLong("cycle_id"), Db.instant(rs, "started_at"),
                        rs.getString("reason")))
                .list();
    }

    public Optional<Window> first(long cycleId) {
        List<Window> all = forCycle(cycleId);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.getFirst());
    }

    public Optional<Window> latest(long cycleId) {
        List<Window> all = forCycle(cycleId);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.getLast());
    }
}
