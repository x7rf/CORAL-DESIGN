package coral.repair;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/**
 * Patch attempts and their outcomes. Both tables are append-only in the database (NFR-07):
 * a saved patch never changes; validation results and later outcomes are added as patch events.
 */
@Repository
public class Patches {

    public record Patch(long id, long cycleId, int attemptNo, String baseVersion, List<String> changedFiles,
                        String diff, String summary, Instant createdAt) {
    }

    public record PatchEvent(long id, long patchId, String kind, String detail, Instant occurredAt) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    public Patches(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public long save(long cycleId, int attemptNo, String baseVersion, List<String> changedFiles, String diff, String summary) {
        return jdbc.sql("""
                INSERT INTO patch (cycle_id, attempt_no, base_version, changed_files, diff, summary, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                .params(cycleId, attemptNo, baseVersion, String.join("\n", changedFiles), diff, summary, clock.instant().toString())
                .query(Long.class).single();
    }

    public void recordEvent(long patchId, String kind, String detail) {
        jdbc.sql("INSERT INTO patch_event (patch_id, kind, detail, occurred_at) VALUES (?, ?, ?, ?)")
                .params(patchId, kind, detail, clock.instant().toString())
                .update();
    }

    /** How many patch attempts a cycle has had. */
    public int countFor(long cycleId) {
        return jdbc.sql("SELECT count(*) FROM patch WHERE cycle_id = ?").param(cycleId).query(Integer.class).single();
    }

    public Optional<Patch> latestFor(long cycleId) {
        return jdbc.sql("SELECT * FROM patch WHERE cycle_id = ? ORDER BY attempt_no DESC LIMIT 1").param(cycleId)
                .query((rs, n) -> new Patch(rs.getLong("id"), rs.getLong("cycle_id"), rs.getInt("attempt_no"),
                        rs.getString("base_version"), List.of(rs.getString("changed_files").split("\n")),
                        rs.getString("diff"), rs.getString("summary"), Db.instant(rs, "created_at")))
                .optional();
    }

    /** Every attempt for a cycle, oldest first. */
    public List<Patch> forCycle(long cycleId) {
        return jdbc.sql("SELECT * FROM patch WHERE cycle_id = ? ORDER BY attempt_no").param(cycleId)
                .query((rs, n) -> new Patch(rs.getLong("id"), rs.getLong("cycle_id"), rs.getInt("attempt_no"),
                        rs.getString("base_version"), List.of(rs.getString("changed_files").split("\n")),
                        rs.getString("diff"), rs.getString("summary"), Db.instant(rs, "created_at")))
                .list();
    }

    public List<PatchEvent> eventsFor(long patchId) {
        return jdbc.sql("SELECT * FROM patch_event WHERE patch_id = ? ORDER BY id").param(patchId)
                .query((rs, n) -> new PatchEvent(rs.getLong("id"), rs.getLong("patch_id"), rs.getString("kind"),
                        rs.getString("detail"), Db.instant(rs, "occurred_at")))
                .list();
    }
}
