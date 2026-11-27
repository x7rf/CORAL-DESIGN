package coral.deployment;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/** Append-only deployment history (NFR-07, D-11). Each outcome is a new event, never an edit. */
@Repository
public class DeploymentEvents {

    public enum Kind { BACKUP_SAVED, DEPLOY_STARTED, DEPLOY_OK, DEPLOY_FAILED, HEALED, ROLLBACK_STARTED, ROLLBACK_VERIFIED, ROLLBACK_UNVERIFIED }

    public record DeploymentEvent(long id, long cycleId, Long patchId, Kind kind, String version, String detail, Instant occurredAt) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    public DeploymentEvents(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void record(long cycleId, Long patchId, Kind kind, String version, String detail) {
        jdbc.sql("INSERT INTO deployment_event (cycle_id, patch_id, kind, version, detail, occurred_at) VALUES (?, ?, ?, ?, ?, ?)")
                .params(cycleId, patchId, kind.name(), version, detail, clock.instant().toString())
                .update();
    }

    public List<DeploymentEvent> forCycle(long cycleId) {
        return jdbc.sql("SELECT * FROM deployment_event WHERE cycle_id = ? ORDER BY id").param(cycleId)
                .query((rs, n) -> new DeploymentEvent(rs.getLong("id"), rs.getLong("cycle_id"), Db.nullableLong(rs, "patch_id"),
                        Kind.valueOf(rs.getString("kind")), rs.getString("version"), rs.getString("detail"),
                        Db.instant(rs, "occurred_at")))
                .list();
    }
}
