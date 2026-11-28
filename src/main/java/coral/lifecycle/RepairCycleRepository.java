package coral.lifecycle;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/** Plain SQL for repair cycles and their status history. Only LifecycleService changes a status. */
@Repository
public class RepairCycleRepository {

    private static final String FINAL = "('HEALED','UNRESOLVED','ROLLED_BACK')";

    private final JdbcClient jdbc;

    public RepairCycleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<RepairCycle> find(long id) {
        return jdbc.sql("SELECT * FROM repair_cycle WHERE id = ?").param(id).query(RepairCycleRepository::cycle).optional();
    }

    public Optional<RepairCycle> findUnfinishedByDedupKey(String dedupKey) {
        return jdbc.sql("SELECT * FROM repair_cycle WHERE dedup_key = ? AND status NOT IN " + FINAL)
                .param(dedupKey).query(RepairCycleRepository::cycle).optional();
    }

    /** Newest update first (FR-24). */
    public List<RepairCycle> all() {
        return jdbc.sql("SELECT * FROM repair_cycle ORDER BY updated_at DESC, id DESC").query(RepairCycleRepository::cycle).list();
    }

    public List<RepairCycle> withStatus(List<CycleStatus> statuses) {
        String in = String.join(",", statuses.stream().map(s -> "'" + s.name() + "'").toList());
        return jdbc.sql("SELECT * FROM repair_cycle WHERE status IN (" + in + ") ORDER BY updated_at DESC, id DESC")
                .query(RepairCycleRepository::cycle).list();
    }

    /** Awaiting approval, plus Unresolved or Rolled Back since the given time (docs/design.md §10 Q3). */
    public List<RepairCycle> needsAttention(Instant since) {
        return jdbc.sql("""
                SELECT * FROM repair_cycle
                WHERE status = 'AWAITING_APPROVAL' OR (status IN ('UNRESOLVED','ROLLED_BACK') AND updated_at >= ?)
                ORDER BY updated_at DESC, id DESC""")
                .param(since.toString()).query(RepairCycleRepository::cycle).list();
    }

    /** The oldest cycle waiting for an operator decision. */
    public Optional<RepairCycle> oldestAwaitingApproval() {
        return jdbc.sql("SELECT * FROM repair_cycle WHERE status = 'AWAITING_APPROVAL' ORDER BY updated_at, id LIMIT 1")
                .query(RepairCycleRepository::cycle).optional();
    }

    public long count() {
        return jdbc.sql("SELECT count(*) FROM repair_cycle").query(Long.class).single();
    }

    public long insert(String problemType, String title, String errorMessage, String dedupKey, Instant now) {
        return jdbc.sql("""
                INSERT INTO repair_cycle (problem_type, title, error_message, dedup_key, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'DETECTED', ?, ?) RETURNING id""")
                .params(problemType, title, errorMessage, dedupKey, now.toString(), now.toString())
                .query(Long.class).single();
    }

    /** Optimistic update: succeeds only if nobody changed the cycle since it was read. */
    public boolean updateStatus(RepairCycle cycle, CycleStatus next, Instant now) {
        return jdbc.sql("UPDATE repair_cycle SET status = ?, updated_at = ?, version = version + 1 WHERE id = ? AND version = ?")
                .params(next.name(), now.toString(), cycle.id(), cycle.version())
                .update() == 1;
    }

    public boolean updateRisk(RepairCycle cycle, RiskLevel risk, Instant now) {
        return jdbc.sql("UPDATE repair_cycle SET risk_level = ?, updated_at = ?, version = version + 1 WHERE id = ? AND version = ?")
                .params(risk.name(), now.toString(), cycle.id(), cycle.version())
                .update() == 1;
    }

    public boolean incrementFailedAttempts(RepairCycle cycle, Instant now) {
        return jdbc.sql("""
                UPDATE repair_cycle SET failed_attempts = failed_attempts + 1, updated_at = ?, version = version + 1
                WHERE id = ? AND version = ?""")
                .params(now.toString(), cycle.id(), cycle.version())
                .update() == 1;
    }

    public long insertStatusChange(long cycleId, CycleStatus from, CycleStatus to, String actor, Instant at, String note) {
        return jdbc.sql("""
                INSERT INTO status_change (cycle_id, from_status, to_status, changed_by, changed_at, note)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id""")
                .params(cycleId, from == null ? null : from.name(), to.name(), actor, at.toString(), note)
                .query(Long.class).single();
    }

    /** FR-23 history, newest first. */
    public List<StatusChange> history(long cycleId) {
        return jdbc.sql("SELECT * FROM status_change WHERE cycle_id = ? ORDER BY id DESC")
                .param(cycleId)
                .query((rs, n) -> new StatusChange(rs.getLong("id"), rs.getLong("cycle_id"),
                        rs.getString("from_status") == null ? null : CycleStatus.valueOf(rs.getString("from_status")),
                        CycleStatus.valueOf(rs.getString("to_status")), rs.getString("changed_by"),
                        Db.instant(rs, "changed_at"), rs.getString("note")))
                .list();
    }

    /** Is another cycle being deployed, observed or rolled back (FR-17)? */
    /**
     * Changes whenever a cycle opens or changes status, a decision is recorded or the queue moves, so a page can tell
     * that what it shows is out of date without comparing every row.
     */
    public String activityToken() {
        return jdbc.sql("""
                SELECT (SELECT coalesce(max(id), 0) FROM status_change) || '-' || (SELECT coalesce(max(id), 0) FROM patch_review)
                       || '-' || (SELECT coalesce(max(id), 0) FROM work_item) || '-' || (SELECT coalesce(max(id), 0) FROM deployment_event)""")
                .query(String.class).single();
    }

    public boolean deploymentInProgress() {
        return jdbc.sql("SELECT count(*) FROM repair_cycle WHERE status IN ('DEPLOYING','OBSERVING')")
                .query(Long.class).single() > 0;
    }

    private static RepairCycle cycle(ResultSet rs, int n) throws SQLException {
        String risk = rs.getString("risk_level");
        return new RepairCycle(rs.getLong("id"), rs.getString("problem_type"), rs.getString("title"),
                rs.getString("error_message"), rs.getString("dedup_key"), CycleStatus.valueOf(rs.getString("status")),
                risk == null ? null : RiskLevel.valueOf(risk), rs.getInt("failed_attempts"),
                Db.instant(rs, "created_at"), Db.instant(rs, "updated_at"), rs.getLong("version"));
    }
}
