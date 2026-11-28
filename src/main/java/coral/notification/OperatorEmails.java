package coral.notification;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Where each operator's alerts go (D-16). Only operators that exist and have an address are listed. */
@Repository
public class OperatorEmails {

    public record Address(String username, String email) {
    }

    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+");

    private final JdbcClient jdbc;

    public OperatorEmails(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public static boolean valid(String email) {
        return email != null && email.length() <= 254 && EMAIL.matcher(email).matches();
    }

    public void set(String username, String email, Instant now) {
        if (!valid(email)) {
            throw new IllegalArgumentException("Not an email address: " + email);
        }
        jdbc.sql("""
                INSERT INTO operator_email (username, email, updated_at) VALUES (?, ?, ?)
                ON CONFLICT (username) DO UPDATE SET email = excluded.email, updated_at = excluded.updated_at""")
                .params(username.toLowerCase(), email.strip(), now.toString())
                .update();
    }

    public List<Address> all() {
        return jdbc.sql("""
                SELECT o.username, e.email FROM operator o JOIN operator_email e ON e.username = o.username
                ORDER BY o.username""")
                .query((rs, n) -> new Address(rs.getString("username"), rs.getString("email")))
                .list();
    }
}
