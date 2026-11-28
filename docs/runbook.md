# CORAL operator runbook

For the person on duty. It assumes the stack is installed as in the [README](../README.md). Commands run from the repository root. All data is synthetic.

## Start, check, stop

| Task | Do this | You should see |
|---|---|---|
| Start | `docker compose up -d` | `coral`, `bank`, `bank-db` and `mailpit` running (`docker compose ps`) |
| Check | Open http://localhost:8080 and sign in | Overview: **Target health** "Healthy", a last check a few seconds old |
| Alerts | Open http://localhost:8025 | Mailpit's inbox: one email per cycle that needs a person |
| Pause the stack | `docker compose stop`, later `docker compose start` | Everything stops and resumes as it was, including a repaired bank |
| Stop, keep data | `docker compose down` | Containers removed; CORAL's records, saved releases and the bank's data stay in their volumes. **The bank container goes too, so its next start runs the image's release, without any fix CORAL deployed** (D-11). Seen in Prompt 10: `src-d34d041efc3b` before, `src-d058725e7fc7` after. |
| Stop and erase | `docker compose down -v` | Everything is deleted. Use it only to start over. |

Only one CORAL stack can run on one Docker host: CORAL deploys to the container labelled `coral.target=bank`, and refuses to deploy when it finds two.

## Accounts

- The first operator comes from `.env` at the first start (README, *First sign-in*).
- Add a teammate: `scripts/add-operator.sh <username> [email]`. The password is typed twice at a hidden prompt. Every operator gets every alert (D-16).
- Passwords are stored only as BCrypt hashes. There is no self-registration and no password reset page: add a new account instead.

## Every cycle, at a glance

A cycle goes Detected → Localized → Repairing → Validating → (Awaiting Approval) → Deploying → Observing → Healed. It can end Unresolved or Rolled Back instead. The Overview lists what needs you first.

| You see | It means | Do this |
|---|---|---|
| **Waiting for your decision** | A Medium- or High-risk patch passed validation | Review it (next section) |
| A cycle moving on its own | Low risk, or already approved | Nothing. CORAL deploys, watches for the observation period, and heals or rolls back |
| **Unresolved** | The baseline failed, the attempt limit was reached, a patch was rejected, or an approved patch failed re-validation (D-03) | Read the last status note on Cycle History; fix the bank by hand if the fault is real |
| **Rolled Back** (verified) | The release failed and CORAL restored the saved version, checked by `/version` and 3 healthy checks | Read why on the Release card. The fault is still there; the next occurrence opens a new cycle |
| **Rollback not verified** (red, first on the page) | CORAL could not confirm the saved version is back | Follow [Rollback not verified](#rollback-not-verified) now |

## Review a patch

1. On the Overview, open the cycle under **Waiting for your decision**.
2. Read the four answers at the top: what failed, the proposed change and who wrote it (Gemini, or a scripted test patch), whether the tests passed, and what you need to do.
3. Check the risk and its reason (beside the diff and in the rail). High means the problem is Unmatched or the patch changes a money class (Account, Balance, Transfer, Payment); Medium means several files changed.
4. Read the diff. On a phone, **Wrap lines** turns wrapping off and on; the **Decision required** button jumps to the decision.
5. Decide:
   - **Approve and queue patch n** puts that exact patch in the deployment queue. CORAL deploys it automatically, one release at a time, observes it, and rolls it back automatically if it fails.
   - **Reject with a reason** ends the cycle Unresolved. The reason is recorded with your username and emailed to every operator.
6. If a notice says **This review is out of date**, someone else decided or a new patch arrived. Your buttons are off and your typed reason is kept: press **Reload**.

## Pause and resume deployment

- **Pause deployment** (Overview) stops only *new* deployments. Detection, diagnosis, patching, validation and approvals continue; approved and Low-risk patches wait in the queue as "Queued #n · waiting (paused)". A deployment, observation or rollback already running finishes.
- Pause before maintenance on the bank, or while you investigate something odd.
- **Resume deployment** (Overview, or the banner on any page) deploys the queue oldest first. If the bank's release changed while a patch waited, CORAL re-validates the same diff against it first (D-03).

## Rollback not verified

CORAL pauses deployment by itself and emails "ACTION NEEDED: rollback not verified".

1. Open the cycle. The red banner names the version CORAL expected (`src-…`) and why it could not confirm it.
2. Look at the bank: `docker compose ps bank` and `docker compose logs --tail 50 bank`.
3. If the bank is stopped, start it: `docker compose start bank`. If it will not start on that release, recreate it from its image: `docker compose up -d --force-recreate bank` (the data stays in `bank-db`).
4. Check it: `curl -s http://127.0.0.1:8000/version` and `curl -s http://127.0.0.1:8000/health` (`{"status":"UP"}`). The Overview's health should turn Healthy within one interval.
5. Only then press **Resume deployment**. The banner changes to "Automatic deployment was resumed by <you>".

The rollback stays recorded as not verified: the record is append-only (NFR-07).

## Restarts and recovery

- Restarting CORAL (`docker compose restart coral`) is safe. Work in progress resumes: an interrupted repair stage counts as one failed attempt; an interrupted deployment rolls back; an observation starts its period again; a queued deployment keeps its place (D-02).
- Restarting the bank during observation counts as a failed health check and rolls the release back.
- CORAL's records live in the `coral-data` volume (`/app/data/coral.db`), with the saved releases in `/app/data/work/releases`. Back them up with `docker compose cp coral:/app/data ./coral-backup` while CORAL is stopped.

## Saved releases

Every backup and every deployed release is kept as `data/work/releases/<jar sha256>.jar` (about 29 MB each) with its source in `data/work/revisions/`. CORAL never deletes them, so a rollback always finds the saved version. The retention rule is an open team decision (D-22): never delete the jar of the running release, of a queued patch, or of a backup that a non-final cycle may restore.

## Problems

| Problem | Likely cause | Fix |
|---|---|---|
| Sign-in fails for the first operator | `.env` was changed after the first start; the credentials are read only once | Use the original password, or `docker compose down -v` to start over (erases everything) |
| No cycle appears after a fault | The bank's log is not where CORAL reads it, or the request did not fail | `docker compose logs coral` for "Opened cycle"; `scripts/trigger-fault.sh s1` prints the HTTP status |
| Every validation fails to start | CORAL cannot use the Docker socket | On Linux set `DOCKER_SOCKET_GID` in `.env` (`stat -c %g /var/run/docker.sock`) and `docker compose up -d` |
| "expected one container labelled coral.target=bank, found 2" | Another CORAL stack's bank exists | `docker compose down` in the other checkout or project (keeps its data) |
| Gemini errors or "not configured" | Missing key, wrong model, quota | `scripts/set-gemini-key.sh --check-only`; meanwhile `CORAL_REPAIR_MODEL=scripted` keeps the release path testable |
| Health shows **No recent check** | No result for 3 intervals: CORAL is busy or stopped | `docker compose ps`, `docker compose logs coral` |
