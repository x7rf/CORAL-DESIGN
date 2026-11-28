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
import coral.worker.RepairWorker;
import coral.worker.WorkKind;
import coral.worker.WorkQueue;

/** SQLite data survives a full stop and start of the application, and running work is recovered. */
class RestartPersistenceTest {

    private static final String PASSWORD = "first operator password";

    @Test
    void operatorsCyclesPauseAndPendingWorkSurviveRestarts() {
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
            assertThat(second.getBean(coral.notification.OperatorEmails.class).all()).as("D-16: alerts go to the seeded address")
                    .containsExactly(new coral.notification.OperatorEmails.Address("first.op", "first.op@example.test"));

            // D-02: the interrupted baseline consumes exactly one failed attempt, and the stage is queued again.
            WorkQueue queue = second.getBean(WorkQueue.class);
            assertThat(second.getBean(RepairWorker.class).recover()).isEqualTo(1);
            WorkQueue.WorkItem item = queue.find(runningItem).orElseThrow();
            assertThat(item.kind()).isEqualTo(WorkKind.BASELINE);
            assertThat(item.state()).isEqualTo("FAILED");
            assertThat(second.getBean(LifecycleService.class).get(cycleId).failedAttempts()).isEqualTo(1);
            WorkQueue.WorkItem retry = queue.pendingFor(cycleId).orElseThrow();
            assertThat(retry.kind()).isEqualTo(WorkKind.BASELINE);
            assertThat(queue.claim(retry.id())).isTrue(); // the second stop happens during the retry
        }

        // Third start: the second interruption is one more failed attempt; the configured limit (3) still applies.
        try (ConfigurableApplicationContext third = start(file, "first.op", PASSWORD)) {
            assertThat(third.getBean(RepairWorker.class).recover()).isEqualTo(1);
            RepairCycle cycle = third.getBean(LifecycleService.class).get(cycleId);
            assertThat(cycle.failedAttempts()).isEqualTo(2);
            assertThat(cycle.status()).isEqualTo(CycleStatus.LOCALIZED);
            assertThat(third.getBean(coral.config.CoralProperties.class).attemptLimit()).isEqualTo(3);
            assertThat(third.getBean(WorkQueue.class).pendingFor(cycleId)).get().extracting(WorkQueue.WorkItem::kind)
                    .isEqualTo(WorkKind.BASELINE);
            assertThat(third.getBean(RepairWorker.class).recover()).as("nothing left to count").isZero();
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
                        "--CORAL_FIRST_OPERATOR_USERNAME=" + username, "--CORAL_FIRST_OPERATOR_PASSWORD=" + password,
                        "--CORAL_FIRST_OPERATOR_EMAIL=" + (username.isEmpty() ? "" : username + "@example.test"));
    }
}
