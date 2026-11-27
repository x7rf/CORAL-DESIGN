package bank.admin;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Synthetic demo data for CORAL scenarios (CON-01): a demo administrator from the environment, three fictional
 * customers with one account each, and postings in October to December 2026. Runs only when bank.demo-seed=true,
 * and only into a database with no customers, so restarts never duplicate it.
 * Three customers also means the top-five report has fewer than five rows.
 */
@Component
@ConditionalOnProperty(name = "bank.demo-seed", havingValue = "true")
class DemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DemoSeed.class);
    private final JdbcClient db;
    private final Administrators administrators;
    private final TransactionTemplate transaction;
    private final String adminEmail;
    private final String adminPassword;

    DemoSeed(JdbcClient db, Administrators administrators, TransactionTemplate transaction,
             @Value("${bank.demo-admin.email:}") String adminEmail,
             @Value("${bank.demo-admin.password:}") String adminPassword) {
        this.db = db;
        this.administrators = administrators;
        this.transaction = transaction;
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        createAdministrator();
        Long actor = db.sql("SELECT min(id) FROM banking_administrator").query(Long.class).optional().orElse(null);
        if (actor == null) {
            log.warn("Demo data not loaded: no administrator. Set BANK_DEMO_ADMIN_EMAIL and BANK_DEMO_ADMIN_PASSWORD.");
            return;
        }
        if (db.sql("SELECT count(*) FROM banking_customer").query(Long.class).single() > 0) {
            return;
        }
        transaction.executeWithoutResult(status -> load(actor));
        log.info("Loaded synthetic demo data: 3 customers, 3 accounts, 8 postings");
    }

    private void createAdministrator() {
        boolean none = db.sql("SELECT count(*) FROM banking_administrator").query(Long.class).single() == 0;
        if (!none || adminEmail.isBlank()) return;
        if (adminPassword.length() < 12 || adminPassword.length() > 256 || adminPassword.isBlank()) {
            log.warn("Demo administrator not created: BANK_DEMO_ADMIN_PASSWORD must have 12 to 256 characters.");
            return;
        }
        administrators.create(Input.email(adminEmail), adminPassword.toCharArray());
        log.info("Created the demo administrator {}", adminEmail);
    }

    private void load(long actor) {
        long noura = customer("C-5EED0000000001", "Noura Example", "noura@example.test", "+966500000001", "2026-09-28T09:00:00+03:00");
        long faisal = customer("C-5EED0000000002", "Faisal Example", "faisal@example.test", "+966500000002", "2026-09-29T09:00:00+03:00");
        long sara = customer("C-5EED0000000003", "Sara Example", "sara@example.test", "+966500000003", "2026-09-30T09:00:00+03:00");
        long savings = account("40000000000001", noura, "savings", "4950.00", "2026-10-01T10:00:00+03:00", actor);
        long current = account("40000000000002", faisal, "current", "1400.00", "2026-10-02T10:00:00+03:00", actor);
        long sarasSavings = account("40000000000003", sara, "savings", "875.50", "2026-10-03T10:00:00+03:00", actor);
        posting(1, "opening", null, savings, "5000.00", "", "2026-10-01T10:00:00+03:00", actor);
        posting(2, "opening", null, current, "1200.00", "", "2026-10-02T10:00:00+03:00", actor);
        posting(3, "opening", null, sarasSavings, "800.00", "", "2026-10-03T10:00:00+03:00", actor);
        posting(4, "deposit", null, savings, "250.00", "", "2026-11-03T11:15:00+03:00", actor);
        posting(5, "transfer", savings, current, "300.00", "", "2026-11-10T12:30:00+03:00", actor);
        posting(6, "withdrawal", current, null, "100.00", "", "2026-11-15T14:45:00+03:00", actor);
        posting(7, "withdrawal", sarasSavings, null, "2000.00", "Insufficient funds.", "2026-11-20T09:05:00+03:00", actor);
        posting(8, "deposit", null, sarasSavings, "75.50", "", "2026-12-05T16:20:00+03:00", actor);
    }

    private long customer(String code, String name, String email, String phone, String registered) {
        return db.sql("""
                INSERT INTO banking_customer (customer_id, full_name, email, phone, address, registered_at)
                VALUES (:code, :name, :email, :phone, 'Riyadh', :registered) RETURNING id
                """).param("code", code).param("name", name).param("email", email).param("phone", phone)
                .param("registered", OffsetDateTime.parse(registered)).query(Long.class).single();
    }

    private long account(String number, long customer, String kind, String balance, String opened, long actor) {
        return db.sql("""
                INSERT INTO banking_account (number, customer_id, kind, status, balance, opened_at, opening_key, opened_by_id)
                VALUES (:number, :customer, :kind, 'active', :balance, :opened, :key, :actor) RETURNING id
                """).param("number", number).param("customer", customer).param("kind", kind)
                .param("balance", new BigDecimal(balance)).param("opened", OffsetDateTime.parse(opened))
                .param("key", UUID.nameUUIDFromBytes(number.getBytes())).param("actor", actor).query(Long.class).single();
    }

    private void posting(int n, String kind, Long source, Long destination, String amount, String reason,
                         String recorded, long actor) {
        db.sql("""
                INSERT INTO banking_posting (id, reference, kind, status, source_id, destination_id, amount,
                    currency, reason, actor_id, recorded_at)
                VALUES (:id, :reference, :kind, :status, :source, :destination, :amount, 'SAR', :reason, :actor, :recorded)
                """).param("id", UUID.nameUUIDFromBytes(("seed-posting-" + n).getBytes()))
                .param("reference", String.format("REF-5EED%012d", n)).param("kind", kind)
                .param("status", reason.isEmpty() ? "completed" : "failed").param("source", source)
                .param("destination", destination).param("amount", new BigDecimal(amount)).param("reason", reason)
                .param("actor", actor).param("recorded", OffsetDateTime.parse(recorded)).update();
    }
}
