package coral.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import coral.lifecycle.CycleStatus;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.StatusChange;

/** Builds the eight lifecycle steps on Cycle History from the cycle's actual status history. */
final class Stepper {

    /** state is done, current, pending, skipped or failed. */
    record Step(String name, String state, String meta) {
    }

    private static final List<CycleStatus> STAGES = List.of(CycleStatus.DETECTED, CycleStatus.LOCALIZED, CycleStatus.REPAIRING,
            CycleStatus.VALIDATING, CycleStatus.AWAITING_APPROVAL, CycleStatus.DEPLOYING, CycleStatus.OBSERVING);

    private Stepper() {
    }

    static List<Step> build(RepairCycle cycle, List<StatusChange> history, Display display) {
        List<Step> steps = new ArrayList<>();
        for (CycleStatus stage : STAGES) {
            String name = display.label(stage);
            Optional<StatusChange> entered = firstEntry(history, stage);
            if (cycle.status() == stage) {
                steps.add(new Step(name, "current", "since " + display.time(entered.map(StatusChange::changedAt).orElse(null))));
            } else if (entered.isPresent()) {
                long times = history.stream().filter(c -> c.toStatus() == stage).count();
                String meta = times > 1 ? times + " times" : display.time(entered.get().changedAt());
                steps.add(new Step(name, "done", meta));
            } else if (stage == CycleStatus.AWAITING_APPROVAL && firstEntry(history, CycleStatus.DEPLOYING).isPresent()) {
                steps.add(new Step(name, "skipped", "skipped (Low risk)"));
            } else {
                steps.add(new Step(name, "pending", "not started"));
            }
        }
        if (cycle.status().isFinal()) {
            String state = cycle.status() == CycleStatus.HEALED ? "done" : "failed";
            String time = display.time(firstEntry(history, cycle.status()).map(StatusChange::changedAt).orElse(null));
            steps.add(new Step(display.label(cycle.status()), state, time));
        } else {
            steps.add(new Step("Outcome", "pending", "final status"));
        }
        return steps;
    }

    private static Optional<StatusChange> firstEntry(List<StatusChange> history, CycleStatus stage) {
        return history.stream().filter(c -> c.toStatus() == stage).reduce((newer, older) -> older);
    }
}
