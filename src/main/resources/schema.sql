-- CORAL database schema (SQLite). Runs at every start; every statement is idempotent.
-- Statements are separated by a line containing only @@ because trigger bodies contain semicolons.
-- Times are ISO-8601 UTC text. Records marked APPEND-ONLY reject UPDATE and DELETE in the database itself.

PRAGMA journal_mode = WAL
@@

CREATE TABLE IF NOT EXISTS operator (
    id            INTEGER PRIMARY KEY,
    username      TEXT NOT NULL UNIQUE COLLATE NOCASE,
    password_hash TEXT NOT NULL,          -- BCrypt: salted, salt stored inside the hash
    created_at    TEXT NOT NULL
)
@@

-- Official cycle status lives here and only changes through LifecycleService.
CREATE TABLE IF NOT EXISTS repair_cycle (
    id              INTEGER PRIMARY KEY,
    problem_type    TEXT NOT NULL,        -- catalogue name, or UNMATCHED
    title           TEXT NOT NULL,
    error_message   TEXT NOT NULL,
    dedup_key       TEXT NOT NULL,
    status          TEXT NOT NULL CHECK (status IN ('DETECTED','LOCALIZED','REPAIRING','VALIDATING','AWAITING_APPROVAL',
                                                    'DEPLOYING','OBSERVING','HEALED','UNRESOLVED','ROLLED_BACK')),
    risk_level      TEXT CHECK (risk_level IN ('LOW','MEDIUM','HIGH')),
    failed_attempts INTEGER NOT NULL DEFAULT 0 CHECK (failed_attempts >= 0),
    created_at      TEXT NOT NULL,
    updated_at      TEXT NOT NULL,
    version         INTEGER NOT NULL DEFAULT 0
)
@@

-- FR-04: at most one unfinished cycle per problem type and error message.
CREATE UNIQUE INDEX IF NOT EXISTS one_unfinished_cycle_per_problem
    ON repair_cycle (dedup_key) WHERE status NOT IN ('HEALED','UNRESOLVED','ROLLED_BACK')
@@

CREATE TRIGGER IF NOT EXISTS repair_cycle_no_delete BEFORE DELETE ON repair_cycle
BEGIN
    SELECT RAISE(ABORT, 'repair cycles are never deleted');
END
@@

-- Safety net under LifecycleService: a final status (FR-21) is never changed, even by hand-written SQL.
CREATE TRIGGER IF NOT EXISTS repair_cycle_final_is_final BEFORE UPDATE ON repair_cycle
WHEN OLD.status IN ('HEALED','UNRESOLVED','ROLLED_BACK')
BEGIN
    SELECT RAISE(ABORT, 'a repair cycle with a final status cannot change');
END
@@

-- APPEND-ONLY. FR-23: one row per status change, with time and actor ('system' or a username).
CREATE TABLE IF NOT EXISTS status_change (
    id          INTEGER PRIMARY KEY,
    cycle_id    INTEGER NOT NULL REFERENCES repair_cycle (id),
    from_status TEXT,                     -- NULL when the cycle is opened
    to_status   TEXT NOT NULL,
    changed_by  TEXT NOT NULL CHECK (length(trim(changed_by)) > 0),
    changed_at  TEXT NOT NULL,
    note        TEXT
)
@@

-- APPEND-ONLY. Everything else an operator or the system does (approvals, pause, recovery, sign-up of operators).
CREATE TABLE IF NOT EXISTS audit_event (
    id          INTEGER PRIMARY KEY,
    cycle_id    INTEGER REFERENCES repair_cycle (id),
    actor       TEXT NOT NULL CHECK (length(trim(actor)) > 0),
    action      TEXT NOT NULL,
    detail      TEXT,
    occurred_at TEXT NOT NULL
)
@@

-- APPEND-ONLY (NFR-07). One row per patch attempt; later outcomes go to patch_event.
CREATE TABLE IF NOT EXISTS patch (
    id            INTEGER PRIMARY KEY,
    cycle_id      INTEGER NOT NULL REFERENCES repair_cycle (id),
    attempt_no    INTEGER NOT NULL CHECK (attempt_no >= 1),
    base_version  TEXT NOT NULL,          -- release the patch was generated and validated against (D-03)
    changed_files TEXT NOT NULL,          -- newline-separated paths
    diff          TEXT NOT NULL,
    summary       TEXT,
    created_at    TEXT NOT NULL,
    UNIQUE (cycle_id, attempt_no)
)
@@

-- APPEND-ONLY. Validation results and other outcomes for a saved patch.
CREATE TABLE IF NOT EXISTS patch_event (
    id          INTEGER PRIMARY KEY,
    patch_id    INTEGER NOT NULL REFERENCES patch (id),
    kind        TEXT NOT NULL,
    detail      TEXT,
    occurred_at TEXT NOT NULL
)
@@

-- APPEND-ONLY. Operator decisions, kept apart from the official cycle status (D-06).
CREATE TABLE IF NOT EXISTS patch_review (
    id          INTEGER PRIMARY KEY,
    cycle_id    INTEGER NOT NULL REFERENCES repair_cycle (id),
    patch_id    INTEGER NOT NULL REFERENCES patch (id),
    decision    TEXT NOT NULL CHECK (decision IN ('APPROVED','REJECTED')),
    reason      TEXT CHECK (decision = 'APPROVED' OR length(trim(coalesce(reason, ''))) > 0),
    reviewed_by TEXT NOT NULL,
    reviewed_at TEXT NOT NULL,
    UNIQUE (patch_id)
)
@@

-- APPEND-ONLY (NFR-07, D-11). Deployment history as events; outcomes are new rows, never edits.
CREATE TABLE IF NOT EXISTS deployment_event (
    id          INTEGER PRIMARY KEY,
    cycle_id    INTEGER NOT NULL REFERENCES repair_cycle (id),
    patch_id    INTEGER REFERENCES patch (id),
    kind        TEXT NOT NULL CHECK (kind IN ('BACKUP_SAVED','DEPLOY_STARTED','DEPLOY_OK','DEPLOY_FAILED','HEALED',
                                              'ROLLBACK_STARTED','ROLLBACK_VERIFIED','ROLLBACK_UNVERIFIED')),
    version     TEXT,
    detail      TEXT,
    occurred_at TEXT NOT NULL
)
@@

-- Pending work for the background worker, persisted so it survives a restart.
-- Pending DEPLOY items are the deployment queue (FR-17, D-05), oldest first.
CREATE TABLE IF NOT EXISTS work_item (
    id          INTEGER PRIMARY KEY,
    cycle_id    INTEGER NOT NULL REFERENCES repair_cycle (id),
    kind        TEXT NOT NULL CHECK (kind IN ('ANALYZE','BASELINE','GENERATE_PATCH','VALIDATE','DEPLOY','OBSERVE')),
    state       TEXT NOT NULL CHECK (state IN ('PENDING','RUNNING','DONE','FAILED','CANCELLED')),
    created_at  TEXT NOT NULL,
    claimed_at  TEXT,
    finished_at TEXT,
    recoveries  INTEGER NOT NULL DEFAULT 0,
    last_error  TEXT
)
@@

CREATE UNIQUE INDEX IF NOT EXISTS one_pending_item_per_cycle ON work_item (cycle_id) WHERE state = 'PENDING'
@@

-- Single row: is automatic deployment paused (FR-18, D-07)?
CREATE TABLE IF NOT EXISTS deployment_control (
    id         INTEGER PRIMARY KEY CHECK (id = 1),
    paused     INTEGER NOT NULL CHECK (paused IN (0, 1)),
    changed_by TEXT NOT NULL,
    changed_at TEXT NOT NULL
)
@@

INSERT OR IGNORE INTO deployment_control (id, paused, changed_by, changed_at) VALUES (1, 0, 'system', strftime('%Y-%m-%dT%H:%M:%SZ', 'now'))
@@

-- Health observations supplied by the detector (FR-02). None yet means "Awaiting first check".
CREATE TABLE IF NOT EXISTS health_check (
    id         INTEGER PRIMARY KEY,
    checked_at TEXT NOT NULL,
    ok         INTEGER NOT NULL CHECK (ok IN (0, 1)),
    detail     TEXT
)
@@

-- Every entry collected from the target's log (FR-01), one row per occurrence.
-- occurrence_key = log file fingerprint + byte offset of the line, so re-reading the same file never adds a row twice,
-- while two identical messages at different offsets stay two rows. cycle_id is set when the entry opened or joined a cycle.
CREATE TABLE IF NOT EXISTS evidence (
    id             INTEGER PRIMARY KEY,
    occurrence_key TEXT NOT NULL UNIQUE,
    source         TEXT NOT NULL,
    logged_at      TEXT NOT NULL,
    collected_at   TEXT NOT NULL,
    level          TEXT NOT NULL,
    logger         TEXT,
    thread         TEXT,
    message        TEXT NOT NULL,
    exception      TEXT,
    stack_trace    TEXT,
    problem_type   TEXT,
    cycle_id       INTEGER REFERENCES repair_cycle (id),
    CHECK ((problem_type IS NULL) = (cycle_id IS NULL))
)
@@
CREATE INDEX IF NOT EXISTS evidence_by_cycle ON evidence (cycle_id, id)
@@
CREATE TRIGGER IF NOT EXISTS evidence_no_update BEFORE UPDATE ON evidence
BEGIN SELECT RAISE(ABORT, 'evidence records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS evidence_no_delete BEFORE DELETE ON evidence
BEGIN SELECT RAISE(ABORT, 'evidence records are append-only'); END
@@

-- Gemini's root-cause statement for a cycle (FR-06), saved before the cycle becomes Localized. Every source reference
-- was checked against the target revision (the snapshot of the bank's source the cycle is repaired against).
CREATE TABLE IF NOT EXISTS diagnosis (
    id             INTEGER PRIMARY KEY,
    cycle_id       INTEGER NOT NULL REFERENCES repair_cycle (id),
    revision       TEXT NOT NULL,
    model          TEXT NOT NULL,
    faulty_class   TEXT NOT NULL,
    faulty_method  TEXT NOT NULL,
    cause          TEXT NOT NULL,
    log_quote      TEXT,
    stack_frame    TEXT,
    source_file    TEXT NOT NULL,
    source_start   INTEGER NOT NULL,
    source_end     INTEGER NOT NULL,
    source_excerpt TEXT NOT NULL,
    created_at     TEXT NOT NULL
)
@@
CREATE TRIGGER IF NOT EXISTS diagnosis_no_update BEFORE UPDATE ON diagnosis
BEGIN SELECT RAISE(ABORT, 'diagnosis records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS diagnosis_no_delete BEFORE DELETE ON diagnosis
BEGIN SELECT RAISE(ABORT, 'diagnosis records are append-only'); END
@@

-- One run of the isolated validator (FR-07, FR-10): the baseline (patch_id NULL) or one candidate patch.
CREATE TABLE IF NOT EXISTS validation_run (
    id           INTEGER PRIMARY KEY,
    cycle_id     INTEGER NOT NULL REFERENCES repair_cycle (id),
    patch_id     INTEGER REFERENCES patch (id),
    kind         TEXT NOT NULL CHECK (kind IN ('BASELINE','CANDIDATE')),
    revision     TEXT NOT NULL,
    passed       INTEGER NOT NULL CHECK (passed IN (0, 1)),
    build        TEXT NOT NULL,           -- SUCCESS, FAILURE or NOT_RUN
    regression   TEXT NOT NULL,           -- the regression suite's counts
    catalog_test TEXT NOT NULL,           -- the targeted test's result, or why none applies
    summary      TEXT NOT NULL,           -- the one-line verdict
    output       TEXT,                    -- relevant build and test output, given to Gemini on a retry
    started_at   TEXT NOT NULL,
    finished_at  TEXT NOT NULL,
    CHECK ((kind = 'BASELINE') = (patch_id IS NULL))
)
@@
CREATE TRIGGER IF NOT EXISTS validation_run_no_update BEFORE UPDATE ON validation_run
BEGIN SELECT RAISE(ABORT, 'validation_run records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS validation_run_no_delete BEFORE DELETE ON validation_run
BEGIN SELECT RAISE(ABORT, 'validation_run records are append-only'); END
@@

-- The regression tests that ran and passed in a cycle's baseline (FR-07, FR-10). Every one of them must run and pass
-- again for each candidate of that cycle; a missing or unreadable result rejects the candidate.
CREATE TABLE IF NOT EXISTS baseline_test (
    id         INTEGER PRIMARY KEY,
    cycle_id   INTEGER NOT NULL REFERENCES repair_cycle (id),
    run_id     INTEGER NOT NULL REFERENCES validation_run (id),
    class_name TEXT NOT NULL,
    test_name  TEXT NOT NULL,
    UNIQUE (run_id, class_name, test_name)
)
@@
CREATE TRIGGER IF NOT EXISTS baseline_test_no_update BEFORE UPDATE ON baseline_test
BEGIN SELECT RAISE(ABORT, 'baseline_test records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS baseline_test_no_delete BEFORE DELETE ON baseline_test
BEGIN SELECT RAISE(ABORT, 'baseline_test records are append-only'); END
@@

-- Deployable bank releases (D-11). revision is the release id the bank's /version reports: src- plus the first 12 hex
-- digits of a SHA-256 over the build inputs, the same id as a source snapshot (data/work/revisions/<revision>).
-- jar_sha256 names the runnable jar kept in data/work/releases/<jar_sha256>.jar.
--   VALIDATED: built by the validator from base_revision plus patch_id, in validation_run_id; the only kind deployed.
--   BACKUP:    the jar that was running before cycle_id deployed (FR-16), restored on rollback.
CREATE TABLE IF NOT EXISTS release (
    id                INTEGER PRIMARY KEY,
    revision          TEXT NOT NULL,
    jar_sha256        TEXT NOT NULL,
    origin            TEXT NOT NULL CHECK (origin IN ('VALIDATED','BACKUP')),
    cycle_id          INTEGER NOT NULL REFERENCES repair_cycle (id),
    patch_id          INTEGER REFERENCES patch (id),
    base_revision     TEXT,
    validation_run_id INTEGER REFERENCES validation_run (id),
    created_at        TEXT NOT NULL,
    CHECK ((origin = 'VALIDATED') = (patch_id IS NOT NULL AND base_revision IS NOT NULL AND validation_run_id IS NOT NULL))
)
@@
CREATE TRIGGER IF NOT EXISTS release_no_update BEFORE UPDATE ON release
BEGIN SELECT RAISE(ABORT, 'release records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS release_no_delete BEFORE DELETE ON release
BEGIN SELECT RAISE(ABORT, 'release records are append-only'); END
@@

-- When a cycle's observation period started (FR-19, D-10): first when the new version answered healthy, and again
-- after a CORAL restart during observation (D-02). The latest row is the period that counts.
CREATE TABLE IF NOT EXISTS observation_window (
    id         INTEGER PRIMARY KEY,
    cycle_id   INTEGER NOT NULL REFERENCES repair_cycle (id),
    started_at TEXT NOT NULL,
    reason     TEXT NOT NULL
)
@@
CREATE TRIGGER IF NOT EXISTS observation_window_no_update BEFORE UPDATE ON observation_window
BEGIN SELECT RAISE(ABORT, 'observation_window records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS observation_window_no_delete BEFORE DELETE ON observation_window
BEGIN SELECT RAISE(ABORT, 'observation_window records are append-only'); END
@@

-- Operator email addresses for alerts (FR-26, D-16), seeded from .env.
CREATE TABLE IF NOT EXISTS operator_email (
    username   TEXT PRIMARY KEY COLLATE NOCASE,  -- an operator's username
    email      TEXT NOT NULL,
    updated_at TEXT NOT NULL
)
@@

-- One email per operator per alerting status change (FR-26), created in the same transaction as the change.
-- The unique key and the stored delivery state stop a repeated request or a restart from sending it twice.
CREATE TABLE IF NOT EXISTS notification (
    id               INTEGER PRIMARY KEY,
    cycle_id         INTEGER NOT NULL REFERENCES repair_cycle (id),
    status_change_id INTEGER NOT NULL REFERENCES status_change (id),
    recipient        TEXT NOT NULL,
    subject          TEXT NOT NULL,
    body             TEXT NOT NULL,
    state            TEXT NOT NULL CHECK (state IN ('PENDING','SENT','FAILED')),
    attempts         INTEGER NOT NULL DEFAULT 0,
    last_error       TEXT,
    created_at       TEXT NOT NULL,
    sent_at          TEXT,
    UNIQUE (status_change_id, recipient)
)
@@

-- How far each log source has been read: saved in the same transaction as the evidence it covers.
-- fingerprint = SHA-256 of the file's first line; a different first line means the file was rotated or replaced.
CREATE TABLE IF NOT EXISTS ingestion_cursor (
    source      TEXT PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    byte_offset INTEGER NOT NULL CHECK (byte_offset >= 0),
    updated_at  TEXT NOT NULL
)
@@

CREATE TRIGGER IF NOT EXISTS status_change_no_update BEFORE UPDATE ON status_change
BEGIN SELECT RAISE(ABORT, 'status_change records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS status_change_no_delete BEFORE DELETE ON status_change
BEGIN SELECT RAISE(ABORT, 'status_change records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS audit_event_no_update BEFORE UPDATE ON audit_event
BEGIN SELECT RAISE(ABORT, 'audit_event records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS audit_event_no_delete BEFORE DELETE ON audit_event
BEGIN SELECT RAISE(ABORT, 'audit_event records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS patch_no_update BEFORE UPDATE ON patch
BEGIN SELECT RAISE(ABORT, 'patch records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS patch_no_delete BEFORE DELETE ON patch
BEGIN SELECT RAISE(ABORT, 'patch records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS patch_event_no_update BEFORE UPDATE ON patch_event
BEGIN SELECT RAISE(ABORT, 'patch_event records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS patch_event_no_delete BEFORE DELETE ON patch_event
BEGIN SELECT RAISE(ABORT, 'patch_event records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS patch_review_no_update BEFORE UPDATE ON patch_review
BEGIN SELECT RAISE(ABORT, 'patch_review records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS patch_review_no_delete BEFORE DELETE ON patch_review
BEGIN SELECT RAISE(ABORT, 'patch_review records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS deployment_event_no_update BEFORE UPDATE ON deployment_event
BEGIN SELECT RAISE(ABORT, 'deployment_event records are append-only'); END
@@
CREATE TRIGGER IF NOT EXISTS deployment_event_no_delete BEFORE DELETE ON deployment_event
BEGIN SELECT RAISE(ABORT, 'deployment_event records are append-only'); END
