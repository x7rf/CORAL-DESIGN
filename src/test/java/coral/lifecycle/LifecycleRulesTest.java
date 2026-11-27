package coral.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * FR-22, checked against an independent copy of the table in docs/requirements.md §2:
 * every (from, to) pair at every risk level is either in the table or rejected.
 */
class LifecycleRulesTest {

    private static final RiskLevel[] RISKS = {null, RiskLevel.LOW, RiskLevel.MEDIUM, RiskLevel.HIGH};

    /** Rows 1-12 of the transition table, written out by hand. Risk conditions are noted after the pair. */
    private static boolean expected(CycleStatus from, CycleStatus to, RiskLevel risk) {
        String pair = from + "->" + to;
        return switch (pair) {
            case "DETECTED->LOCALIZED", "LOCALIZED->REPAIRING", "REPAIRING->VALIDATING", "VALIDATING->REPAIRING",
                 "AWAITING_APPROVAL->DEPLOYING", "DEPLOYING->OBSERVING", "DEPLOYING->ROLLED_BACK",
                 "OBSERVING->HEALED", "OBSERVING->ROLLED_BACK" -> true;
            case "VALIDATING->AWAITING_APPROVAL" -> risk == RiskLevel.MEDIUM || risk == RiskLevel.HIGH;
            case "VALIDATING->DEPLOYING" -> risk == RiskLevel.LOW;
            default -> to == CycleStatus.UNRESOLVED && !from.isFinal();
        };
    }

    @Test
    void everyPairAtEveryRiskMatchesTheTransitionTable() {
        List<String> mismatches = new ArrayList<>();
        for (CycleStatus from : CycleStatus.values()) {
            for (CycleStatus to : CycleStatus.values()) {
                for (RiskLevel risk : RISKS) {
                    if (LifecycleService.isAllowed(from, to, risk) != expected(from, to, risk)) {
                        mismatches.add(from + "->" + to + " risk " + risk);
                    }
                }
            }
        }
        assertThat(mismatches).isEmpty();
    }

    @Test
    void exactlyEighteenOfTheHundredPairsAreLegal() {
        Set<String> legal = new HashSet<>();
        for (CycleStatus from : CycleStatus.values()) {
            for (CycleStatus to : CycleStatus.values()) {
                for (RiskLevel risk : RISKS) {
                    if (LifecycleService.isAllowed(from, to, risk)) {
                        legal.add(from + "->" + to);
                    }
                }
            }
        }
        assertThat(legal).hasSize(18);
        assertThat(CycleStatus.values().length * CycleStatus.values().length - legal.size()).isEqualTo(82);
    }

    @Test
    void lowRiskSkipsApprovalAndOthersNeverDo() {
        assertThat(LifecycleService.isAllowed(CycleStatus.VALIDATING, CycleStatus.DEPLOYING, RiskLevel.LOW)).isTrue();
        assertThat(LifecycleService.isAllowed(CycleStatus.VALIDATING, CycleStatus.AWAITING_APPROVAL, RiskLevel.LOW)).isFalse();
        for (RiskLevel risk : List.of(RiskLevel.MEDIUM, RiskLevel.HIGH)) {
            assertThat(LifecycleService.isAllowed(CycleStatus.VALIDATING, CycleStatus.DEPLOYING, risk)).isFalse();
            assertThat(LifecycleService.isAllowed(CycleStatus.VALIDATING, CycleStatus.AWAITING_APPROVAL, risk)).isTrue();
        }
    }

    @Test
    void finalStatusesHaveNoWayOut() {
        for (CycleStatus from : List.of(CycleStatus.HEALED, CycleStatus.UNRESOLVED, CycleStatus.ROLLED_BACK)) {
            assertThat(from.isFinal()).isTrue();
            for (CycleStatus to : CycleStatus.values()) {
                for (RiskLevel risk : RISKS) {
                    assertThat(LifecycleService.isAllowed(from, to, risk)).as(from + "->" + to).isFalse();
                }
            }
        }
    }
}
