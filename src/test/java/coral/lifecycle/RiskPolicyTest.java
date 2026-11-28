package coral.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** FR-13 / D-12: High first (Unmatched or a money class), then Medium (several files), then Low. */
class RiskPolicyTest {

    private final RiskPolicy policy = new RiskPolicy(new RiskPolicy.Settings(null));
    private static final String STATEMENT = "src/main/java/bank/admin/StatementService.java";
    private static final String REPORT = "src/main/java/bank/admin/ReportService.java";

    @Test
    void oneOrdinaryFileIsLow() {
        assertThat(policy.assess(false, List.of(STATEMENT)))
                .isEqualTo(new RiskPolicy.Assessment(RiskLevel.LOW, "Low: one file changed (StatementService) and no money class"));
    }

    @Test
    void severalFilesAreMedium() {
        assertThat(policy.assess(false, List.of(STATEMENT, REPORT)))
                .isEqualTo(new RiskPolicy.Assessment(RiskLevel.MEDIUM, "Medium: 2 files changed (StatementService, ReportService)"));
    }

    @Test
    void aMoneyClassIsHighWhateverItsCaseAndEvenAmongOthers() {
        assertThat(policy.assess(false, List.of("src/main/java/bank/admin/transferservice.java")).level()).isEqualTo(RiskLevel.HIGH);
        assertThat(policy.assess(false, List.of(STATEMENT, "src/main/java/bank/admin/AccountLock.java")))
                .isEqualTo(new RiskPolicy.Assessment(RiskLevel.HIGH, "High: changed class AccountLock matches the money rule 'Account'"));
        assertThat(policy.assess(false, List.of("src/main/java/bank/admin/BalanceView.java")).level()).isEqualTo(RiskLevel.HIGH);
        assertThat(policy.assess(false, List.of("src/main/java/bank/admin/PaymentReview.java")).level()).isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void anUnmatchedFaultIsAlwaysHigh() {
        assertThat(policy.assess(true, List.of(REPORT)))
                .isEqualTo(new RiskPolicy.Assessment(RiskLevel.HIGH, "High: the fault is Unmatched, so no targeted test proves the fix"));
    }

    @Test
    void theMoneyWordsComeFromConfiguration() {
        RiskPolicy custom = new RiskPolicy(new RiskPolicy.Settings(List.of("Ledger")));
        assertThat(custom.assess(false, List.of("src/main/java/bank/admin/LedgerService.java")).level()).isEqualTo(RiskLevel.HIGH);
        assertThat(custom.assess(false, List.of("src/main/java/bank/admin/TransferService.java")).level()).isEqualTo(RiskLevel.LOW);
    }
}
