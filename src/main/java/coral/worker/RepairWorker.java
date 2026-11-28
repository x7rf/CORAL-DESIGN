package coral.worker;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import coral.audit.AuditLog;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RepairCycleRepository;
import coral.repair.Patches;
import coral.sandbox.ValidationRuns;
import coral.worker.WorkQueue.WorkItem;

/**
 * The background worker for the four repair stages. It runs in the same JVM as the web app, takes the oldest pending
 * job it has a handler for, and records the outcome. Deployment jobs (the deployment queue) belong to the release
 * manager, which has its own loop.
 * <p>
 * D-02 restart accounting: a repair stage that a restart interrupted consumes exactly one failed attempt. The
 * interrupted job is closed and the failed attempt recorded in one transaction, so a second restart cannot count it
 * again; the attempt limit applies as usual. A stage that had already finished its status change is not counted.
 */
@Component
public class RepairWorker {

    static final Set<WorkKind> REPAIR_STAGES = EnumSet.of(WorkKind.ANALYZE, WorkKind.BASELINE, WorkKind.GENERATE_PATCH,
            WorkKind.VALIDATE);
    private static final Logger log = LoggerFactory.getLogger(RepairWorker.class);
    private static final int MAX_JOBS_PER_TICK = 20;

    private final WorkQueue queue;
    private final Map<WorkKind, StageHandler> handlers = new EnumMap<>(WorkKind.class);
    private final RepairCycleRepository cycles;
    private final LifecycleService lifecycle;
    private final Patches patches;
    private final ValidationRuns runs;
    private final AuditLog audit;
    private final TransactionTemplate tx;
    private volatile boolean recovered;

    public RepairWorker(WorkQueue queue, ObjectProvider<StageHandler> handlers, RepairCycleRepository cycles,
                        LifecycleService lifecycle, Patches patches, ValidationRuns runs, AuditLog audit,
                        TransactionTemplate tx) {
        this.queue = queue;
        handlers.orderedStream().filter(h -> REPAIR_STAGES.contains(h.kind())).forEach(h -> this.handlers.put(h.kind(), h));
        this.cycles = cycles;
        this.lifecycle = lifecycle;
        this.patches = patches;
        this.runs = runs;
        this.audit = audit;
        this.tx = tx;
    }

    /**
     * After a restart, each repair job left running is either counted as one failed attempt (D-02) or, if its stage
     * had already finished, closed. Runs on the worker's first tick, before it takes any new job.
     */
    public synchronized int recover() {
        List<WorkItem> interrupted = queue.running(REPAIR_STAGES);
        int counted = 0;
        for (WorkItem item : interrupted) {
            Boolean wasCounted = tx.execute(status -> recover(item));
            if (Boolean.TRUE.equals(wasCounted)) {
                counted++;
            }
        }
        if (!interrupted.isEmpty()) {
            log.info("Recovered {} interrupted repair job(s) after a restart; {} counted as failed attempts", interrupted.size(), counted);
        }
        recovered = true;
        return counted;
    }

    private boolean recover(WorkItem item) {
        RepairCycle cycle = cycles.find(item.cycleId()).orElse(null);
        String stage = stageName(item.kind());
        if (cycle == null || cycle.status().isFinal() || WorkKind.forStatus(cycle.status()) != item.kind()
                || queue.pendingFor(item.cycleId()).isPresent() || finishedValidation(item)) {
            queue.close(item.id(), "CANCELLED", "interrupted by a restart after the " + stage + " stage had finished");
            return false;
        }
        String reason = "the " + stage + " stage was interrupted by a CORAL restart";
        queue.close(item.id(), "FAILED", reason);
        audit.record(cycle.id(), LifecycleService.SYSTEM, "WORK_INTERRUPTED", item.kind() + ": " + reason
                + "; this counts as one failed attempt (D-02)");
        lifecycle.recordFailedAttempt(cycle.id(), reason);
        return true;
    }

    /** A VALIDATE job whose patch already has its result saved finished before the stop. */
    private boolean finishedValidation(WorkItem item) {
        return item.kind() == WorkKind.VALIDATE && patches.latestFor(item.cycleId())
                .map(p -> runs.forPatch(p.id()).isPresent()).orElse(false);
    }

    private static String stageName(WorkKind kind) {
        return switch (kind) {
            case ANALYZE -> "diagnosis";
            case BASELINE -> "baseline";
            case GENERATE_PATCH -> "patch request";
            case VALIDATE -> "validation";
            default -> kind.name().toLowerCase();
        };
    }

    /** Called on a fixed delay (the health-check interval). */
    public void tick() {
        try {
            if (!recovered) {
                recover();
            }
            for (int i = 0; i < MAX_JOBS_PER_TICK && runOnce(); i++) {
                // keep going while there is work this worker can do
            }
        } catch (RuntimeException e) {
            log.error("Worker tick failed", e);
        }
    }

    /** Runs at most one job. Returns true if a job ran. */
    public boolean runOnce() {
        Set<WorkKind> runnable = EnumSet.noneOf(WorkKind.class);
        handlers.forEach((kind, handler) -> {
            if (handler.ready()) {
                runnable.add(kind);
            }
        });
        Optional<WorkItem> next = queue.oldestPending(runnable);
        if (next.isEmpty() || !queue.claim(next.get().id())) {
            return false;
        }
        WorkItem item = next.get();
        try {
            handlers.get(item.kind()).handle(item);
            queue.finish(item.id());
        } catch (Exception e) {
            log.warn("{} job {} for cycle #{} failed: {}", item.kind(), item.id(), item.cycleId(), e.getMessage());
            queue.fail(item.id(), String.valueOf(e.getMessage()));
            audit.record(item.cycleId(), LifecycleService.SYSTEM, "WORK_FAILED", item.kind() + ": " + e.getMessage());
        }
        return true;
    }

    public Set<WorkKind> handledKinds() {
        return Set.copyOf(handlers.keySet());
    }
}
