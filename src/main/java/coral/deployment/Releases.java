package coral.deployment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/**
 * Deployable bank releases (D-11), append-only. A VALIDATED release links the validated source (its revision, which
 * the bank's /version reports once it runs), the patch and the base release it was built from, the validator run
 * that built and tested it, and its jar. A BACKUP release is the jar that ran before a cycle deployed (FR-16).
 */
@Repository
public class Releases {

    public enum Origin { VALIDATED, BACKUP }

    public record Release(long id, String revision, String jarSha256, Origin origin, long cycleId, Long patchId,
                          String baseRevision, Long validationRunId, java.time.Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    public Releases(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public long insertValidated(String revision, String jarSha256, long cycleId, long patchId, String baseRevision, long runId) {
        return jdbc.sql("""
                INSERT INTO release (revision, jar_sha256, origin, cycle_id, patch_id, base_revision, validation_run_id, created_at)
                VALUES (?, ?, 'VALIDATED', ?, ?, ?, ?, ?) RETURNING id""")
                .params(revision, jarSha256, cycleId, patchId, baseRevision, runId, clock.instant().toString())
                .query(Long.class).single();
    }

    public long insertBackup(String revision, String jarSha256, long cycleId) {
        return jdbc.sql("""
                INSERT INTO release (revision, jar_sha256, origin, cycle_id, created_at)
                VALUES (?, ?, 'BACKUP', ?, ?) RETURNING id""")
                .params(revision, jarSha256, cycleId, clock.instant().toString())
                .query(Long.class).single();
    }

    /** The newest release built from this patch on this base, which is what gets deployed. */
    public Optional<Release> validated(long patchId, String baseRevision) {
        return jdbc.sql("SELECT * FROM release WHERE origin = 'VALIDATED' AND patch_id = ? AND base_revision = ? ORDER BY id DESC LIMIT 1")
                .params(patchId, baseRevision).query(Releases::row).optional();
    }

    /** The newest release built from this patch, on any base. */
    public Optional<Release> latestValidated(long patchId) {
        return jdbc.sql("SELECT * FROM release WHERE origin = 'VALIDATED' AND patch_id = ? ORDER BY id DESC LIMIT 1")
                .param(patchId).query(Releases::row).optional();
    }

    /** The jar saved before this cycle's deployment, restored on rollback. */
    public Optional<Release> backupFor(long cycleId) {
        return jdbc.sql("SELECT * FROM release WHERE origin = 'BACKUP' AND cycle_id = ? ORDER BY id DESC LIMIT 1")
                .param(cycleId).query(Releases::row).optional();
    }

    /** Any saved jar for a release, so a backup can reuse a jar CORAL already keeps. */
    public Optional<Release> anyWithJar(String revision, String jarSha256) {
        return jdbc.sql("SELECT * FROM release WHERE revision = ? AND jar_sha256 = ? ORDER BY id DESC LIMIT 1")
                .params(revision, jarSha256).query(Releases::row).optional();
    }

    public Optional<Release> find(long id) {
        return jdbc.sql("SELECT * FROM release WHERE id = ?").param(id).query(Releases::row).optional();
    }

    public List<Release> forCycle(long cycleId) {
        return jdbc.sql("SELECT * FROM release WHERE cycle_id = ? ORDER BY id").param(cycleId).query(Releases::row).list();
    }

    private static Release row(ResultSet rs, int n) throws SQLException {
        return new Release(rs.getLong("id"), rs.getString("revision"), rs.getString("jar_sha256"),
                Origin.valueOf(rs.getString("origin")), rs.getLong("cycle_id"), Db.nullableLong(rs, "patch_id"),
                rs.getString("base_revision"), Db.nullableLong(rs, "validation_run_id"), Db.instant(rs, "created_at"));
    }
}
