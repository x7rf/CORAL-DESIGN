package coral.lifecycle;

import java.time.Instant;

/** One FR-23 audit record: who moved a cycle from one status to another, and when. */
public record StatusChange(long id, long cycleId, CycleStatus fromStatus, CycleStatus toStatus,
                           String changedBy, Instant changedAt, String note) {
}
