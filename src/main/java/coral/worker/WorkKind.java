package coral.worker;

import coral.lifecycle.CycleStatus;

/** Background jobs. Each repair stage belongs to a cycle status; DEPLOY jobs form the deployment queue (D-05). */
public enum WorkKind {
    ANALYZE,        // Detected: ask Gemini for the root cause
    BASELINE,       // Localized: run the baseline check in the validator
    GENERATE_PATCH, // Repairing: ask Gemini for a patch
    VALIDATE,       // Validating: build and test the patch in the validator
    DEPLOY,         // queued Low-risk or approved patch: the release manager deploys it (the deployment queue)
    OBSERVE;        // not queued since Prompt 06: the release manager watches Observing cycles directly

    /** The job a cycle needs when it enters a status, or null when it waits for a person or a queue. */
    public static WorkKind forStatus(CycleStatus status) {
        return switch (status) {
            case DETECTED -> ANALYZE;
            case LOCALIZED -> BASELINE;
            case REPAIRING -> GENERATE_PATCH;
            case VALIDATING -> VALIDATE;
            default -> null;
        };
    }
}
