package coral.notification;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/** Alert emails and their delivery state (FR-26). One row per status change and recipient. */
@Repository
public class Notifications {

    public enum State { PENDING, SENT, FAILED }

    public record Notification(long id, long cycleId, long statusChangeId, String recipient, String subject, String body,
                               State state, int attempts, String lastError, Instant createdAt, Instant sentAt) {
    }

    private final JdbcClient jdbc;

    public Notifications(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Adds the email unless this status change already has one for this recipient. */
    public void create(long cycleId, long statusChangeId, String recipient, String subject, String body, Instant now) {
        jdbc.sql("""
                INSERT OR IGNORE INTO notification (cycle_id, status_change_id, recipient, subject, body, state, created_at)
                VALUES (?, ?, ?, ?, ?, 'PENDING', ?)""")
                .params(cycleId, statusChangeId, recipient, subject, body, now.toString())
                .update();
    }

    public List<Notification> pending(int limit) {
        return jdbc.sql("SELECT * FROM notification WHERE state = 'PENDING' ORDER BY id LIMIT ?").param(limit)
                .query(Notifications::row).list();
    }

    /** Marks a pending email sent. False if it was not pending any more (someone else sent it). */
    public boolean markSent(long id, Instant at) {
        return jdbc.sql("UPDATE notification SET state = 'SENT', attempts = attempts + 1, sent_at = ?, last_error = NULL "
                        + "WHERE id = ? AND state = 'PENDING'")
                .params(at.toString(), id).update() == 1;
    }

    public void markAttemptFailed(long id, String error, int maxAttempts) {
        jdbc.sql("""
                UPDATE notification SET attempts = attempts + 1, last_error = ?,
                       state = CASE WHEN attempts + 1 >= ? THEN 'FAILED' ELSE 'PENDING' END
                WHERE id = ? AND state = 'PENDING'""")
                .params(error, maxAttempts, id).update();
    }

    public List<Notification> forCycle(long cycleId) {
        return jdbc.sql("SELECT * FROM notification WHERE cycle_id = ? ORDER BY id").param(cycleId)
                .query(Notifications::row).list();
    }

    private static Notification row(ResultSet rs, int n) throws SQLException {
        return new Notification(rs.getLong("id"), rs.getLong("cycle_id"), rs.getLong("status_change_id"),
                rs.getString("recipient"), rs.getString("subject"), rs.getString("body"), State.valueOf(rs.getString("state")),
                rs.getInt("attempts"), rs.getString("last_error"), Db.instant(rs, "created_at"), Db.instant(rs, "sent_at"));
    }
}
