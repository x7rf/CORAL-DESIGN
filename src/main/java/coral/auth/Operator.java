package coral.auth;

import java.time.Instant;

/** A person who can sign in to the dashboard. The password is stored only as a BCrypt hash. */
public record Operator(long id, String username, String passwordHash, Instant createdAt) {
}
