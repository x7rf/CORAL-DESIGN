package bank.admin;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class Administrators {
    private static final int ITERATIONS = 1_000_000;
    private static final Duration LOGIN_WINDOW = Duration.ofMinutes(15);
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcClient db;
    private final String dummyHash = hash("unused account".toCharArray());

    record Staff(long id, String email) implements Principal {
        @Override public String getName() {
            return email;
        }
    }

    record Attempt(Staff staff, boolean throttled) {}
    record Credentials(long id, String email, String password, boolean isActive, boolean isStaff) {}
    record Bucket(OffsetDateTime started, int failures) {}

    Administrators(JdbcClient db) {
        this.db = db;
    }

    void create(String email, char[] password) {
        int count = db.sql("""
                INSERT INTO banking_administrator
                    (email, password, first_name, last_name, is_staff, is_active, is_superuser, date_joined)
                VALUES (:email, :password, '', '', TRUE, TRUE, TRUE, now())
                ON CONFLICT DO NOTHING
                """).param("email", normalize(email)).param("password", hash(password)).update();
        if (count == 0) throw new IllegalArgumentException("That administrator email already exists.");
    }

    boolean active(Staff staff) {
        return db.sql("SELECT is_staff AND is_active FROM banking_administrator WHERE id = :id")
                .param("id", staff.id()).query(Boolean.class).optional().orElse(false);
    }

    @Transactional
    public Attempt authenticate(String email, char[] password, String peer) {
        email = normalize(email);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String emailKey = "email:" + digest(email);
        String peerKey = "ip:" + digest(peer);
        Bucket emailBucket = bucket(emailKey, now);
        Bucket peerBucket = bucket(peerKey, now);
        if (emailBucket.failures() >= 6 || peerBucket.failures() >= 20) {
            return new Attempt(null, true);
        }
        var user = db.sql("""
                SELECT id, email, password, is_active, is_staff FROM banking_administrator
                WHERE lower(email) = :email
                """).param("email", email).query(Credentials.class).optional().orElse(null);
        String stored = user == null ? dummyHash : user.password();
        boolean valid = password.length <= 4096 && matches(password, stored);
        if (valid && user != null && user.isActive() && user.isStaff()) {
            db.sql("UPDATE banking_administrator SET last_login = now() WHERE id = :id")
                    .param("id", user.id()).update();
            return new Attempt(new Staff(user.id(), user.email()), false);
        }
        fail(emailKey, emailBucket);
        fail(peerKey, peerBucket);
        return new Attempt(null, false);
    }

    private Bucket bucket(String key, OffsetDateTime now) {
        db.sql("""
                INSERT INTO banking_loginbucket (key, started, failures) VALUES (:key, :now, 0)
                ON CONFLICT DO NOTHING
                """).param("key", key).param("now", now).update();
        Bucket bucket = db.sql("SELECT started, failures FROM banking_loginbucket WHERE key = :key FOR UPDATE")
                .param("key", key).query(Bucket.class).single();
        return Duration.between(bucket.started(), now).compareTo(LOGIN_WINDOW) >= 0
                ? new Bucket(now, 0) : bucket;
    }

    private void fail(String key, Bucket bucket) {
        db.sql("UPDATE banking_loginbucket SET started = :started, failures = :failures WHERE key = :key")
                .param("key", key).param("started", bucket.started())
                .param("failures", bucket.failures() + 1).update();
    }

    private static String normalize(String email) {
        return Input.text(email).toLowerCase(Locale.ROOT);
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // Django's default PBKDF2 format keeps existing staff accounts usable after migration.
    private static String hash(char[] password) {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        String salt = HexFormat.of().formatHex(bytes);
        return "pbkdf2_sha256$" + ITERATIONS + "$" + salt + "$"
                + Base64.getEncoder().encodeToString(derive(password, salt, ITERATIONS));
    }

    private static boolean matches(char[] password, String encoded) {
        String[] fields = encoded.split("\\$", -1);
        if (fields.length != 4 || !fields[0].equals("pbkdf2_sha256")) return false;
        try {
            int iterations = Integer.parseInt(fields[1]);
            if (iterations < 1 || iterations > 5_000_000 || fields[2].isEmpty()) return false;
            byte[] expected = Base64.getDecoder().decode(fields[3]);
            return MessageDigest.isEqual(expected, derive(password, fields[2], iterations));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] derive(char[] password, String salt, int iterations) {
        var spec = new PBEKeySpec(password, salt.getBytes(StandardCharsets.UTF_8), iterations, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 is unavailable.", e);
        } finally {
            spec.clearPassword();
        }
    }
}
