# CORAL evaluation

This guide reproduces CORAL's evaluation and records the results. The six metrics and the scenario sequence come from [requirements.md §6](requirements.md#6-demo-scenarios-and-evaluation); the ground truth is [`scenarios/ground-truth.csv`](../scenarios/ground-truth.csv), which CORAL never sees (D-18).

**Read the results with these limits in mind.**
- **Scripted, not Gemini.** The recorded run used the reproducible test patches (`CORAL_REPAIR_MODEL=scripted`): every diagnosis and patch was canned. Localization accuracy and patch success therefore measure CORAL's checks and validator on known-good answers, not Gemini's ability. The live Gemini run (traceability check 36) is still to do; see [Live Gemini](#live-gemini-check-36).
- **Induced rollbacks.** S6, S7 and S7b break the release on purpose, and S7b also breaks the restore on purpose. Every rollback in the sample was induced, so the regression and rollback rates describe the rollback machinery, not patch quality.
- **Small sample.** 16 cycles: the 8-scenario sequence, twice.
- **Not the demo laptop.** The run used an 8 GB, 2-vCPU Linux cloud VM. The team's laptop measurements (CON-02, D-17) are still to do.

## Reproduce it

Run it on an isolated Compose project, so its cycles do not mix with your own stack's. Only one CORAL stack can run per Docker host.

```bash
docker compose down                                    # stop your own stack; without -v its data stays
export COMPOSE_PROJECT_NAME=coral-eval CORAL_REPAIR_MODEL=scripted
docker compose up -d --build                           # fresh volumes for the project coral-eval
scenarios/run.py --repeat 2                            # about 30 minutes; prints scenarios/results/<UTC time>
scenarios/evaluate.py scenarios/results/<UTC time>     # writes metrics.md, metrics.json, cycles.csv there
docker compose down -v                                 # remove the evaluation stack and its volumes
```

`scenarios/run.py` follows requirements §6: before each scenario except S4 it resets the bank to the tagged faulty release; it sends the scenario's request (S4 writes one matching log line instead, marked `scenario-runner-S4`); it repeats the request every 20 s while a cycle is Observing; it approves S2 and S3 and rejects S5 as the first operator, at once; it turns on the demo health switch during S6's observation and sets the demo flags for S7 and S7b; after S7b it starts the bank by hand and resumes deployment, which is what an operator must do after an unverified rollback. It samples `docker stats` throughout. `scenarios/evaluate.py` reads CORAL's records from a copy of its database and checks them as well as computing the metrics.

## Results: scripted run, 28 Nov 2026

Folder [`scenarios/results/20261128T093943Z`](../scenarios/results/20261128T093943Z/): `runs.csv`, `cycles.csv`, `metrics.md`, `metrics.json`, `memory.csv`. Sequence S1 → S4 → S2 → S3 → S5 → S6 → S7 → S7b, run twice, 09:39–10:09 UTC. **All 16 cycles ended as the ground truth expects.**

| Metric | Definition | Result | Sample and boundaries |
|---|---|---|---|
| Detection rate | Cycles opened ÷ faults triggered | **16/16 (100 %)** | One trigger per scenario run; S4's trigger is an injected log line. Detection time, bank log timestamp → Detected: median 0.49 s, max 0.89 s (n = 16), against a limit of one 10 s interval (NFR-02). |
| Localization accuracy | Root cause matching ground truth ÷ cycles with a root cause | **16/16 (100 %)** | Class and method. *Scripted*: canned answers, checked by CORAL against the evidence and source. |
| Patch success rate | Cycles with an accepted patch ÷ cycles that passed the baseline | **14/14 (100 %)** | The two S4 cycles failed the baseline on purpose (targeted test passes) and are excluded. *Scripted* patches, real validator. |
| Regression rate | Deployments rolled back ÷ deployments | **6/12 (50 %)**; **0/6 (0 %)** without induced rollbacks | All 6 rollbacks were induced (S6, S7, S7b ×2). No deployment was rolled back for any other reason. |
| Recovery time | First evidence → Healed | **median 176 s** (min 166, max 190; n = 6) | S1, S2 and S3 ×2. Includes the 2 min observation period, and for S2 and S3 an approval that the runner gave at once; a human reviewer adds their own time. Unresolved and Rolled Back cycles have no recovery time. |
| Rollback success rate | Verified rollbacks ÷ all rollbacks | **4/6 (67 %)** | All induced. The 2 unverified rollbacks are S7b, where the restore was made to fail on purpose; both were flagged, paused deployment and sent "ACTION NEEDED". Without S7b: 4/4. |

**Unresolved runs.** #2 and #10 (S4: "Baseline failed: … StatementMonthRolloverTest: passed, so the fault is not reproduced", **0 patch requests**), #5 and #13 (S5: rejected by `ops.check` with the runner's reason). No cycle ended Unresolved unexpectedly.

| Run | Scenario | Cycle | Problem type | Risk | Decision | Deployments | Rollbacks (verified) | Final status | Detection | Recovery |
|---|---|---|---|---|---|---|---|---|---|---|
| 1 | S1 | #1 | STATEMENT_MONTH_ROLLOVER | Low | – | 1 | 0 | Healed | 0.52 s | 166 s |
| 1 | S4 | #2 | STATEMENT_MONTH_ROLLOVER | – | – | 0 | 0 | Unresolved | 0.60 s | – |
| 1 | S2 | #3 | TRANSFER_FEE_DIVISION | High | approved | 1 | 0 | Healed | 0.36 s | 175 s |
| 1 | S3 | #4 | UNMATCHED | High | approved | 1 | 0 | Healed | 0.34 s | 181 s |
| 1 | S5 | #5 | TRANSFER_FEE_DIVISION | High | rejected | 0 | 0 | Unresolved | 0.56 s | – |
| 1 | S6 | #6 | STATEMENT_MONTH_ROLLOVER | Low | – | 1 | 1 (1) | Rolled Back | 0.34 s | – |
| 1 | S7 | #7 | STATEMENT_MONTH_ROLLOVER | Low | – | 1 | 1 (1) | Rolled Back | 0.80 s | – |
| 1 | S7b | #8 | STATEMENT_MONTH_ROLLOVER | Low | – | 1 | 1 (0) | Rolled Back, not verified | 0.89 s | – |
| 2 | S1 | #9 | STATEMENT_MONTH_ROLLOVER | Low | – | 1 | 0 | Healed | 0.19 s | 166 s |
| 2 | S4 | #10 | STATEMENT_MONTH_ROLLOVER | – | – | 0 | 0 | Unresolved | 0.53 s | – |
| 2 | S2 | #11 | TRANSFER_FEE_DIVISION | High | approved | 1 | 0 | Healed | 0.26 s | 176 s |
| 2 | S3 | #12 | UNMATCHED | High | approved | 1 | 0 | Healed | 0.46 s | 190 s |
| 2 | S5 | #13 | TRANSFER_FEE_DIVISION | High | rejected | 0 | 0 | Unresolved | 0.27 s | – |
| 2 | S6 | #14 | STATEMENT_MONTH_ROLLOVER | Low | – | 1 | 1 (1) | Rolled Back | 0.05 s | – |
| 2 | S7 | #15 | STATEMENT_MONTH_ROLLOVER | Low | – | 1 | 1 (1) | Rolled Back | 0.70 s | – |
| 2 | S7b | #16 | STATEMENT_MONTH_ROLLOVER | Low | – | 1 | 1 (0) | Rolled Back, not verified | 0.71 s | – |

**Record checks on the same run** (`scenarios/evaluate.py`):
- 102 status changes, all among the 18 legal transitions (FR-21, FR-22); every change made by `system` or an existing operator (FR-23).
- 16 changes into Awaiting Approval, Unresolved or Rolled Back, 16 Mailpit messages and 16 notification rows sent once each (FR-26).
- All 16 cycles on the Repair Cycles page (FR-24).
- Five attempted updates and deletes on patch, deployment, review, status and validation records were refused by the database's append-only triggers, on a copy (NFR-07).
- S3 duplicate check, both runs: sending the fault again while its cycle awaited approval added one evidence entry to the same cycle and opened no new one (FR-04).
- No container was OOM-killed or restarted.

## Environment and configuration

| Item | Value |
|---|---|
| Machine | Cloud VM, Intel Xeon @ 2.30 GHz, **2 vCPUs, 8 GB RAM** (8,023 MiB), Linux 6.18, Ubuntu 24.04.5. **Not the team's demo laptop.** |
| Docker | Engine 29.9.3, Compose 5.7.1; Docker had the whole VM (not limited to 4 GB as CON-02's check asks) |
| Java | Temurin 21.0.13.1 in the `coral`, `bank` and validator images |
| Repair model | `scripted test patches (not Gemini)`; Gemini model configured for live runs: `gemini-3.8-flash` (not reached) |
| Settings | `config/coral.yml`: health-check interval 10 s, attempt limit 3, stage time limit 5 min, observation period 2 min, log poll 1 s; validator 1.5 GB, 2 CPUs, 512 processes |
| Bank releases | Tagged faulty release `src-d058725e7fc7` (Prompt 09 added the S2 fault, so it is no longer `src-208bb297cbfa`) |
| Peak memory | `docker stats` every 2–5 s, 434 samples: **1,267 MiB for the whole stack, reached while a validator ran**. Per container peak: `coral` 601 MiB (limit 768 MiB), validator 493 MiB (limit 1.5 GB), `bank` 177 MiB, `bank-db` 55 MiB, `mailpit` 8 MiB. |
| Saved releases | 15 jars, 423 MB, after 16 cycles (one per validated patch, plus the backup of the faulty release) |

**Separate settings check (FR-29).** With `config/coral.yml` set to 5 s, 2 attempts, 60 s and 30 s on the same stack, CORAL logged `Settings: health-check-interval=5s, attempt-limit=2, stage-time-limit=1m, observation-period=30s`; an S1 cycle (#17) had health checks exactly 5.0 s apart (15 checks) and healed 30.1 s after its observation window opened. The file was then restored. The attempt-limit and stage-time-limit effects are covered by `RepairStagesTest` and `RepairWorkerTest` (traceability checks 28, 34 and 39).

## Live Gemini (check 36)

**Not run.** On 28 Nov 2026 this workspace still could not reach Gemini: its network policy answered `403 request blocked: no rule allows host "generativelanguage.googleapis.com"`, its `.env` holds no key, and this session has no access to the Mac where the key is configured. No live diagnosis or patch exists yet, so the Gemini columns of the metrics are empty rather than estimated.

Smallest action to finish it, on the configured Mac (about 10 minutes):

```bash
docker compose down                                   # keeps the team's data
export COMPOSE_PROJECT_NAME=coral-gemini              # isolated project; CORAL_REPAIR_MODEL left unset = gemini
scripts/set-gemini-key.sh --check-only                # key and model reach the coral container
docker compose up -d --build
scripts/trigger-fault.sh s1
scripts/release-check.py latest                       # the cycle id
scripts/release-check.py wait <id> HEALED UNRESOLVED ROLLED_BACK
scripts/release-check.py cycle <id> > gemini-check-36.txt
```

`gemini-check-36.txt` then holds what the check needs: the model (from the diagnosis), the cycle id, the diagnosis, the submitted diff, the baseline result, the candidate's test result and the final status. Record it in traceability check 36 whatever the outcome; quota or provider errors count as a result. Then `scenarios/run.py --only S1,S2,S3` on the same project gives Gemini's localization and patch success on the three faults.

## What would change the numbers

- **Gemini** may misplace a root cause or need several attempts; localization accuracy and patch success are where live runs will differ.
- **Human approval** adds the reviewer's time to recovery for S2 and S3.
- **A slower laptop** lengthens validation (about 25 s per candidate here) and so recovery; detection should stay well under one interval.
