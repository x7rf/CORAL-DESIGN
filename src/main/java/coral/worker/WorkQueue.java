package coral.worker;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/**
 * Pending work, stored in the database so the worker can pick it up again after a restart.
 * A cycle has at most one PENDING item. Pending DEPLOY items are the deployment queue, oldest first.
 */
@Repository
public class WorkQueue {

    public record WorkItem(long id, long cycleId, WorkKind kind, String state, Instant createdAt,
                           Instant claimedAt, Instant finishedAt, int recoveries, String lastError) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    public WorkQueue(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Adds work for a cycle, replacing any work it still had pending. */
    public void enqueue(long cycleId, WorkKind kind) {
        cancelPending(cycleId);
        jdbc.sql("INSERT INTO work_item (cycle_id, kind, state, created_at) VALUES (?, ?, 'PENDING', ?)")
                .params(cycleId, kind.name(), clock.instant().toString())
                .update();
    }

    public void cancelPending(long cycleId) {
        jdbc.sql("UPDATE work_item SET state = 'CANCELLED', finished_at = ? WHERE cycle_id = ? AND state = 'PENDING'")
                .params(clock.instant().toString(), cycleId)
                .update();
    }

    public Optional<WorkItem> pendingFor(long cycleId) {
        return jdbc.sql("SELECT * FROM work_item WHERE cycle_id = ? AND state = 'PENDING'").param(cycleId)
                .query(WorkQueue::item).optional();
    }

    /** Oldest pending item of the given kinds (FIFO). */
    public Optional<WorkItem> oldestPending(Collection<WorkKind> kinds) {
        if (kinds.isEmpty()) {
            return Optional.empty();
        }
        String in = String.join(",", kinds.stream().map(k -> "'" + k.name() + "'").toList());
        return jdbc.sql("SELECT * FROM work_item WHERE state = 'PENDING' AND kind IN (" + in + ") ORDER BY created_at, id LIMIT 1")
                .query(WorkQueue::item).optional();
    }

    /** The deployment queue (FR-17), in the order patches will deploy. */
    public List<WorkItem> deploymentQueue() {
        return jdbc.sql("SELECT * FROM work_item WHERE state = 'PENDING' AND kind = 'DEPLOY' ORDER BY created_at, id")
                .query(WorkQueue::item).list();
    }

    /** Atomically takes a pending item; false if someone else took it first. */
    public boolean claim(long id) {
        return jdbc.sql("UPDATE work_item SET state = 'RUNNING', claimed_at = ? WHERE id = ? AND state = 'PENDING'")
                .params(clock.instant().toString(), id)
                .update() == 1;
    }

    public void finish(long id) {
        jdbc.sql("UPDATE work_item SET state = 'DONE', finished_at = ? WHERE id = ? AND state = 'RUNNING'")
                .params(clock.instant().toString(), id)
                .update();
    }

    public void fail(long id, String error) {
        jdbc.sql("UPDATE work_item SET state = 'FAILED', finished_at = ?, last_error = ? WHERE id = ? AND state = 'RUNNING'")
                .params(clock.instant().toString(), error, id)
                .update();
    }

    /** Items left RUNNING (by a stopped JVM, when called at startup), oldest first. */
    public List<WorkItem> running(Collection<WorkKind> kinds) {
        if (kinds.isEmpty()) {
            return List.of();
        }
        String in = String.join(",", kinds.stream().map(k -> "'" + k.name() + "'").toList());
        return jdbc.sql("SELECT * FROM work_item WHERE state = 'RUNNING' AND kind IN (" + in + ") ORDER BY id")
                .query(WorkQueue::item).list();
    }

    /** Puts a running item back in the queue at its old place (its creation time is kept). */
    public boolean requeue(long id, String note) {
        return jdbc.sql("UPDATE work_item SET state = 'PENDING', claimed_at = NULL, recoveries = recoveries + 1, last_error = ? "
                        + "WHERE id = ? AND state = 'RUNNING'")
                .params(note, id).update() == 1;
    }

    /** Closes a running item that will not be repeated, with the reason. */
    public void close(long id, String state, String note) {
        jdbc.sql("UPDATE work_item SET state = ?, finished_at = ?, last_error = ? WHERE id = ? AND state = 'RUNNING'")
                .params(state, clock.instant().toString(), note, id).update();
    }

    public Optional<WorkItem> find(long id) {
        return jdbc.sql("SELECT * FROM work_item WHERE id = ?").param(id).query(WorkQueue::item).optional();
    }

    private static WorkItem item(ResultSet rs, int n) throws SQLException {
        return new WorkItem(rs.getLong("id"), rs.getLong("cycle_id"), WorkKind.valueOf(rs.getString("kind")),
                rs.getString("state"), Db.instant(rs, "created_at"), Db.instant(rs, "claimed_at"),
                Db.instant(rs, "finished_at"), rs.getInt("recoveries"), rs.getString("last_error"));
    }
}
