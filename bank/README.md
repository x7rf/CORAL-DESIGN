# BANK Admin: the synthetic Banking System CORAL watches

BANK Admin manages customers, accounts and SAR transactions. It is the application CORAL monitors and repairs. It uses Java 21, Spring Boot 3.5, Spring Security, Thymeleaf and PostgreSQL 16 (Flyway migrations). All data is synthetic (CON-01).

For CORAL, Prompt 04 added:
- a public health endpoint;
- a JSON log file;
- a monthly statement page and a top-customers report, which carry two planted faults (Prompt 09 adds a third: the transfer-fee page);
- synthetic demo data with a demo administrator.

## Run it

The bank runs as the `bank` service in CORAL's [`compose.yaml`](../compose.yaml), with its own PostgreSQL (`bank-db`). From the repository root:

```bash
cp .env.example .env      # then set BANK_DB_PASSWORD and BANK_DEMO_ADMIN_PASSWORD
docker compose up --build
```

- Open http://127.0.0.1:8000 and sign in as `BANK_DEMO_ADMIN_EMAIL` with `BANK_DEMO_ADMIN_PASSWORD`.
- On first start, the bank creates that administrator and loads the demo data into its empty database.
- The port is bound to 127.0.0.1 only. PostgreSQL is not published at all.

**Demo data**

| Customer | Customer ID | Account | Balance |
|---|---|---|---|
| Noura Example | C-5EED0000000001 | savings 40000000000001 | SAR 4,950.00 |
| Faisal Example | C-5EED0000000002 | current 40000000000002 | SAR 1,400.00 |
| Sara Example | C-5EED0000000003 | savings 40000000000003 | SAR 875.50 |

These accounts carry 8 postings dated October to December 2026, including one failed withdrawal.

## Health

`GET /health` needs no sign-in.

| Database | Response |
|---|---|
| Answers | `200` `{"status":"UP"}` |
| Unreachable | `503` `{"status":"DOWN"}`, within about 1 s, and a WARN log line |

CORAL treats anything other than `200` with `UP` within 2 s as a failed check (D-08).


## Version

`GET /version` needs no sign-in. It returns the release id and the SHA-256 of the running jar, for example `{"version":"src-208bb297cbfa","jarSha256":"3ffcf3bc…"}`.
- The release id is a SHA-256 over the build inputs (`pom.xml`, the Maven Wrapper and `src/`). [`release-id.sh`](release-id.sh) computes it when the image is built and writes it to `/app/RELEASE`; CORAL computes the same id.
- When CORAL deploys a validated release, it replaces `/app/bank.jar` and `/app/RELEASE` in this container and restarts it. The data stays in the separate database.
- A missing or malformed release file reports `unknown`.

**Demo health switch (CORAL scenario S6).** When `BANK_DEMO_HEALTH_SWITCH` names a file (Compose uses `/tmp/bank-demo-unhealthy`), `/health` answers `503` `{"status":"DOWN"}` while that file exists. The file is removed at startup, so a restart turns the switch off. Without the variable the switch does not exist.
## Logs

When `BANK_LOG_FILE` is set, Spring Boot's structured logging writes every entry to that file as one JSON object per line, using Logstash field names. Compose sets it to `/var/log/bank/bank.log` on the `bank-logs` volume, which CORAL mounts read-only.

```json
{"@timestamp":"2026-11-27T18:44:32.953558030+03:00","@version":"1","message":"Servlet.service() for servlet [dispatcherServlet] … threw exception [Request processing failed: java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13] with root cause","logger_name":"org.apache.catalina.core.ContainerBase.[Tomcat].[localhost].[/].[dispatcherServlet]","thread_name":"http-nio-0.0.0.0-8000-exec-3","level":"ERROR","level_value":40000,"stack_trace":"java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13\n\tat java.base/java.time.LocalDate.of(…)\n\tat bank.admin.StatementService.periodEnd(StatementService.java:51)\n…"}
```

- An unhandled exception in a page is logged by Tomcat at `ERROR`, with the full stack trace in `stack_trace`.
- Ordinary entries are `INFO` or `WARN` and have no stack trace. One example is `Statement prepared for account …, period 2026-11: 2 transactions`.
- The console keeps the normal human-readable format.

## Planted faults and their inputs

Each fault sits on a code path the regression suite does not exercise in a failing way, so the suite passes while the fault is present (D-01).

| Scenario | Request | What happens | CORAL problem type |
|---|---|---|---|
| S1, known fault | `GET /accounts/{id}/statements/2026-12/` (any December) | `StatementService.periodEnd()` computes `month + 1`, so `LocalDate.of(2026, 13, 1)` throws `DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13` | `STATEMENT_MONTH_ROLLOVER` (catalogue) |
| S2 and S5, known fault in a money class | `GET /transfers/fee/?amount=100.00` | `TransferService.fee()` divides `amount × 0.01` by 3 with no scale, so `BigDecimal.divide` throws `ArithmeticException: Non-terminating decimal expansion` (300.00 still works: its fee is exactly 1.00, which the regression suite checks) | `TRANSFER_FEE_DIVISION` (catalogue) |
| S3, unhandled error outside the catalogue | `GET /reports/top-customers/` with fewer than 5 customers | `ReportService.topCustomers()` takes `subList(0, 5)` of 3 rows and throws `IndexOutOfBoundsException: toIndex = 5` | `UNMATCHED` |
| Ordinary entry | `GET /accounts/{id}/statements/2026-11/` | Statement shown; one `INFO` line | none (evidence only) |

The pages are reachable from the UI too: **Monthly statement** on an account, then **Next month** up to December; and **Top customers** on the dashboard. The transfer-fee page is reached by its address only.

[`scripts/trigger-fault.sh`](../scripts/trigger-fault.sh) `s1|s3|ordinary` signs in with the demo administrator and sends these requests to seeded account 40000000000001.

## Build and test

Use Java 21. The Maven Wrapper downloads Maven.

```bash
cd bank
./mvnw -B -DskipTests package       # target/bank.jar
./mvnw -B test                      # unit tests; AdminWebTest is skipped without a database
```

**Regression suite**

| Test | Needs PostgreSQL | What it covers |
|---|---|---|
| `StatementPeriodTest` | No | Statement periods for ordinary months |
| `ReleaseIdentityTest` | No | `/version` values and the demo health switch |
| `AdminWebTest` | Yes | Every admin workflow over HTTP: customers, accounts, transactions, a June statement, invalid months, and `/health` |

`AdminWebTest` runs only when `BANK_TEST_JDBC_URL` is set. It creates its own schema with fictional data:

```bash
BANK_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/bank_test \
BANK_TEST_POSTGRES_USER=bank BANK_TEST_POSTGRES_PASSWORD=... ./mvnw -B test
```

From the repository root, [`scripts/baseline-check.sh`](../scripts/baseline-check.sh) does this against a throwaway PostgreSQL container. Then it adds the S1 targeted test from `catalogue/tests` and confirms that it fails for the expected reason.

## Settings

All settings are environment variables.

| Variable | Default | Meaning |
|---|---|---|
| `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `POSTGRES_SSLMODE` | `127.0.0.1`, `5546`, `bank_admin_java`, `bank`, none, `prefer` | Database |
| `BANK_BIND_ADDRESS`, `BANK_PORT` | `127.0.0.1`, `8000` | Web server; the image uses `0.0.0.0` |
| `BANK_LOG_FILE` | none | JSON log file; empty means console only |
| `BANK_DEMO_SEED` | `false` | Load the demo data into an empty database; Compose sets `true` |
| `BANK_DEMO_ADMIN_EMAIL`, `BANK_DEMO_ADMIN_PASSWORD` | none | Demo administrator created when there is none |
| `BANK_DB_CONNECTION_TIMEOUT_MS` | `1000` | How long a request waits for a database connection |
| `BANK_CURRENCY`, `BANK_TIME_ZONE` | `SAR`, `Asia/Riyadh` | Display |
| `BANK_SECURE_COOKIE` | `false` | Set `true` behind HTTPS |

Outside Docker, the original interactive command still creates an administrator: `java -jar target/bank.jar admin`.

## Where to make changes

| File | Responsibility |
|---|---|
| `AdminPages.java` | Page routes, form validation and redirects |
| `BankStore.java` | Customer and account records, dashboard totals, searches and statement queries |
| `MoneyService.java` | Account opening, transaction review and posting |
| `StatementService.java` | Monthly statements |
| `ReportService.java` | Management reports |
| `Health.java` | `/health` |
| `Version.java`, `DemoHealthSwitch.java` | `/version` and the demo health switch |
| `DemoSeed.java` | Synthetic demo data and the demo administrator |
| `Security.java` and `Administrators.java` | Administrator login, sessions, throttling and authorization |
| `src/main/resources/templates` | Server-rendered pages |
| `src/main/resources/db/migration` | Database structure and history protections |

**Money and history**
- Amounts use `BigDecimal` with two decimal places.
- A confirmation locks the affected accounts, rechecks their status and balance, and commits the posting and the balance changes together.
- Postings and audit events are append-only, enforced by database triggers.
