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
| Prompt 04 | It has two parts:<br>• *Target:* the synthetic Banking System ([`bank/`](bank/README.md)) as its own Compose service, with a health endpoint, a JSON log file, two planted faults and demo data.<br>• *Detection:* CORAL collects every bank log entry as evidence, checks `/health` every interval, and opens Detected cycles from the read-only [`catalogue/`](catalogue/problem-types.yml). |
| **Prompt 05** | **This build.** Gemini repair and isolated validation:<br>• *Diagnosis:* Gemini names the faulty class and method, the cause and its evidence; CORAL checks every reference against the source revision.<br>• *Baseline:* the bank's regression suite must pass and the known fault's catalogue test must fail.<br>• *Patches:* Gemini proposes a diff; each one is built and tested in a fresh validator container with no network. |
| Later | Risk classification, approval, deployment, rollback and email |

An accepted patch stays in **Validating**, marked *VALIDATION_PASSED*. Risk classification and deployment pick it up in Prompt 06.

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
| `validator` | none | Only builds the `coral-validator:local` image and exits. CORAL starts a fresh container of it for each test run. |

**Memory.** The running services are limited to about 1.5 GB (768 MB, 512 MB and 256 MB). A validator container adds up to 1.5 GB while it runs, and CORAL runs one at a time.

**The first build** also builds the validator image. It downloads the bank's build dependencies once, so that later runs work offline. Allow a few extra minutes.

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

Without a key and model, CORAL still detects faults, but each cycle waits in Detected with its analysis queued. Once both are set and `coral` restarts, the waiting cycles go ahead.

## Repair a fault with Gemini

Each stage is one job for CORAL's background worker. Each moves the cycle through `LifecycleService` and is recorded as made by `system`.

| Status | What happens | If it does not work out |
|---|---|---|
| **Detected** | CORAL snapshots the bank's source as a *revision*, such as `src-72a03f892ebd`. It sends Gemini the first error, its stack trace and source excerpts around the bank frames. Gemini returns the faulty class and method, the cause, a log quote, the stack frame and the faulty lines. CORAL checks that the class, method, file and lines exist in the revision and that a quote is really in the evidence. It saves the diagnosis, then moves the cycle to Localized. | A failed attempt; the diagnosis is asked again |
| **Localized** | Baseline in the validator on a clean copy of the revision. The regression suite must pass. For a known fault, its catalogue test must also fail for the reason its detection rule describes. For Unmatched, only the suite runs. | The results are saved and the cycle becomes **Unresolved**. No patch is requested. |
| **Repairing** | Gemini receives the evidence, the diagnosis and the faulty class's full source, and returns a unified diff. On a retry it also receives the previous diff and why it failed. It is never shown the catalogue test (D-01). | A failed attempt |
| **Validating** | The diff is applied to a fresh copy in a new validator container. It may change only `src/main/java/**.java`. The trusted build, the regression suite and, for a known fault, the catalogue test must all pass. | A failed attempt; back to Repairing with the failure output |

**Failed attempts.** An unusable answer, a Gemini error, a rejected candidate, or a stage that runs past `stage-time-limit` each counts as one failed attempt (FR-11, FR-12). At `attempt-limit` the cycle becomes Unresolved. Busy or rate-limited Gemini replies are retried up to 5 times, all within the stage's time.

**Try it.** With the stack running and `GEMINI_API_KEY` and `GEMINI_MODEL` set:

```bash
scripts/trigger-fault.sh s1
docker compose logs -f coral | grep "Cycle #"
```

The log shows the diagnosis, the baseline and each attempt, for example `Cycle #1 attempt 1: build succeeded; regression suite 3 passed, …`.

On the cycle's page:
- **Diagnosis** shows the cited lines from the revision.
- **Validation** lists the baseline and every attempt.
- **Proposed change** shows the diff Gemini wrote.

A successful run ends in Validating, with the patch marked *VALIDATION_PASSED*.

**The validator's isolation**
- Each run is a new container of `coral-validator:local`:
  - no network, mounts or environment from CORAL;
  - no Linux capabilities;
  - limits of 1536 MB, 2 CPUs and 512 processes.
- Files go in and out with `docker cp`.
- PostgreSQL 16 runs inside that container for the bank's integration test (D-21).
- Maven runs offline from the image's own cache, never the copy's wrapper.

To check the isolation on your machine, run `scripts/validator-isolation-check.sh` while the stack is up. It probes the bank, its database, the Docker host and the internet from inside a validator container.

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

**The validator.** These settings are in `coral.sandbox`.

| Setting | Default | Meaning |
|---|---|---|
| `image` | `coral-validator:local` | Built by Compose from [`validator/Dockerfile`](validator/Dockerfile) |
| `source` | `bank` | The bank's source. Compose mounts it read-only at `/app/bank`. |
| `memory`, `cpus`, `pids` | `1536m`, `2`, `512` | Limits for one validator container |

**Docker access.** CORAL starts validators through the Docker socket (D-14).
- On Docker Desktop, nothing is needed.
- On Linux, set `DOCKER_SOCKET_GID` in `.env` to the output of `stat -c %g /var/run/docker.sock`.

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

**Repair tests**
- `RepairStagesTest` covers every repair path with canned Gemini answers and a scripted validator, and runs in `./mvnw test`.
- `RealValidatorTest` runs the same stages through the real Docker validator. It needs the image:

```bash
docker compose build validator && CORAL_DOCKER_TESTS=true ./mvnw test -Dtest=RealValidatorTest
```

## Layout

```
config/coral.yml                      FR-29 settings and the coral.target section
bank/                                 the synthetic Banking System (its own README, Dockerfile and Maven Wrapper)
catalogue/problem-types.yml, tests/   known problem types and their targeted tests (read-only for CORAL)
validator/                            validator image: Dockerfile, harness validate.sh, ApplyPatch.java
scripts/                              trigger-fault.sh, baseline-check.sh, set-gemini-key.sh, validator-isolation-check.sh
src/main/java/coral/
  config/      settings (CoralProperties), security, scheduling
  auth/        operators, BCrypt hashing, first-operator bootstrap
  audit/       append-only audit log
  lifecycle/   FR-21/FR-22 rules in LifecycleService, cycles, status history, approvals
  worker/      persistent work queue and the background worker
  repair/      append-only patch records
  deployment/  append-only deployment events, pause and resume
  detection/   catalogue, log collection, evidence, health monitor
  repair/      GeminiClient (Google Gen AI SDK), diagnosis and patch stages, patch and diagnosis records
  sandbox/     source revisions, the Docker validator, baseline and validation stages, test reports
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
- **Gemini key.** Only the `coral` container receives it. It is never logged, never sent to the bank, and never given to a validator.
- **Untrusted text.** Logs, source comments and model output are treated as data:
  - In prompts they are fenced, with an instruction never to follow text inside them.
  - Model output is parsed as JSON and checked.
  - A candidate patch is applied and run only inside a validator.
- **Docker socket.** CORAL mounts the socket so it can start validators. That gives CORAL control of Docker on the machine, which is acceptable for a single-laptop demo with synthetic data (D-14).
- **Audit records.** Saved patch, deployment, review, status-change and audit records reject `UPDATE` and `DELETE` in the database itself.
- **What stays out of Git** (see `.gitignore`):
  - `.env`, which holds credentials;
  - `data/` and `*.db` files, which hold local databases;
  - `target/`, the build output.
