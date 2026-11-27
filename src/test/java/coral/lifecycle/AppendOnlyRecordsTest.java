package coral.lifecycle;

import static coral.lifecycle.LifecycleService.SYSTEM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import coral.TestDatabase;
import coral.audit.AuditLog;
import coral.auth.OperatorService;
import coral.deployment.DeploymentEvents;
import coral.repair.Patches;

/** NFR-07: saved patch and deployment records (and the audit trail) reject UPDATE and DELETE in the database itself. */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class AppendOnlyRecordsTest {

    private static final String DB = TestDatabase.freshUrl("append-only");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
    }

    @Autowired JdbcTemplate jdbc;

    @BeforeAll
    static void oneOfEachRecord(@Autowired LifecycleService lifecycle, @Autowired Patches patches,
                                @Autowired DeploymentEvents deployments, @Autowired AuditLog audit,
                                @Autowired OperatorService operators) {
        operators.create("ops.auditor", "correct horse battery", SYSTEM);
        RepairCycle cycle = lifecycle.open("UNMATCHED", "Ledger.post() throws", "append-only fixture");
        lifecycle.transition(cycle.id(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "root cause saved");
        lifecycle.transition(cycle.id(), CycleStatus.LOCALIZED, CycleStatus.REPAIRING, SYSTEM, "baseline passed");
        lifecycle.transition(cycle.id(), CycleStatus.REPAIRING, CycleStatus.VALIDATING, SYSTEM, "attempt 1");
        long patch = patches.save(cycle.id(), 1, "a1b2c3d", List.of("bank/src/main/java/com/bank/Ledger.java"), "+fix", "Fix it");
        patches.recordEvent(patch, "VALIDATION_PASSED", "40/40");
        lifecycle.acceptValidatedPatch(cycle.id(), patch, RiskLevel.HIGH);
        lifecycle.reject(cycle.id(), "ops.auditor", "Needs a manual fix");
        deployments.record(cycle.id(), patch, DeploymentEvents.Kind.BACKUP_SAVED, "a1b2c3d", "saved before deploy");
        audit.record(cycle.id(), SYSTEM, "TEST_EVENT", "fixture");
    }

    @ParameterizedTest
    @ValueSource(strings = {"patch", "patch_event", "patch_review", "deployment_event", "status_change", "audit_event"})
    void updatesAndDeletesAreRejectedAndTheRowsStayTheSame(String table) {
        List<Map<String, Object>> before = jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id");
        assertThat(before).as(table + " has rows to protect").isNotEmpty();

        assertThatThrownBy(() -> jdbc.update("UPDATE " + table + " SET id = id WHERE id = (SELECT min(id) FROM " + table + ")"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining(table + " records are append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM " + table))
                .isInstanceOf(DataAccessException.class).hasMessageContaining(table + " records are append-only");

        assertThat(jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id")).isEqualTo(before);
    }

    @Test
    void newOutcomesAreAddedAsNewEvents() {
        long patch = jdbc.queryForObject("SELECT min(id) FROM patch", Long.class);
        long cycle = jdbc.queryForObject("SELECT cycle_id FROM patch WHERE id = ?", Long.class, patch);
        int before = jdbc.queryForObject("SELECT count(*) FROM deployment_event", Integer.class);
        jdbc.update("INSERT INTO deployment_event (cycle_id, patch_id, kind, version, detail, occurred_at) VALUES (?, ?, 'ROLLBACK_VERIFIED', 'a1b2c3d', 'later outcome', '2026-11-27T10:00:00Z')",
                cycle, patch);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deployment_event", Integer.class)).isEqualTo(before + 1);
    }

    @Test
    void repairCyclesAreNeverDeleted() {
        assertThatThrownBy(() -> jdbc.update("DELETE FROM repair_cycle"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("never deleted");
    }
}
