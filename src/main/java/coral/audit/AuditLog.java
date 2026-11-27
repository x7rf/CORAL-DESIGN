package coral.audit;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/** Append-only record of actions that are not status changes (approvals, pause, recovery, operators). */
@Repository
public class AuditLog {

    public record Event(long id, Long cycleId, String actor, String action, String detail, Instant occurredAt) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    public AuditLog(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void record(Long cycleId, String actor, String action, String detail) {
        jdbc.sql("INSERT INTO audit_event (cycle_id, actor, action, detail, occurred_at) VALUES (?, ?, ?, ?, ?)")
                .params(cycleId, actor, action, detail, clock.instant().toString())
                .update();
    }

    public List<Event> forCycle(long cycleId) {
        return jdbc.sql("SELECT * FROM audit_event WHERE cycle_id = ? ORDER BY id")
                .param(cycleId)
                .query((rs, n) -> new Event(rs.getLong("id"), Db.nullableLong(rs, "cycle_id"), rs.getString("actor"),
                        rs.getString("action"), rs.getString("detail"), Instant.parse(rs.getString("occurred_at"))))
                .list();
    }
}
