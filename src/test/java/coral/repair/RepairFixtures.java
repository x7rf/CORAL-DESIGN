package coral.repair;

import java.time.Instant;
import java.util.Optional;

import coral.TestDatabase;
import coral.detection.BankLog;
import coral.detection.EvidenceRepository;
import coral.detection.LogEntry;
import coral.lifecycle.LifecycleService;
import coral.sandbox.SandboxService;
import coral.worker.WorkQueue;
import coral.worker.WorkQueue.WorkItem;

/** Canned Gemini answers and helpers for driving a cycle through the repair stages in tests (the H1 harness). */
public final class RepairFixtures {

    public static final String S1 = "STATEMENT_MONTH_ROLLOVER";
    public static final String S1_EXCEPTION = "java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13";

    public static final String S1_DIAGNOSIS = """
            {"faultyClass": "bank.admin.StatementService", "faultyMethod": "periodEnd",
             "cause": "For December, month + 1 is 13, and LocalDate.of rejects month 13.",
             "logQuote": "Invalid value for MonthOfYear (valid values 1 - 12): 13",
             "stackFrame": "at bank.admin.StatementService.periodEnd(StatementService.java:51)",
             "sourceFile": "src/main/java/bank/admin/StatementService.java", "sourceStartLine": 50, "sourceEndLine": 52}""";

    public static final String S1_FIX = """
            {"summary": "Compute the end of the period with YearMonth so December rolls over to January.",
             "diff": "--- a/src/main/java/bank/admin/StatementService.java\\n+++ b/src/main/java/bank/admin/StatementService.java\\n@@ -50,3 +50,3 @@\\n     static LocalDate periodEnd(YearMonth month) {\\n-        return LocalDate.of(month.getYear(), month.getMonthValue() + 1, 1);\\n+        return month.plusMonths(1).atDay(1);\\n     }\\n"}""";

    public static final String S3_DIAGNOSIS = """
            {"faultyClass": "bank.admin.ReportService", "faultyMethod": "topCustomers",
             "cause": "subList(0, 5) fails when fewer than five customers exist.",
             "logQuote": "IndexOutOfBoundsException: toIndex = 5",
             "stackFrame": "bank.admin.ReportService.topCustomers(ReportService.java:27)",
             "sourceFile": "src/main/java/bank/admin/ReportService.java", "sourceStartLine": 27, "sourceEndLine": 27}""";

    public static final String S3_FIX = """
            {"summary": "Take at most five customers.", "diff": "--- a/src/main/java/bank/admin/ReportService.java\\n+++ b/src/main/java/bank/admin/ReportService.java\\n@@ -27,1 +27,1 @@\\n-        return ranked.subList(0, TOP_CUSTOMERS);\\n+        return ranked.subList(0, Math.min(TOP_CUSTOMERS, ranked.size()));\\n"}""";

    private final LifecycleService lifecycle;
    private final EvidenceRepository evidence;
    private final RepairService repair;
    private final SandboxService sandbox;
    private final WorkQueue work;

    public RepairFixtures(LifecycleService lifecycle, EvidenceRepository evidence, RepairService repair, SandboxService sandbox,
                          WorkQueue work) {
        this.lifecycle = lifecycle;
        this.evidence = evidence;
        this.repair = repair;
        this.sandbox = sandbox;
        this.work = work;
    }

    /** Opens an S1 cycle with its log evidence, logged at {@code at}. */
    public long s1Cycle(Instant at) {
        String tag = TestDatabase.uniqueTag();
        long id = lifecycle.openOrJoin(S1, "StatementService.periodEnd() throws DateTimeException", S1_EXCEPTION + " " + tag,
                "Evidence matched " + S1).cycle().id();
        evidence.insert("test:" + tag, "bank.log", s1Entry(at), at, S1, id);
        return id;
    }

    public static LogEntry s1Entry(Instant at) {
        return new LogEntry(at, "ERROR", BankLog.TOMCAT, "exec-1", BankLog.S1_MESSAGE, BankLog.S1_TRACE);
    }

    /** Opens an Unmatched (S3) cycle with its log evidence. */
    public long unmatchedCycle(Instant at) {
        String tag = TestDatabase.uniqueTag();
        String trace = "java.lang.IndexOutOfBoundsException: toIndex = 5\n\tat java.base/java.util.ArrayList.subList(ArrayList.java:1190)\n"
                + "\tat bank.admin.ReportService.topCustomers(ReportService.java:27)\n\tat bank.admin.AdminPages.topCustomers(AdminPages.java:182)\n";
        long id = lifecycle.openOrJoin("UNMATCHED", "ReportService.topCustomers() throws IndexOutOfBoundsException",
                "java.lang.IndexOutOfBoundsException: toIndex = 5 " + tag, "Unhandled error matched no catalogue rule").cycle().id();
        LogEntry entry = new LogEntry(at, "ERROR", BankLog.TOMCAT, "exec-2",
                "Servlet.service() threw exception [java.lang.IndexOutOfBoundsException: toIndex = 5] with root cause", trace);
        evidence.insert("test:" + tag, "bank.log", entry, at, "UNMATCHED", id);
        return id;
    }

    /** Runs the cycle's queued repair jobs one by one, the way the worker does, until none is left. */
    public void drive(long cycleId) {
        for (int step = 0; step < 20; step++) {
            Optional<WorkItem> next = work.pendingFor(cycleId);
            if (next.isEmpty() || next.get().kind() == coral.worker.WorkKind.DEPLOY || !work.claim(next.get().id())) {
                return; // deployment belongs to the release manager
            }
            switch (next.get().kind()) {
                case ANALYZE -> repair.analyze(cycleId);
                case BASELINE -> sandbox.baseline(cycleId);
                case GENERATE_PATCH -> repair.generatePatch(cycleId);
                case VALIDATE -> sandbox.validate(cycleId);
                default -> {
                    return;
                }
            }
            work.finish(next.get().id());
        }
    }
}
