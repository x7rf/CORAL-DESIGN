package coral.auth;

import java.time.Clock;
import java.time.Instant;
import java.util.regex.Pattern;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import coral.audit.AuditLog;

/** Creates operators with salted password hashes (NFR-04). */
@Service
public class OperatorService {

    static final int MIN_PASSWORD_LENGTH = 12;
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._-]{2,31}");

    private final OperatorRepository operators;
    private final PasswordEncoder encoder;
    private final AuditLog audit;
    private final Clock clock;

    public OperatorService(OperatorRepository operators, PasswordEncoder encoder, AuditLog audit, Clock clock) {
        this.operators = operators;
        this.encoder = encoder;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public void create(String username, String password, String createdBy) {
        String name = username == null ? "" : username.trim().toLowerCase();
        if (!USERNAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Operator username must be 3-32 characters: lowercase letters, digits, '.', '_' or '-'");
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("Operator password must be at least " + MIN_PASSWORD_LENGTH + " characters");
        }
        if (operators.exists(name)) {
            throw new IllegalArgumentException("Operator '" + name + "' already exists");
        }
        Instant now = clock.instant();
        operators.insert(name, encoder.encode(password), now);
        audit.record(null, createdBy, "OPERATOR_CREATED", name);
    }
}
