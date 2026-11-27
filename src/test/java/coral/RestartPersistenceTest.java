package coral;

import static coral.lifecycle.LifecycleService.SYSTEM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.password.PasswordEncoder;

import coral.auth.OperatorRepository;
import coral.deployment.DeploymentControl;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RepairCycleRepository;
import coral.worker.WorkKind;
import coral.worker.WorkQueue;

/** SQLite data survives a full stop and start of the application, and running work is recovered. */
class RestartPersistenceTest {

    private static final String PASSWORD = "first operator password";

    @Test
    void operatorsCyclesPauseAndPendingWorkSurviveARestart() {
        Path file = TestDatabase.freshFile("restart");
        long cycleId;
        long runningItem;
        try (ConfigurableApplicationContext first = start(file, "first.op", PASSWORD)) {
            assertThat(first.getBean(OperatorRepository.class).exists("first.op")).isTrue();
            LifecycleService lifecycle = first.getBean(LifecycleService.class);
            RepairCycle cycle = lifecycle.open("UNMATCHED", "Ledger.post() throws", "restart " + TestDatabase.uniqueTag());
            lifecycle.transition(cycle.id(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "root cause saved");
            cycleId = cycle.id();
            WorkQueue queue = first.getBean(WorkQueue.class);
            runningItem = queue.pendingFor(cycleId).orElseThrow().id();
            queue.claim(runningItem); // the stop happens while this job runs
            first.getBean(DeploymentControl.class).pause("first.op");
        }

        // Second start: the bootstrap credentials changed, but the existing operator is kept as it was.
        try (ConfigurableApplicationContext second = start(file, "first.op", "a different password now")) {
            String hash = second.getBean(OperatorRepository.class).findByUsername("first.op").orElseThrow().passwordHash();
            assertThat(second.getBean(PasswordEncoder.class).matches(PASSWORD, hash)).isTrue();

            RepairCycle cycle = second.getBean(LifecycleService.class).get(cycleId);
            assertThat(cycle.status()).isEqualTo(CycleStatus.LOCALIZED);
            assertThat(second.getBean(RepairCycleRepository.class).history(cycleId)).hasSize(2);
            assertThat(second.getBean(DeploymentControl.class).state().paused()).isTrue();

            WorkQueue.WorkItem item = second.getBean(WorkQueue.class).find(runningItem).orElseThrow();
            assertThat(item.kind()).isEqualTo(WorkKind.BASELINE);
            assertThat(item.state()).as("recovered on startup").isEqualTo("PENDING");
            assertThat(item.recoveries()).isEqualTo(1);
        }
    }

    @Test
    void aShortFirstOperatorPasswordStopsStartup() {
        assertThatThrownBy(() -> start(TestDatabase.freshFile("short-password"), "first.op", "too short").close())
                .satisfies(e -> assertThat(rootOrSelf(e)).hasMessageContaining("at least 12 characters"));
    }

    @Test
    void withoutBootstrapCredentialsNoOperatorIsCreated() {
        try (ConfigurableApplicationContext context = start(TestDatabase.freshFile("no-operator"), "", "")) {
            assertThat(context.getBean(OperatorRepository.class).count()).isZero();
        }
    }

    /** Spring Boot may rethrow a startup failure directly or wrapped, so check the innermost cause. */
    private static Throwable rootOrSelf(Throwable e) {
        while (e.getCause() != null) {
            e = e.getCause();
        }
        return e;
    }

    private static ConfigurableApplicationContext start(Path file, String username, String password) {
        // Command-line arguments, because SpringApplicationBuilder.properties() only sets defaults that application.yml overrides.
        return new SpringApplicationBuilder(CoralApplication.class)
                .run("--spring.datasource.url=jdbc:sqlite:" + file, "--server.port=0", "--coral.worker.enabled=false", "--coral.target.enabled=false",
                        "--CORAL_FIRST_OPERATOR_USERNAME=" + username, "--CORAL_FIRST_OPERATOR_PASSWORD=" + password);
    }
}
