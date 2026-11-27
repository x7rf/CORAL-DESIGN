package coral.deployment;

import java.time.Clock;
import java.time.Instant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import coral.Db;
import coral.audit.AuditLog;

/**
 * Pause and resume automatic deployment (FR-18, D-07). Pausing only stops new deployments from starting;
 * detection, repair, validation and approvals keep running. The state is stored, so it survives restarts.
 */
@Service
public class DeploymentControl {

    public record State(boolean paused, String changedBy, Instant changedAt) {
    }

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Clock clock;

    public DeploymentControl(JdbcClient jdbc, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    public State state() {
        return jdbc.sql("SELECT paused, changed_by, changed_at FROM deployment_control WHERE id = 1")
                .query((rs, n) -> new State(rs.getInt("paused") == 1, rs.getString("changed_by"), Db.instant(rs, "changed_at")))
                .single();
    }

    public boolean isPaused() {
        return state().paused();
    }

    @Transactional
    public void pause(String username) {
        set(true, username);
    }

    @Transactional
    public void resume(String username) {
        set(false, username);
    }

    private void set(boolean paused, String username) {
        if (state().paused() == paused) {
            return;
        }
        jdbc.sql("UPDATE deployment_control SET paused = ?, changed_by = ?, changed_at = ? WHERE id = 1")
                .params(paused ? 1 : 0, username, clock.instant().toString())
                .update();
        audit.record(null, username, paused ? "DEPLOYMENT_PAUSED" : "DEPLOYMENT_RESUMED", null);
    }
}
