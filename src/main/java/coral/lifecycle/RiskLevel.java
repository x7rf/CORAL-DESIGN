package coral.lifecycle;

/** FR-13 risk of a validated patch. Low-risk patches skip approval; the others need an operator. */
public enum RiskLevel {
    LOW,
    MEDIUM,
    HIGH;

    public boolean needsApproval() {
        return this != LOW;
    }
}
