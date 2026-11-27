package bank.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;

/** Statement periods run from the first day of the month up to, but not including, the first day of the next. */
class StatementPeriodTest {
    @Test
    void juneStatementCoversJune() {
        YearMonth june = YearMonth.of(2026, 6);
        assertThat(StatementService.periodStart(june)).isEqualTo(LocalDate.of(2026, 6, 1));
        assertThat(StatementService.periodEnd(june)).isEqualTo(LocalDate.of(2026, 7, 1));
    }

    @Test
    void februaryInALeapYearEndsOnTheFirstOfMarch() {
        YearMonth february = YearMonth.of(2028, 2);
        assertThat(StatementService.periodStart(february)).isEqualTo(LocalDate.of(2028, 2, 1));
        assertThat(StatementService.periodEnd(february)).isEqualTo(LocalDate.of(2028, 3, 1));
    }
}
