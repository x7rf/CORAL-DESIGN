# CORAL

CORAL is an AI-powered self-healing system for a synthetic Banking System. It detects software faults, asks Google Gemini for a diagnosis and a patch, validates the patch in an isolated validator, and deploys it under operator control.

It is a graduation project built by a team of three.

**Team requirement: the backend is Java.**
- Java 21, Spring Boot MVC, Spring Security, the Maven Wrapper, and SQLite through Spring JDBC.
- Thymeleaf pages with CSS and minimal JavaScript.
- The web app and the background worker run in one JVM.

## Status

| Stage | What exists |
|---|---|
| Prompt 01 | Requirements, traceability and decisions in [`docs/`](docs/) |
| Prompt 02 | Branded operator design: [`docs/design.md`](docs/design.md) and [`docs/design-preview.html`](docs/design-preview.html) |
| Prompt 03 | It has two parts:<br>• *Operator side:* sign-in, sign-out, and the branded dashboard shell (Overview, Repair cycles, Cycle history).<br>• *Repair lifecycle:* status rules, an audit trail, append-only patch and deployment records, approval and rejection, deployment pause and queue, and persistent background work. |
| **Prompt 04** | **This build.** It has two parts:<br>• *Target:* the synthetic Banking System ([`bank/`](bank/README.md)) as its own Compose service, with a health endpoint, a JSON log file, two planted faults and demo data.<br>• *Detection:* CORAL collects every bank log entry as evidence, checks `/health` every interval, and opens Detected cycles from the read-only [`catalogue/`](catalogue/problem-types.yml). |
| Later | The Gemini client, the isolated validator, deployment and rollback |

A Detected cycle waits with a queued *analyze* job. The repair stages that pick it up arrive in Prompt 05.

## Start CORAL

You need **Docker Desktop**, or another Docker Engine with Compose v2.24 or later. The first build downloads Maven, the Java dependencies, and the `eclipse-temurin` and `postgres:16` images.

1. Create `.env` and fill in its values, as described under [First sign-in](#first-sign-in). Compose refuses to start without `BANK_DB_PASSWORD`.
2. Start everything:

   ```bash
   docker compose up --build
   ```

**What starts**

| Service | Address | What it is |
|---|---|---|
| `coral` | http://localhost:8080 | CORAL: web app, worker and detector |
| `bank` | http://127.0.0.1:8000 | The synthetic Banking System that CORAL watches |
| `bank-db` | not published | The bank's PostgreSQL |

The memory limits total about 1.5 GB (768 MB, 512 MB and 256 MB).

Stopping and restarting:
- Stop CORAL with `Ctrl+C`, or with `docker compose down` if you started it with `-d`.
- Data lives in the `coral-data` Docker volume, so it survives `docker compose down` and restarts.
- Only `docker compose down -v` deletes it.

## First sign-in

CORAL has no default account. You create the first operator from credentials you supply locally.

1. Copy the example file:

   ```bash
   cp .env.example .env
   ```

2. Fill in the values in `.env`. The username uses 3–32 lowercase letters, digits, `.`, `_` or `-`. Passwords must be at least 12 characters.

   ```
   CORAL_FIRST_OPERATOR_USERNAME=your.name
   CORAL_FIRST_OPERATOR_PASSWORD=choose-a-long-passphrase
   BANK_DB_PASSWORD=another-private-value
   BANK_DEMO_ADMIN_EMAIL=demo.admin@example.test
   BANK_DEMO_ADMIN_PASSWORD=a-third-long-passphrase
   ```

   The last three are for the Banking System: its database, and the demo administrator that signs in to it.

   `.env` is listed in `.gitignore`. **Never commit it.**
3. Start CORAL with `docker compose up --build`. The log confirms `Created the first operator 'your.name'`.
4. Open http://localhost:8080 and sign in with those credentials. You land on the Overview.
5. Delete the `CORAL_FIRST_OPERATOR_PASSWORD` line from `.env`.

**How the credentials are used**
- They are read only while the database has no operators. Once an operator exists, they are ignored and never overwrite an existing account.
- Passwords are stored only as salted BCrypt hashes.
- If `.env` is missing or empty and there are no operators, CORAL starts and logs how to create one.

**Starting over.** To start again with fresh databases for CORAL and the bank, run `docker compose down -v`, then repeat from step 2.

## Gemini key

CORAL reads `GEMINI_API_KEY` and `GEMINI_MODEL` from `.env`. Compose passes them to the `coral` container only; the bank never receives them. Create the key in Google AI Studio, click its copy button, then run from the checkout:

```bash
scripts/set-gemini-key.sh --model gemini-3.8-flash --from-clipboard   # leave out --from-clipboard to type it at a hidden prompt
```

**What the script does**
- Stops if Git would track `.env`.
- Saves both values and keeps every other line. The key is never printed or put on a command line, and the clipboard is cleared.
- Validates Compose without printing the resolved configuration.
- Restarts `coral` and confirms it received both values.
- Sends one short synthetic request to the model and prints the reply or the error, with any key redacted.

`scripts/set-gemini-key.sh --check-only` repeats the checks without changing `.env`.

## Trigger a fault and find its cycle

With the stack running and `.env` filled in, from the repository root:

1. Send the known fault (S1, a December statement):

   ```bash
   scripts/trigger-fault.sh s1
   # s1: GET /accounts/1/statements/2026-12/ -> HTTP 500 (sent 2026-11-27T16:08:09Z)
   ```

   The script signs in to the bank as the demo administrator. You can do the same by hand: open the seeded account 40000000000001, choose **Monthly statement**, then **Next month** until December.
2. Open http://localhost:8080/cycles. Within a few seconds a cycle appears:
   - status **Detected**;
   - problem type `STATEMENT_MONTH_ROLLOVER`;
   - title *StatementService.periodEnd() throws DateTimeException*.
3. Open the cycle. Under **Evidence** you see:
   - the log entries with their times;
   - the stack trace, with bank frames in bold;
   - *Detected N s after the first log entry*. NFR-02 allows one health-check interval.

**Other inputs**
- `scripts/trigger-fault.sh s3` opens an **Unmatched** cycle from the top-customers report.
- `scripts/trigger-fault.sh ordinary` adds a plain `INFO` evidence line and opens no cycle.
- Repeating `s1` while the cycle is unfinished adds evidence to the same cycle.

**Where the evidence comes from**
- CORAL logs each new cycle, for example `Opened cycle #1 (STATEMENT_MONTH_ROLLOVER) in Detected 0.112 s after the log entry at …`.
- The bank's raw log is in the `bank-logs` volume: `docker compose exec bank tail -f /var/log/bank/bank.log`.

## Settings

The four FR-29 settings are in [`config/coral.yml`](config/coral.yml). Compose mounts the file read-only, so edit it and restart; no rebuild is needed.

| Setting | Default | Allowed |
|---|---|---|
| `health-check-interval` | `10s` | 1s – 10m |
| `attempt-limit` | `3` | 1 – 10 |
| `stage-time-limit` | `5m` | 10s – 1h |
| `observation-period` | `2m` | from one health-check interval to 1h |

- **Units.** Durations take a unit: `s`, `m` or `h`. A bare number means seconds.
- **Checks.** CORAL checks every value at startup. A missing or out-of-range value stops startup with a message such as `coral.attempt-limit must be between 1 and 10 (was 0)`.
- **Time zone.** `display-time-zone` (default `Asia/Riyadh`) sets the time zone used on the dashboard.

**The watched application.** These settings are in `coral.target` in the same file. Compose overrides `health-url` and `log-file` with the in-container addresses (`http://bank:8000/health`, `/app/bank-logs/bank.log`).

| Setting | Default | Meaning |
|---|---|---|
| `health-url` | `http://localhost:8000/health` | Checked every `health-check-interval`. A pass is HTTP 200 with `{"status":"UP"}` (D-08). |
| `health-timeout` | `2s` | No reply in this time is a failed check (100ms – 30s) |
| `log-file` | `bank-logs/bank.log` | The bank's JSON log |
| `log-poll-interval` | `1s` | How often new log lines are read. It must not exceed `health-check-interval` (NFR-02). |
| `catalogue` | `catalogue/problem-types.yml` | Known problem types (FR-03). Mounted read-only. |
| `app-package` | `bank.` | The bank's own classes. Used to name a cycle after its top frame. |
| `replay` | `false` | `true` re-reads the log from the start once. Stored entries are skipped. |

## Develop and test

You need a JDK 21. The Maven Wrapper downloads the right Maven version.

```bash
./mvnw test             # all unit, integration and web tests
./mvnw spring-boot:run  # run without Docker; data goes to ./data/coral.db
```

The checks run for each stage, and their results, are listed in [`docs/traceability.md`](docs/traceability.md#checks-run).

When you run without Docker, set the first-operator values as environment variables:

```bash
CORAL_FIRST_OPERATOR_USERNAME=... CORAL_FIRST_OPERATOR_PASSWORD=... ./mvnw spring-boot:run
```

**The Banking System's tests and the S1 baseline**

```bash
(cd bank && ./mvnw -B test)      # bank unit tests; AdminWebTest needs PostgreSQL, see bank/README.md
scripts/baseline-check.sh        # suite passes, then StatementMonthRolloverTest fails as expected (needs Docker)
```

## Layout

```
config/coral.yml                      FR-29 settings and the coral.target section
bank/                                 the synthetic Banking System (its own README, Dockerfile and Maven Wrapper)
catalogue/problem-types.yml, tests/   known problem types and their targeted tests (read-only for CORAL)
scripts/                              trigger-fault.sh (fault inputs), baseline-check.sh (S1 baseline), set-gemini-key.sh
src/main/java/coral/
  config/      settings (CoralProperties), security, scheduling
  auth/        operators, BCrypt hashing, first-operator bootstrap
  audit/       append-only audit log
  lifecycle/   FR-21/FR-22 rules in LifecycleService, cycles, status history, approvals
  worker/      persistent work queue and the background worker
  repair/      append-only patch records
  deployment/  append-only deployment events, pause and resume
  detection/   catalogue, log collection, evidence, health monitor
  web/         Thymeleaf controllers
src/main/resources/schema.sql         SQLite schema with append-only triggers
src/main/resources/templates, static  pages, CSS, icons (from docs/design-preview.html)
docs/                                 requirements, traceability, decisions, design
```

## Security notes

- **Sign-in.** Session-based, with CSRF protection on every form, including sign-out. A request with a wrong CSRF token gets 403. A request with no token is treated as an ended session and sent back to sign-in (Spring Security's default).
- **Access.** Every page except sign-in redirects to `/login` until you sign in.
- **The bank.** Its port is bound to 127.0.0.1 and its database is not published. CORAL reaches it only over the Compose network and reads its log volume read-only.
- **Separate secrets.** Each container receives only its own values from `.env`. CORAL never sees the bank's database or administrator passwords.
- **Audit records.** Saved patch, deployment, review, status-change and audit records reject `UPDATE` and `DELETE` in the database itself.
- **What stays out of Git** (see `.gitignore`):
  - `.env`, which holds credentials;
  - `data/` and `*.db` files, which hold local databases;
  - `target/`, the build output.
