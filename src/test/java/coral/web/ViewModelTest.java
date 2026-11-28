package coral.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import coral.deployment.DeploymentEvents.DeploymentEvent;
import coral.deployment.DeploymentEvents.Kind;
import coral.detection.HealthObservations.Observation;

/** The view models behind the operator interface: diff viewer, health freshness and the safe return path. */
class ViewModelTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final Duration INTERVAL = Duration.ofSeconds(10);

    @Test
    void aDiffIsSplitIntoFilesWithLineNumbersAndCounts() {
        String diff = """
                diff --git a/bank/src/main/java/com/bank/A.java b/bank/src/main/java/com/bank/A.java
                --- a/bank/src/main/java/com/bank/A.java
                +++ b/bank/src/main/java/com/bank/A.java
                @@ -10,3 +10,3 @@ class A {
                     int a;
                -    int b = 1 / 0;
                +    int b = 1;
                     int c;
                diff --git a/bank/src/main/java/com/bank/B.java b/bank/src/main/java/com/bank/B.java
                --- a/bank/src/main/java/com/bank/B.java
                +++ b/bank/src/main/java/com/bank/B.java
                @@ -5,2 +5,3 @@
                     x();
                +    y();
                     z();
                """;
        List<DiffView.FileDiff> files = DiffView.parse(diff);
        assertThat(files).extracting(DiffView.FileDiff::path)
                .containsExactly("bank/src/main/java/com/bank/A.java", "bank/src/main/java/com/bank/B.java");
        assertThat(files.getFirst().fileName()).isEqualTo("A.java");
        assertThat(DiffView.added(files)).isEqualTo(2);
        assertThat(DiffView.removed(files)).isEqualTo(1);

        List<DiffView.Line> a = files.getFirst().lines();
        assertThat(a.getFirst().kind()).isEqualTo("hunk");
        assertThat(a.get(1)).isEqualTo(new DiffView.Line("ctx", 10, 10, "    int a;"));
        assertThat(a.get(2)).isEqualTo(new DiffView.Line("del", 11, null, "    int b = 1 / 0;"));
        assertThat(a.get(3)).isEqualTo(new DiffView.Line("add", null, 11, "    int b = 1;"));
        assertThat(a.get(4)).isEqualTo(new DiffView.Line("ctx", 12, 12, "    int c;"));
        assertThat(files.get(1).lines().get(2)).isEqualTo(new DiffView.Line("add", null, 6, "    y();"));
    }

    @Test
    void aDiffWithoutFileHeadersIsStillShown() {
        List<DiffView.FileDiff> files = DiffView.parse("-return a;\n+return b;");
        assertThat(files).hasSize(1);
        assertThat(files.getFirst().added()).isEqualTo(1);
        assertThat(files.getFirst().removed()).isEqualTo(1);
        assertThat(DiffView.parse("  ")).isEmpty();
    }

    @Test
    void healthIsHealthyFailingStaleOrNotYetChecked() {
        assertThat(HealthView.of(List.of(), NOW, INTERVAL).state()).isEqualTo("none");
        assertThat(HealthView.of(List.of(), NOW, INTERVAL).label()).isEqualTo("Awaiting first check");

        HealthView healthy = HealthView.of(List.of(ok(5), fail(15)), NOW, INTERVAL);
        assertThat(healthy.state()).isEqualTo("healthy");
        assertThat(healthy.ageSeconds()).isEqualTo(5);
        assertThat(healthy.checkedAt()).isEqualTo(NOW.minusSeconds(5));
        assertThat(healthy.recent()).containsExactly(false, true);
        assertThat(healthy.observedAt()).isEqualTo(NOW);

        HealthView failing = HealthView.of(List.of(fail(2), fail(12), ok(22)), NOW, INTERVAL);
        assertThat(failing.state()).isEqualTo("failing");
        assertThat(failing.failedInARow()).isEqualTo(2);
        assertThat(failing.tone()).isEqualTo("danger");

        assertThat(HealthView.of(List.of(ok(30)), NOW, INTERVAL).state()).as("exactly 3 intervals is still recent").isEqualTo("healthy");
        HealthView stale = HealthView.of(List.of(ok(31)), NOW, INTERVAL);
        assertThat(stale.state()).isEqualTo("stale");
        assertThat(stale.label()).isEqualTo("No recent check");
        assertThat(stale.ok()).as("the last result is kept but not trusted").isTrue();
    }

    @Test
    void pauseAndResumeOnlyReturnToPagesOnThisSite() {
        assertThat(DashboardController.safeReturn("/cycles/12?from=attention")).isEqualTo("/cycles/12?from=attention");
        assertThat(DashboardController.safeReturn("/cycles?filter=active")).isEqualTo("/cycles?filter=active");
        assertThat(DashboardController.safeReturn("/")).isEqualTo("/");
        assertThat(DashboardController.safeReturn(null)).isEqualTo("/");
        assertThat(DashboardController.safeReturn("//evil.example/")).isEqualTo("/");
        assertThat(DashboardController.safeReturn("https://evil.example/")).isEqualTo("/");
        assertThat(DashboardController.safeReturn("/cycles/12?from=x&next=//evil")).isEqualTo("/");
    }

    @Test
    void aReleaseIsCalledDeployedOnlyWhenItAnswered() {
        assertThat(ReleaseView.deployedLabel(List.of())).isNull();
        assertThat(ReleaseView.deployedLabel(List.of(event(Kind.DEPLOY_STARTED, 30)))).isEqualTo("Deploying");
        assertThat(ReleaseView.deployedLabel(List.of(event(Kind.DEPLOY_STARTED, 30), event(Kind.DEPLOY_OK, 20)))).isEqualTo("Deployed");
        assertThat(ReleaseView.deployedLabel(List.of(event(Kind.DEPLOY_STARTED, 30), event(Kind.DEPLOY_FAILED, 20))))
                .isEqualTo("Deployment attempted (failed to start)");
    }

    @Test
    void theRollbackOutcomeIsAlwaysStated() {
        assertThat(ReleaseView.rollback(List.of())).isNull();
        assertThat(ReleaseView.rollback(List.of(event(Kind.BACKUP_SAVED, 40), event(Kind.HEALED, 5))).label()).isEqualTo("Rollback not needed");
        assertThat(ReleaseView.rollback(List.of(event(Kind.ROLLBACK_STARTED, 20), event(Kind.ROLLBACK_VERIFIED, 5))).label())
                .isEqualTo("Rollback verified");
        ReleaseView.Outcome unverified = ReleaseView.rollback(List.of(event(Kind.ROLLBACK_STARTED, 20), event(Kind.ROLLBACK_UNVERIFIED, 5)));
        assertThat(unverified.label()).isEqualTo("Rollback not verified");
        assertThat(unverified.tone()).isEqualTo("danger");
    }

    private static DeploymentEvent event(Kind kind, int secondsAgo) {
        return new DeploymentEvent(0, 1, 1L, kind, "src-0123456789ab", "", NOW.minusSeconds(secondsAgo));
    }

    private static Observation ok(int secondsAgo) {
        return new Observation(NOW.minusSeconds(secondsAgo), true, "HTTP 200");
    }

    private static Observation fail(int secondsAgo) {
        return new Observation(NOW.minusSeconds(secondsAgo), false, "HTTP 500");
    }
}
