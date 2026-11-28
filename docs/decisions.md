# CORAL — Open Points and Decisions

This file covers gaps or ambiguities in *Coral Requirements v14* that affect implementation. Page numbers refer to the v14 PDF:

| Pages | Content |
|---|---|
| p.1 | FR-01 to FR-11 |
| p.2 | FR-12 to FR-22 |
| p.3 | FR-23 to FR-29 |
| p.4 | Non-functional requirements |
| p.5 | Constraints |
| p.6–13 | Figures 1–8 |

Each point ends with one of two labels:

- **Team assumption.** We will build this unless a teammate objects at the next meeting.
- **Needs team decision.** Someone must choose before the affected code is written.

## Decisions needed before implementation

| ID | What we must decide | Status at the release check (Prompt 10, 28 Nov 2026) |
|---|---|---|
| D-04 | How to report a rollback that cannot be verified, and whether CORAL may pause deployment on its own | **Open.** Built provisionally: Rolled Back with a "Rollback not verified" flag, deployment paused by `system`, an ACTION NEEDED email (checked in S7b, cycles #8 and #16 of the evaluation) |
| D-15 | Who owns the Gemini API key and which model to use | **Partly decided.** The team's `.env` names `gemini-3.8-flash` and the key is set on the team's Mac; the account owner and free-tier billing (CON-06) are to be confirmed |
| D-17 | Final demo values for the four settings, after timing the demo laptop | **Open.** Running with 10 s, 3, 5 min, 2 min; no laptop timing yet |
| D-19 | The technology stack | **Decided:** Java is a team requirement (AGENTS.md); built with Java 21, Spring Boot, SQLite, Thymeleaf; the bank uses PostgreSQL, not H2 |
| D-20 | Who takes each role, and the submission deadline from the department | **Open.** No owners named and no date or submission format received |
| D-22 | How long saved release jars are kept | **Open** (added in Prompt 10). Nothing is deleted today, which keeps every release a rollback or queued patch may need |

---

### D-01 · The regression suite must pass while the known fault's targeted test fails

**Source**
- FR-03, FR-07 and FR-10 (p.1)
- Figure 3 (p.8) and Figure 6 (p.11)

**Gap**
- FR-07 needs two things at once: "existing tests pass" and "the problem type's test fails".
- If the targeted test were one of the existing tests, both could never be true together.
- v14 does not say where targeted tests live.
- v14 does not say whether "all tests" in FR-10 includes them.

**Proposal**
- **Where tests live.** "Existing tests" means the Banking System's own regression suite (`bank/src/test`). Targeted tests live only in the read-only catalogue.
- **Baseline check.**
  1. CORAL copies the running release into the sandbox and runs the suite, which must pass.
  2. It then adds the cycle's targeted test and runs it, which must fail.
  3. Unmatched cycles run only the suite.
- **Validation.** "All tests" means the suite plus the targeted test. CORAL copies the targeted test in *after* the protected-file check, so a patch can never edit it (see D-13).
- **Fault design.** Each planted fault must sit on a code path the suite does not exercise, which is a realistic test gap.
- **Catalogue check.** Before the demo, a `catalogue-check` script proves three things for every catalogue entry:
  - the suite passes on the faulty code;
  - the suite passes on a reference fix;
  - the targeted test fails on the faulty code and passes on the reference fix.
- **Gemini.** Gemini never sees the targeted test, so it cannot write a patch that only satisfies the test.

**Label:** Team assumption.

### D-02 · What the stage time limit measures, and which waits are excluded

**Source**
- FR-12 (p.2) and FR-29 (p.3)
- The note in Figure 3 (p.8)
- `RepairService.isStageOverTime` in Figure 8 (p.13)

**Gap**
- v14 excludes only two waits: time awaiting approval and time queued for deployment.
- It does not define a "repair stage".
- It does not say what an overrun means outside patch generation.
- It does not say how to treat other waits, such as Gemini quota back-off, waiting for the repair worker, observation, or a CORAL restart.

**Proposal**

| Stage | Status while it runs | Timed? | Overrun counts as |
|---|---|---|---|
| Root-cause analysis | Detected | Yes | A failed attempt. The stage is retried. |
| Baseline check | Localized | Yes | A failed attempt. The stage is retried. |
| Patch request to Gemini | Repairing | Yes | A failed attempt |
| Patch validation in the sandbox | Validating | Yes | A failed attempt. The cycle goes back to Repairing. |
| Deployment, until the new version first answers healthy | Deploying | Yes | A failed deployment, so CORAL rolls back |
| Waiting for the repair worker to pick up the cycle | Detected | No | — |
| Awaiting approval | Awaiting Approval | **No** (stated in FR-12) | — |
| Queued for deployment | Validating or Awaiting Approval | **No** (stated in FR-12) | — |
| Re-validation of a stale queued patch (D-03) | Unchanged | Yes | A failed re-validation (D-03) |
| Observation | Observing | No. The observation period bounds it (FR-19). | — |

- **Gemini time counts.** Gemini response time, retries and quota back-off all count as part of the stage. A Gemini outage therefore ends in Unresolved through the attempt limit, which is the honest result.
- **One counter.** Each cycle has a single `failedAttempts` counter, as in Figure 8.
- **One repair worker.** It handles one cycle at a time, so there is no hidden wait for the sandbox.
- **Cold builds.** The time limit must be longer than a cold Maven build on the demo laptop. We measure this in week 1.
- **Restarts.** If CORAL restarts during a stage, that stage counts as a failed attempt. There are two exceptions:
  - Deploying is treated as a failed deployment, so CORAL rolls back.
  - Observing starts its period again from zero.

  We do not build resume logic.

**Update (Prompt 06).** Built as proposed, with one addition.
- A repair stage interrupted by a restart is closed and recorded as one failed attempt in the same transaction, so a second restart cannot count it again. The usual attempt limit applies (for Validating, back to Repairing).
- A stage that had already made its status change before the stop is not counted.
- A restart during Deploying rolls back; during an interrupted rollback, the saved jar is restored again; during Observing, a new observation window starts at the restart.
- *Added:* a queued deployment that was interrupted before the bank was touched (for example during a D-03 re-validation) keeps its place in the queue and is not counted, because nothing changed on the bank.
- Validator containers left by an interrupted run are removed when CORAL starts.

**Label:** Team assumption.

### D-03 · A queued patch that was validated against an older release

**Source**
- FR-10 (p.1), FR-16 and FR-17 (p.2)
- Figure 4 (p.9)

**Gap**
- A patch can wait while another cycle deploys, either in the queue or in Awaiting Approval.
- When it leaves the queue, the running release may differ from the one it was tested on.
- Deploying it blindly could undo the other cycle's fix, because patches replace whole files (D-13). It could also break the build.
- v14 is silent on this.
- FR-22 forbids Awaiting Approval → Repairing.

**Proposal**
- **How patches are stored.** Each patch is a git commit on top of its *base version*, and the patch records that commit SHA.
- **Same release.** When the patch leaves the queue and the running version equals its base version, CORAL deploys it.
- **Different release.** Otherwise CORAL re-validates in the sandbox:
  1. It cherry-picks the patch onto the running version.
  2. It runs the full validation again: the protected-file check, the build, the suite and the targeted test.
  3. There is no new Gemini call and the status does not change. The results are added to the patch's test history.
- **If re-validation passes.** CORAL deploys the rebased commit. The diff is the same, so the risk level and any approval still apply.
- **If it conflicts, fails or overruns the stage time limit:**
  - *A Low-risk patch* (status Validating) records a failed attempt and goes back to Repairing. Gemini then writes a new patch against the current release.
  - *An approved patch* (status Awaiting Approval) becomes Unresolved, and the operator gets an email saying "approved patch no longer valid on the current release". An approval cannot carry over to a different patch, and FR-22 forbids returning to Repairing.

**Update (Prompt 06).** Built as follows. The changes from the proposal are marked *changed*.
- *Changed:* there is no git repository. A release is identified by its release id (D-11), and "rebasing" means the harness applies the **same diff text** to a clean copy of the running release, matching each hunk by its text.
- The re-validation is a full validation: protected files, the release build, every baseline test and the targeted test. Its result is a new validation run on the same patch, and a pass records a new release built on the running one.
- The same reviewed change means the same patch record (append-only, so the same diff) changing the same files. If the diff now changes other files, the re-validation fails.
- On failure: a Low-risk patch is one failed attempt (back to Repairing, and the next patch is written against the running release); an approved patch becomes Unresolved with "approved patch no longer valid on the current release", and every operator is emailed.

**Label:** Team assumption.

### D-04 · Reporting a rollback that cannot be verified

**Source**
- FR-20, FR-21 and FR-22 (p.2), FR-26 (p.3)
- NFR-07 (p.4)
- Figure 4 (p.9) and Figure 7 (p.12)

**Gap**
- v14 assumes a restore always works.
- No status means "restore attempted, but the system is not back".
- From Deploying or Observing, both Rolled Back and Unresolved are legal.

**Proposal**
- **What "verified" means.** Two things must hold within one stage time limit:
  - the bank's `/version` equals the saved version;
  - the next 3 health checks in a row pass.
- **Verified rollback.** The cycle becomes Rolled Back, with a `ROLLBACK_VERIFIED` deployment record.
- **Unverified rollback.** The cycle *still* becomes Rolled Back, because that status records what CORAL did. Keeping the status also lets us compute the rollback success rate as verified rollbacks ÷ all Rolled Back cycles. CORAL also:
  - appends a `ROLLBACK_UNVERIFIED` record that gives the reason;
  - shows a red flag on the cycle list and the history page;
  - starts the email subject with "ACTION NEEDED: rollback not verified";
  - pauses automatic deployment, logged as done by `system`, so nothing deploys onto an unknown state. An operator resumes after fixing the bank by hand.
- **Rejected alternative.** Marking the cycle Unresolved would hide that a rollback happened, and it would split the rollback metric across two statuses.

**Provisional behaviour as built (Prompt 06, scenario S7b).** CORAL implements the proposal above until the team decides:
- Verified: `/version` equals the saved release and the last 3 health checks (`coral.deployment.verify-checks`) passed, within one stage time limit of `ROLLBACK_STARTED`.
- Unverified: Rolled Back with `ROLLBACK_UNVERIFIED` and its reason, a red "Rollback not verified" flag on the list and the history page, deployment paused by `system`, and an email whose subject starts with "ACTION NEEDED: rollback not verified". A restore that errors (for example the bank does not start) is unverified at once; otherwise CORAL waits until the time limit.
- Switching to Unresolved instead, or not pausing, would be a change in `ReleaseManager.unverified` only.

**Label:** Needs team decision. Choose between Rolled Back with a flag and Unresolved. Also decide whether the system may pause deployment itself, since FR-18 mentions only the operator.

### D-05 · v14 has no "Queued" status

**Source**
- FR-17 and FR-21 (p.2)
- Figure 4 (p.9)

**Gap.** Figure 4 places the queue between Validating or Awaiting Approval and Deploying, but there is no status for it.

**Proposal**
- **Status.** A queued cycle keeps its current status.
- **Queue table.** A separate table holds the queue: cycle, patch and enqueue time. It is stored in the database, so it survives restarts.
- **Dashboard.** The cycle list shows a "Queued #n" badge.
- **Order.** The queue is first in, first out, by enqueue time. A Low-risk patch joins when it is accepted; a Medium- or High-risk patch joins when it is approved.

**Update (Prompt 06).** *Changed:* the queue is the set of pending `DEPLOY` work items, oldest first, rather than a separate table; each item belongs to one cycle and the patch is the cycle's latest, which the approval names. "Queued #n" is shown next to the status on the list and the history page.

**Label:** Team assumption.

### D-06 · Recording approvals, rejections and reasons

**Source**
- FR-14 (p.2) and FR-23 (p.3)
- NFR-07 (p.4)
- Figure 8 (p.13)

**Gap**
- The class diagram has no field for a rejection reason or an approval.
- Approving a patch that then waits in the queue is not a status change, so `StatusChange` alone cannot record who approved it.

**Proposal.** We change the model as follows:

- **New `PatchReview` record.** It is append-only and holds `patchId`, `decision`, `reason`, `username` and `time`. A reason is required when rejecting.
- **New `note` on `StatusChange`.** This optional field holds system reasons, such as "attempt limit reached" or "stage time limit".
- **Who deployed.** Awaiting Approval → Deploying is recorded under the approving operator's username, even if it happens later from the queue.
- **`baseVersion` on `Patch`** (see D-03).
- **Deployment.** It becomes a series of append-only events (see D-11).

**Label:** Team assumption.

### D-07 · What a deployment pause stops

**Source**
- FR-17 and FR-18 (p.2)
- Figure 4 (p.9)

**Gap.** v14 does not say whether a pause also affects work already in progress.

**Proposal**
- **What pause blocks.** Only the start of a new deployment from the queue.
- **What keeps going.** Detection, repair, validation and approvals all continue.
- **Work in progress.** Deploying, Observing and any rollback in progress finish. A rollback is never blocked.
- **Storage and logging.** The pause state is stored in the database, so it survives restarts. Pause and resume are logged with the username, but they are not status changes.
- **Resume.** Resume deploys the queue one patch at a time, oldest first.

**Label:** Team assumption.

### D-08 · Health checks do not open cycles, and how often CORAL reads evidence

**Source**
- FR-02 and FR-04 (p.1)
- NFR-02 (p.4)
- Figure 2 (p.7), where the health-check branch ends in a flow-final node

**Gap**
- v14 does not say whether a failed health check opens a cycle.
- NFR-02 measures detection against the health-check interval, but v14 never says how often evidence is read.

**Proposal**
- **What health checks do.** CORAL records health results, shows them on the dashboard, and uses them during observation (FR-19 and FR-20).
- **Outside observation.** A failed health check opens no cycle. This follows FR-04 and Figure 2. An application that is down produces no evidence to repair.
- **Reading evidence.** CORAL reads new evidence at least once per health-check interval, which meets NFR-02 by design.
- **What counts as OK.** HTTP 200 with status `UP` within 2 s. Anything else, including a timeout, counts as a failed check.

**Update (Prompt 04).** Evidence is now read every second, on its own thread, instead of on the health-check tick.
- *Why.* A health check can wait up to 2 s for its timeout. With a shared tick, detection could take the interval plus that wait, which is just over 10 s.
- *The setting.* `coral.target.log-poll-interval`, default `1s`. CORAL refuses to start if it is longer than the health-check interval.
- *Threads.* Health checks, log collection and the repair worker each have their own thread, so a long repair job delays neither.
- *Measured.* Over 10 runs of S1 on the Compose stack, the time from the bank's log line to the saved Detected status was at most 0.90 s.

**Label:** Team assumption.

### D-09 · Duplicate detection and errors that keep recurring

**Source**
- FR-04 and FR-05 (p.1)
- Figure 2 (p.7)

**Gap**
- "Same error message": messages that contain IDs or amounts would make every occurrence unique.
- Once a cycle ends, every repeat of the fault opens a new cycle.

**Proposal**
- **Duplicate key.** Problem type + exception class + the message with digits replaced by `#`.
- **Reading the log.** Each log line is read once, tracked by file offset, and belongs to at most one cycle.
- **Which entries open a cycle (implemented in Prompt 04).**
  - Only `ERROR` entries can open a cycle.
  - A catalogue rule is searched in the entry's message and stack trace.
  - With no rule match, an entry needs a stack trace to count as an unhandled error, and opens an Unmatched cycle.
  - A `WARN`, even with a stack trace, is a handled warning and stays evidence only. So does any `INFO` line.
- **Occurrences (implemented in Prompt 04).**
  - Each line's key is the SHA-256 of the file's first line plus the line's byte offset. Two identical messages therefore stay two evidence rows.
  - The reading position is saved in the same transaction as the evidence.
  - A restart, or a replay from the start, never stores a line twice or opens a second cycle for it.
  - A changed first line, or a file shorter than the saved position, means the log was rotated. The new file is then read from the start.
- **Matching lines.** Lines that match an unfinished cycle are attached to it.
- **Repeats after a cycle ends.** A repeat after a cycle reaches a final status opens a new cycle, as v14 requires. Demo traffic comes from the scenario runner, so this cannot loop forever.
- **If loops appear in testing.** We would propose a cooldown, which would be a new requirement.

**Label:** Team assumption.

### D-10 · What "the problem returns" means, and traffic during observation

**Source**
- FR-19 and FR-20 (p.2)
- Figure 4 (p.9)

**Gap**
- If nothing exercises the faulty path during observation, *Healed* proves nothing.
- v14 does not define "returns".
- Log lines written before the deployment could trigger a false rollback.

**Proposal**
- **When the problem has returned.** New evidence with the cycle's duplicate key arrives, time-stamped after the new version first answered healthy.
- **When observation starts.** The observation period starts at that same moment.
- **Demo traffic.** During observation, the scenario runner repeats the triggering request every 20 s.
- **Other evidence.** Evidence of a different type during observation opens its own cycle and does not roll this one back. Only a failed health check rolls this cycle back.

**Update (Prompt 06).** Built as proposed. Observation starts when the new release first answers healthy on `/health` with the expected `/version`. Health checks are dated when they are sent, so a slow check sent before that moment never counts against the new release. Healed needs the whole period with only healthy checks (at least one per interval) and no evidence of the same fault logged after the start.

**Label:** Team assumption.

### D-11 · Version identity, backup and deployment mechanics

**Source**
- FR-15, FR-16 and FR-20 (p.2)
- NFR-07 (p.4)
- The `Deployment` class in Figure 8 (p.13)

**Gap**
- v14 does not define "running application version".
- `Deployment` has a single `result` field, but NFR-07 forbids editing the record once the result is known.

**Proposal**
- **Version.** The git commit SHA of the bank source. CORAL keeps the source in its own git repository, and the bank exposes `/version`.
- **Artifact.** The jar built in the sandbox, stored as `artifacts/<sha>.jar`.
- **Deploy.** Point the bank's current jar at the new artifact, then restart the bank container.
- **Backup (FR-16).** Before deploying, record the running SHA and keep its jar.
- **Rollback.** Point the bank back at the saved jar, restart, then verify (D-04).
- **Deployment records.** Each deployment is stored as a series of append-only events:
  - `BACKUP_SAVED`
  - `DEPLOY_STARTED`
  - `DEPLOY_OK` or `DEPLOY_FAILED`
  - `HEALED`
  - `ROLLBACK_VERIFIED` or `ROLLBACK_UNVERIFIED`

  The class diagram's `Deployment` object is built from these events.
- **Reading the running version.** CORAL always reads the running version from `/version` and never caches it. That way, the scenario runner's reset can use the same jar-switch mechanism without confusing CORAL.

**Update (Prompt 06).** Built as follows. The changes from the proposal are marked *changed*.
- *Changed:* **version** is the release id `src-` plus 12 hex digits of a SHA-256 over the bank's build inputs (`pom.xml`, Maven Wrapper, `src/`), not a git SHA. It is the same id as Prompt 05's source revisions. `bank/release-id.sh` writes it into the image at build time; the validator computes it for each candidate; CORAL computes it in `TargetSource.revisionOf`. A test checks that the script and CORAL agree.
- `/version` (public) returns `{"version", "jarSha256"}`, read at the bank's startup. CORAL reads it whenever it needs the running release and never caches it; diagnoses and patches are made against the running release's source.
- *Changed:* **artifact.** The validator builds the jar before any candidate code runs, prints its release id and checksum, and exports the source and jar; CORAL checks both against the printed values and keeps the jar as `data/work/releases/<sha256>.jar` and the source as `data/work/revisions/<release id>`. The `release` table links release id, jar checksum, patch, base release and validation run.
- *Changed:* **deploy.** CORAL stops the container labelled `coral.target=bank`, copies the jar and release id in with `docker cp`, and starts it. The database is the separate `bank-db` service and volume. Recreating the container returns it to the image's release.
- **Backup.** CORAL reads `/version`, keeps the running jar (checked against `jarSha256`) and records `BACKUP_SAVED` before `DEPLOY_STARTED`.

**Label:** Team assumption.

### D-12 · Risk rules and the Low-risk skip

**Source**
- FR-13 and FR-22 (p.2)
- The note in Figure 4 (p.9)

**Gap**
- v14 does not define a "money class".
- Read literally, FR-22 would let a Low-risk patch enter Awaiting Approval, because that is the "next status". FR-15 says Low-risk patches deploy automatically.

**Proposal**
- **Money class.** A changed file whose class name contains Account, Balance, Transfer or Payment, ignoring case. The list lives in `coral.yml`.
- **"Multiple files".** More than one changed file.
- **Order of checks.** High first, then Medium, then Low.
- **Enforcement.** `canMoveTo` allows two transitions only under these conditions:
  - Validating → Deploying only for Low risk;
  - Validating → Awaiting Approval only for Medium or High risk.

**Label:** Team assumption.

### D-13 · Gemini input and output, and protected files

**Source.** FR-06, FR-08, FR-09 and FR-10 (p.1).

**Gap**
- v14 does not set a patch format.
- It does not say which source code goes with the root-cause request.
- It does not say what counts as "test and build files".
- It does not say what happens when Gemini's output is unusable.

**Proposal**
- **Root-cause request.**
  - *What CORAL sends:* the evidence, plus the source of the bank classes named in the stack trace (at most 5 files).
  - *What Gemini returns:* JSON `{class, method, cause, evidence}`, using Gemini's structured JSON output.
  - *Check:* the named class must exist in the bank source.
- **Patch request.**
  - *What CORAL sends:* the evidence, the root cause and the faulty class's source (FR-08).
  - *What Gemini returns:* JSON `{files:[{path, content}]}` containing whole replacement files, which are more reliable from an LLM than diffs.
  - *Then:* CORAL commits the files in the sandbox copy to get the diff and the list of changed files.
- **Allowed paths.** Only `bank/src/main/java/**/*.java`. Any other path rejects the patch as "protected file changed". That includes:
  - `src/test/**`
  - `pom.xml`
  - `mvnw` and `.mvn/**`
  - the `Dockerfile`
  - resources
  - the catalogue
- **Unusable output.** Each of the following counts as a failed attempt, with a note explaining why:
  - invalid JSON;
  - a class that does not exist;
  - an empty patch;
  - an HTTP or quota error.

**Update (Prompt 05).** Built as follows. The changes from the proposal above are marked *changed*.
- **Root-cause request.** *Changed:* CORAL sends excerpts rather than whole files: the bank classes in the stack trace, from 25 lines before the first cited frame to 25 after the last, with line numbers. That is at most 5 files.
- **Root-cause answer.** JSON with:
  - `faultyClass` and `faultyMethod`;
  - `cause`;
  - `logQuote` and `stackFrame`;
  - `sourceFile`, `sourceStartLine` and `sourceEndLine`.
- **Checks on the diagnosis.** CORAL accepts it only if all of these hold:
  - the class's file exists in the revision, and the method appears in it;
  - the cited file and lines exist;
  - the log quote or the stack frame appears verbatim in the evidence (whitespace is ignored).
  Only verified quotes are saved.
- **Patch answer.** *Changed:* JSON `{summary, diff}` with a unified diff, as the Prompt 05 brief asks, instead of whole replacement files.
  - CORAL reads the paths from the diff headers and rejects any path outside `src/main/java/**.java` before starting a validator.
  - Inside the validator, the harness's own `ApplyPatch.java` applies the diff. Each hunk's old lines are matched by text, so wrong line numbers in model output still apply.
  - The harness then re-checks every file by SHA-256 against the clean copy. Any change outside the allowed paths is "protected file changed".
  - The diff is stored as the patch.
- **Retries.** The next patch request includes the previous diff, the verdict and the relevant output: compiler errors, or the failing regression tests.
  - The catalogue test is never shown, and neither is its name: Gemini only learns that "the hidden reproduction test still fails with" a given exception type (D-01).

**Label:** Team assumption.

### D-14 · Sandbox isolation and the 8 GB memory budget

**Source**
- FR-09 (p.1)
- NFR-05 (p.4)
- CON-02 and CON-06 (p.5)

**Gap.** v14 does not say how to isolate the sandbox or how the system fits in 8 GB.

**Proposal**
- **The sandbox run.** Each baseline and validation runs in `docker run --rm --network none --memory 1536m` on a fresh copy of the source.
  - No bank volume and no database credentials are mounted.
  - Maven runs offline (`mvn -o`) using a dependency cache built into the sandbox image. The image build runs the bank's build once to fill that cache.
- **How CORAL controls Docker.** Through the mounted Docker socket, which it uses to start sandboxes and restart the bank. This gives CORAL full control of the laptop's Docker. That is acceptable for a single-laptop demo with synthetic data, and the README will say so.
- **One sandbox at a time.** There is only one repair worker.
- **Estimated peak memory.** We will measure it in week 1.

  | Component | Estimate |
  |---|---|
  | Docker VM | capped at 4 GB |
  | Bank JVM | about 400 MB |
  | CORAL JVM | about 550 MB |
  | Sandbox Maven | up to 1.5 GB |
  | Mailpit | about 30 MB |
  | **Total peak** | **about 2.5 GB** |

  That leaves about 4 GB for macOS, a browser and an editor. Gemini runs in the cloud rather than as a local model, which is why 8 GB is enough.
- **Images.** Use images published for both amd64 and arm64, so any team laptop works.
- **Licensing.** Check Docker Desktop's current licence terms for student use. Colima is an open-source fallback.

**Label:** Team assumption.

### D-15 · Gemini account, model and quota

**Source.** CON-01, CON-03 and CON-06 (p.5).

**Gap.** v14 does not name a model, a key owner, free-tier limits or data-use terms.

**Proposal**
- **API key.** One free-tier key from Google AI Studio, held by a team account. It is stored in `.env`, which is never committed.
- **Model.** The model name goes in `coral.yml`, so it can change without code edits. At the start of implementation, pick a current Flash-class model and confirm its free-tier rate limits.
- **Retries.** Retries use back-off and stay inside the stage time limit.
- **Data use.** Google's terms may let it use free-tier prompts; check the current terms. This is acceptable only because every prompt contains synthetic code and data.
- **Fake client.** The fake Gemini client (H1) lets tests and rehearsals run without using quota.

**Label:** Needs team decision. Who owns the key, and which model?

### D-16 · Operator accounts and email

**Source**
- FR-26 and FR-27 (p.3)
- NFR-03 and NFR-04 (p.4)
- CON-06 (p.5)
- Figure 5 (p.10)

**Gap**
- v14 does not say how operator accounts are created.
- It does not say who "the operator" is when sending email.
- It does not name a mail service.

**Proposal**
- **No registration page.** v14 does not require one.
- **Creating accounts.** On first start, CORAL seeds operator accounts from `.env`: username, email and initial password.
- **Passwords.** Stored as BCrypt hashes. BCrypt keeps the salt inside the hash, so the separate `salt` field in Figure 8 stays empty or is dropped.
- **Who gets alerts.** Every operator account receives every alert.
- **Mail service.** For the demo, mail goes to Mailpit, which is free, runs in Docker and has a web inbox. Real SMTP is a configuration switch.
- **Access.** Only the login page and its static files work without a session. Everything else needs one, including the approve and reject endpoints.

**Update (Prompt 06).** `CORAL_FIRST_OPERATOR_EMAIL` sets the first operator's address at every start. Alerts are written in the same transaction as the status change, one per operator and status change (a unique key), and sent by a separate loop that records the result, so a repeated request or a restart does not send one twice. Mailpit runs in Compose (web inbox on port 8025).

**Label:** Team assumption.

### D-17 · Configuration values

**Source**
- FR-29 (p.3)
- Figure 8 (p.13)

**Gap**
- v14 names the four required settings but gives no values.
- It does not say whether extra keys are allowed.

**Proposal**
- **File.** `coral.yml`, read at startup. A change needs a restart.
- **Required settings and demo defaults.**

  | Setting | Demo default |
  |---|---|
  | `healthCheckInterval` | 10 s |
  | `attemptLimit` | 3 |
  | `stageTimeLimit` | 5 min |
  | `observationPeriod` | 2 min |

- **Extra keys.** v14 does not forbid them.
  - `gemini.model`
  - `risk.moneyClassNames`
  - `sandbox.allowedPaths`
  - `rollback.verifyChecks` (default 3)
  - mail settings
  - demo flags `failNextDeploy` and `failNextRestore`, off by default

**Label**
- The set of keys: Team assumption.
- The final demo values, after timing the laptop: **Needs team decision**.

### D-18 · Scope differences between the idea document and v14, and evaluation ground truth

**Source**
- CORAL-IDEA §1.1–1.4 and objectives 1, 6, 9 and 10
- v14 as a whole

**Gap**
- The idea document mentions performance issues, configuration errors, security vulnerabilities and gradual deployment. v14 does not require any of these.
- The "localization accuracy" metric needs ground truth, which v14 does not define.

**Proposal**
- **v14 governs.**
- **In scope.** Faults that show up as logged errors or unhandled exceptions in the synthetic Banking System.
- **"Controlled deployment".** This means one deployment at a time, then observation, then rollback if needed. There is no canary deployment.
- **Ground truth.** The expected class and method for each scenario go in `scenarios/ground-truth.yml`. This file is never sent to Gemini and is not part of the catalogue.

**Update (Prompt 06).** *Changed:* the demo flags are one-shot files rather than `coral.yml` keys, so a scenario needs no restart: `data/demo/fail-next-deploy` and `data/demo/fail-next-restore` in CORAL's volume (`scripts/release-check.py flag …`). Each is removed when used and recorded as `DEMO_FLAG_USED`. New keys: `coral.risk.money-class-names`, `coral.deployment.*` (bank label, `verify-checks`, poll interval) and `coral.notifications.*` (link base URL, sender). `coral.repair.model` is `gemini` by default; `scripted` uses the reproducible test patches in `scenarios/test-patches` for deterministic release checks.

**Label:** Team assumption.

### D-19 · Technology stack

**Source**
- NFR-05 and NFR-06 (p.4)
- CON-02 to CON-06 (p.5)
- Figure 8 (p.13), whose types are written in Java style

**Gap.** v14 does not name a language, framework or database.

**Proposal.** Use one language throughout.

| Part | Choice |
|---|---|
| Language and framework | Java (current LTS) with Spring Boot, for both the bank and CORAL |
| Build and tests | Maven and JUnit 5 |
| Dashboard | Thymeleaf, rendered on the server, so there is no separate frontend |
| Login | Spring Security: form login, sessions and BCrypt |
| CORAL records | SQLite through JdbcTemplate. `BEFORE UPDATE` and `BEFORE DELETE` triggers that `RAISE(ABORT)` keep records append-only. |
| Bank data | H2 in memory, with synthetic data |
| Gemini | Plain HTTPS calls behind a `GeminiClient` interface, plus a fake for tests |
| Email | Mailpit |
| Packaging | Docker Compose |

- **NFR-06 modules.** `detection`, `repair`, `sandbox` and `deployment` are separate packages or Maven modules. An ArchUnit test keeps them apart.
- **Alternative.** Python for CORAL would mean less code, but three people would then maintain two languages.

**Label:** Needs team decision.

**Update (Prompt 10).** The team made Java a requirement for CORAL's backend (AGENTS.md, README), and CORAL is built as proposed, except that the bank runs on PostgreSQL 16 (Prompt 04) and Gemini is called through the Google Gen AI Java SDK. Treat the stack as decided.

### D-20 · Team roles and the deadline

**Source.** CON-04 and CON-05 (p.5).

**Gap**
- v14 does not split the work among the three members.
- It refers to the department's submission deadline but gives no date.

**Proposal: roles**

| Role | Covers |
|---|---|
| R1 · Target & Detection | Bank, synthetic data, catalogue, scenarios, detection module, evaluation |
| R2 · Repair & Sandbox | Repair module, Gemini client, sandbox module, risk rules, lifecycle model |
| R3 · Deployment & Dashboard | Deployment module, queue and pause, notifications, login, dashboard, Docker Compose |

Each member reviews another member's pull requests, so all three can explain the whole system.

**Proposal: deadline.** v14 says only "the official graduation-project submission deadline set by the department". No date is given, so it stays **OPEN**.

**Label:** Needs team decision. Name a person for each of R1–R3, and confirm the date with the department.

### D-21 · The bank's regression suite needs a database inside the validator

**Source**
- FR-07 and FR-09 (p.1)
- D-01 and D-14

**Gap**
- The bank's main regression test (`AdminWebTest`) runs the whole app against PostgreSQL. Without a database it is skipped.
- D-14 gives the sandbox no network and no database credentials. A baseline there would quietly skip the main test.

**Proposal (as built in Prompt 05)**
- The validator image is based on `postgres:16`, the bank's database version, and adds a JDK 21, Maven and the bank's dependencies.
- Each run starts PostgreSQL inside the same container, on 127.0.0.1 only, then runs the suite. The validator therefore keeps `--network none` and needs no second container or network.
- The database lives and dies with the container. It uses `trust` authentication on loopback only, so no password exists to leak.
- Memory: included in the validator's 1536 MB limit.
- A baseline fails if any suite test was skipped, so a missing database can never pass silently.
- [`scripts/baseline-check.sh`](../scripts/baseline-check.sh) still runs the same check on the host with a throwaway container.

**Label:** Team assumption (built in Prompt 05). R2 may still object at the next meeting.

### D-22 · How long saved release jars are kept

**Source**
- FR-16 and FR-20 (p.2): the saved version must be restorable.
- CON-02 (p.5): one 8 GB laptop, so disk and memory are limited.

**Gap**
- CORAL keeps every backup jar and every validated jar as `data/work/releases/<jar sha256>.jar` (about 29 MB each) and the matching source in `data/work/revisions/`. Nothing removes them, so the `coral-data` volume grows with every cycle that reaches validation.

**Proposal**
- Keep, always: the jar of the release the bank runs now; the validated jar of every queued or approved patch; and the backup of every cycle that is not final (a rollback may need it).
- Of the rest, keep the newest 20 jars, and delete older ones only with a command an operator runs (`scripts/prune-releases`, not built), never automatically.
- Record each deletion in the audit log.

**Status (Prompt 10).** Not decided. CORAL deletes nothing, which satisfies the first rule. Measured growth: 2 jars per deployed cycle and 1 per validated, undeployed candidate, about 29 MB each.

**Label:** Needs team decision.
