package bank.admin;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Monthly account statements: opening balance, the month's transactions, money in and out, and closing balance. */
@Service
class StatementService {
    private static final Logger log = LoggerFactory.getLogger(StatementService.class);
    private final BankStore store;
    private final BankDisplay bank;

    record Statement(BankStore.Account account, YearMonth month, BigDecimal openingBalance, BigDecimal moneyIn,
                     BigDecimal moneyOut, BigDecimal closingBalance, List<BankStore.Posting> postings) {}

    StatementService(BankStore store, BankDisplay bank) {
        this.store = store;
        this.bank = bank;
    }

    Statement statement(long accountId, YearMonth month) {
        BankStore.Account account = store.account(accountId);
        OffsetDateTime start = periodStart(month).atStartOfDay(bank.zone).toOffsetDateTime();
        OffsetDateTime end = periodEnd(month).atStartOfDay(bank.zone).toOffsetDateTime();
        BigDecimal opening = store.balanceBefore(accountId, start);
        List<BankStore.Posting> postings = store.statementPostings(accountId, start, end);
        BigDecimal in = BigDecimal.ZERO;
        BigDecimal out = BigDecimal.ZERO;
        for (BankStore.Posting posting : postings) {
            if (!posting.status().equals("completed")) continue;
            if (Long.valueOf(accountId).equals(posting.destinationId())) in = in.add(posting.amount());
            if (Long.valueOf(accountId).equals(posting.sourceId())) out = out.add(posting.amount());
        }
        log.info("Statement prepared for account {}, period {}: {} transactions", account.number(), month, postings.size());
        return new Statement(account, month, opening, in, out, opening.add(in).subtract(out), postings);
    }

    /** The first day of the statement period. */
    static LocalDate periodStart(YearMonth month) {
        return LocalDate.of(month.getYear(), month.getMonthValue(), 1);
    }

    /** The first day after the statement period. */
    static LocalDate periodEnd(YearMonth month) {
        return LocalDate.of(month.getYear(), month.getMonthValue() + 1, 1);
    }
}
