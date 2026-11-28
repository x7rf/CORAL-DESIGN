package coral.auth;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import coral.audit.AuditLog;
import coral.notification.OperatorEmails;

/**
 * Adds another operator to an existing CORAL database (the first one comes from .env, FirstOperatorInitializer).
 * It runs without the web app or the worker, so it never touches validators, the bank or the schedule:
 *
 * <pre>scripts/add-operator.sh &lt;username&gt; [email]</pre>
 *
 * The password comes from the CORAL_NEW_OPERATOR_PASSWORD environment variable, never from the command line, so it
 * stays out of shell history and process lists. The rules are the first operator's: a 3-32 character lowercase
 * username and a password of at least 12 characters, stored as a BCrypt hash (NFR-04).
 */
public final class AddOperator {

    private AddOperator() {
    }

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Usage: AddOperator <username> [email]  (password in CORAL_NEW_OPERATOR_PASSWORD)");
            System.exit(2);
        }
        String password = System.getenv().getOrDefault("CORAL_NEW_OPERATOR_PASSWORD", "");
        Path database = Path.of(System.getenv().getOrDefault("CORAL_DATA_DIR", "data"), "coral.db");
        if (!Files.isRegularFile(database)) {
            System.err.println("No CORAL database at " + database + ". Start CORAL once first.");
            System.exit(1);
        }
        try {
            String created = add(database, args[0], password, args.length == 2 ? args[1] : "");
            System.out.println("Added operator '" + created + "'" + (args.length == 2 ? " with alerts to " + args[1] : "") + ".");
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    /** Creates the operator (and its alert address, if given) in the database file; returns the stored username. */
    static String add(Path database, String username, String password, String email) {
        if (!email.isBlank() && !OperatorEmails.valid(email)) {
            throw new IllegalArgumentException("'" + email + "' is not an email address");
        }
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(10_000); // CORAL may be writing at the same moment; SQLite serialises the two writers
        SQLiteDataSource source = new SQLiteDataSource(config);
        source.setUrl("jdbc:sqlite:" + database);
        JdbcClient jdbc = JdbcClient.create(source);
        Clock clock = Clock.systemUTC();
        OperatorRepository operators = new OperatorRepository(jdbc);
        new OperatorService(operators, new BCryptPasswordEncoder(), new AuditLog(jdbc, clock), clock)
                .create(username, password, "system");
        String name = username.trim().toLowerCase();
        if (!email.isBlank()) {
            new OperatorEmails(jdbc).set(name, email.trim(), clock.instant());
        }
        return name;
    }
}
