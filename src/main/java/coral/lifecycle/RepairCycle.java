package coral.lifecycle;

import java.time.Instant;

public record RepairCycle(
        long id,
        String problemType,
        String title,
        String errorMessage,
        String dedupKey,
        CycleStatus status,
        RiskLevel riskLevel,
        int failedAttempts,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    public static final String UNMATCHED = "UNMATCHED";

    public boolean isUnmatched() {
        return UNMATCHED.equals(problemType);
    }
}
