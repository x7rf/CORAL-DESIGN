package bank.admin;

import java.math.BigDecimal;

/** Transfer charges. */
final class TransferService {
    static final BigDecimal FEE_RATE = new BigDecimal("0.01");
    static final BigDecimal THREE = BigDecimal.valueOf(3);

    private TransferService() {
    }

    /** The fee for a transfer: one third of one percent of the amount, in the bank's currency. */
    static BigDecimal fee(BigDecimal amount) {
        BigDecimal base = amount.multiply(FEE_RATE);
        return base.divide(THREE);
    }
}
