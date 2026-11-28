# CORAL

CORAL is an AI-powered self-healing system for a synthetic Banking System. It detects software faults, asks Google Gemini for a diagnosis and a patch, validates the patch in an isolated validator, and deploys it under operator control.

It is a graduation project built by a team of three. **All data is synthetic** (CON-01): the bank's customers, accounts, transactions, faults and traffic are invented, and no real banking data is used anywhere.

## Graduation release

| Read | For |
|---|---|
| [Architecture](docs/architecture.md) | The components, the path of one fault, modules and isolation |
| [Operator runbook](docs/runbook.md) | Running CORAL day to day: reviews, pause, rollback problems, recovery |
| [Graduation walkthroughs](docs/graduation-walkthroughs.md) | Detection → review → Healed (cycle #1) and a verified rollback (cycle #2), observed on a clean clone |
| [Evaluation](docs/evaluation.md) | The six metrics, how to reproduce them, and the recorded run |
| [Requirements](docs/requirements.md), [decisions](docs/decisions.md), [traceability](docs/traceability.md) | What CORAL must do, the open team decisions, and the evidence for each of the 42 requirements |
| [Design](docs/design.md), [teammate walkthrough](docs/teammate-walkthrough.md) | The operator interface and its usability check |

**Clean start** (details under [Start CORAL](#start-coral) and [First sign-in](#first-sign-in)):

```bash
git clone https://github.com/x7rf/CORAL-DESIGN coral && cd coral
cp .env.example .env          # fill in the private values; never commit .env
docker compose up -d --build  # then open http://localhost:8080
```

**Tests**

```bash
./mvnw test                   # 145 unit, integration and web tests (2 Docker tests skip unless CORAL_DOCKER_TESTS=true)
scripts/ui-tests.sh           # browser tests of the operator interface, on an isolated stack
scenarios/run.py              # the evaluation scenarios, on an isolated stack (docs/evaluation.md)
```

**Release status (28 Nov 2026).** Every part of CORAL is built and checked with the reproducible scripted patches, from a clean clone. Still to do before submission: the live Gemini run (traceability check 36), the measurements on the team's 8 GB laptop, the teammate walkthrough, and the team's open decisions (D-04, D-15 billing, D-17, D-20 owners and deadline, D-22). See [traceability, Prompt 10](docs/traceability.md#prompt-10--28-nov-2026) for the verdict and the smallest action for each.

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
| Prompt 05 | Gemini repair and isolated validation:<br>• *Diagnosis:* Gemini names the faulty class and method, the cause and its evidence; CORAL checks every reference against the source revision.<br>• *Baseline:* the bank's regression suite must pass and the known fault's catalogue test must fail.<br>• *Patches:* Gemini proposes a diff; each one is built and tested in a fresh validator container with no network. |
| Prompt 06 | A real release of the Banking System:<br>• *Review:* risk from the validated diff, the operator's decision bound to the patch reviewed, with the risk reason, diff and test results on one page.<br>• *Release:* a FIFO deployment queue with pause; the bank's `/version`; the exact jar built from the validated source, with the running jar saved first.<br>• *Outcome:* Healed after the full observation period, or Rolled Back with the restore verified (or flagged), and email to every operator through Mailpit. |

| Prompt 07 | The operator interface: Cycle History opens with what failed, the proposed change, the test result and the action needed; Overview, Repair Cycles and Sign in in Light, Dark and System themes; live status that marks a stale review. |
| Prompt 08 | The operator experience, verified: corrected approval wording (approval queues the patch for automatic deployment; a paused queue says the patch waits), a browser test suite ([`ui-tests/`](ui-tests/), `scripts/ui-tests.sh`), an accessibility scan of the four screens, `scripts/add-operator.sh`, and a [teammate walkthrough](docs/teammate-walkthrough.md). |
| Prompt 09 | Repair reliability, evaluated: the S2 transfer-fee fault (High risk, money class) and S4 (a fault that cannot be reproduced), a scenario runner for S1 → S4 → S2 → S3 → S5 → S6 → S7 → S7b, and the six metrics from a recorded run: [`docs/evaluation.md`](docs/evaluation.md). All 16 scripted cycles ended as expected; the live Gemini run is still to do. |
| **Prompt 10** | **This build.** The graduation release: a clean-clone start, the architecture overview, the operator runbook, the evaluation guide and two observed walkthroughs, the open decisions recorded (D-22 added), a credential and real-data check, and a release verdict. |

See [Review, deploy and roll back](#review-deploy-and-roll-back) for how a validated patch reaches the bank.

## Start CORAL

You need **Docker Desktop**, or another Docker Engine with Compose v2.24 or later. The first build downloads Maven, the Java dependencies, and the `eclipse-temurin` and `postgres:16` images.

1. Create `.env` and fill in its values, as described under [First sign-in](#first-sign-in). Compose refuses to start without `BANK_DB_PASSWORD`.
2. Start everything:

   ```bash
   docker compose up --build
   ```

**Behind a proxy.** The image builds download Maven, the Java dependencies and the base images. On a network that only allows traffic through a TLS-inspecting proxy, the build stops at `./mvnw … dependency:go-offline` with `wget: Failed to fetch https://repo.maven.apache.org/…`. Then add the proxy and its CA certificate to the build stages with a local Compose override that you do not commit, and build with `docker compose -f compose.yaml -f <your override> up -d --build`. The release check needed this (traceability check 97); a laptop with ordinary internet access does not.

**What starts**

| Service | Address | What it is |
|---|---|---|
| `coral` | http://localhost:8080 | CORAL: web app, worker and detector |
| `bank` | http://127.0.0.1:8000 | The synthetic Banking System that CORAL watches |
| `bank-db` | not published | The bank's PostgreSQL |
| `mailpit` | http://127.0.0.1:8025 | Local mail server and web inbox for CORAL's alert emails (D-16) |
| `validator` | none | Only builds the `coral-validator:local` image and exits. CORAL starts a fresh container of it for each test run. |

**Memory.** The running services are limited to about 1.6 GB (768 MB, 512 MB, 256 MB and 64 MB). A validator container adds up to 1.5 GB while it runs, and CORAL runs one at a time.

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
   CORAL_FIRST_OPERATOR_EMAIL=your.name@example.test
   BANK_DB_PASSWORD=another-private-value
   BANK_DEMO_ADMIN_EMAIL=demo.admin@example.test
   BANK_DEMO_ADMIN_PASSWORD=a-third-long-passphrase
   ```

   The email is where this operator's alerts go; Compose delivers them to Mailpit, so any address works. It is applied at every start, so you can add or change it later. The last three values are for the Banking System: its database, and the demo administrator that signs in to it.

   `.env` is listed in `.gitignore`. **Never commit it.**
3. Start CORAL with `docker compose up --build`. The log confirms `Created the first operator 'your.name'`.
4. Open http://localhost:8080 and sign in with those credentials. You land on the Overview.
5. Delete the `CORAL_FIRST_OPERATOR_PASSWORD` line from `.env`.

**How the credentials are used**
- They are read only while the database has no operators. Once an operator exists, they are ignored and never overwrite an existing account.
- Passwords are stored only as salted BCrypt hashes.
- If `.env` is missing or empty and there are no operators, CORAL starts and logs how to create one.

**More operators.** Add each teammate with `scripts/add-operator.sh <username> [email]` while the stack runs. The password is typed at a hidden prompt (twice) and stored only as a BCrypt hash; the email is where that operator's alerts go. Every operator gets the same alerts (D-16).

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
| **Detected** | CORAL reads the running release from the bank's `/version`, such as `src-208bb297cbfa`, and works on that release's source (a *revision*). It sends Gemini the first error, its stack trace and source excerpts around the bank frames. Gemini returns the faulty class and method, the cause, a log quote, the stack frame and the faulty lines. CORAL checks that the class, method, file and lines exist in the revision and that a quote is really in the evidence. It saves the diagnosis, then moves the cycle to Localized. | A failed attempt; the diagnosis is asked again |
| **Localized** | Baseline in the validator on a clean copy of the revision. The regression suite must pass. For a known fault, its catalogue test must also fail for the reason its detection rule describes. For Unmatched, only the suite runs. | The results are saved and the cycle becomes **Unresolved**. No patch is requested. |
| **Repairing** | Gemini receives the evidence, the diagnosis and the faulty class's full source, and returns a unified diff. On a retry it also receives the previous diff and why it failed. It is never shown the catalogue test (D-01). | A failed attempt |
| **Validating** | The diff is applied to a fresh copy in a new validator container. It may change only `src/main/java/**.java`. The validator builds the release jar first, then the regression suite and, for a known fault, the catalogue test must pass. Every test the baseline ran must run and pass again: a missing, unreadable or incomplete report rejects the candidate. | A failed attempt; back to Repairing with the failure output |

**Failed attempts.** An unusable answer, a Gemini error, a rejected candidate, or a stage that runs past `stage-time-limit` each counts as one failed attempt (FR-11, FR-12). At `attempt-limit` the cycle becomes Unresolved. Busy or rate-limited Gemini replies are retried up to 5 times, all within the stage's time.

**Try it.** With the stack running and `GEMINI_API_KEY` and `GEMINI_MODEL` set:

```bash
scripts/trigger-fault.sh s1
docker compose logs -f coral | grep "Cycle #"
```

The log shows the diagnosis, the baseline and each attempt, for example `Cycle #1 attempt 1: build succeeded; regression suite 6 passed, …`.

On the cycle's page:
- **Diagnosis** shows the cited lines from the revision.
- **Validation** lists the baseline and every attempt.
- **Proposed change** shows the diff Gemini wrote.

A successful run marks the patch *VALIDATION_PASSED* and continues with [review and deployment](#review-deploy-and-roll-back).

**The validator's isolation**
- Each run is a new container of `coral-validator:local`:
  - no network, mounts or environment from CORAL;
  - no Linux capabilities;
  - limits of 1536 MB, 2 CPUs and 512 processes.
- Files go in and out with `docker cp`.
- PostgreSQL 16 runs inside that container for the bank's integration test (D-21).
- Maven runs offline from the image's own cache, never the copy's wrapper.

To check the isolation on your machine, run `scripts/validator-isolation-check.sh` while the stack is up. It probes the bank, its database, the Docker host and the internet from inside a validator container.

## Review, deploy and roll back

A patch that passes validation is a **release**: the patched source, named by its release id, and the runnable jar the validator built from it before any test ran. Each step below is a status change through `LifecycleService` or an append-only record.

**1. Risk (FR-13, D-12).** Classified from the files the validator saw change, in this order:

| Risk | When | What happens |
|---|---|---|
| High | The fault is Unmatched, or a changed class name contains Account, Balance, Transfer or Payment (any case; the list is `coral.risk.money-class-names`) | Awaiting Approval, and every operator is emailed |
| Medium | More than one file changed | Awaiting Approval, and every operator is emailed |
| Low | Otherwise | Joins the deployment queue at once, still Validating |

**2. Review (FR-14, D-06).** The cycle's page shows the risk and its reason, the diff and the test results together, including the list of regression tests the baseline ran (every one must run and pass again).
- *Approve* queues the patch. *Reject* needs a reason and marks the cycle Unresolved under your username.
- Your decision names the patch the page showed. If Gemini has since written another attempt, the decision is refused and you are asked to reload. Clicking twice, or submitting the same form again, finds the decision already recorded and changes nothing.

**3. Queue and pause (FR-17, FR-18, D-05, D-07).** One release at a time deploys, is observed or rolls back. The queue is first in, first out, and survives restarts. A queued cycle keeps its status and shows **Queued #n** on the list and its page. *Pause* (Overview) stops only the next deployment from starting; detection, repair, review, observation and rollback continue.

**4. Deployment (FR-15, FR-16, D-03, D-11).**
- *Release ids.* The bank reports `{"version": "src-…", "jarSha256": "…"}` on `/version`. The id is a SHA-256 over the bank's build inputs, computed by [`bank/release-id.sh`](bank/release-id.sh) when the image is built and by the validator for each candidate, and identical to CORAL's source revisions. A recreated bank container is back on its image's release, and CORAL sees that because it never caches `/version`.
- *Stale patches.* If the bank runs a different release than the one the patch was validated on, CORAL re-applies the same diff to the running release and runs the full validation again (D-03). A pass deploys the new release, and an approval carries forward because the change is the same. A failure is one failed attempt for a Low-risk patch (Gemini then writes a new one against the current release); an approved patch becomes Unresolved and the operators are emailed: *approved patch no longer valid on the current release*.
- *Backup.* CORAL reads `/version`, keeps the running jar under `data/work/releases/<sha256>.jar` (checked against `jarSha256`) and records `BACKUP_SAVED`.
- *Switch.* CORAL stops the container labelled `coral.target=bank`, copies in the validated jar and its release id, and starts it. The synthetic data lives in `bank-db`, so it is untouched.

**5. Observation (FR-19, D-10).** It starts when the new release first answers healthy on `/health` and `/version`. The cycle is **Healed** only when the whole `observation-period` has passed with every health check healthy and no new evidence of the same fault.

**6. Rollback (FR-20, D-04).** A failed deployment, a failed health check or the fault coming back restores the saved jar. CORAL then verifies, within one `stage-time-limit`, that `/version` is the saved release and the last 3 health checks passed: the cycle is **Rolled Back** with `ROLLBACK_VERIFIED`.
- *If it cannot verify* (D-04, provisional until the team decides): the cycle is still Rolled Back, with `ROLLBACK_UNVERIFIED` and the reason, a red **Rollback not verified** flag, automatic deployment paused by `system`, and an email whose subject starts with *ACTION NEEDED: rollback not verified*. Fix the bank by hand (for example `docker compose start bank`), then resume deployment.

**7. Email (FR-26, D-16).** Every operator with an address gets one email when a cycle enters Awaiting Approval, Unresolved or Rolled Back, with the cycle id, the reason and a link to its history page. Delivery is recorded per email, so a repeated request or a restart does not send it again. Read them at http://127.0.0.1:8025.

**Restarts (D-02).** A repair stage interrupted by a CORAL restart counts as exactly one failed attempt, within the usual limit. A restart during deployment rolls back. A restart during observation starts the period again. A queued deployment that had not yet touched the bank keeps its place.

**Demo switches (S6, S7, S7b).** Off by default and one-shot:

```bash
scripts/release-check.py unhealthy                 # S6: the bank's /health answers 503 until it restarts
scripts/release-check.py flag fail-next-deploy     # S7: the next deployment's bank restart fails
scripts/release-check.py flag fail-next-restore    # S7b: with the above, the restore fails too
```

### Release scenarios without Gemini

When the Gemini service is unavailable, set `CORAL_REPAIR_MODEL=scripted` in `.env` and restart `coral`. CORAL then answers diagnosis and patch requests from the reproducible test patches in [`scenarios/test-patches`](scenarios/test-patches/README.md) (S1, S2 and S3). Everything else is real: the checks on the diagnosis, the isolated validator, risk, approval, deployment, observation and rollback. Cycles show *Scripted test patch, not Gemini*. Remove the line to go back to Gemini.

[`scripts/release-check.py`](scripts/release-check.py) drives and inspects a run:

```bash
scripts/trigger-fault.sh s1                     # Low risk: deploys and heals without approval
scripts/release-check.py wait 1 HEALED          # follow the cycle's status
scripts/release-check.py cycle 1                # history, releases, deployment records, emails
scripts/release-check.py version                # what the bank runs now
scripts/trigger-fault.sh s3                     # Unmatched, so High risk: waits for you
scripts/release-check.py approve 2              # or: reject 2 "reason"
scripts/release-check.py reset-bank             # back to the image's (faulty) release, data kept
scripts/release-check.py mail                   # what Mailpit received
```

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
- `scripts/trigger-fault.sh s2` opens a `TRANSFER_FEE_DIVISION` cycle from the transfer-fee page; its patch changes `TransferService`, a money class, so it is High risk.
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

**Risk, deployment and alerts.** These are in `coral.risk`, `coral.deployment` and `coral.notifications`.

| Setting | Default | Meaning |
|---|---|---|
| `risk.money-class-names` | `[Account, Balance, Transfer, Payment]` | A changed class whose name contains one of these (any case) is High risk |
| `deployment.bank-label` | `coral.target=bank` | The Docker label on the bank's container |
| `deployment.verify-checks` | `3` | Consecutive healthy checks that verify a rollback (D-04) |
| `deployment.poll-interval` | `1s` | How often the deployment in progress is looked at |
| `notifications.base-url` | `http://localhost:8080` | Links in alert emails |
| `notifications.from` | `coral@localhost` | Sender of alert emails |

Compose sets the mail server (`SPRING_MAIL_HOST=mailpit`, port 1025). Without one, alerts wait in the database as pending.

**Docker access.** CORAL starts validators and switches the bank's jar through the Docker socket (D-11, D-14).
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

**Repair and release tests**
- `RepairStagesTest` covers every repair path with canned Gemini answers and a scripted validator, and runs in `./mvnw test`. It includes a candidate whose test report disappears while every other test passes; CORAL rejects it.
- `ReleaseManagerTest` covers the release path with a fake bank container and a clock the test moves: a Low-risk heal, approval, rejection, pause and FIFO, stale patches, verified and unverified rollbacks, recurrence, and restarts.
- `RepairWorkerTest` and `RestartPersistenceTest` cover D-02 restart accounting across two restarts.
- `RealValidatorTest` runs the same stages through the real Docker validator. It needs the image:

```bash
docker compose build validator && CORAL_DOCKER_TESTS=true ./mvnw test -Dtest=RealValidatorTest
```

**Browser tests of the operator interface**

```bash
python3 -m pip install -r ui-tests/requirements.txt && python3 -m playwright install   # once
scripts/ui-tests.sh                        # about 6 minutes, in Chromium
scripts/ui-tests.sh --browser firefox      # or webkit; any pytest-playwright option is passed on
```

The script starts an isolated Compose project, `coral-uitest`, with its own volumes and the scripted repair model, adds a second operator for the run, and drives real cycles through the bank's faults. It checks: an axe accessibility scan of Sign in, Overview, Repair Cycles and Cycle History in Light, Dark and System at laptop, tablet and phone widths; keyboard access to the decision and reflow at 320 px; a rejection on a phone with JavaScript off, from the Needs attention filter and back; two operators on one patch (the stale page keeps the draft, focus and scroll, and one decision is recorded); a paused queue, resume, and the page's release facts against the stored deployment records; and the warning for a rollback that could not be verified. CORAL finds the bank by its container label, so stop any other CORAL stack first with `docker compose down` (without `-v`, which keeps its data). Screenshots and axe reports of the last run go to `ui-tests/artifacts/`.

## Layout

```
config/coral.yml                      FR-29 settings and the coral.target section
bank/                                 the synthetic Banking System (its own README, Dockerfile and Maven Wrapper)
catalogue/problem-types.yml, tests/   known problem types and their targeted tests (read-only for CORAL)
validator/                            validator image: Dockerfile, harness validate.sh, ApplyPatch.java
scripts/                              trigger-fault.sh, baseline-check.sh, set-gemini-key.sh, validator-isolation-check.sh,
                                      release-check.py (drive and inspect the release path), add-operator.sh,
                                      ui-tests.sh (browser tests)
ui-tests/                             Playwright and axe browser tests of the operator interface
scenarios/test-patches/               reproducible test patches for CORAL_REPAIR_MODEL=scripted
scenarios/run.py, evaluate.py         the evaluation: scenario runner and metrics (docs/evaluation.md)
scenarios/ground-truth.csv, results/  each scenario's expected cause and outcome; recorded runs
src/main/java/coral/
  config/      settings (CoralProperties), security, scheduling
  auth/        operators, BCrypt hashing, first-operator bootstrap
  audit/       append-only audit log
  lifecycle/   FR-21/FR-22 rules in LifecycleService, cycles, status history, approvals
  worker/      persistent work queue and the repair worker (D-02 restart accounting)
  deployment/  release manager (queue, deploy, observe, roll back), the bank's container, releases, pause
  notification/ alert emails and their delivery state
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
- **Docker socket.** CORAL mounts the socket so it can start validators and switch the bank's jar. That gives CORAL control of Docker on the machine, which is acceptable for a single-laptop demo with synthetic data (D-14). Validators never get the socket, the network or the bank's volumes, so candidate code cannot reach the running bank, its database or the deployment controls.
- **What deploys.** Only a jar built by the validator before any candidate code ran, whose checksum and release id were printed then and checked by CORAL afterwards.
- **Public endpoints on the bank.** `/health` and `/version` only; `/version` shows the release id and the jar's checksum, nothing secret. The demo health switch is off unless `BANK_DEMO_HEALTH_SWITCH` is set, as Compose does for the demo.
- **Audit records.** Saved patch, deployment, review, status-change and audit records reject `UPDATE` and `DELETE` in the database itself.
- **What stays out of Git** (see `.gitignore`):
  - `.env`, which holds credentials;
  - `data/` and `*.db` files, which hold local databases;
  - `target/`, the build output.
