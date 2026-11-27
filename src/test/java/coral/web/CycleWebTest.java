package coral.web;

import static coral.lifecycle.LifecycleService.SYSTEM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import coral.repair.Patches;

/** FR-14, FR-24, FR-25 through the web: list, history, approve and reject. */
@SpringBootTest(properties = "coral.worker.enabled=false")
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
                .andExpect(content().string(containsString("TransferService.fee() throws ArithmeticException")))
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
        mvc.perform(post("/cycles/" + cycle.id() + "/approve").with(user(USER)).with(csrf()))
                .andExpect(redirectedUrl("/cycles/" + cycle.id())).andExpect(flash().attributeExists("notice"));
        mvc.perform(get("/cycles/" + cycle.id()).with(user(USER)))
                .andExpect(content().string(containsString("Approved by " + USER)))
                .andExpect(content().string(containsString("Queued #")));
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(CycleStatus.AWAITING_APPROVAL);
    }

    @Test
    void rejectingNeedsAReason() throws Exception {
        RepairCycle cycle = awaitingApproval();
        mvc.perform(post("/cycles/" + cycle.id() + "/reject").param("reason", " ").with(user(USER)).with(csrf()))
                .andExpect(flash().attribute("decisionError", "A reason is required to reject a patch"));
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(CycleStatus.AWAITING_APPROVAL);

        mvc.perform(post("/cycles/" + cycle.id() + "/reject").param("reason", "Needs a manual fix").with(user(USER)).with(csrf()))
                .andExpect(redirectedUrl("/cycles/" + cycle.id()));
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
