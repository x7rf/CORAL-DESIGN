# Graduation walkthroughs

Two walkthroughs for the demonstration, each run on 28 Nov 2026 from a **clean clone of `main` (commit `0788a91`) with fresh volumes**, set up as the README says. Times are AST (UTC+3), as the pages show them. The repair model was `scripted` because Gemini cannot be reached from the machine used (see [evaluation.md](evaluation.md#live-gemini-check-36)); with Gemini the same steps apply and the patch labels read "Written by Gemini".

Setup for both (README, *Start CORAL* and *First sign-in*):

```bash
git clone https://github.com/x7rf/CORAL-DESIGN coral-release && cd coral-release
cp .env.example .env            # fill in the private values; CORAL_REPAIR_MODEL=scripted without a Gemini key
docker compose up -d --build    # this machine also needed a local proxy override for the build (traceability check 97)
```

The first operator `release.check` was created at the first start; the bank started on its tagged faulty release `src-d058725e7fc7`.

## 1. From detection to Healed, with a review (scenario S2)

**Do**

```bash
scripts/trigger-fault.sh s2     # a transfer fee of SAR 100.00 fails in the bank
```

Then, signed in at http://localhost:8080: the Overview shows the patch under **Waiting for your decision**. Open it, read the four answers, the risk and the diff, and press **Approve and queue patch 1**.

**Observed: cycle #1**

| Time | Status | What happened |
|---|---|---|
| 13:18:58 | – | The bank logged `java.lang.ArithmeticException: Non-terminating decimal expansion` in `TransferService.fee` |
| 13:18:59 | Detected | Matched `TRANSFER_FEE_DIVISION`, 0.8 s after the log entry |
| 13:18:59 | Localized | Root cause `bank.admin.TransferService.fee`, lines 14–17, checked against the evidence and the source of `src-d058725e7fc7` |
| 13:19:15 | Repairing | Baseline: build succeeded; regression suite 6 passed; `TransferFeeDivisionTest` failed as expected |
| 13:19:15 | Validating | Patch 1: `.divide(THREE, 2, RoundingMode.HALF_EVEN)`, one file, +2 −1 |
| 13:19:37 | Awaiting Approval | Candidate passed (6/6 and the targeted test); **High: changed class TransferService matches the money rule 'Transfer'**; email "CORAL cycle #1 is awaiting approval" |
| 13:19:41 | Deploying | Approved by `release.check` on the page; `BACKUP_SAVED src-d058725e7fc7` (jar `cc52844a…`), then `DEPLOY_STARTED src-d34d041efc3b` (jar `f6af625c…`, validation run #2) |
| 13:19:47 | Observing | `src-d34d041efc3b` answered healthy |
| 13:21:47 | **Healed** | "Observed for 2m: 12 healthy checks, no recurrence"; `/version` = `src-d34d041efc3b` with jar `f6af625c…` |

Detection to Healed: 2 min 49 s, of which 4 s waiting for the approval. Screenshots: [`walk1-overview-waiting.png`](screenshots/prompt-10/walk1-overview-waiting.png), [`walk1-review.png`](screenshots/prompt-10/walk1-review.png), [`walk1-review-diff.png`](screenshots/prompt-10/walk1-review-diff.png), [`walk1-healed-release.png`](screenshots/prompt-10/walk1-healed-release.png).

**Persistence.** `docker compose restart`: the cycle, the operator and the repaired bank (`src-d34d041efc3b`) were all still there, and sign-in worked. `docker compose down` then `up -d` (no `-v`): the cycle history and the bank's data (3 customers, 3 accounts, 8 postings) were intact and no second operator was created, but the recreated bank container ran the image's release `src-d058725e7fc7` again, as D-11 describes; the [runbook](runbook.md) warns about this.

## 2. A verified rollback (scenario S6)

**Do**

```bash
scenarios/run.py --only S6      # resets the bank, sends S1, and turns on the bank's demo health switch during observation
```

By hand, the same is: `scripts/release-check.py reset-bank`, `scripts/trigger-fault.sh s1`, wait for Observing on the cycle page, then `scripts/release-check.py unhealthy`.

**Observed: cycle #2**

| Time | Status | What happened |
|---|---|---|
| 13:22:48 | Detected | `STATEMENT_MONTH_ROLLOVER` from the December statement |
| 13:22:54 | Localized | `bank.admin.StatementService.periodEnd` |
| 13:23:11 | Repairing → Validating | Baseline passed; `StatementMonthRolloverTest` failed as expected |
| 13:23:33 | Deploying | **Low** risk, so no approval; `BACKUP_SAVED src-d058725e7fc7` (jar `cc52844a…`, already kept), `DEPLOY_STARTED src-2660ace0584f` (jar `817cd1e6…`) |
| 13:23:39 | Observing | `src-2660ace0584f` answered healthy |
| 13:23:54 | Observing | The demo switch made `/health` answer 503; CORAL recorded `ROLLBACK_STARTED src-d058725e7fc7` at once |
| 13:24:24 | **Rolled Back** | `ROLLBACK_VERIFIED`: "/version is src-d058725e7fc7 and the last 3 health checks passed"; email "CORAL cycle #2 was rolled back" |

Afterwards `/version` reported `src-d058725e7fc7` with jar `cc52844a344e…`, the jar CORAL had saved before deploying, and `/health` was UP: **the saved release was restored**. Screenshots: [`walk2-rolled-back.png`](screenshots/prompt-10/walk2-rolled-back.png), [`walk2-release.png`](screenshots/prompt-10/walk2-release.png), and the list [`clean-cycles-list.png`](screenshots/prompt-10/clean-cycles-list.png).

## For the demonstration

- Allow about 3 minutes per healed cycle (2 of them are the observation period) and 1.5 minutes per rollback.
- Use `docker compose stop` and `start` between rehearsals, not `down`, if the bank should keep its repaired release.
- To show the unverified rollback as well: `scripts/release-check.py flag fail-next-deploy`, `flag fail-next-restore`, then `scripts/trigger-fault.sh s1`; afterwards follow the runbook's *Rollback not verified* steps.
