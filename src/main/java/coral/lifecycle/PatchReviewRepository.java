package coral.lifecycle;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/** Operator decisions on patches (FR-14, D-06). Stored apart from the cycle status; rows are append-only. */
@Repository
public class PatchReviewRepository {

    public enum Decision { APPROVED, REJECTED }

    public record PatchReview(long id, long cycleId, long patchId, Decision decision, String reason,
                              String reviewedBy, Instant reviewedAt) {
    }

    private final JdbcClient jdbc;

    public PatchReviewRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(long cycleId, long patchId, Decision decision, String reason, String reviewedBy, Instant at) {
        jdbc.sql("""
                INSERT INTO patch_review (cycle_id, patch_id, decision, reason, reviewed_by, reviewed_at)
                VALUES (?, ?, ?, ?, ?, ?)""")
                .params(cycleId, patchId, decision.name(), reason, reviewedBy, at.toString())
                .update();
    }

    public Optional<PatchReview> forPatch(long patchId) {
        return jdbc.sql("SELECT * FROM patch_review WHERE patch_id = ?").param(patchId).query(PatchReviewRepository::row).optional();
    }

    public List<PatchReview> forCycle(long cycleId) {
        return jdbc.sql("SELECT * FROM patch_review WHERE cycle_id = ? ORDER BY id DESC").param(cycleId)
                .query(PatchReviewRepository::row).list();
    }

    private static PatchReview row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new PatchReview(rs.getLong("id"), rs.getLong("cycle_id"), rs.getLong("patch_id"),
                Decision.valueOf(rs.getString("decision")), rs.getString("reason"), rs.getString("reviewed_by"),
                Db.instant(rs, "reviewed_at"));
    }
}
