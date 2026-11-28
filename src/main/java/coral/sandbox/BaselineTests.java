package coral.sandbox;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The identities ("class#name") of the regression tests that ran and passed in a cycle's baseline. Each candidate of
 * the cycle must run and pass every one of them (FR-10), so a report that disappears cannot pass for a clean run.
 */
@Repository
public class BaselineTests {

    private final JdbcClient jdbc;

    public BaselineTests(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void save(long cycleId, long runId, List<String> testIds) {
        for (String id : testIds) {
            int split = id.indexOf('#');
            jdbc.sql("INSERT OR IGNORE INTO baseline_test (cycle_id, run_id, class_name, test_name) VALUES (?, ?, ?, ?)")
                    .params(cycleId, runId, id.substring(0, split), id.substring(split + 1))
                    .update();
        }
    }

    /** The tests of the cycle's latest passing baseline; empty if none was recorded. */
    public Set<String> expectedFor(long cycleId) {
        List<String> ids = jdbc.sql("""
                SELECT class_name || '#' || test_name FROM baseline_test
                WHERE run_id = (SELECT max(r.id) FROM validation_run r
                                WHERE r.cycle_id = ? AND r.kind = 'BASELINE' AND r.passed = 1)
                ORDER BY id""")
                .param(cycleId).query(String.class).list();
        return new LinkedHashSet<>(ids);
    }
}
