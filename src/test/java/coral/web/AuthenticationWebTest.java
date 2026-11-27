package coral.web;

import static coral.lifecycle.LifecycleService.SYSTEM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import coral.TestDatabase;
import coral.auth.OperatorService;

/** FR-27, FR-28, NFR-03, NFR-04: sign-in, protected pages, CSRF, logout and password storage. No cycles exist here. */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class AuthenticationWebTest {

    private static final String DB = TestDatabase.freshUrl("auth");
    private static final String USER = "ops.tester";
    private static final String PASSWORD = "correct horse battery staple";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
    }

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    MockMvc mvc;

    @BeforeAll
    static void operators(@Autowired OperatorService operators) {
        operators.create(USER, PASSWORD, SYSTEM);
        operators.create("ops.second", PASSWORD, SYSTEM);
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/cycles", "/cycles/1"})
    void dashboardPagesRedirectToSignInWhenNotSignedIn(String page) throws Exception {
        mvc.perform(get(page)).andExpect(status().isFound()).andExpect(redirectedUrl("/login"));
    }

    @Test
    void dashboardActionsRedirectToSignInWhenNotSignedIn() throws Exception {
        mvc.perform(post("/deployment/pause").with(csrf())).andExpect(status().isFound()).andExpect(redirectedUrl("/login"));
        assertThat(jdbc.queryForObject("SELECT paused FROM deployment_control", Integer.class)).isZero();
    }

    @Test
    void signInPageIsPublicAndCarriesACsrfToken() throws Exception {
        mvc.perform(get("/login")).andExpect(status().isOk())
                .andExpect(content().string(containsString("<h1 id=\"signin-title\">Sign in</h1>")))
                .andExpect(content().string(containsString("for=\"username\">Username</label>")))
                .andExpect(content().string(containsString("for=\"password\">Password</label>")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    void validCredentialsSignInAndOpenTheDashboard() throws Exception {
        mvc.perform(formLogin("/login").user(USER).password(PASSWORD))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/")).andExpect(authenticated().withUsername(USER));
    }

    @Test
    void invalidCredentialsShowAnErrorAndKeepOnlyTheUsername() throws Exception {
        MockHttpSession session = (MockHttpSession) mvc.perform(formLogin("/login").user(USER).password("wrong password here"))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/login?error")).andExpect(unauthenticated())
                .andReturn().getRequest().getSession();
        mvc.perform(get("/login?error").session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Sign-in failed")))
                .andExpect(content().string(containsString("value=\"" + USER + "\"")))
                .andExpect(content().string(not(containsString("wrong password here"))));
        mvc.perform(formLogin("/login").user("nobody").password(PASSWORD))
                .andExpect(redirectedUrl("/login?error")).andExpect(unauthenticated());
    }

    /**
     * Spring Security's default with an invalid-session URL: a missing token is treated as an ended session and sent
     * back to sign-in, and a wrong token gets 403. Either way the request is refused.
     */
    @Test
    void signInWithoutAValidCsrfTokenIsRefused() throws Exception {
        mvc.perform(post("/login").param("username", USER).param("password", PASSWORD))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/login?expired")).andExpect(unauthenticated());
        mvc.perform(post("/login").param("username", USER).param("password", PASSWORD).with(csrf().useInvalidToken()))
                .andExpect(status().isForbidden()).andExpect(unauthenticated());
    }

    @Test
    void signedInOperatorSeesTheBrandedEmptyDashboard() throws Exception {
        MockHttpSession session = signIn();
        mvc.perform(get("/").session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString("No repair cycles yet")))
                .andExpect(content().string(containsString("Awaiting first check")))
                .andExpect(content().string(containsString("/icons/sprite.svg#coral-logo")))
                .andExpect(content().string(containsString("/css/coral.css")))
                .andExpect(content().string(containsString(USER)));
        mvc.perform(get("/cycles").session(session)).andExpect(status().isOk())
                .andExpect(content().string(containsString("No repair cycles yet")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/cycles", "/cycles/999"})
    void everyDashboardPageHasASignOutFormWithCsrf(String page) throws Exception {
        String html = mvc.perform(get(page).session(signIn())).andReturn().getResponse().getContentAsString();
        int form = html.indexOf("action=\"/logout\"");
        assertThat(form).as("sign-out form on " + page).isPositive();
        assertThat(html.indexOf("name=\"_csrf\"", form)).as("CSRF token inside the sign-out form").isPositive();
    }

    @Test
    void signOutEndsTheSessionAndNeedsCsrf() throws Exception {
        MockHttpSession session = signIn();
        mvc.perform(post("/logout").session(session)).andExpect(redirectedUrl("/login?expired"));
        mvc.perform(post("/logout").with(csrf().useInvalidToken()).session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/").session(session)).andExpect(status().isOk()); // still signed in after the refused sign-outs
        mvc.perform(post("/logout").with(csrf()).session(session))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/login?logout"));
        mvc.perform(get("/").session(session)).andExpect(status().isFound())
                .andExpect(result -> assertThat(result.getResponse().getRedirectedUrl()).startsWith("/login"));
        mvc.perform(get("/login?logout")).andExpect(content().string(containsString("You are signed out")));
    }

    @Test
    void passwordsAreStoredAsSaltedHashes() {
        String first = jdbc.queryForObject("SELECT password_hash FROM operator WHERE username = ?", String.class, USER);
        String second = jdbc.queryForObject("SELECT password_hash FROM operator WHERE username = ?", String.class, "ops.second");
        assertThat(first).startsWith("$2").doesNotContain(PASSWORD);
        assertThat(second).as("same password, different salt").isNotEqualTo(first);
        assertThat(encoder.matches(PASSWORD, first)).isTrue();
    }

    private MockHttpSession signIn() throws Exception {
        return (MockHttpSession) mvc.perform(formLogin("/login").user(USER).password(PASSWORD))
                .andExpect(authenticated()).andReturn().getRequest().getSession();
    }
}
