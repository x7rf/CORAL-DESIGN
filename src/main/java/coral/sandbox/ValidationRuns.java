package coral.sandbox;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/** Baseline and candidate results from the validator (FR-07, FR-10). Append-only in the database. */
@Repository
public class ValidationRuns {

    public record Run(long id, long cycleId, Long patchId, String kind, String revision, boolean passed, String build,
                      String regression, String catalogTest, String summary, String output, Instant startedAt,
                      Instant finishedAt) {
    }

    private final JdbcClient jdbc;

    public ValidationRuns(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long save(long cycleId, Long patchId, String revision, SandboxService.Verdict v, Instant started, Instant finished) {
        return jdbc.sql("""
                INSERT INTO validation_run (cycle_id, patch_id, kind, revision, passed, build, regression, catalog_test,
                                            summary, output, started_at, finished_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                .params(cycleId, patchId, patchId == null ? "BASELINE" : "CANDIDATE", revision, v.passed() ? 1 : 0,
                        v.build(), v.regression(), v.catalogTest(), v.summary(), v.output(), started.toString(),
                        finished.toString())
                .query(Long.class).single();
    }

    /** Every run for a cycle, oldest first. */
    public List<Run> forCycle(long cycleId) {
        return jdbc.sql("SELECT * FROM validation_run WHERE cycle_id = ? ORDER BY id").param(cycleId)
                .query(ValidationRuns::run).list();
    }

    public Optional<Run> forPatch(long patchId) {
        return jdbc.sql("SELECT * FROM validation_run WHERE patch_id = ? ORDER BY id DESC LIMIT 1").param(patchId)
                .query(ValidationRuns::run).optional();
    }

    private static Run run(ResultSet rs, int n) throws SQLException {
        return new Run(rs.getLong("id"), rs.getLong("cycle_id"), Db.nullableLong(rs, "patch_id"), rs.getString("kind"),
                rs.getString("revision"), rs.getInt("passed") == 1, rs.getString("build"), rs.getString("regression"),
                rs.getString("catalog_test"), rs.getString("summary"), rs.getString("output"),
                Db.instant(rs, "started_at"), Db.instant(rs, "finished_at"));
    }
}
