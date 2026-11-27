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
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import coral.audit.AuditLog;
import coral.deployment.DeploymentControl;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycleRepository;
import coral.worker.WorkQueue.WorkItem;

/**
 * The background worker. It runs in the same JVM as the web app, takes the oldest pending job it has a
 * handler for, and records the outcome. Deployment jobs wait while deployment is paused or busy (FR-17).
 */
@Component
public class RepairWorker {

    private static final Logger log = LoggerFactory.getLogger(RepairWorker.class);
    private static final int MAX_JOBS_PER_TICK = 20;

    private final WorkQueue queue;
    private final Map<WorkKind, StageHandler> handlers = new EnumMap<>(WorkKind.class);
    private final DeploymentControl deployment;
    private final RepairCycleRepository cycles;
    private final AuditLog audit;

    public RepairWorker(WorkQueue queue, ObjectProvider<StageHandler> handlers, DeploymentControl deployment,
                        RepairCycleRepository cycles, AuditLog audit) {
        this.queue = queue;
        handlers.orderedStream().forEach(h -> this.handlers.put(h.kind(), h));
        this.deployment = deployment;
        this.cycles = cycles;
        this.audit = audit;
    }

    /** After a restart, jobs that were running when the JVM stopped go back into the queue. */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public int recover() {
        List<WorkItem> recovered = queue.recoverInterrupted();
        for (WorkItem item : recovered) {
            audit.record(item.cycleId(), LifecycleService.SYSTEM, "WORK_RECOVERED",
                    item.kind() + " job was interrupted by a restart and is queued again");
        }
        if (!recovered.isEmpty()) {
            log.info("Recovered {} interrupted job(s) after restart", recovered.size());
        }
        return recovered.size();
    }

    /** Called on a fixed delay (the health-check interval). */
    public void tick() {
        try {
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
        if (!deploymentMayStart()) {
            runnable.remove(WorkKind.DEPLOY);
        }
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

    private boolean deploymentMayStart() {
        return !deployment.isPaused() && !cycles.deploymentInProgress() && !queue.deploymentRunning();
    }
}
