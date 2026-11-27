package bank.admin;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class MoneyService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcClient db;
    private final BankStore store;
    private final BankDisplay bank;

    record Opened(long id, String number, long openedById) {}
    record Review(UUID id, String kind, Long sourceId, String sourceNumber, String sourceName,
                  Long destinationId, String destinationNumber, String destinationName, BigDecimal amount,
                  String currency, UUID postingId) {}
    record LockedAccount(long id, String status, BigDecimal balance) {}

    MoneyService(JdbcClient db, BankStore store, BankDisplay bank) {
        this.db = db;
        this.store = store;
        this.bank = bank;
    }

    @Transactional
    public Opened open(String customerCode, String kind, BigDecimal amount, UUID submission, long actor) {
        long customer = db.sql("SELECT id FROM banking_customer WHERE customer_id = upper(:code) FOR UPDATE")
                .param("code", customerCode).query(Long.class).optional()
                .orElseThrow(() -> new IllegalArgumentException("Enter the ID of an existing customer."));
        while (true) {
            String number = Long.toString(RANDOM.nextLong(10_000_000_000_000L, 100_000_000_000_000L));
            var inserted = db.sql("""
                    INSERT INTO banking_account
                        (number, customer_id, kind, status, balance, opened_at, opening_key, opened_by_id)
                    VALUES (:number, :customer, :kind, 'active', :amount, now(), :submission, :actor)
                    ON CONFLICT DO NOTHING RETURNING id, number, opened_by_id
                    """).param("number", number).param("customer", customer).param("kind", kind)
                    .param("amount", amount).param("submission", submission).param("actor", actor)
                    .query(Opened.class).optional();
            if (inserted.isPresent()) {
                Opened account = inserted.get();
                store.audit(actor, "account.created", account.number(), Map.of("customer", customerCode, "account_type", kind));
                if (amount.signum() > 0) {
                    record(null, "opening", null, account.id(), amount, bank.currency, "", actor);
                }
                return account;
            }
            var existing = db.sql("SELECT id, number, opened_by_id FROM banking_account WHERE opening_key = :key")
                    .param("key", submission).query(Opened.class).optional();
            if (existing.isPresent()) {
                if (existing.get().openedById() != actor) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
                return existing.get();
            }
            // The randomly generated account number collided. Try another number.
        }
    }

    long accountId(String number) {
        return db.sql("SELECT id FROM banking_account WHERE number = :number")
                .param("number", number.replace(" ", "")).query(Long.class).optional()
                .orElseThrow(() -> new IllegalArgumentException("Enter an existing account number."));
    }

    @Transactional
    public void createReview(UUID id, String kind, Long source, Long destination, BigDecimal amount, long actor) {
        int count = db.sql("""
                INSERT INTO banking_moneyreview (id, kind, source_id, destination_id, amount, currency, actor_id, created_at)
                VALUES (:id, :kind, :source, :destination, :amount, :currency, :actor, now())
                ON CONFLICT (id) DO NOTHING
                """).param("id", id).param("kind", kind).param("source", source).param("destination", destination)
                .param("amount", amount).param("currency", bank.currency).param("actor", actor).update();
        if (count == 0) review(id, actor);
    }

    Review review(UUID id, long actor) {
        return db.sql("""
                SELECT r.*, s.number AS source_number, sc.full_name AS source_name,
                    d.number AS destination_number, dc.full_name AS destination_name, p.id AS posting_id
                FROM banking_moneyreview r
                LEFT JOIN banking_account s ON s.id = r.source_id
                LEFT JOIN banking_customer sc ON sc.id = s.customer_id
                LEFT JOIN banking_account d ON d.id = r.destination_id
                LEFT JOIN banking_customer dc ON dc.id = d.customer_id
                LEFT JOIN banking_posting p ON p.review_id = r.id
                WHERE r.id = :id AND r.actor_id = :actor
                """).param("id", id).param("actor", actor).query(Review.class).optional().orElseThrow(Input::notFound);
    }

    @Transactional
    public UUID confirm(UUID id, long actor) {
        db.sql("SELECT id FROM banking_moneyreview WHERE id = :id AND actor_id = :actor FOR UPDATE")
                .param("id", id).param("actor", actor).query(UUID.class).optional().orElseThrow(Input::notFound);
        Review review = review(id, actor);
        if (review.postingId() != null) return review.postingId();

        List<LockedAccount> accounts = db.sql("""
                SELECT id, status, balance FROM banking_account
                WHERE id IN (:source, :destination) ORDER BY id FOR UPDATE
                """).param("source", review.sourceId()).param("destination", review.destinationId())
                .query(LockedAccount.class).list();
        LockedAccount source = findLocked(accounts, review.sourceId());
        LockedAccount destination = findLocked(accounts, review.destinationId());
        String reason = rejection(source, destination, review.amount());
        if (reason.isEmpty()) {
            if (source != null) updateBalance(source.id(), review.amount().negate());
            if (destination != null) updateBalance(destination.id(), review.amount());
        }
        return record(id, review.kind(), review.sourceId(), review.destinationId(),
                review.amount(), review.currency(), reason, actor);
    }

    private static LockedAccount findLocked(List<LockedAccount> accounts, Long id) {
        if (id == null) return null;
        return accounts.stream().filter(account -> account.id() == id).findFirst().orElseThrow(Input::notFound);
    }

    private static String rejection(LockedAccount source, LockedAccount destination, BigDecimal amount) {
        if (source != null && destination != null && source.id() == destination.id()) return "Choose two different accounts.";
        if (source != null && !source.status().equals("active")) return "The source account is not Active.";
        if (destination != null && !destination.status().equals("active")) return "The destination account is not Active.";
        if (source != null && source.balance().compareTo(amount) < 0) return "Insufficient funds.";
        if (destination != null && destination.balance().add(amount).compareTo(Input.MAX_AMOUNT) > 0) {
            return "The destination account would exceed its maximum balance.";
        }
        return "";
    }

    private void updateBalance(long id, BigDecimal change) {
        db.sql("UPDATE banking_account SET balance = balance + :change WHERE id = :id")
                .param("id", id).param("change", change).update();
    }

    private UUID record(UUID review, String kind, Long source, Long destination, BigDecimal amount,
                        String currency, String reason, long actor) {
        UUID id = UUID.randomUUID();
        String reference = Input.code("REF-", 16);
        String status = reason.isEmpty() ? "completed" : "failed";
        db.sql("""
                INSERT INTO banking_posting (id, reference, review_id, kind, status, source_id, destination_id, amount,
                    currency, reason, actor_id, recorded_at)
                VALUES (:id, :reference, :review, :kind, :status, :source, :destination, :amount,
                    :currency, :reason, :actor, now())
                """).param("id", id).param("reference", reference).param("review", review).param("kind", kind)
                .param("status", status).param("source", source).param("destination", destination).param("amount", amount)
                .param("currency", currency).param("reason", reason).param("actor", actor).update();
        store.audit(actor, "posting." + status, reference,
                Map.of("kind", kind, "amount", amount.toPlainString(), "currency", currency, "reason", reason));
        return id;
    }
}
