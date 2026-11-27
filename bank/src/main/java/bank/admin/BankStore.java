package bank.admin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class BankStore {
    static final int PAGE_SIZE = 20;
    private static final String CUSTOMERS = """
            SELECT c.*, (SELECT count(*) FROM banking_account a WHERE a.customer_id = c.id) AS account_count
            FROM banking_customer c
            """;
    private static final String ACCOUNTS = """
            SELECT a.*, c.full_name AS owner, c.customer_id AS owner_code
            FROM banking_account a JOIN banking_customer c ON c.id = a.customer_id
            """;
    private static final String ACCOUNT_ORDER = " ORDER BY a.opened_at DESC, a.id DESC";
    private static final String POSTING_ORDER = " ORDER BY p.recorded_at DESC, p.id DESC";
    private static final String POSTINGS = """
            SELECT p.*, s.number AS source_number, sc.full_name AS source_name,
                d.number AS destination_number, dc.full_name AS destination_name, u.email AS actor_email
            FROM banking_posting p
            LEFT JOIN banking_account s ON s.id = p.source_id
            LEFT JOIN banking_customer sc ON sc.id = s.customer_id
            LEFT JOIN banking_account d ON d.id = p.destination_id
            LEFT JOIN banking_customer dc ON dc.id = d.customer_id
            JOIN banking_administrator u ON u.id = p.actor_id
            """;
    private final JdbcClient db;
    private final ObjectMapper json;

    record Totals(long customers, long accounts, long transactions, BigDecimal balance) {}
    record Customer(long id, String customerId, String fullName, String email, String phone,
                    String address, OffsetDateTime registeredAt, long accountCount) {}
    record Account(long id, String number, long customerId, String owner, String ownerCode,
                   String kind, String status, BigDecimal balance, OffsetDateTime openedAt) {}
    record Posting(UUID id, String reference, String kind, String status, Long sourceId, String sourceNumber,
                   String sourceName, Long destinationId, String destinationNumber, String destinationName,
                   BigDecimal amount, String currency, String reason, String actorEmail, OffsetDateTime recordedAt) {}
    record Page<T>(List<T> rows, long count, int number) {
        public long first() { return count == 0 ? 0 : (number - 1L) * PAGE_SIZE + 1; }
        public long last() { return (number - 1L) * PAGE_SIZE + rows.size(); }
        public boolean hasNext() { return last() < count; }
    }

    BankStore(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    Totals totals() {
        return db.sql("""
                SELECT (SELECT count(*) FROM banking_customer) AS customers,
                       count(*) AS accounts, (SELECT count(*) FROM banking_posting) AS transactions,
                       coalesce(sum(balance), 0) AS balance
                FROM banking_account
                """).query(Totals.class).single();
    }

    Page<Customer> customers(String query, int page) {
        String q = query.toLowerCase(Locale.ROOT);
        String digits = q.matches("[0-9+ ()-]+") ? q.replaceAll("[^0-9]", "") : "";
        String sql = CUSTOMERS + """
                WHERE position(:q in lower(full_name)) > 0 OR position(:q in lower(customer_id)) > 0
                   OR position(:q in lower(email)) > 0 OR position(:q in phone) > 0
                   OR (:digits <> '' AND position(:digits in phone) > 0)
                """;
        return page(sql, " ORDER BY c.registered_at DESC, c.id DESC", Customer.class,
                Map.of("q", q, "digits", digits), page);
    }

    Customer customer(long id) {
        return db.sql(CUSTOMERS + "WHERE c.id = :id")
                .param("id", id).query(Customer.class).optional().orElseThrow(Input::notFound);
    }

    @Transactional
    public long saveCustomer(Long id, String name, String email, String phone, String address, long actor) {
        var fields = Map.of("name", name, "email", email, "phone", phone, "address", address);
        if (id == null) {
            String code = Input.code("C-", 14);
            long created = db.sql("""
                    INSERT INTO banking_customer (customer_id, full_name, email, phone, address, registered_at)
                    VALUES (:code, :name, :email, :phone, :address, now()) RETURNING id
                    """).params(fields).param("code", code).query(Long.class).single();
            audit(actor, "customer.created", code, Map.of());
            return created;
        }
        String code = db.sql("""
                UPDATE banking_customer SET full_name = :name, email = :email, phone = :phone, address = :address
                WHERE id = :id RETURNING customer_id
                """).params(fields).param("id", id).query(String.class).optional().orElseThrow(Input::notFound);
        audit(actor, "customer.updated", code, Map.of());
        return id;
    }

    @Transactional
    public boolean deleteCustomer(long id, long actor) {
        String code = db.sql("SELECT customer_id FROM banking_customer WHERE id = :id FOR UPDATE")
                .param("id", id).query(String.class).optional().orElseThrow(Input::notFound);
        int deleted = db.sql("""
                DELETE FROM banking_customer c WHERE c.id = :id AND NOT EXISTS
                    (SELECT 1 FROM banking_account a WHERE a.customer_id = c.id)
                """).param("id", id).update();
        if (deleted == 0) return false;
        audit(actor, "customer.deleted", code, Map.of());
        return true;
    }

    Account account(long id) {
        return db.sql(ACCOUNTS + "WHERE a.id = :id").param("id", id)
                .query(Account.class).optional().orElseThrow(Input::notFound);
    }

    List<Account> customerAccounts(long id) {
        return db.sql(ACCOUNTS + "WHERE a.customer_id = :id" + ACCOUNT_ORDER)
                .param("id", id).query(Account.class).list();
    }

    Page<Account> accounts(String query, String kind, String status, int page) {
        String q = query.toLowerCase(Locale.ROOT);
        String sql = ACCOUNTS + """
                WHERE (position(:number in a.number) > 0 OR position(:q in lower(c.full_name)) > 0
                       OR position(:q in lower(c.customer_id)) > 0)
                AND (:kind = '' OR a.kind = :kind) AND (:status = '' OR a.status = :status)
                """;
        return page(sql, ACCOUNT_ORDER, Account.class,
                Map.of("q", q, "number", q.replace(" ", ""), "kind", kind, "status", status), page);
    }

    @Transactional
    public void editAccount(long id, String kind, String status, long actor) {
        Account previous = db.sql(ACCOUNTS + "WHERE a.id = :id FOR UPDATE OF a")
                .param("id", id).query(Account.class).optional().orElseThrow(Input::notFound);
        if (kind.equals(previous.kind()) && status.equals(previous.status())) return;
        db.sql("UPDATE banking_account SET kind = :kind, status = :status WHERE id = :id")
                .param("kind", kind).param("status", status).param("id", id).update();
        audit(actor, "account.updated", previous.number(), Map.of("previous_type", previous.kind(),
                "previous_status", previous.status(), "account_type", kind, "status", status));
    }

    List<Posting> recentPostings(Long account, int limit) {
        String where = account == null ? "" : "WHERE p.source_id = :account OR p.destination_id = :account";
        var query = db.sql(POSTINGS + where + POSTING_ORDER + " LIMIT :limit").param("limit", limit);
        if (account != null) query.param("account", account);
        return query.query(Posting.class).list();
    }

    /** Balance from completed postings recorded before the given time. */
    BigDecimal balanceBefore(long account, OffsetDateTime time) {
        return db.sql("""
                SELECT coalesce(sum(CASE WHEN destination_id = :account THEN amount ELSE -amount END), 0)
                FROM banking_posting
                WHERE status = 'completed' AND (source_id = :account OR destination_id = :account) AND recorded_at < :time
                """).param("account", account).param("time", time).query(BigDecimal.class).single();
    }

    /** Postings for one account in [start, end), oldest first. */
    List<Posting> statementPostings(long account, OffsetDateTime start, OffsetDateTime end) {
        return db.sql(POSTINGS + """
                WHERE (p.source_id = :account OR p.destination_id = :account)
                AND p.recorded_at >= :start AND p.recorded_at < :end
                ORDER BY p.recorded_at, p.id
                """).param("account", account).param("start", start).param("end", end).query(Posting.class).list();
    }

    Posting posting(UUID id) {
        return db.sql(POSTINGS + "WHERE p.id = :id").param("id", id)
                .query(Posting.class).optional().orElseThrow(Input::notFound);
    }

    Page<Posting> postings(String query, String kind, String status, OffsetDateTime start, OffsetDateTime end, int page) {
        String q = query.toLowerCase(Locale.ROOT);
        String sql = POSTINGS + """
                WHERE (position(:q in cast(p.id as text)) > 0 OR position(:q in lower(p.reference)) > 0
                       OR position(:number in s.number) > 0 OR position(:number in d.number) > 0
                       OR position(:q in lower(sc.full_name)) > 0 OR position(:q in lower(dc.full_name)) > 0)
                AND (:kind = '' OR p.kind = :kind) AND (:status = '' OR p.status = :status)
                """;
        var params = new LinkedHashMap<String, Object>();
        params.putAll(Map.of("q", q, "number", q.replace(" ", ""), "kind", kind, "status", status));
        if (start != null) {
            sql += " AND p.recorded_at >= :start";
            params.put("start", start);
        }
        if (end != null) {
            sql += " AND p.recorded_at < :end";
            params.put("end", end);
        }
        return page(sql, POSTING_ORDER, Posting.class, params, page);
    }

    void audit(long actor, String action, String target, Map<String, ?> details) {
        try {
            db.sql("""
                    INSERT INTO banking_auditevent (actor_id, action, target, detail, recorded_at)
                    VALUES (:actor, :action, :target, cast(:details as jsonb), now())
                    """).param("actor", actor).param("action", action).param("target", target)
                    .param("details", json.writeValueAsString(details)).update();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not encode audit event.", e);
        }
    }

    private <T> Page<T> page(String sql, String order, Class<T> type, Map<String, ?> params, int requested) {
        long total = db.sql("SELECT count(*) FROM (" + sql + ") results")
                .params(params).query(Long.class).single();
        int number = (int) Math.clamp(requested, 1, Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE));
        List<T> rows = db.sql(sql + order + " LIMIT :size OFFSET :offset").params(params)
                .param("size", PAGE_SIZE).param("offset", (number - 1L) * PAGE_SIZE).query(type).list();
        return new Page<>(rows, total, number);
    }
}
