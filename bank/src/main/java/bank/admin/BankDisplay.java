package bank.admin;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component("bank")
public class BankDisplay {
    static final Map<String, String> ACCOUNT_TYPES = Map.of("savings", "Savings", "current", "Current");
    static final Map<String, String> ACCOUNT_STATUSES = Map.of("active", "Active", "frozen", "Frozen", "closed", "Closed");
    static final Map<String, String> POSTING_TYPES = Map.of("opening", "Opening deposit", "deposit", "Deposit",
            "withdrawal", "Withdrawal", "transfer", "Transfer");
    static final Map<String, String> POSTING_STATUSES = Map.of("completed", "Completed", "failed", "Failed");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("d MMM uuuu, HH:mm z", Locale.ENGLISH);
    final String currency;
    final ZoneId zone;

    BankDisplay(@Value("${bank.currency}") String currency, @Value("${bank.time-zone}") String zone) {
        if (!currency.matches("[A-Z]{3}")) throw new IllegalArgumentException("BANK_CURRENCY must be a three-letter uppercase code.");
        this.currency = currency;
        this.zone = ZoneId.of(zone);
    }

    public String money(BigDecimal amount, String code) {
        return String.format(Locale.US, "%s %,.2f", code, amount);
    }

    public String money(BigDecimal amount) {
        return money(amount, currency);
    }

    public String date(OffsetDateTime value) {
        return DATE.format(value.atZoneSameInstant(zone));
    }

    public String timestamp(OffsetDateTime value) {
        return TIMESTAMP.format(value.atZoneSameInstant(zone));
    }

    public String label(String value) {
        if (value.equals("opening")) return "Opening deposit";
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }
}
