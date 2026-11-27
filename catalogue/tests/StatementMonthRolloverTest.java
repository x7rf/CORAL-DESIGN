package bank.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;

/**
 * Targeted test for STATEMENT_MONTH_ROLLOVER (scenario S1). It lives in CORAL's read-only catalogue, not in the
 * bank's suite (D-01). The validator copies it into src/test/java/bank/admin of a copy of the bank.
 * On the faulty code it fails with DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13.
 */
class StatementMonthRolloverTest {
    @Test
    void decemberStatementEndsOnTheFirstOfJanuary() {
        assertThat(StatementService.periodEnd(YearMonth.of(2026, 12))).isEqualTo(LocalDate.of(2027, 1, 1));
    }
}
