package coral.lifecycle;

/** FR-21: the statuses of a repair cycle, in lifecycle order. The last three are final. */
public enum CycleStatus {
    DETECTED,
    LOCALIZED,
    REPAIRING,
    VALIDATING,
    AWAITING_APPROVAL,
    DEPLOYING,
    OBSERVING,
    HEALED,
    UNRESOLVED,
    ROLLED_BACK;

    public boolean isFinal() {
        return this == HEALED || this == UNRESOLVED || this == ROLLED_BACK;
    }
}
