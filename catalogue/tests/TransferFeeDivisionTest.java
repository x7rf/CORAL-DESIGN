package bank.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/**
 * Targeted test for TRANSFER_FEE_DIVISION (scenario S2). It lives in CORAL's read-only catalogue, not in the bank's
 * suite (D-01). The validator copies it into src/test/java/bank/admin of a copy of the bank.
 * On the faulty code it fails with ArithmeticException: Non-terminating decimal expansion.
 */
class TransferFeeDivisionTest {
    @Test
    void feeForOneHundredRiyalsIsRoundedToTheHalala() {
        assertThat(TransferService.fee(new BigDecimal("100.00"))).isEqualByComparingTo("0.33");
    }
}
