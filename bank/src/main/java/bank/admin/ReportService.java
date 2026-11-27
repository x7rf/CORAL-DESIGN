package bank.admin;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Management reports. */
@Service
class ReportService {
    static final int TOP_CUSTOMERS = 5;
    private final JdbcClient db;

    record CustomerBalance(long id, String customerId, String fullName, long accounts, BigDecimal balance) {}

    ReportService(JdbcClient db) {
        this.db = db;
    }

    /** The customers with the largest combined balance, largest first. */
    List<CustomerBalance> topCustomers() {
        List<CustomerBalance> ranked = db.sql("""
                SELECT c.id, c.customer_id, c.full_name, count(a.id) AS accounts, coalesce(sum(a.balance), 0) AS balance
                FROM banking_customer c LEFT JOIN banking_account a ON a.customer_id = c.id
                GROUP BY c.id ORDER BY balance DESC, c.id
                """).query(CustomerBalance.class).list();
        return ranked.subList(0, TOP_CUSTOMERS);
    }
}
