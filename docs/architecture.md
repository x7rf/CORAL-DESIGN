# CORAL architecture

CORAL watches one application, the synthetic Banking System, and repairs its faults. One JVM runs the operator web app and the background worker; candidate code runs only in short-lived, network-less validator containers. Details and reasons are in [requirements.md](requirements.md) and [decisions.md](decisions.md).

```mermaid
flowchart LR
  subgraph compose["docker compose (one 8 GB laptop)"]
    bank["bank<br/>Spring Boot 3.5, :8000<br/>/health, /version, JSON log"]
    db[("bank-db<br/>PostgreSQL 16")]
    coral["coral<br/>Spring Boot 4.1, :8080<br/>web app + worker, one JVM"]
    sqlite[("coral-data volume<br/>SQLite coral.db, saved releases")]
    mail["mailpit<br/>:8025"]
  end
  val["validator container<br/>per baseline and candidate<br/>no network, no mounts"]
  gemini["Google Gemini API"]
  operator(("operator<br/>browser"))
  bank --- db
  bank -- "bank-logs volume (read-only for CORAL)" --> coral
  coral -- "GET /health, /version" --> bank
  coral -- "docker cp jar, restart (label coral.target=bank)" --> bank
  coral -- "docker create/start" --> val
  coral -- "evidence, source, root cause" --> gemini
  coral --- sqlite
  coral -- "SMTP" --> mail
  operator -- "HTTPS form login, CSRF" --> coral
```

## The path of one fault

| Step | Module (`src/main/java/coral/…`) | What happens | Record |
|---|---|---|---|
| 1. Collect | `detection` | Reads every new line of the bank's JSON log each second; checks `/health` every interval | `evidence`, `health_check` |
| 2. Detect | `detection` | An ERROR with a stack trace that matches a catalogue rule, or matches nothing (Unmatched), opens a cycle unless an unfinished one has the same type and message | `repair_cycle`, `status_change` |
| 3. Diagnose | `repair` | Gemini gets the evidence and the source of the bank classes in the trace; its class, method, quote and line numbers are checked against the evidence and the source | `diagnosis` |
| 4. Baseline | `sandbox` | A validator runs the bank's regression suite (it must pass) and the catalogue's targeted test (it must fail) on the running release | `validation_run`, `baseline_test` |
| 5. Patch | `repair` | Gemini proposes a diff; protected files (tests, build files) may not change | `patch`, `patch_event` |
| 6. Validate | `sandbox` | A fresh validator applies the diff to a copy, builds the jar first, then runs every baseline test and the targeted test | `validation_run`, `release` |
| 7. Risk | `deployment` | Low, Medium or High from the validated diff (D-12); Medium and High wait for an operator | `patch_event` |
| 8. Review | `web`, `lifecycle` | An operator approves or rejects the exact patch shown | `patch_review` |
| 9. Release | `deployment` | One release at a time from a FIFO queue, unless paused: save the running jar, switch the bank, wait for health | `deployment_event`, `work_item` |
| 10. Observe | `deployment` | For the observation period, any failed check or new matching evidence rolls back | `observation_window` |
| 11. Outcome | `deployment`, `notification` | Healed; or Rolled Back, verified by `/version` and 3 healthy checks (else flagged and paused); emails go through Mailpit | `notification` |

Every status change goes through `lifecycle.LifecycleService`, which allows only the 18 legal transitions (FR-22) and records who made each one (FR-23). Patch, review, validation, release and deployment records are append-only: SQLite triggers refuse updates and deletes (NFR-07).

## Modules

| Package | Responsibility | Depends on |
|---|---|---|
| `detection` | Log collection, catalogue, duplicate rule, health monitor | `lifecycle` |
| `repair` | Diagnosis and patch stages, `GeminiClient` (the only AI client), scripted test patches | `detection`, `sandbox`, `lifecycle`, `worker` |
| `sandbox` | Source revisions, the Docker validator, baseline and candidate verdicts | `repair` records, `deployment` releases, `lifecycle` |
| `deployment` | Queue, pause, release manager, the bank's container, rollback | `sandbox`, `repair` records, `notification` |
| `lifecycle`, `worker`, `audit` | Status rules, persistent work items with restart accounting (D-02), audit log | – |
| `notification`, `auth`, `web`, `config` | Alerts, operators, Thymeleaf pages and live status, settings and wiring | the modules above |

`ModuleBoundariesTest` (ArchUnit) enforces the boundaries that matter for NFR-06: only `coral.repair` talks to an AI service or holds the prompts and model; detection depends on no later stage; repair never deploys; nothing but `web` uses `web`.

## Isolation and secrets

- **Validator.** `--network none`, no mounts, a non-root user, memory 1.5 GB, 2 CPUs, 512 processes; the source and diff go in with `docker cp`, the jar and reports come out the same way. The harness builds the jar before any candidate code runs (D-14, D-21).
- **Bank.** CORAL never connects to the bank's database. It reads the log through a read-only volume and switches the jar through Docker.
- **Secrets.** `.env` (ignored by Git) holds the bank's database password, the demo administrator, the first operator and the Gemini key. Only the `coral` container receives the key. Operator passwords are BCrypt hashes.
- **Read-only inputs.** The catalogue, the bank's source and the scripted test patches are mounted read-only into `coral`.

## Configuration

`config/coral.yml` holds the four FR-29 settings (health-check interval 10 s, attempt limit 3, stage time limit 5 min, observation period 2 min) and the rest of D-17. `.env` chooses the repair model: `gemini` (default) or `scripted`, the reproducible answers in `scenarios/test-patches` used when Gemini is unavailable.
