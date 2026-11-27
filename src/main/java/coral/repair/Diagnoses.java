package coral.repair;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import coral.Db;

/** Root-cause statements (FR-06). Append-only in the database: a saved diagnosis never changes. */
@Repository
public class Diagnoses {

    public record Diagnosis(long id, long cycleId, String revision, String model, String faultyClass, String faultyMethod,
                            String cause, String logQuote, String stackFrame, String sourceFile, int sourceStart,
                            int sourceEnd, String sourceExcerpt, Instant createdAt) {

        /** Class.method, for notes and the history page. */
        public String location() {
            return faultyClass.substring(faultyClass.lastIndexOf('.') + 1) + "." + faultyMethod;
        }
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    public Diagnoses(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public long save(Diagnosis d) {
        return jdbc.sql("""
                INSERT INTO diagnosis (cycle_id, revision, model, faulty_class, faulty_method, cause, log_quote, stack_frame,
                                       source_file, source_start, source_end, source_excerpt, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                .params(d.cycleId(), d.revision(), d.model(), d.faultyClass(), d.faultyMethod(), d.cause(), d.logQuote(),
                        d.stackFrame(), d.sourceFile(), d.sourceStart(), d.sourceEnd(), d.sourceExcerpt(),
                        clock.instant().toString())
                .query(Long.class).single();
    }

    public Optional<Diagnosis> latestFor(long cycleId) {
        return jdbc.sql("SELECT * FROM diagnosis WHERE cycle_id = ? ORDER BY id DESC LIMIT 1").param(cycleId)
                .query((rs, n) -> new Diagnosis(rs.getLong("id"), rs.getLong("cycle_id"), rs.getString("revision"),
                        rs.getString("model"), rs.getString("faulty_class"), rs.getString("faulty_method"),
                        rs.getString("cause"), rs.getString("log_quote"), rs.getString("stack_frame"),
                        rs.getString("source_file"), rs.getInt("source_start"), rs.getInt("source_end"),
                        rs.getString("source_excerpt"), Db.instant(rs, "created_at")))
                .optional();
    }
}
