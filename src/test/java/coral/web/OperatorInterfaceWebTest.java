package coral.web;

import static coral.lifecycle.LifecycleService.SYSTEM;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import coral.deployment.DeploymentControl;
import coral.deployment.DeploymentEvents;
import coral.deployment.DeploymentEvents.Kind;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RiskLevel;
import coral.repair.Diagnoses;
import coral.repair.Patches;
import coral.repair.ScriptedRepairModel;
import coral.sandbox.SandboxService;
import coral.sandbox.ValidationRuns;

/** Prompt 07: the review summary, live status JSON, filter memory, release records and pause scope. */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class OperatorInterfaceWebTest {

    private static final String DB = TestDatabase.freshUrl("operator-ui");
    private static final String USER = "ops.ui";
    private static final String DIFF = """
            --- a/bank/src/main/java/com/bank/transfer/TransferService.java
            +++ b/bank/src/main/java/com/bank/transfer/TransferService.java
            @@ -40,3 +40,3 @@ class TransferService {
                 BigDecimal base = amount.multiply(RATE);
            -    return base.divide(THREE);
            +    return base.divide(THREE, 2, RoundingMode.HALF_EVEN);
                 }
            """;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
    }

    @Autowired WebApplicationContext context;
    @Autowired LifecycleService lifecycle;
    @Autowired Patches patches;
    @Autowired Diagnoses diagnoses;
    @Autowired ValidationRuns runs;
    @Autowired DeploymentEvents events;
    @Autowired DeploymentControl control;
    MockMvc mvc;

    @BeforeAll
    static void operator(@Autowired OperatorService operators) {
        operators.create(USER, "correct horse battery", SYSTEM);
        operators.create("ops.other", "correct horse battery", SYSTEM);
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void theReviewAnswersTheFourQuestionsFirst() throws Exception {
        RepairCycle c = awaitingApproval(ScriptedRepairModel.NAME);
        String page = mvc.perform(get("/cycles/" + c.id()).with(user(USER))).andExpect(status().isOk())
                .andExpect(content().string(containsString("What failed?")))
                .andExpect(content().string(containsString("What change is proposed?")))
                .andExpect(content().string(containsString("Did the tests pass?")))
                .andExpect(content().string(containsString("What do you need to do?")))
                .andExpect(content().string(containsString("Approve or reject")))
                .andExpect(content().string(containsString("Yes, all passed")))
                .andExpect(content().string(containsString("1 file · +1 −1")))
                .andExpect(content().string(containsString("Scripted test patch, not Gemini")))
                .andExpect(content().string(not(containsString("Written by Gemini"))))
                .andExpect(content().string(containsString("Run by the isolated validator")))
                .andExpect(content().string(containsString("return base.divide(THREE, 2, RoundingMode.HALF_EVEN);")))
                .andReturn().getResponse().getContentAsString();
        // The four answers come before the diff, and the decision sits beside the tests.
        org.assertj.core.api.Assertions.assertThat(page.indexOf("What failed?")).isLessThan(page.indexOf("id=\"patch\""));
        org.assertj.core.api.Assertions.assertThat(page.indexOf("id=\"validation\"")).isLessThan(page.indexOf("id=\"decision\""));
    }

    @Test
    void approvalSaysItQueuesThePatchAndWhenItWaits() throws Exception {
        RepairCycle c = awaitingApproval("gemini-test");
        long patch = patches.latestFor(c.id()).orElseThrow().id();
        mvc.perform(get("/cycles/" + c.id()).with(user(USER)))
                .andExpect(content().string(containsString("High risk patches deploy only after an operator approves them.")))
                .andExpect(content().string(containsString("Approving puts this exact patch in the deployment queue. CORAL then deploys it automatically")))
                .andExpect(content().string(containsString("Approve and queue patch " + patch)))
                .andExpect(content().string(not(containsString("never deployed automatically"))));
        control.pause(USER);
        try {
            mvc.perform(get("/cycles/" + c.id()).with(user(USER)))
                    .andExpect(content().string(containsString("data-paused=\"true\"")))
                    .andExpect(content().string(containsString("Approve patch " + patch + ": it waits while paused")))
                    .andExpect(content().string(containsString("If you approve, this patch waits in the queue as #")))
                    .andExpect(content().string(containsString("nothing is deployed until an operator resumes deployment")));
            lifecycle.approve(c.id(), patch, USER);
            mvc.perform(get("/cycles/" + c.id()).with(user(USER)))
                    .andExpect(content().string(containsString("and waiting: automatic deployment is paused")))
                    .andExpect(content().string(containsString("waiting (paused)")));
        } finally {
            control.resume(USER);
        }
    }

    @Test
    void titlesWrapBetweenNamesAndStayEscaped() throws Exception {
        RepairCycle c = lifecycle.open("UNMATCHED", "Weird.<b>name</b>() throws X", "x " + TestDatabase.uniqueTag());
        mvc.perform(get("/cycles/" + c.id()).with(user(USER)))
                .andExpect(content().string(containsString("Weird.<wbr>&lt;b&gt;name&lt;/b&gt;() throws X")))
                .andExpect(content().string(not(containsString("<b>name</b>"))));
    }

    @Test
    void theListFilterIsKeptWhenOpeningACycleAndComingBack() throws Exception {
        RepairCycle c = awaitingApproval("gemini-test");
        long patch = patches.latestFor(c.id()).orElseThrow().id();
        mvc.perform(get("/cycles?filter=attention").with(user(USER)))
                .andExpect(content().string(containsString("href=\"/cycles/" + c.id() + "?from=attention\"")))
                .andExpect(content().string(containsString("Cycles that need attention")));
        mvc.perform(get("/cycles/" + c.id() + "?from=attention").with(user(USER)))
                .andExpect(content().string(containsString("href=\"/cycles?filter=attention\"")))
                .andExpect(content().string(containsString("name=\"from\" value=\"attention\"")));
        mvc.perform(get("/cycles/" + c.id() + "?from=javascript:alert(1)").with(user(USER)))
                .andExpect(content().string(containsString("href=\"/cycles\"")))
                .andExpect(content().string(not(containsString("javascript:alert"))));
        mvc.perform(post("/cycles/" + c.id() + "/approve").param("patchId", String.valueOf(patch)).param("from", "attention")
                        .with(user(USER)).with(csrf()))
                .andExpect(redirectedUrl("/cycles/" + c.id() + "?from=attention"));
    }

    @Test
    void liveStatusReportsTheServerTimeHealthAndTheReviewedPatch() throws Exception {
        RepairCycle c = awaitingApproval("gemini-test");
        long patch = patches.latestFor(c.id()).orElseThrow().id();
        mvc.perform(get("/cycles/" + c.id() + "/status").with(user(USER))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.status").value("AWAITING_APPROVAL"))
                .andExpect(jsonPath("$.statusLabel").value("Awaiting approval"))
                .andExpect(jsonPath("$.patchId").value(patch))
                .andExpect(jsonPath("$.decision").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.observedAt", notNullValue()))
                .andExpect(jsonPath("$.health.state").value("none"))
                .andExpect(jsonPath("$.activity", notNullValue()));

        lifecycle.approve(c.id(), patch, "ops.other");
        mvc.perform(get("/cycles/" + c.id() + "/status").with(user(USER)))
                .andExpect(jsonPath("$.decision").value("APPROVED"))
                .andExpect(jsonPath("$.decidedBy").value("ops.other"));

        mvc.perform(get("/status").with(user(USER))).andExpect(status().isOk())
                .andExpect(jsonPath("$.observedAt", notNullValue()))
                .andExpect(jsonPath("$.intervalSeconds", notNullValue()))
                .andExpect(jsonPath("$.paused", notNullValue()))
                .andExpect(jsonPath("$.health.label").value("Awaiting first check"));
        mvc.perform(get("/cycles/987654/status").with(user(USER))).andExpect(status().isNotFound());
        mvc.perform(get("/status")).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
    }

    @Test
    void anUnverifiedRollbackComesFirstAndShowsWhetherDeploymentIsPaused() throws Exception {
        RepairCycle c = awaitingApproval("gemini-test");
        long patch = patches.latestFor(c.id()).orElseThrow().id();
        lifecycle.approve(c.id(), patch, USER);
        lifecycle.transition(c.id(), CycleStatus.AWAITING_APPROVAL, CycleStatus.DEPLOYING, SYSTEM, "deploying");
        events.record(c.id(), patch, Kind.BACKUP_SAVED, "src-aaaaaaaaaaaa", "backup of the running jar");
        events.record(c.id(), patch, Kind.DEPLOY_STARTED, "src-bbbbbbbbbbbb", "patch " + patch);
        events.record(c.id(), patch, Kind.DEPLOY_OK, "src-bbbbbbbbbbbb", "/version answered");
        events.record(c.id(), patch, Kind.ROLLBACK_STARTED, "src-aaaaaaaaaaaa", "health failed during observation");
        events.record(c.id(), patch, Kind.ROLLBACK_UNVERIFIED, "src-aaaaaaaaaaaa", "/version did not answer (expected src-aaaaaaaaaaaa)");
        control.pause(SYSTEM);
        lifecycle.transition(c.id(), null, CycleStatus.ROLLED_BACK, SYSTEM, "Rolled back. Rollback not verified");
        try {
            String page = mvc.perform(get("/cycles/" + c.id()).with(user(USER))).andExpect(status().isOk())
                    .andExpect(content().string(containsString("Rollback not verified: action needed")))
                    .andExpect(content().string(containsString("Check the bank by hand")))
                    .andExpect(content().string(containsString("Automatic deployment is paused (by system")))
                    .andExpect(content().string(containsString("src-aaaaaaaaaaaa")))
                    .andExpect(content().string(containsString("src-bbbbbbbbbbbb")))
                    .andExpect(content().string(containsString("Approved by " + USER)))
                    .andExpect(content().string(containsString("Backed up the running release")))
                    .andExpect(content().string(containsString("Restoring src-aaaaaaaaaaaa could not be confirmed")))
                    .andReturn().getResponse().getContentAsString();
            org.assertj.core.api.Assertions.assertThat(page.indexOf("Rollback not verified: action needed"))
                    .isLessThan(page.indexOf("What failed?"));
            mvc.perform(get("/cycles?filter=attention").with(user(USER)))
                    .andExpect(content().string(containsString("Rollback not verified")));
            mvc.perform(get("/cycles/" + c.id() + "/status").with(user(USER)))
                    .andExpect(jsonPath("$.rollbackUnverified").value(true))
                    .andExpect(jsonPath("$.paused").value(true));
        } finally {
            control.resume(USER);
        }
        mvc.perform(get("/cycles/" + c.id()).with(user(USER)))
                .andExpect(content().string(containsString("Automatic deployment was resumed by " + USER)));
    }

    @Test
    void pauseAndResumeReturnToThePageAndMonitoringContinues() throws Exception {
        mvc.perform(post("/deployment/pause").param("returnTo", "/cycles?filter=active").with(user(USER)).with(csrf()))
                .andExpect(redirectedUrl("/cycles?filter=active"))
                .andExpect(flash().attribute("deploymentNotice", containsString("Monitoring continues")));
        try {
            mvc.perform(get("/").with(user(USER)))
                    .andExpect(content().string(containsString("Monitoring continues")))
                    .andExpect(content().string(containsString("data-paused=\"true\"")));
        } finally {
            mvc.perform(post("/deployment/resume").param("returnTo", "https://evil.example/").with(user(USER)).with(csrf()))
                    .andExpect(redirectedUrl("/"));
        }
        mvc.perform(get("/").with(user(USER))).andExpect(content().string(not(containsString("data-paused=\"true\""))))
                .andExpect(content().string(containsString("your decision")));
        mvc.perform(post("/deployment/pause").with(user(USER))).andExpect(redirectedUrl("/login?expired"));
    }

    private RepairCycle awaitingApproval(String model) {
        String tag = TestDatabase.uniqueTag();
        RepairCycle c = lifecycle.open("TRANSFER_FEE_DIVISION", "TransferService.fee() throws ArithmeticException",
                "Non-terminating decimal expansion " + tag);
        diagnoses.save(new Diagnoses.Diagnosis(0, c.id(), "src-0123456789ab", model, "com.bank.transfer.TransferService", "fee",
                "Division without a scale.", "Non-terminating decimal expansion", "com.bank.transfer.TransferService.fee(TransferService.java:41)",
                "bank/src/main/java/com/bank/transfer/TransferService.java", 40, 42, "41:     return base.divide(THREE);\n", null));
        lifecycle.transition(c.id(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "root cause saved");
        Instant now = Instant.now();
        runs.save(c.id(), null, "src-0123456789ab", new SandboxService.Verdict(true, "SUCCESS", "12 passed, 0 failed, 0 skipped",
                "TransferFeeDivisionTest: failed as expected", "baseline passed", null), now, now);
        lifecycle.transition(c.id(), CycleStatus.LOCALIZED, CycleStatus.REPAIRING, SYSTEM, "baseline passed");
        lifecycle.transition(c.id(), CycleStatus.REPAIRING, CycleStatus.VALIDATING, SYSTEM, "attempt 1");
        long patch = patches.save(c.id(), 1, "src-0123456789ab", List.of("bank/src/main/java/com/bank/transfer/TransferService.java"),
                DIFF, "Round the fee to cents");
        runs.save(c.id(), patch, "src-0123456789ab", new SandboxService.Verdict(true, "SUCCESS", "12 passed, 0 failed, 0 skipped",
                "TransferFeeDivisionTest: passed", "all checks passed", null), now, now);
        return lifecycle.acceptValidatedPatch(c.id(), patch, RiskLevel.HIGH);
    }
}
