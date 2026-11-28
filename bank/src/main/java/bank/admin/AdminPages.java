package bank.admin;

import static bank.admin.BankDisplay.ACCOUNT_STATUSES;
import static bank.admin.BankDisplay.ACCOUNT_TYPES;
import static bank.admin.BankDisplay.POSTING_STATUSES;
import static bank.admin.BankDisplay.POSTING_TYPES;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
class AdminPages {
    private static final DateTimeFormatter MONTH_NAME = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH);
    private final BankStore store;
    private final MoneyService money;
    private final BankDisplay brand;
    private final Administrators administrators;
    private final StatementService statements;
    private final ReportService reports;

    AdminPages(BankStore store, MoneyService money, BankDisplay brand, Administrators administrators,
               StatementService statements, ReportService reports) {
        this.store = store;
        this.money = money;
        this.brand = brand;
        this.administrators = administrators;
        this.statements = statements;
        this.reports = reports;
    }

    @ModelAttribute
    void layout(Model model, @AuthenticationPrincipal Administrators.Staff staff) {
        model.addAttribute("administrator", staff);
        model.addAttribute("currency", brand.currency);
    }

    @GetMapping("/login/")
    String login(@AuthenticationPrincipal Administrators.Staff staff, @RequestParam Map<String, String> params,
                 HttpServletResponse response, Model model) {
        if (staff != null && administrators.active(staff)) return "redirect:/";
        if (params.containsKey("limited")) {
            response.setStatus(429);
            response.setHeader("Retry-After", "900");
            model.addAttribute("loginError", "Too many attempts. Try again in 15 minutes.");
        } else if (params.containsKey("error")) {
            model.addAttribute("loginError", "The email or password is incorrect.");
        }
        model.addAttribute("title", "Sign in");
        return "login";
    }

    @GetMapping("/")
    String dashboard(Model model) {
        model.addAttribute("totals", store.totals());
        model.addAttribute("postings", store.recentPostings(null, 7));
        return display(model, "dashboard", "Dashboard", "dashboard");
    }

    @GetMapping("/customers/")
    String customers(@RequestParam Map<String, String> params, Model model) {
        Form form = new Form(params);
        String query = form.read("q", AdminPages::search);
        form.field("q", "Search", "search", false);
        var page = form.valid() ? store.customers(query, pageNumber(params)) : emptyPage();
        return directory(model, "customers", "Customers", "Find and manage customer records.", params, page, form);
    }

    @GetMapping("/customers/{id}/")
    String customer(@PathVariable long id, Model model) {
        var customer = store.customer(id);
        var accounts = store.customerAccounts(id);
        model.addAttribute("customer", customer);
        model.addAttribute("accounts", accounts);
        model.addAttribute("combinedBalance", accounts.stream()
                .map(BankStore.Account::balance).reduce(BigDecimal.ZERO, BigDecimal::add));
        return display(model, "customers", customer.fullName(), "customer-detail");
    }

    @RequestMapping(value = {"/customers/new/", "/customers/{id}/edit/"}, method = {RequestMethod.GET, RequestMethod.POST})
    String editCustomer(@PathVariable(required = false) Long id, @RequestParam Map<String, String> params,
                        HttpServletRequest request, @AuthenticationPrincipal Administrators.Staff staff,
                        Model model, RedirectAttributes redirect) {
        boolean creating = id == null;
        Form form = new Form(params);
        if (request.getMethod().equals("POST")) {
            String name = form.read("full_name", Input::name);
            String email = form.read("email", Input::email);
            String phone = form.read("phone", Input::phone);
            String address = form.read("address", value -> Input.require(value, 500, "Address"));
            if (form.valid()) {
                long saved = store.saveCustomer(id, name, email, phone, address, staff.id());
                redirect.addFlashAttribute("notice", creating
                        ? "Customer registered. Customer ID " + store.customer(saved).customerId() + "."
                        : "Customer details saved.");
                return "redirect:/customers/" + saved + "/";
            }
        } else if (!creating) {
            var current = store.customer(id);
            form = new Form(Map.of("full_name", current.fullName(), "email", current.email(),
                    "phone", current.phone(), "address", current.address()));
        }
        form.field("full_name", "Full name", "text", true).field("email", "Email", "email", true)
                .field("phone", "Phone number", "tel", true).field("address", "Address", "textarea", true);
        return editor(model, "customers", creating ? "Register customer" : "Edit customer", "",
                creating ? "Register customer" : "Save changes", creating ? "/customers/" : "/customers/" + id + "/", form);
    }

    @GetMapping("/customers/{id}/delete/")
    String deletePage(@PathVariable long id, Model model) {
        model.addAttribute("customer", store.customer(id));
        return display(model, "customers", "Delete customer", "customer-delete");
    }

    @PostMapping("/customers/{id}/delete/")
    String deleteCustomer(@PathVariable long id, @AuthenticationPrincipal Administrators.Staff staff,
                          RedirectAttributes redirect) {
        if (!store.deleteCustomer(id, staff.id())) {
            redirect.addFlashAttribute("errorNotice", "This customer has linked bank accounts and cannot be deleted.");
            return "redirect:/customers/" + id + "/";
        }
        redirect.addFlashAttribute("notice", "Customer deleted.");
        return "redirect:/customers/";
    }

    @GetMapping("/accounts/")
    String accounts(@RequestParam Map<String, String> params, Model model) {
        Form form = new Form(params);
        String query = form.read("q", AdminPages::search);
        String kind = form.read("kind", value -> filter(value, ACCOUNT_TYPES, "account type"));
        String status = form.read("status", value -> filter(value, ACCOUNT_STATUSES, "status"));
        form.field("q", "Search", "search", false).select("kind", "Account type", ACCOUNT_TYPES, "All types")
                .select("status", "Status", ACCOUNT_STATUSES, "All statuses");
        var page = form.valid() ? store.accounts(query, kind, status, pageNumber(params)) : emptyPage();
        return directory(model, "accounts", "Accounts", "Find accounts by number, customer name, or customer ID.", params, page, form);
    }

    @GetMapping("/accounts/{id}/")
    String account(@PathVariable long id, Model model) {
        model.addAttribute("account", store.account(id));
        model.addAttribute("postings", store.recentPostings(id, 10));
        model.addAttribute("currentMonth", YearMonth.now(brand.zone).toString());
        return display(model, "accounts", "Account details", "account-detail");
    }

    @GetMapping("/accounts/{id}/statements/{period}/")
    String statement(@PathVariable long id, @PathVariable String period, Model model) {
        YearMonth month = Input.month(period);
        var statement = statements.statement(id, month);
        model.addAttribute("statement", statement);
        model.addAttribute("account", statement.account());
        model.addAttribute("monthName", month.format(MONTH_NAME));
        model.addAttribute("previousMonth", month.minusMonths(1).toString());
        model.addAttribute("nextMonth", month.plusMonths(1).toString());
        return display(model, "accounts", "Statement", "statement");
    }

    @GetMapping("/reports/top-customers/")
    String topCustomers(Model model) {
        model.addAttribute("rows", reports.topCustomers());
        return display(model, "dashboard", "Top customers", "top-customers");
    }

    /** The fee for a transfer of the given amount (CORAL scenario S2 plants its fault in TransferService.fee). */
    @GetMapping("/transfers/fee/")
    String transferFee(@RequestParam(defaultValue = "100.00") String amount, Model model) {
        BigDecimal value = Input.amount(amount, false);
        model.addAttribute("amount", value);
        model.addAttribute("fee", TransferService.fee(value));
        return display(model, "transactions", "Transfer fee", "fee");
    }

    @RequestMapping(value = "/accounts/new/", method = {RequestMethod.GET, RequestMethod.POST})
    String openAccount(@RequestParam Map<String, String> params, HttpServletRequest request,
                       @AuthenticationPrincipal Administrators.Staff staff, Model model, RedirectAttributes redirect) {
        Form form = new Form(params);
        if (request.getMethod().equals("GET")) {
            form = new Form(Map.of("submission", UUID.randomUUID().toString(), "amount", "0.00",
                    "kind", "savings", "customer_id", params.getOrDefault("customer", "")));
        } else {
            UUID key = form.read("submission", Input::submission);
            String customer = form.read("customer_id", value -> Input.require(value, 16, "Customer ID"));
            String kind = form.read("kind", value -> Input.choice(value, ACCOUNT_TYPES, "account type"));
            BigDecimal amount = form.read("amount", value -> Input.amount(value, true));
            if (form.valid()) {
                try {
                    var account = money.open(customer, kind, amount, key, staff.id());
                    redirect.addFlashAttribute("notice", "Account opened. Account number " + account.number() + ".");
                    return "redirect:/accounts/" + account.id() + "/";
                } catch (IllegalArgumentException problem) {
                    form.error("customer_id", problem.getMessage());
                }
            }
        }
        form.field("submission", "", "hidden", true).field("customer_id", "Customer ID", "text", true)
                .select("kind", "Account type", ACCOUNT_TYPES, null).field("amount", "Opening balance", "amount", true);
        return editor(model, "accounts", "Open account", "Use the customer ID from the Customers directory.",
                "Open account", "/accounts/", form);
    }

    @RequestMapping(value = "/accounts/{id}/edit/", method = {RequestMethod.GET, RequestMethod.POST})
    String editAccount(@PathVariable long id, @RequestParam Map<String, String> params, HttpServletRequest request,
                       @AuthenticationPrincipal Administrators.Staff staff, Model model, RedirectAttributes redirect) {
        var account = store.account(id);
        Form form = new Form(params);
        if (request.getMethod().equals("POST")) {
            String kind = form.read("kind", value -> Input.choice(value, ACCOUNT_TYPES, "account type"));
            String status = form.read("status", value -> Input.choice(value, ACCOUNT_STATUSES, "status"));
            if (form.valid()) {
                store.editAccount(id, kind, status, staff.id());
                redirect.addFlashAttribute("notice", "Account details saved.");
                return "redirect:/accounts/" + id + "/";
            }
        } else {
            form = new Form(Map.of("kind", account.kind(), "status", account.status()));
        }
        form.select("kind", "Account type", ACCOUNT_TYPES, null).select("status", "Status", ACCOUNT_STATUSES, null);
        return editor(model, "accounts", "Edit account", "Account " + account.number(),
                "Save changes", "/accounts/" + id + "/", form);
    }

    @GetMapping("/transactions/")
    String transactions(@RequestParam Map<String, String> params, Model model) {
        Form form = new Form(params);
        String query = form.read("q", AdminPages::search);
        String kind = form.read("kind", value -> filter(value, POSTING_TYPES, "transaction type"));
        String status = form.read("status", value -> filter(value, POSTING_STATUSES, "status"));
        LocalDate start = form.read("start", AdminPages::date);
        LocalDate end = form.read("end", AdminPages::date);
        if (start != null && end != null && end.isBefore(start)) {
            form.error("end", "Use an end date on or after the start date.");
        }
        form.field("q", "Search", "search", false).select("kind", "Transaction type", POSTING_TYPES, "All types")
                .select("status", "Status", POSTING_STATUSES, "All statuses").field("start", "From date", "date", false)
                .field("end", "To date", "date", false);
        var page = form.valid() ? store.postings(query, kind, status,
                start == null ? null : start.atStartOfDay(brand.zone).toOffsetDateTime(),
                end == null ? null : end.plusDays(1).atStartOfDay(brand.zone).toOffsetDateTime(),
                pageNumber(params)) : emptyPage();
        return directory(model, "transactions", "Transactions", "Search or filter posted transactions and failed attempts.",
                params, page, form);
    }

    @GetMapping("/transactions/{id}/")
    String transaction(@PathVariable UUID id, Model model) {
        model.addAttribute("posting", store.posting(id));
        return display(model, "transactions", "Transaction details", "transaction-detail");
    }

    @RequestMapping(value = "/transactions/new/{kind}/", method = {RequestMethod.GET, RequestMethod.POST})
    String newTransaction(@PathVariable String kind, @RequestParam Map<String, String> params,
                          HttpServletRequest request, @AuthenticationPrincipal Administrators.Staff staff, Model model) {
        if (!POSTING_TYPES.containsKey(kind) || kind.equals("opening")) throw Input.notFound();
        boolean hasSource = !kind.equals("deposit");
        boolean hasDestination = !kind.equals("withdrawal");
        Form form = new Form(params);
        if (request.getMethod().equals("GET")) {
            form = new Form(Map.of("submission", UUID.randomUUID().toString(),
                    hasSource ? "source" : "destination", params.getOrDefault("account", "")));
        } else {
            UUID key = form.read("submission", Input::submission);
            Long source = hasSource ? form.read("source", this::accountNumber) : null;
            Long destination = hasDestination ? form.read("destination", this::accountNumber) : null;
            BigDecimal amount = form.read("amount", value -> Input.amount(value, false));
            if (form.valid()) {
                money.createReview(key, kind, source, destination, amount, staff.id());
                return "redirect:/transactions/review/" + key + "/";
            }
        }
        form.field("submission", "", "hidden", true);
        if (hasSource) form.field("source", "Source account number", "text", true);
        if (hasDestination) form.field("destination", "Destination account number", "text", true);
        form.field("amount", "Amount", "amount", true);
        return editor(model, "transactions", brand.label(kind), "Enter the account numbers and amount to review this transaction.",
                "Review transaction", "/transactions/", form);
    }

    @GetMapping("/transactions/review/{id}/")
    String review(@PathVariable UUID id, @AuthenticationPrincipal Administrators.Staff staff, Model model) {
        var review = money.review(id, staff.id());
        if (review.postingId() != null) return "redirect:/transactions/" + review.postingId() + "/";
        model.addAttribute("review", review);
        return display(model, "transactions", "Review " + review.kind(), "review");
    }

    @PostMapping("/transactions/review/{id}/confirm/")
    String confirm(@PathVariable UUID id, @AuthenticationPrincipal Administrators.Staff staff) {
        return "redirect:/transactions/" + money.confirm(id, staff.id()) + "/";
    }

    private long accountNumber(String value) {
        return money.accountId(Input.require(value, 24, "Account number"));
    }

    private static String display(Model model, String section, String title, String template) {
        model.addAttribute("title", title);
        model.addAttribute("section", section);
        return template;
    }

    private static String editor(Model model, String section, String title, String description,
                                 String submit, String cancel, Form form) {
        model.addAttribute("description", description);
        model.addAttribute("fields", form.fields());
        model.addAttribute("submit", submit);
        model.addAttribute("cancel", cancel);
        return display(model, section, title, "editor");
    }

    private static String directory(Model model, String section, String title, String description,
                                    Map<String, String> params, BankStore.Page<?> page, Form form) {
        String path = "/" + section + "/";
        String filters = params.entrySet().stream()
                .filter(entry -> !entry.getKey().equals("page") && !entry.getValue().isBlank())
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        String pageLink = path + "?" + (filters.isEmpty() ? "" : filters + "&") + "page=";
        model.addAttribute("description", description);
        model.addAttribute("fields", form.fields());
        model.addAttribute("path", path);
        model.addAttribute("filtered", !filters.isEmpty());
        model.addAttribute("page", page);
        model.addAttribute("previous", page.number() > 1 ? pageLink + (page.number() - 1) : null);
        model.addAttribute("nextPage", page.hasNext() ? pageLink + (page.number() + 1) : null);
        return display(model, section, title, "list");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static int pageNumber(Map<String, String> params) {
        try {
            return Integer.parseInt(params.getOrDefault("page", "1"));
        } catch (NumberFormatException ignored) {
            return 1;
        }
    }

    private static BankStore.Page<?> emptyPage() {
        return new BankStore.Page<>(List.of(), 0, 1);
    }

    private static String search(String term) {
        String query = Input.text(term);
        if (query.length() > 150) throw new IllegalArgumentException("Search must be 150 characters or fewer.");
        return query;
    }

    private static String filter(String value, Map<String, String> choices, String label) {
        value = Input.text(value);
        return value.isEmpty() ? "" : Input.choice(value, choices, label);
    }

    private static LocalDate date(String value) {
        value = Input.text(value);
        if (value.isEmpty()) return null;
        if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            try {
                return LocalDate.parse(value);
            } catch (DateTimeException ignored) {
                // Use the same message for invalid formats and dates.
            }
        }
        throw new IllegalArgumentException("Enter a valid date.");
    }
}
