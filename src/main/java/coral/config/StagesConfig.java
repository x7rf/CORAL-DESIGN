package coral.config;

import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import coral.repair.RepairModel;
import coral.repair.RepairService;
import coral.sandbox.SandboxService;
import coral.worker.StageHandler;
import coral.worker.WorkKind;
import coral.worker.WorkQueue.WorkItem;

/**
 * The repair stages the background worker runs, one per cycle status (FR-21):
 * Detected → diagnosis, Localized → baseline, Repairing → patch request, Validating → validation.
 * The two Gemini stages wait while Gemini is not configured; their jobs stay queued.
 */
@Configuration
public class StagesConfig {

    @Bean
    StageHandler diagnosisStage(RepairService repair, RepairModel model) {
        return stage(WorkKind.ANALYZE, model::configured, repair::analyze);
    }

    @Bean
    StageHandler baselineStage(SandboxService sandbox) {
        return stage(WorkKind.BASELINE, () -> true, sandbox::baseline);
    }

    @Bean
    StageHandler patchStage(RepairService repair, RepairModel model) {
        return stage(WorkKind.GENERATE_PATCH, model::configured, repair::generatePatch);
    }

    @Bean
    StageHandler validationStage(SandboxService sandbox) {
        return stage(WorkKind.VALIDATE, () -> true, sandbox::validate);
    }

    private static StageHandler stage(WorkKind kind, BooleanSupplier ready, LongConsumer job) {
        return new StageHandler() {
            @Override public WorkKind kind() {
                return kind;
            }

            @Override public void handle(WorkItem item) {
                job.accept(item.cycleId());
            }

            @Override public boolean ready() {
                return ready.getAsBoolean();
            }
        };
    }
}
