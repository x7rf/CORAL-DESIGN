package coral.web;

import static coral.lifecycle.LifecycleService.SYSTEM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import coral.TestDatabase;
import coral.auth.OperatorService;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.PatchReviewRepository;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RiskLevel;
import coral.detection.EvidenceIngestor;
import coral.detection.EvidenceRepository;
import coral.detection.LogEntry;
import coral.repair.Diagnoses;
import coral.repair.Patches;
import coral.sandbox.SandboxService;
import coral.sandbox.ValidationRuns;

/** FR-14, FR-24, FR-25 through the web: list, history, approve and reject. */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class CycleWebTest {

    private static final String DB = TestDatabase.freshUrl("cycles-web");
    private static final String USER = "ops.web";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
    }

    @Autowired WebApplicationContext context;
    @Autowired LifecycleService lifecycle;
    @Autowired Patches patches;
    @Autowired PatchReviewRepository reviews;
    @Autowired EvidenceIngestor ingestor;
    @Autowired Diagnoses diagnoses;
    @Autowired ValidationRuns runs;
    MockMvc mvc;

    @BeforeAll
    static void operator(@Autowired OperatorService operators) {
        operators.create(USER, "correct horse battery", SYSTEM);
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void listAndHistoryShowTheCycle() throws Exception {
        RepairCycle cycle = awaitingApproval();
        mvc.perform(get("/cycles").with(user(USER))).andExpect(status().isOk())
                .andExpect(content().string(containsString("TransferService.<wbr>fee() throws ArithmeticException")))
                .andExpect(content().string(containsString("TRANSFER_FEE_DIVISION")))
                .andExpect(content().string(containsString("Awaiting approval")))
                .andExpect(content().string(containsString("High risk")))
                .andExpect(content().string(containsString("href=\"/cycles/" + cycle.id() + "\"")));
        mvc.perform(get("/cycles/" + cycle.id()).with(user(USER))).andExpect(status().isOk())
                .andExpect(content().string(containsString("Status history")))
                .andExpect(content().string(containsString("Validating → Awaiting approval")))
                .andExpect(content().string(containsString("action=\"/cycles/" + cycle.id() + "/approve\"")))
                .andExpect(content().string(containsString("Reject with a reason")))
                .andExpect(content().string(containsString("Recorded as <strong>" + USER + "</strong>")));
    }

    @Test
    void approvingRecordsTheOperatorAndQueuesTheDeployment() throws Exception {
        RepairCycle cycle = awaitingApproval();
        String patch = String.valueOf(patches.latestFor(cycle.id()).orElseThrow().id());
        mvc.perform(get("/cycles/" + cycle.id()).with(user(USER)))
                .andExpect(content().string(containsString("name=\"patchId\" value=\"" + patch + "\"")))
                .andExpect(content().string(containsString("Risk and tests")));
        mvc.perform(post("/cycles/" + cycle.id() + "/approve").param("patchId", patch).with(user(USER)).with(csrf()))
                .andExpect(redirectedUrl("/cycles/" + cycle.id()))
                .andExpect(flash().attribute("notice", "Approved. The patch is queued for deployment."));
        mvc.perform(post("/cycles/" + cycle.id() + "/approve").param("patchId", patch).with(user(USER)).with(csrf()))
                .andExpect(flash().attribute("notice", "Already approved by " + USER + "; nothing changed."));
        mvc.perform(get("/cycles/" + cycle.id()).with(user(USER)))
                .andExpect(content().string(containsString("Approved by " + USER)))
                .andExpect(content().string(containsString("Queued #")));
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(CycleStatus.AWAITING_APPROVAL);
    }

    @Test
    void rejectingNeedsAReason() throws Exception {
        RepairCycle cycle = awaitingApproval();
        String patch = String.valueOf(patches.latestFor(cycle.id()).orElseThrow().id());
        mvc.perform(post("/cycles/" + cycle.id() + "/reject").param("patchId", patch).param("reason", " ").with(user(USER)).with(csrf()))
                .andExpect(flash().attribute("decisionError", "A reason is required to reject a patch"));
        mvc.perform(post("/cycles/" + cycle.id() + "/reject").param("patchId", "999999").param("reason", "Old page")
                        .with(user(USER)).with(csrf()))
                .andExpect(flash().attribute("decisionError", org.hamcrest.Matchers.containsString("The page showed an older patch")));
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(CycleStatus.AWAITING_APPROVAL);

        mvc.perform(post("/cycles/" + cycle.id() + "/reject").param("patchId", patch).param("reason", "Needs a manual fix")
                        .with(user(USER)).with(csrf()))
                .andExpect(redirectedUrl("/cycles/" + cycle.id()));
        mvc.perform(post("/cycles/" + cycle.id() + "/reject").param("patchId", patch).param("reason", "Needs a manual fix")
                        .with(user(USER)).with(csrf()))
                .andExpect(flash().attribute("notice", "Already rejected by " + USER + "; nothing changed."));
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(CycleStatus.UNRESOLVED);
        mvc.perform(get("/cycles/" + cycle.id()).with(user(USER)))
                .andExpect(content().string(containsString("Rejected by " + USER)))
                .andExpect(content().string(containsString("Needs a manual fix")));
    }

    @Test
    void decisionsWithoutCsrfAreRefused() throws Exception {
        RepairCycle cycle = awaitingApproval();
        mvc.perform(post("/cycles/" + cycle.id() + "/approve").with(user(USER))).andExpect(redirectedUrl("/login?expired"));
        mvc.perform(post("/cycles/" + cycle.id() + "/approve").with(user(USER)).with(csrf().useInvalidToken()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/cycles/" + cycle.id() + "/reject").param("reason", "no token").with(user(USER)))
                .andExpect(redirectedUrl("/login?expired"));
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(CycleStatus.AWAITING_APPROVAL);
        assertThat(reviews.forPatch(patches.latestFor(cycle.id()).orElseThrow().id())).as("no decision recorded").isEmpty();
    }

    @Test
    void historyShowsTheEvidenceStackTraceAndDetectionTime() throws Exception {
        String tag = TestDatabase.uniqueTag();
        String exception = "java.lang.IndexOutOfBoundsException: toIndex = 5 " + tag;
        String trace = exception + "\n\tat java.base/java.util.ArrayList.subList(ArrayList.java:1190)\n"
                + "\tat bank.admin.ReportService.topCustomers(ReportService.java:27)\n"
                + "\tat org.springframework.web.method.support.InvocableHandlerMethod.doInvoke(InvocableHandlerMethod.java:258)\n"
                + "\tat org.springframework.web.servlet.DispatcherServlet.doDispatch(DispatcherServlet.java:1089)\n";
        LogEntry entry = new LogEntry(Instant.now().minusMillis(700), "ERROR", "tomcat", "http-exec-1", "Servlet.service() threw " + tag, trace);
        var result = ingestor.ingest("bank.log", "web-test:" + tag, entry, new EvidenceRepository.Cursor("web-" + tag, "f", 1));

        mvc.perform(get("/cycles/" + result.cycleId()).with(user(USER))).andExpect(status().isOk())
                .andExpect(content().string(containsString("ReportService.<wbr>topCustomers() throws IndexOutOfBoundsException")))
                .andExpect(content().string(containsString("unmatched error")))
                .andExpect(content().string(containsString("1 log entry")))
                .andExpect(content().string(containsString(exception)))
                .andExpect(content().string(containsString("<span class=\"frame app\">   at bank.admin.ReportService.topCustomers(ReportService.java:27)</span>")))
                .andExpect(content().string(containsString("2 framework frames hidden")))
                .andExpect(content().string(containsString("Show the full stack trace (5 lines)")))
                .andExpect(content().string(matchesPattern("(?s).*Detected <strong>0\\.[0-9]{2} s</strong> after the first log entry.*")))
                .andExpect(content().string(containsString("Unhandled error matched no catalogue rule")));
    }

    @Test
    void historyShowsTheDiagnosisAndValidatorRuns() throws Exception {
        String tag = TestDatabase.uniqueTag();
        RepairCycle c = lifecycle.open("STATEMENT_MONTH_ROLLOVER", "StatementService.periodEnd() throws DateTimeException", "web " + tag);
        diagnoses.save(new Diagnoses.Diagnosis(0, c.id(), "src-0123456789ab", "gemini-test", "bank.admin.StatementService",
                "periodEnd", "December asks for month 13.", "Invalid value for MonthOfYear (valid values 1 - 12): 13",
                "bank.admin.StatementService.periodEnd(StatementService.java:51)", "src/main/java/bank/admin/StatementService.java",
                51, 51, "51:         return LocalDate.of(month.getYear(), month.getMonthValue() + 1, 1);\n", null));
        Instant now = Instant.now();
        runs.save(c.id(), null, "src-0123456789ab", new SandboxService.Verdict(true, "SUCCESS", "3 passed, 0 failed, 0 skipped",
                "StatementMonthRolloverTest: failed as expected", "baseline summary " + tag, null), now, now);
        long patch = patches.save(c.id(), 1, "src-0123456789ab", List.of("src/main/java/bank/admin/StatementService.java"), "diff", "s");
        runs.save(c.id(), patch, "src-0123456789ab", new SandboxService.Verdict(false, "FAILURE", "not run", "not run",
                "build failed", "[ERROR] x"), now, now);

        mvc.perform(get("/cycles/" + c.id()).with(user(USER))).andExpect(status().isOk())
                .andExpect(content().string(containsString("bank.admin.StatementService.periodEnd")))
                .andExpect(content().string(containsString("December asks for month 13.")))
                .andExpect(content().string(containsString("at bank.admin.StatementService.periodEnd(StatementService.java:51)")))
                .andExpect(content().string(containsString("Written by Gemini (gemini-test)")))
                .andExpect(content().string(containsString("Checked by CORAL against revision <span class=\"mono\">src-0123456789ab</span>")))
                .andExpect(content().string(containsString("Baseline: passed")))
                .andExpect(content().string(containsString("baseline summary " + tag)))
                .andExpect(content().string(containsString("Attempt 1: failed")))
                .andExpect(content().string(containsString("build failed · src-0123456789ab")));
    }

    @Test
    void anUnknownCycleShowsANotFoundPage() throws Exception {
        mvc.perform(get("/cycles/987654").with(user(USER))).andExpect(status().isNotFound())
                .andExpect(content().string(containsString("Cycle #987654 doesn&#39;t exist")));
    }

    private RepairCycle awaitingApproval() {
        RepairCycle c = lifecycle.open("TRANSFER_FEE_DIVISION", "TransferService.fee() throws ArithmeticException",
                "Non-terminating decimal expansion " + TestDatabase.uniqueTag());
        lifecycle.transition(c.id(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "root cause saved");
        lifecycle.transition(c.id(), CycleStatus.LOCALIZED, CycleStatus.REPAIRING, SYSTEM, "baseline passed");
        lifecycle.transition(c.id(), CycleStatus.REPAIRING, CycleStatus.VALIDATING, SYSTEM, "attempt 1");
        long patch = patches.save(c.id(), 1, "a1b2c3d", List.of("bank/src/main/java/com/bank/transfer/TransferService.java"),
                "-return base.divide(THREE);\n+return base.divide(THREE, 2, RoundingMode.HALF_EVEN);", "Round the fee to cents");
        return lifecycle.acceptValidatedPatch(c.id(), patch, RiskLevel.HIGH);
    }
}
