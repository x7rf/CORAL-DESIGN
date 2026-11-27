package coral.auth;

import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OperatorRepository {

    private final JdbcClient jdbc;

    public OperatorRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Operator> findByUsername(String username) {
        return jdbc.sql("SELECT id, username, password_hash, created_at FROM operator WHERE username = ?")
                .param(username)
                .query((rs, n) -> new Operator(rs.getLong("id"), rs.getString("username"),
                        rs.getString("password_hash"), Instant.parse(rs.getString("created_at"))))
                .optional();
    }

    public boolean exists(String username) {
        return findByUsername(username).isPresent();
    }

    public long count() {
        return jdbc.sql("SELECT count(*) FROM operator").query(Long.class).single();
    }

    public void insert(String username, String passwordHash, Instant now) {
        jdbc.sql("INSERT INTO operator (username, password_hash, created_at) VALUES (?, ?, ?)")
                .params(username, passwordHash, now.toString())
                .update();
    }
}
