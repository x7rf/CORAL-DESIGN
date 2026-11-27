# CORAL Requirements Walkthrough

**Authority:** *Coral Requirements v14* (13-page PDF). It defines all required behaviour.
**Context:** *CORAL-IDEA* gives the project purpose and the evaluation objectives.
**Gaps:** Wherever v14 is silent or ambiguous, this file follows the proposal in `decisions.md` (cited as D-xx).
**Status:** Stage 1 draft for team review. Nothing has been implemented yet.

---

## 1. Who does what

### What the operator sees

The operator is a logged-in team member. Everything they see is listed here.

| Where | The operator sees | The operator can |
|---|---|---|
| Login page | Username and password fields. Bad credentials show an error. | Log in (FR-27) |
| Repair cycle list | One row per cycle showing ID, problem type, risk level, status and last update (FR-24).<br>A **Queued** badge on cycles waiting to deploy (D-05).<br>A red **Rollback not verified** flag where that applies (D-04).<br>A banner saying whether automatic deployment is *Running* or *Paused*. | Pause or resume automatic deployment (FR-18)<br>Open a cycle<br>Log out (FR-28) |
| Cycle history page | Evidence lines with stack traces<br>Gemini's root-cause statement<br>Every patch attempt, with its diff and test results<br>The status timeline (time, from, to, who)<br>Deployment and rollback records (FR-23, FR-25) | Approve a Medium- or High-risk patch that is *Awaiting Approval*, or reject it with a reason (FR-14, NFR-01)<br>Log out |
| Email | One message each time a cycle becomes *Awaiting Approval*, *Unresolved* or *Rolled Back*, with a link to its history page (FR-26) | Follow the link |

Any dashboard request from someone who is not logged in redirects to the login page (NFR-03).

### What CORAL does automatically

CORAL does the following with no operator action:

- collects evidence and checks health;
- matches evidence against the catalogue;
- opens repair cycles and skips duplicates;
- asks Gemini for a root cause;
- runs the baseline check;
- asks Gemini for patches and validates each one in the sandbox;
- enforces the attempt limit and the stage time limit;
- classifies risk;
- deploys Low-risk patches and queues patches that cannot deploy yet;
- backs up the running version before each deployment;
- observes each deployment, then marks it *Healed* or rolls it back;
- logs every status change and sends the emails.

The operator's only decisions are approving or rejecting a patch and pausing or resuming deployment.

---

## 2. Lifecycle states and legal transitions

v14 defines ten statuses, used in this exact order (FR-21). A cycle has exactly one status at a time.

1. **Detected**
2. **Localized**
3. **Repairing**
4. **Validating**
5. **Awaiting Approval**
6. **Deploying**
7. **Observing**
8. One final status: **Healed**, **Unresolved** or **Rolled Back**

FR-22 allows only the transitions below. CORAL rejects any other change and leaves the status as it was.

| # | From | To | When | Recorded as made by |
|---|---|---|---|---|
| 1 | Detected | Localized | Gemini's root-cause statement is saved | system |
| 2 | Localized | Repairing | The baseline check passes | system |
| 3 | Repairing | Validating | A patch is received and applied to a sandbox copy | system |
| 4 | Validating | Repairing | The patch is rejected and the attempt limit is not reached | system |
| 5 | Validating | Awaiting Approval | The patch is accepted and its risk is Medium or High | system |
| 6 | Validating | Deploying | The patch is accepted, its risk is **Low**, and the deployment slot is free and not paused | system |
| 7 | Awaiting Approval | Deploying | The patch is approved, and the slot is free and not paused | approving operator |
| 8 | Deploying | Observing | The new version answers its health check OK | system |
| 9 | Deploying | Rolled Back | Deployment failed and the saved version was restored | system |
| 10 | Observing | Healed | The observation period ended with no matching evidence and every health check OK | system |
| 11 | Observing | Rolled Back | The problem returned or a health check failed, and the saved version was restored | system |
| 12 | Any of the 7 non-final statuses | Unresolved | One of these happened:<br>• the baseline check failed<br>• the attempt limit was reached<br>• the operator rejected the patch<br>• an approved patch failed re-validation (D-03) | system, or the rejecting operator |

**Counting the pairs.** Rows 1–11 give 11 (from, to) pairs. Row 12 gives 7 more, one from each non-final status, so there are **18 legal pairs** in total.

**Final statuses.** Nothing leaves *Healed*, *Unresolved* or *Rolled Back*.

**Risk guard.** CORAL enforces the risk conditions in rows 5 and 6. A Low-risk patch never waits for approval, and a Medium- or High-risk patch never skips it (D-12).

```mermaid
stateDiagram-v2
    state "Awaiting Approval" as AwaitingApproval
    state "Rolled Back" as RolledBack
    [*] --> Detected
    Detected --> Localized: root cause saved
    Localized --> Repairing: baseline passed
    Repairing --> Validating: patch received
    Validating --> Repairing: patch failed, attempts left
    Validating --> AwaitingApproval: accepted, Medium/High
    Validating --> Deploying: accepted, Low
    AwaitingApproval --> Deploying: approved
    Deploying --> Observing: new version healthy
    Deploying --> RolledBack: deploy failed
    Observing --> Healed: period clean
    Observing --> RolledBack: problem returned / check failed
    Healed --> [*]
    RolledBack --> [*]
    Unresolved --> [*]
    note right of Unresolved: reachable from every non-final status (not drawn)
```

---

## 3. Walkthrough: one known fault, from first log line to verified repair (scenario S1)

**The planted fault.** In the synthetic Banking System, `StatementService.periodEnd()` calls `LocalDate.of(year, month + 1, 1)`. For a December statement that asks for month 13, and the call fails.

**The catalogue entry.** The catalogue is read-only (FR-03).

```yaml
- name: STATEMENT_MONTH_ROLLOVER
  detectionRule: 'java\.time\.DateTimeException: Invalid value for MonthOfYear.*: 13'
  test: StatementMonthRolloverTest   # targeted test, kept outside the bank's own test suite (D-01)
```

**Settings for this run.** Health-check interval 10 s, attempt limit 3, stage time limit 5 min, observation period 2 min (D-17).

**About the times.** They are illustrative. We will replace them with measurements from the demo laptop.

| t | Status | What happens | Req. |
|---|---|---|---|
| 0 | none | The scenario runner requests `GET /accounts/ACC-1001/statements/2026-12`. The bank logs `ERROR … java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13`, with a stack trace through `StatementService.periodEnd(StatementService.java:42)`. | none |
| ≤ 10 s | **Detected** | CORAL collects the entry with its time, message and stack trace, and matches it to STATEMENT_MONTH_ROLLOVER. No unfinished cycle has this type and message, so CORAL opens cycle #1. The change is logged as made by `system`, and the cycle appears on the list. | FR-01, FR-03, FR-04, FR-23, FR-24, NFR-02 |
| ~20 s | **Localized** | The repair worker sends Gemini the evidence plus the source of the bank classes in the stack trace. Gemini names `StatementService.periodEnd`, gives the cause (month + 1 = 13 in December) and cites the stack-trace line. CORAL saves this statement. | FR-06 |
| ~2 min | **Repairing** | The baseline check runs in the sandbox against the running release (commit `a1b2c3`). The bank's regression suite passes (e.g. 40/40) and `StatementMonthRolloverTest` fails, so the fault is reproduced. | FR-07 |
| ~2.5 min | **Validating** | CORAL sends Gemini the evidence, the root cause and `StatementService.java`. Gemini returns a full replacement file that uses `ym.plusMonths(1).atDay(1)`. CORAL applies it to a fresh copy of the code with no network access. | FR-08, FR-09 |
| ~4 min | Validating | **Validation result.** Only `src/main/java/.../StatementService.java` changed. The build succeeds, and 40/40 regression tests plus the targeted test pass. CORAL accepts the patch and stores it with its results as append-only records.<br>**Risk.** The problem type is known, one file changed, and it is not a money class, so the risk is **Low**. | FR-10, FR-13, NFR-07 |
| ~4 min | **Deploying** | Deployment is not paused and the slot is free. CORAL records `a1b2c3` as the version to restore, then starts the patched build `d4e5f6`. | FR-15, FR-16, FR-17 |
| ~4.5 min | **Observing** | The new version answers health OK. For 2 minutes CORAL watches the logs and health checks while the scenario runner repeats the December request every 20 s. | FR-19 |
| ~6.5 min | **Healed** | No matching error appeared and every health check passed. No email is sent. The history page tells the whole story from evidence to `Healed`. | FR-19, FR-25 |

"Verified repair" means *Healed*: the fix passed every test in isolation and then survived the observation period in the running application.

---

## 4. What changes in the other paths

**The fault is Unmatched (S3).**
- **Opening.** An unhandled error that matches no catalogue rule still opens a cycle, with problem type **Unmatched**. Duplicates are checked using *Unmatched* plus the error message (FR-04, FR-05).
- **Baseline.** There is no targeted test, so the baseline check only requires the regression suite to pass.
- **Validation.** Validation can show that nothing else broke, but it cannot show that the fault is fixed.
- **Approval.** For that reason the risk is always **High**. The cycle goes to *Awaiting Approval* and the operator is emailed.
- **Operator's role.** The operator judges the root cause and the diff. After approval the cycle follows the normal path, and observation is still required.

**The baseline check fails (S4).**
- **Why it fails.** In *Localized*, either the regression suite fails (the release is already broken, so a passing test would prove nothing), or the targeted test *passes* (the fault cannot be reproduced on the current code).
- **Result.** The cycle becomes *Unresolved* and the operator is emailed.
- **Gemini and attempts.** CORAL never asks Gemini for a patch, and no patch attempts are used.
- **History.** The root cause and the baseline results stay in the history.

**The operator rejects the patch (S5).**
- **Rejection.** From *Awaiting Approval*, the operator must enter a reason. The cycle becomes *Unresolved*, recorded under the operator's username, and an email is sent.
- **What remains.** Nothing is deployed. The patch and the reason stay in the history, and the queue is unaffected.
- **If the fault recurs.** It opens a new cycle.

**Deployment needs a rollback (S6, S7).**
- **Rollback during deployment (S7).** If the new version is not healthy within the stage time limit, or the restart itself errors, CORAL restores the saved version. The cycle goes from *Deploying* to *Rolled Back*.
- **Rollback during observation (S6).** If any health check fails, or matching evidence time-stamped after the deployment appears, CORAL restores the saved version. The cycle goes from *Observing* to *Rolled Back*.
- **Email.** Either way the operator is emailed (FR-20, FR-26).
- **Verifying the rollback.** CORAL then checks two things: the running version must equal the saved version, and the next 3 health checks must pass (D-04).
- **If verification fails.** The status stays *Rolled Back*, but the cycle is flagged **Rollback not verified**. The email is marked *ACTION NEEDED*, and CORAL pauses automatic deployment until an operator resumes it.

---

## 5. How approval, queueing and pause affect a cycle

**Approval**
- Only Medium- and High-risk patches stop for approval.
- The cycle waits in *Awaiting Approval* with no timeout, and this wait does not count against the stage time limit (FR-12, D-02).
- Approving sends the patch straight to deployment, or to the queue if deployment cannot start yet.
- Rejecting ends the cycle as *Unresolved*.

**Queueing**
- Only one deployment runs at a time.
- A Low-risk or approved patch waits in the queue in two cases (FR-17):
  - deployment is paused;
  - another cycle is *Deploying*, *Observing* or rolling back.
- While queued, the cycle keeps its current status (*Validating* or *Awaiting Approval*) and shows a **Queued #n** badge. v14 has no "Queued" status (D-05).
- The queue is first in, first out.
- Time spent queued is not timed.
- If the running version changed after the patch was validated, CORAL re-validates the patch against the current release before deploying it (D-03).

**Pause**
- Pausing only stops *new* deployments from starting.
- Detection, repair, validation and approval all carry on, so the queue can grow while deployment is paused.
- A deployment, observation or rollback already in progress always finishes.
- Resume deploys the queued patches one at a time, oldest first (FR-18, D-07).

---

## 6. Demo scenarios and evaluation

All data, faults and traffic are synthetic (CON-01).

**How a full run works**
- **One stack.** One `docker compose up`, then the scenarios in this order: S1, S4, S2, S3, S5, S6, S7, S7b.
- **Reset.** Before each scenario except S4, the runner waits for the previous cycle to reach a final status, then resets the bank to the tagged faulty release.
- **Records.** CORAL's records accumulate, so a full run leaves 8 cycles to inspect.
- **Export.** At the end, the runner exports everything to CSV.

| ID | Scenario | Expected final status |
|---|---|---|
| S1 | Known fault, Low risk: December statement crash (`StatementService`) | Healed |
| S2 | Known fault, High risk: `TransferService.fee()` divides a `BigDecimal` without rounding, which throws `ArithmeticException: Non-terminating decimal expansion` | Awaiting Approval, then Healed after approval |
| S3 | Unmatched: `ReportService.topCustomers()` throws `IndexOutOfBoundsException` when there are fewer than 5 customers | Awaiting Approval (High), then a final status after the operator decides |
| S4 | Baseline failure: runs straight after S1 with no reset. The runner writes a log line that matches STATEMENT_MONTH_ROLLOVER, but the code is already fixed. | Unresolved, with no patch requested |
| S5 | Rejection: the S2 fault, and the operator rejects the patch with a reason | Unresolved |
| S6 | Rollback during observation: the S1 fault, plus a demo-only switch that makes the bank's `/health` return 503 while the cycle is *Observing* | Rolled Back (verified) |
| S7 | Rollback during deployment: the S1 fault, plus a demo-only CORAL flag `failNextDeploy`. Variant S7b also sets `failNextRestore`. | Rolled Back; S7b is flagged *not verified* |
| H1 | Test harness: a fake Gemini client returns canned patches (good fix, edits a test file, does not compile, breaks a regression test, slow reply) | Used for deterministic checks of validation, the attempt limit and the stage time limit |

Each of the idea document's metrics (objective 9) comes from records CORAL already keeps:

| Metric | How it is computed |
|---|---|
| Detection rate | Cycles opened ÷ faults triggered |
| Localization accuracy | Root-cause class and method that match the scenario's ground truth ÷ cycles with a root cause. The ground truth is never sent to Gemini (D-18). |
| Patch success rate | Cycles with an accepted patch ÷ cycles that passed the baseline check |
| Regression rate | Deployments rolled back ÷ deployments |
| Recovery time | Time of the first evidence → time of *Healed* |
| Rollback success rate | Verified rollbacks ÷ all rollbacks |

---

## 7. Smallest complete release

The smallest complete release meets all 42 requirements and constraints with one vertical slice and nothing extra.

```
bank/          synthetic Spring Boot Banking System: accounts, balances, transfers, payments, statements;
               seeded fake data; ~40 regression tests; /health and /version; JSON log file;
               demo-only health switch
catalogue/     problem-types.yml + 2 targeted tests (S1, S2); mounted read-only
coral/         detection/  repair/ (+ Gemini client and fake)  sandbox/  deployment/
               auth, notification, web dashboard (3 pages: login, cycle list, cycle history)
scenarios/     scenario runner for S1–S7, ground-truth file, metrics export to CSV
docs/          these three files
docker-compose.yml   bank, coral, mailpit, sandbox image: started with one `docker compose up`
coral.yml      the four FR-29 settings (+ the extra keys in D-17)
.env.example   Gemini API key, operator seed accounts (never commit .env)
```

**Out of scope for this release:**
- gradual (canary) deployment;
- performance, configuration or security faults (these appear in the idea document but not in v14);
- more than one target application;
- operator self-registration;
- reloading settings without a restart.

See D-18.
