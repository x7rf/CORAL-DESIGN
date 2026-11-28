package coral.detection;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/** Plain SQL for collected evidence (append-only) and the per-source reading position. */
@Repository
public class EvidenceRepository {

    public record Evidence(long id, String occurrenceKey, String source, Instant loggedAt, Instant collectedAt,
                           String level, String logger, String thread, String message, String exception,
                           String stackTrace, String problemType, Long cycleId) {
    }

    public record Cursor(String source, String fingerprint, long offset) {
    }

    private final JdbcClient jdbc;

    public EvidenceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean exists(String occurrenceKey) {
        return jdbc.sql("SELECT count(*) FROM evidence WHERE occurrence_key = ?").param(occurrenceKey)
                .query(Long.class).single() > 0;
    }

    public long insert(String occurrenceKey, String source, LogEntry entry, Instant collectedAt, String problemType, Long cycleId) {
        return jdbc.sql("""
                INSERT INTO evidence (occurrence_key, source, logged_at, collected_at, level, logger, thread, message,
                                      exception, stack_trace, problem_type, cycle_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                .params(occurrenceKey, source, entry.loggedAt().toString(), collectedAt.toString(), entry.level(),
                        entry.logger(), entry.thread(), entry.message(), entry.exception(), entry.stackTrace(),
                        problemType, cycleId)
                .query(Long.class).single();
    }

    /** FR-25: the evidence attached to a cycle, oldest first. */
    public List<Evidence> forCycle(long cycleId) {
        return jdbc.sql("SELECT * FROM evidence WHERE cycle_id = ? ORDER BY id").param(cycleId)
                .query((rs, n) -> new Evidence(rs.getLong("id"), rs.getString("occurrence_key"), rs.getString("source"),
                        Db.instant(rs, "logged_at"), Db.instant(rs, "collected_at"), rs.getString("level"),
                        rs.getString("logger"), rs.getString("thread"), rs.getString("message"), rs.getString("exception"),
                        rs.getString("stack_trace"), rs.getString("problem_type"), Db.nullableLong(rs, "cycle_id")))
                .list();
    }

    /** D-10: the first evidence joined to this cycle and logged after {@code after}, which means the fault came back. */
    public Optional<Evidence> firstLoggedAfter(long cycleId, Instant after) {
        return forCycle(cycleId).stream().filter(e -> e.loggedAt().isAfter(after)).findFirst();
    }

    public long count() {
        return jdbc.sql("SELECT count(*) FROM evidence").query(Long.class).single();
    }

    public Optional<Cursor> cursor(String source) {
        return jdbc.sql("SELECT source, fingerprint, byte_offset FROM ingestion_cursor WHERE source = ?").param(source)
                .query((rs, n) -> new Cursor(rs.getString("source"), rs.getString("fingerprint"), rs.getLong("byte_offset")))
                .optional();
    }

    public void saveCursor(Cursor cursor, Instant now) {
        jdbc.sql("""
                INSERT INTO ingestion_cursor (source, fingerprint, byte_offset, updated_at) VALUES (?, ?, ?, ?)
                ON CONFLICT (source) DO UPDATE SET fingerprint = excluded.fingerprint, byte_offset = excluded.byte_offset,
                                                  updated_at = excluded.updated_at""")
                .params(cursor.source(), cursor.fingerprint(), cursor.offset(), now.toString())
                .update();
    }
}
