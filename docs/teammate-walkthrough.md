# Teammate walkthrough: review a patch on one page (NFR-01)

NFR-01 asks that an operator can review a risky patch and its test results, then approve or reject it, without leaving the cycle's history page. Automated checks cover the page itself (`ui-tests/`, [traceability](traceability.md) checks 59–61 and 71–80). This walkthrough checks the part only a person can: whether a teammate who did not build the interface finds and understands what they need.

**Status: not yet run.** No teammate took part in the session that prepared it (28 Nov 2026). Record the first run below.

## Before the session (facilitator, 10 minutes)

1. Start a stack. Use the team's stack, or an isolated one: `scripts/ui-tests.sh --no-build -k accessibility` leaves the `coral-uitest` stack running with one cycle awaiting approval.
2. Make sure one High-risk patch is waiting. If none is, run `scripts/trigger-fault.sh s2` (transfer fee) or `s3` (top customers), then wait until the Overview shows "Waiting for your decision" (about 1–2 minutes).
3. Give the teammate an operator account: `scripts/add-operator.sh <their.name>` (the password is typed at a hidden prompt).
4. Open http://127.0.0.1:8080 on the laptop, signed out. Have a phone or a narrow window ready for task 5.

## Rules

- Read each task aloud once. Do not point at the screen or explain the interface.
- Ask the teammate to think aloud. Note where they look first, where they hesitate, and anything they say.
- Stop a task after 3 minutes and record it as not completed.

## Tasks

| # | Say this | Done when |
|---|---|---|
| 1 | "Sign in and find the patch that is waiting for your decision." | The cycle's history page is open. |
| 2 | "Tell me how risky this patch is, and why." | They name the risk level and its reason (for example "High: the fault is Unmatched…" or "changed class TransferService matches the money rule"). |
| 3 | "Which tests passed? Was anything not tested?" | They name the regression suite result and the targeted test (passed, or "not applicable" for Unmatched). |
| 4 | "Who wrote this patch, and what does it change?" | They say Gemini or "scripted test patch", and describe the diff in a sentence. |
| 5 | "Decide: approve it or reject it. If you reject, give a reason." | A decision record shows their username. |
| 6 | "What happens to the patch now?" | They say it is queued for automatic deployment (or waits, if deployment is paused), or that the cycle is Unresolved after a rejection. |

## Record

| Date | Teammate | Device and browser | Cycle | Task results (✓ / ✗, seconds) | Observations and quotes | Changes made afterwards |
|---|---|---|---|---|---|---|
| | | | | 1: 2: 3: 4: 5: 6: | | |

Copy the result into the NFR-01 row of [traceability.md](traceability.md).
