package coral.detection;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import coral.TestDatabase;
import coral.detection.EvidenceRepository.Evidence;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RepairCycleRepository;
import coral.lifecycle.StatusChange;
import coral.worker.WorkKind;
import coral.worker.WorkQueue;

/**
 * Detection rules from log line to persisted Detected cycle (FR-01, FR-03, FR-04, FR-05, D-09), driven through the real
 * LogCollector, EvidenceIngestor, catalogue and LifecycleService against a log file in a temporary folder.
 */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class DetectionTest {

    private static final String DB = TestDatabase.freshUrl("detection");
    private static final String S1_EXCEPTION = "java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
    }

    @Autowired EvidenceIngestor ingestor;
    @Autowired EvidenceRepository evidence;
    @Autowired RepairCycleRepository cycles;
    @Autowired LifecycleService lifecycle;
    @Autowired WorkQueue work;
    @Autowired JdbcClient jdbc;
    @Autowired Clock clock;
    @TempDir Path dir;

    @Test
    void knownFaultOpensOneDetectedCycleAndLaterOccurrencesAttachUntilItEnds() {
        Path file = dir.resolve("s1.log");
        LogCollector collector = collector(file, false);
        Instant first = Instant.now().minusMillis(400);
        BankLog.append(file, BankLog.s1(first) + "\n");

        assertThat(collector.poll()).isEqualTo(1);

        RepairCycle cycle = onlyS1Cycle();
        assertThat(cycle.status()).isEqualTo(CycleStatus.DETECTED);
        assertThat(cycle.title()).isEqualTo("StatementService.periodEnd() throws DateTimeException");
        assertThat(cycle.errorMessage()).isEqualTo("java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13");
        List<StatusChange> history = cycles.history(cycle.id());
        assertThat(history).singleElement().satisfies(h -> {
            assertThat(h.fromStatus()).isNull();
            assertThat(h.toStatus()).isEqualTo(CycleStatus.DETECTED);
            assertThat(h.changedBy()).isEqualTo(LifecycleService.SYSTEM);
            assertThat(h.note()).isEqualTo("Evidence matched STATEMENT_MONTH_ROLLOVER");
            // NFR-02: persisted well within one health-check interval of the log time.
            assertThat(Duration.between(first, h.changedAt())).isBetween(Duration.ZERO, Duration.ofSeconds(10));
        });
        assertThat(work.pendingFor(cycle.id())).map(WorkQueue.WorkItem::kind).contains(WorkKind.ANALYZE);
        Evidence stored = evidence.forCycle(cycle.id()).getFirst();
        assertThat(stored.loggedAt()).isEqualTo(first);
        assertThat(stored.message()).isEqualTo(BankLog.S1_MESSAGE);
        assertThat(stored.stackTrace()).isEqualTo(BankLog.S1_TRACE);
        assertThat(stored.problemType()).isEqualTo("STATEMENT_MONTH_ROLLOVER");

        // A second occurrence, and two byte-identical lines, attach to the open cycle as separate evidence rows.
        String repeated = BankLog.s1(Instant.now());
        BankLog.append(file, BankLog.s1(Instant.now().minusMillis(200)) + "\n" + repeated + "\n" + repeated + "\n");
        assertThat(collector.poll()).isEqualTo(3);
        assertThat(s1Cycles()).hasSize(1);
        assertThat(evidence.forCycle(cycle.id())).hasSize(4).extracting(Evidence::occurrenceKey).doesNotHaveDuplicates();

        // After a final status, the next occurrence opens a new cycle.
        lifecycle.transition(cycle.id(), CycleStatus.DETECTED, CycleStatus.UNRESOLVED, LifecycleService.SYSTEM, "test: end the cycle");
        BankLog.append(file, BankLog.s1(Instant.now()) + "\n");
        assertThat(collector.poll()).isEqualTo(1);
        List<RepairCycle> s1 = s1Cycles();
        assertThat(s1).hasSize(2);
        RepairCycle second = s1.stream().filter(c -> c.id() != cycle.id()).findFirst().orElseThrow();
        assertThat(second.status()).isEqualTo(CycleStatus.DETECTED);
        assertThat(evidence.forCycle(second.id())).hasSize(1);
        assertThat(evidence.forCycle(cycle.id())).hasSize(4);
    }

    @Test
    void anUnhandledErrorOutsideTheCatalogueOpensAnUnmatchedCycle() {
        Path file = dir.resolve("s3.log");
        String tag = TestDatabase.uniqueTag();
        BankLog.append(file, BankLog.unmatched(Instant.now(), tag) + "\n");

        assertThat(collector(file, false).poll()).isEqualTo(1);

        RepairCycle cycle = cyclesOfType(ProblemCatalogue.UNMATCHED).stream()
                .filter(c -> c.errorMessage().endsWith(tag)).findFirst().orElseThrow();
        assertThat(cycle.isUnmatched()).isTrue();
        assertThat(cycle.title()).isEqualTo("ReportService.topCustomers() throws IndexOutOfBoundsException");
        assertThat(cycles.history(cycle.id()).getFirst().note()).isEqualTo("Unhandled error matched no catalogue rule");
        assertThat(evidence.forCycle(cycle.id())).singleElement()
                .satisfies(e -> assertThat(e.stackTrace()).contains("bank.admin.ReportService.topCustomers"));
    }

    @Test
    void ordinaryEntriesAreKeptAsEvidenceOnly() {
        Path file = dir.resolve("ordinary.log");
        String tag = TestDatabase.uniqueTag();
        long cyclesBefore = cycles.count();
        long evidenceBefore = evidence.count();
        Instant at = Instant.now();
        BankLog.append(file, String.join("\n",
                BankLog.line(at, "INFO", "bank.admin.StatementService", "Statement prepared " + tag, null),
                BankLog.line(at, "WARN", "bank.admin.Health", "handled warning " + tag, "java.io.IOException: retry " + tag + "\n\tat bank.admin.Health.health(Health.java:28)"),
                BankLog.line(at, "ERROR", "bank.admin.Jobs", "error without a stack trace " + tag, null),
                "not json " + tag) + "\n");

        assertThat(collector(file, false).poll()).isEqualTo(4);

        assertThat(cycles.count()).isEqualTo(cyclesBefore);
        assertThat(evidence.count()).isEqualTo(evidenceBefore + 4);
        assertThat(jdbc.sql("SELECT level FROM evidence WHERE message LIKE ? AND cycle_id IS NULL AND problem_type IS NULL ORDER BY id")
                .param("%" + tag).query(String.class).list()).containsExactly("INFO", "WARN", "ERROR", LogEntry.UNPARSED);
    }

    @Test
    void aCatalogueRuleAlsoMatchesAnErrorLineWithoutAStackTrace() {
        Path file = dir.resolve("s4.log");
        long before = cyclesOfType("STATEMENT_MONTH_ROLLOVER").stream().filter(c -> !c.status().isFinal()).count();
        BankLog.append(file, BankLog.line(Instant.now(), "ERROR", "scenario.Runner",
                "java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13 (scenario S4)", null) + "\n");

        collector(file, false).poll();

        assertThat(cyclesOfType("STATEMENT_MONTH_ROLLOVER").stream().filter(c -> !c.status().isFinal()).count()).isEqualTo(before + 1);
    }

    @Test
    void restartAndReplayNeverDuplicateEvidenceOrCycles() {
        Path file = dir.resolve("replay.log");
        String tag = TestDatabase.uniqueTag();
        BankLog.append(file, BankLog.line(Instant.now(), "INFO", "bank.admin.X", "one " + tag, null) + "\n"
                + BankLog.unmatched(Instant.now(), tag) + "\n");
        assertThat(collector(file, false).poll()).isEqualTo(2);
        long cyclesAfter = cycles.count();
        long evidenceAfter = evidence.count();

        // A restart continues from the saved position: nothing new to read.
        assertThat(collector(file, false).poll()).isZero();
        // A replay reads the file again from the start, but every occurrence is already stored.
        assertThat(collector(file, true).poll()).isEqualTo(2);
        assertThat(cycles.count()).isEqualTo(cyclesAfter);
        assertThat(evidence.count()).isEqualTo(evidenceAfter);

        // New lines after the replay are still collected once.
        BankLog.append(file, BankLog.line(Instant.now(), "INFO", "bank.admin.X", "three " + tag, null) + "\n");
        assertThat(collector(file, false).poll()).isEqualTo(1);
        assertThat(evidence.count()).isEqualTo(evidenceAfter + 1);
    }

    @Test
    void aLineStillBeingWrittenWaitsForItsNewline() {
        Path file = dir.resolve("partial.log");
        String tag = TestDatabase.uniqueTag();
        String line = BankLog.line(Instant.now(), "INFO", "bank.admin.X", "partial " + tag, null);
        LogCollector collector = collector(file, false);
        BankLog.append(file, line.substring(0, 40));
        assertThat(collector.poll()).isZero();
        BankLog.append(file, line.substring(40));
        assertThat(collector.poll()).isZero();
        BankLog.append(file, "\n");
        assertThat(collector.poll()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM evidence WHERE message = ?").param("partial " + tag).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aRotatedLogFileIsReadFromTheStart() throws Exception {
        Path file = dir.resolve("rotate.log");
        String tag = TestDatabase.uniqueTag();
        LogCollector collector = collector(file, false);
        BankLog.append(file, BankLog.line(Instant.now(), "INFO", "bank.admin.X", "old one " + tag, null) + "\n"
                + BankLog.line(Instant.now(), "INFO", "bank.admin.X", "old two " + tag, null) + "\n");
        assertThat(collector.poll()).isEqualTo(2);

        // Logback renames the full file away and starts a new, shorter one.
        Files.move(file, dir.resolve("rotate.log.1"));
        Files.writeString(file, BankLog.line(Instant.now().plusMillis(5), "INFO", "bank.admin.X", "new one " + tag, null) + "\n",
                StandardCharsets.UTF_8);
        assertThat(collector.poll()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM evidence WHERE message LIKE ?").param("% " + tag).query(Long.class).single()).isEqualTo(3);
    }

    @Test
    void aMissingLogFileIsWaitedFor() {
        assertThat(collector(dir.resolve("absent.log"), false).poll()).isZero();
    }

    private LogCollector collector(Path file, boolean replay) {
        TargetProperties target = new TargetProperties(true, null, null, file, null, null, null, replay);
        return new LogCollector(target, ingestor, evidence, clock);
    }

    private List<RepairCycle> cyclesOfType(String type) {
        return cycles.all().stream().filter(c -> c.problemType().equals(type)).toList();
    }

    /** Cycles opened from the real S1 exception line (the S4-style test uses a different message). */
    private List<RepairCycle> s1Cycles() {
        return cyclesOfType("STATEMENT_MONTH_ROLLOVER").stream().filter(c -> c.errorMessage().equals(S1_EXCEPTION)).toList();
    }

    private RepairCycle onlyS1Cycle() {
        assertThat(s1Cycles()).hasSize(1);
        return s1Cycles().getFirst();
    }
}
