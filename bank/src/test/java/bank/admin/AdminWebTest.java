package bank.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "BANK_TEST_JDBC_URL", matches = "jdbc:postgresql:.+")
class AdminWebTest {
    private static final String SCHEMA = "bank_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final String EMAIL = "staff@example.test";
    private static final String PASSWORD = "Test-only administrator passphrase";
    @LocalServerPort int port;
    @Autowired Administrators administrators;
    @Autowired JdbcClient db;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry config) {
        String base = System.getenv("BANK_TEST_JDBC_URL");
        config.add("spring.datasource.url", () -> base + (base.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA);
        config.add("spring.datasource.username", () -> System.getenv().getOrDefault("BANK_TEST_POSTGRES_USER", "bank"));
        config.add("spring.datasource.password", () -> System.getenv().getOrDefault("BANK_TEST_POSTGRES_PASSWORD", ""));
        config.add("spring.flyway.default-schema", () -> SCHEMA);
    }

    @Test
    void administersCustomersAccountsAndTransactions() throws Exception {
        administrators.create(EMAIL, PASSWORD.toCharArray());
        var browser = new Browser();
        assertThat(redirect(browser.get("/"))).isEqualTo("/login/");
        assertThat(browser.get("/static/banking/app.css").statusCode()).isEqualTo(200);
        assertThat(body(browser.follow(browser.submit("/login/", "/login/", Map.of("email", EMAIL, "password", "wrong")))))
                .contains("The email or password is incorrect.");
        assertThat(redirect(browser.submit("/login/", "/login/", Map.of("email", EMAIL.toUpperCase(), "password", PASSWORD))))
                .isEqualTo("/");
        assertThat(body(browser.get("/"))).contains("Total account balances", "SAR 0.00", "No transactions yet");

        String invalid = body(browser.submit("/customers/new/", "/customers/new/",
                Map.of("full_name", "123", "email", "bad", "phone", "12", "address", "")));
        assertThat(invalid).contains("Enter a name containing letters.", "Enter a valid email address.",
                "Enter a phone number", "Address must contain");
        String first = customer(browser, "Noura Example", "noura@example.test", "+966 50 123 4567");
        String second = customer(browser, "Faisal Example", "faisal@example.test", "0552222222");
        String disposable = customer(browser, "Delete Example", "delete@example.test", "0553333333");
        String firstCode = match(body(browser.get(first)), "C-[A-F0-9]{14}");
        String secondCode = match(body(browser.get(second)), "C-[A-F0-9]{14}");
        assertThat(body(browser.get(first))).contains("Riyadh", "Registered", "SAR 0.00");
        for (String term : new String[]{"Noura", firstCode, "noura@example.test", "+966 50 123 4567"}) {
            assertThat(body(browser.get("/customers/?q=" + encode(term)))).contains("Noura Example").doesNotContain("Faisal Example");
        }
        assertThat(redirect(browser.submit(first + "edit/", first + "edit/", Map.of("full_name", "Noura Al Example",
                "email", "noura-new@example.test", "phone", "0554444444", "address", "Jeddah")))).isEqualTo(first);
        assertThat(body(browser.get(first))).contains("Noura Al Example", "Jeddah", "0554444444");
        assertThat(body(browser.get(disposable + "delete/"))).contains("permanently removes the customer record");
        assertThat(redirect(browser.submit(disposable + "delete/", disposable + "delete/", Map.of()))).isEqualTo("/customers/");
        assertThat(browser.get(disposable).statusCode()).isEqualTo(404);

        String firstAccount = open(browser, firstCode, "savings", "100.00");
        String secondAccount = open(browser, secondCode, "current", "0.00");
        String firstNumber = match(body(browser.get(firstAccount)), "(?<![0-9])[0-9]{14}(?![0-9])");
        String secondNumber = match(body(browser.get(secondAccount)), "(?<![0-9])[0-9]{14}(?![0-9])");
        assertThat(body(browser.get(firstAccount))).contains("Noura Al Example", "Savings", "SAR 100.00", "Opening deposit", "Active");
        assertThat(body(browser.get(secondAccount))).contains("Current", "SAR 0.00", "No transactions yet");
        assertThat(body(browser.get(first))).contains(firstNumber, "SAR 100.00");
        assertThat(body(browser.get(first + "delete/"))).contains("has linked bank accounts and cannot be deleted");
        assertThat(body(browser.follow(browser.submit(first, first + "delete/", Map.of())))).contains("cannot be deleted");
        assertThatThrownBy(() -> db.sql("DELETE FROM banking_customer WHERE customer_id = :code")
                .param("code", firstCode).update()).hasMessageContaining("foreign key");
        assertThat(body(browser.get("/accounts/?q=" + firstCode + "&kind=savings&status=active"))).contains(firstNumber)
                .doesNotContain(secondNumber);
        assertThat(body(browser.get("/accounts/?q=Noura"))).contains(firstNumber);
        assertThat(body(browser.get("/accounts/?q=" + firstNumber))).contains(firstNumber);

        String invalidDeposit = body(browser.submit("/transactions/new/deposit/", "/transactions/new/deposit/",
                Map.of("destination", firstNumber, "amount", "0.001", "submission", UUID.randomUUID().toString())));
        assertThat(invalidDeposit).contains("at most two decimal places");
        assertThat(post(browser, "deposit", null, firstNumber, "25.00")).contains("Completed", "SAR 25.00", "Deposit");
        assertThat(post(browser, "withdrawal", firstNumber, null, "200.00")).contains("Failed", "Insufficient funds.");
        assertThat(body(browser.get(firstAccount))).contains("SAR 125.00");
        assertThat(post(browser, "withdrawal", firstNumber, null, "15.00")).contains("Completed", "Withdrawal");
        assertThat(post(browser, "transfer", firstNumber, firstNumber, "1.00")).contains("Choose two different accounts.");
        assertThat(post(browser, "transfer", firstNumber, secondNumber, "500.00")).contains("Insufficient funds.");
        assertThat(body(browser.get(secondAccount))).contains("SAR 0.00");

        updateAccount(browser, secondAccount, "savings", "frozen");
        assertThat(body(browser.get("/accounts/?kind=savings&status=frozen"))).contains(secondNumber).doesNotContain(firstNumber);
        assertThat(post(browser, "transfer", firstNumber, secondNumber, "8.00")).contains("destination account is not Active");
        updateAccount(browser, secondAccount, "current", "closed");
        assertThat(post(browser, "deposit", null, secondNumber, "25.00")).contains("destination account is not Active");
        updateAccount(browser, secondAccount, "current", "active");

        String review = review(browser, "transfer", firstNumber, secondNumber, "50.00");
        assertThat(body(browser.get(review))).contains(firstNumber, secondNumber, "SAR 50.00", "Confirm transfer");
        assertThat(body(browser.get(firstAccount))).contains("SAR 110.00");
        String resultPath = redirect(browser.submit(review, review + "confirm/", Map.of()));
        assertThat(redirect(browser.submit(resultPath, review + "confirm/", Map.of()))).isEqualTo(resultPath);
        String result = body(browser.get(resultPath));
        String reference = match(result, "REF-[A-F0-9]{16}");
        assertThat(result).contains("Transaction ID", firstNumber, secondNumber, "SAR 50.00",
                "Completed", "Date and time", "Reference number", EMAIL);
        assertThat(body(browser.get(firstAccount))).contains("SAR 60.00", reference);
        assertThat(body(browser.get(secondAccount))).contains("SAR 50.00", reference);
        String june = body(browser.get(firstAccount + "statements/2026-06/"));
        assertThat(june).contains("Statement for June 2026", firstNumber, "Opening balance", "No transactions yet");
        assertThat(browser.get(firstAccount + "statements/2026-13/").statusCode()).isEqualTo(404);
        assertThat(browser.get(firstAccount + "statements/june/").statusCode()).isEqualTo(404);
        assertThat(body(browser.get("/health"))).contains("\"status\":\"UP\"");
        assertThat(body(browser.get("/transfers/fee/?amount=300.00"))).contains("Transfer fee", "SAR 300.00", "SAR 1.00");
        String today = LocalDate.now(ZoneId.of("Asia/Riyadh")).toString();
        for (String term : new String[]{reference, resultPath.split("/")[2], firstNumber, secondNumber, "Faisal Example"}) {
            assertThat(body(browser.get("/transactions/?q=" + encode(term)
                    + "&kind=transfer&status=completed&start=" + today + "&end=" + today))).contains(reference);
        }
        assertThat(body(browser.get("/transactions/?kind=transfer&status=failed"))).doesNotContain(reference);
        assertThat(body(browser.get("/transactions/?start=2025-01-04&end=2025-01-01"))).contains("Use an end date");

        String dashboard = body(browser.get("/"));
        assertThat(dashboard).contains("SAR 110.00", reference)
                .containsPattern("<h2>Customers</h2>\\s*<p class=\"metric-value\">2</p>")
                .containsPattern("<h2>Accounts</h2>\\s*<p class=\"metric-value\">2</p>")
                .containsPattern("<h2>Transactions</h2>\\s*<p class=\"metric-value\">9</p>");
        assertThat(db.sql("SELECT count(*) FROM banking_customer").query(Long.class).single()).isEqualTo(2L);
        assertThat(db.sql("SELECT count(*) FROM banking_account").query(Long.class).single()).isEqualTo(2L);
        assertThat(db.sql("SELECT count(*) FROM banking_posting").query(Long.class).single()).isEqualTo(9L);
        assertThatThrownBy(() -> db.sql("UPDATE banking_posting SET reason = 'changed'").update())
                .hasMessageContaining("append-only");

        var other = new Browser();
        other.submit("/login/", "/login/", Map.of("email", EMAIL, "password", PASSWORD));
        String reviewA = review(browser, "withdrawal", firstNumber, null, "50.00");
        String reviewB = review(other, "withdrawal", firstNumber, null, "50.00");
        var resultA = browser.sendAsync(reviewA + "confirm/", Map.of("_csrf", token(body(browser.get(reviewA)), "_csrf")));
        var resultB = other.sendAsync(reviewB + "confirm/", Map.of("_csrf", token(body(other.get(reviewB)), "_csrf")));
        String firstResult = body(browser.follow(resultA.get(10, TimeUnit.SECONDS)));
        String secondResult = body(other.follow(resultB.get(10, TimeUnit.SECONDS)));
        assertThat(firstResult.contains("Insufficient funds.") ^ secondResult.contains("Insufficient funds.")).isTrue();
        assertThat(body(browser.get(firstAccount))).contains("SAR 10.00");

        assertThat(browser.post(first + "delete/", Map.of()).statusCode()).isEqualTo(403);
        var logout = browser.submit("/", "/logout/", Map.of());
        assertThat(redirect(logout)).isEqualTo("/login/");
        assertThat(logout.headers().allValues("set-cookie")).anyMatch(cookie -> cookie.startsWith("JSESSIONID=") && cookie.contains("Max-Age=0"));
        assertThat(redirect(browser.get(first))).isEqualTo("/login/");
    }

    private String customer(Browser browser, String name, String email, String phone) throws Exception {
        return redirect(browser.submit("/customers/new/", "/customers/new/",
                Map.of("full_name", name, "email", email, "phone", phone, "address", "Riyadh")));
    }

    private String open(Browser browser, String customer, String kind, String amount) throws Exception {
        String page = "/accounts/new/";
        String key = token(body(browser.get(page)), "submission");
        Map<String, String> form = Map.of("customer_id", customer, "kind", kind, "amount", amount, "submission", key);
        String opened = redirect(browser.submit(page, page, form));
        assertThat(opened).matches("/accounts/[0-9]+/");
        assertThat(redirect(browser.submit(page, page, form))).isEqualTo(opened);
        return opened;
    }

    private void updateAccount(Browser browser, String path, String kind, String status) throws Exception {
        assertThat(redirect(browser.submit(path + "edit/", path + "edit/", Map.of("kind", kind, "status", status)))).isEqualTo(path);
    }

    private String review(Browser browser, String kind, String source, String destination, String amount) throws Exception {
        String path = "/transactions/new/" + kind + "/";
        var form = new LinkedHashMap<String, String>();
        form.put("submission", token(body(browser.get(path)), "submission"));
        form.put("amount", amount);
        if (source != null) form.put("source", source);
        if (destination != null) form.put("destination", destination);
        return redirect(browser.submit(path, path, form));
    }

    private String post(Browser browser, String kind, String source, String destination, String amount) throws Exception {
        String path = review(browser, kind, source, destination, amount);
        return body(browser.follow(browser.submit(path, path + "confirm/", Map.of())));
    }

    private static String body(HttpResponse<String> response) {
        assertThat(response.statusCode()).as("%s: %s", response.uri(), response.body()).isEqualTo(200);
        return response.body();
    }

    private static String redirect(HttpResponse<String> response) {
        assertThat(response.statusCode()).as("%s: %s", response.uri(), response.body()).isBetween(300, 399);
        URI location = URI.create(response.headers().firstValue("location").orElseThrow());
        return location.getRawPath() + (location.getRawQuery() == null ? "" : "?" + location.getRawQuery());
    }

    private static String token(String page, String name) {
        return match(page, "(?<=name=\"" + name + "\" value=\")[^\"]+");
    }

    private static String match(String page, String pattern) {
        var matches = Pattern.compile(pattern).matcher(page);
        assertThat(matches.find()).as("page matches %s", pattern).isTrue();
        return matches.group();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private class Browser {
        private final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

        HttpResponse<String> get(String path) throws IOException, InterruptedException {
            return client.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> submit(String page, String action, Map<String, String> fields) throws Exception {
            var data = new LinkedHashMap<>(fields);
            data.put("_csrf", token(body(get(page)), "_csrf"));
            return post(action, data);
        }

        HttpResponse<String> follow(HttpResponse<String> response) throws Exception {
            return get(redirect(response));
        }

        HttpResponse<String> post(String path, Map<String, String> fields) throws Exception {
            return client.send(request(path, fields), HttpResponse.BodyHandlers.ofString());
        }

        java.util.concurrent.CompletableFuture<HttpResponse<String>> sendAsync(String path, Map<String, String> fields) {
            return client.sendAsync(request(path, fields), HttpResponse.BodyHandlers.ofString());
        }

        private HttpRequest request(String path, Map<String, String> fields) {
            String form = fields.entrySet().stream().map(value -> encode(value.getKey()) + "=" + encode(value.getValue()))
                    .collect(Collectors.joining("&"));
            return HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        }

        private URI uri(String path) {
            return URI.create("http://127.0.0.1:" + port).resolve(path);
        }
    }
}
