#!/usr/bin/env python3
"""Computes CORAL's six evaluation metrics (docs/requirements.md §6) from a scenario run.

  scenarios/evaluate.py scenarios/results/<run>        # writes metrics.md, metrics.json and cycles.csv there

Inputs: the run's runs.csv and memory.csv (scenarios/run.py), scenarios/ground-truth.csv, and a read-only copy of
CORAL's database from the Compose project in COMPOSE_PROJECT_NAME. Each metric is reported as a count over its
sample, with the percentage, so small samples are not overstated. The ground truth never reaches CORAL (D-18).
"""
import csv
import datetime
import importlib.util
import json
import pathlib
import statistics
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("release_check", ROOT / "scripts" / "release-check.py")
rc = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(rc)


def ts(text):
    return datetime.datetime.fromisoformat(text.replace("Z", "+00:00")) if text else None


def pct(n, d):
    return f"{n}/{d} ({100 * n / d:.0f} %)" if d else f"{n}/0 (no sample)"


def main(folder):
    folder = pathlib.Path(folder)
    runs = list(csv.DictReader(open(folder / "runs.csv")))
    truth = {r["scenario"]: r for r in csv.DictReader(open(ROOT / "scenarios" / "ground-truth.csv"))}
    db = rc.database()
    cycles = []
    for r in runs:
        cid = int(r["cycle_id"])
        g = truth[r["scenario"]]
        c = db.execute("SELECT * FROM repair_cycle WHERE id = ?", (cid,)).fetchone()
        ev = db.execute("SELECT min(logged_at) AS first_logged, min(collected_at) AS first_collected FROM evidence WHERE cycle_id = ?",
                        (cid,)).fetchone()
        dx = db.execute("SELECT model, faulty_class, faulty_method FROM diagnosis WHERE cycle_id = ? ORDER BY id DESC LIMIT 1",
                        (cid,)).fetchone()
        baseline = db.execute("SELECT passed, summary FROM validation_run WHERE cycle_id = ? AND kind = 'BASELINE' ORDER BY id DESC LIMIT 1",
                              (cid,)).fetchone()
        patch_requests = db.execute("SELECT count(*) FROM work_item WHERE cycle_id = ? AND kind = 'GENERATE_PATCH'", (cid,)).fetchone()[0]
        accepted = db.execute("SELECT count(*) FROM validation_run WHERE cycle_id = ? AND kind = 'CANDIDATE' AND passed = 1",
                              (cid,)).fetchone()[0] > 0
        events = [e["kind"] for e in db.execute("SELECT kind FROM deployment_event WHERE cycle_id = ? ORDER BY id", (cid,))]
        healed_at = db.execute("SELECT changed_at FROM status_change WHERE cycle_id = ? AND to_status = 'HEALED'", (cid,)).fetchone()
        detected_at = db.execute("SELECT changed_at FROM status_change WHERE cycle_id = ? AND to_status = 'DETECTED'", (cid,)).fetchone()
        reviewed = db.execute("SELECT decision, reviewed_by, reviewed_at FROM patch_review WHERE cycle_id = ?", (cid,)).fetchone()
        first = ts(ev["first_logged"])
        row = {
            "run": r["run"], "scenario": r["scenario"], "cycle_id": cid, "problem_type": c["problem_type"],
            "expected_type": g["problem_type"], "risk": c["risk_level"] or "", "final_status": c["status"],
            "expected_final": g["expected_final"], "as_expected": c["status"] == g["expected_final"],
            "model": dx["model"] if dx else "",
            "root_cause": f"{dx['faulty_class']}.{dx['faulty_method']}" if dx else "",
            "root_cause_correct": bool(dx) and dx["faulty_class"] == g["faulty_class"] and dx["faulty_method"] == g["faulty_method"],
            "baseline_passed": bool(baseline and baseline["passed"]), "baseline": baseline["summary"] if baseline else "",
            "patch_requests": patch_requests, "patch_accepted": accepted,
            "deployments": events.count("DEPLOY_STARTED"), "rollbacks": events.count("ROLLBACK_STARTED"),
            "rollback_verified": events.count("ROLLBACK_VERIFIED"), "rollback_unverified": events.count("ROLLBACK_UNVERIFIED"),
            "induced_rollback": g["induced_rollback"] == "yes",
            "decision": f"{reviewed['decision']} by {reviewed['reviewed_by']}" if reviewed else "",
            "first_evidence_utc": ev["first_logged"] or "", "detected_utc": detected_at[0] if detected_at else "",
            "detection_s": round((ts(detected_at[0]) - first).total_seconds(), 3) if detected_at and first else "",
            "healed_utc": healed_at[0] if healed_at else "",
            "recovery_s": round((ts(healed_at[0]) - first).total_seconds(), 1) if healed_at and first else "",
        }
        cycles.append(row)

    n = len(cycles)
    opened = sum(1 for c in cycles if c["cycle_id"])
    diagnosed = [c for c in cycles if c["root_cause"]]
    baseline_ok = [c for c in cycles if c["baseline_passed"]]
    deploys = sum(c["deployments"] for c in cycles)
    rolled = [c for c in cycles if c["rollbacks"]]
    induced = [c for c in rolled if c["induced_rollback"]]
    healed = [c for c in cycles if c["recovery_s"] != ""]
    rec = [c["recovery_s"] for c in healed]
    det = [c["detection_s"] for c in cycles if c["detection_s"] != ""]
    unplanned_deploys = sum(c["deployments"] for c in cycles if not c["induced_rollback"])
    unplanned_rollbacks = sum(c["rollbacks"] for c in cycles if not c["induced_rollback"])
    rollbacks = sum(c["rollbacks"] for c in cycles)
    verified = sum(c["rollback_verified"] for c in cycles)
    models = sorted({c["model"] for c in cycles if c["model"]})
    memory = peak_memory(folder / "memory.csv")
    metrics = {
        "cycles": n, "models": models, "as_expected": sum(c["as_expected"] for c in cycles),
        "detection_rate": [opened, n], "detection_s": summary(det),
        "localization_accuracy": [sum(c["root_cause_correct"] for c in diagnosed), len(diagnosed)],
        "patch_success_rate": [sum(c["patch_accepted"] for c in baseline_ok), len(baseline_ok)],
        "regression_rate_all": [rollbacks, deploys],
        "regression_rate_not_induced": [unplanned_rollbacks, unplanned_deploys],
        "recovery_s": summary(rec), "recovery_sample": len(healed),
        "rollback_success_rate": [verified, rollbacks], "induced_rollbacks": len(induced),
        "unresolved": [c["cycle_id"] for c in cycles if c["final_status"] == "UNRESOLVED"],
        "memory": memory,
    }
    metrics["records"] = record_checks(db, [c["cycle_id"] for c in cycles])
    with open(folder / "cycles.csv", "w", newline="") as f:
        out = csv.DictWriter(f, fieldnames=list(cycles[0].keys()))
        out.writeheader()
        out.writerows(cycles)
    (folder / "metrics.json").write_text(json.dumps(metrics, indent=2))
    (folder / "metrics.md").write_text(report(metrics, cycles))
    print((folder / "metrics.md").read_text())


NON_FINAL = ["DETECTED", "LOCALIZED", "REPAIRING", "VALIDATING", "AWAITING_APPROVAL", "DEPLOYING", "OBSERVING"]
LEGAL = {(None, "DETECTED"), ("DETECTED", "LOCALIZED"), ("LOCALIZED", "REPAIRING"), ("REPAIRING", "VALIDATING"),
         ("VALIDATING", "REPAIRING"), ("VALIDATING", "AWAITING_APPROVAL"), ("VALIDATING", "DEPLOYING"),
         ("AWAITING_APPROVAL", "DEPLOYING"), ("DEPLOYING", "OBSERVING"), ("DEPLOYING", "ROLLED_BACK"),
         ("OBSERVING", "HEALED"), ("OBSERVING", "ROLLED_BACK")} | {(s, "UNRESOLVED") for s in NON_FINAL}


def record_checks(db, ids):
    """FR-21/22 legal timelines, FR-23 actors, FR-26 one email per alerting change, FR-24 list rows, NFR-07 append-only."""
    marks = ",".join("?" * len(ids))
    operators = {r[0] for r in db.execute("SELECT username FROM operator")}
    changes = db.execute(f"SELECT cycle_id, from_status, to_status, changed_by, changed_at FROM status_change "
                         f"WHERE cycle_id IN ({marks}) ORDER BY id", ids).fetchall()
    illegal = [(c["cycle_id"], c["from_status"], c["to_status"]) for c in changes if (c["from_status"], c["to_status"]) not in LEGAL]
    bad_actor = [(c["cycle_id"], c["changed_by"]) for c in changes if c["changed_by"] != "system" and c["changed_by"] not in operators]
    alerting = sum(1 for c in changes if c["to_status"] in ("AWAITING_APPROVAL", "UNRESOLVED", "ROLLED_BACK"))
    code, body = rc.http_json(rc.MAILPIT + "/api/v1/messages?limit=500")
    subjects = [m["Subject"] for m in body.get("messages", [])] if code == 200 else []
    mailed = sum(1 for subject in subjects for i in ids if f"cycle #{i} " in subject + " " or subject.endswith(f"#{i}"))
    sent_rows = db.execute(f"SELECT count(*) FROM notification WHERE cycle_id IN ({marks}) AND state = 'SENT'", ids).fetchone()[0]
    page = rc.Coral().get("/cycles")
    listed = sum(1 for i in ids if f'href="/cycles/{i}"' in page)
    refused = []
    for sql in ("UPDATE patch SET diff = 'x'", "DELETE FROM deployment_event", "UPDATE patch_review SET reason = 'x'",
                "DELETE FROM status_change", "UPDATE validation_run SET passed = 1"):
        try:
            db.execute(sql)
        except Exception as e:  # the database is a temporary copy, so nothing real could change
            refused.append("append-only" in str(e) or "not allowed" in str(e) or "cannot" in str(e))
        else:
            refused.append(False)
    return {"status_changes": len(changes), "illegal_transitions": illegal, "unknown_actors": bad_actor,
            "alerting_changes": alerting, "mailpit_messages_for_these_cycles": mailed, "notification_rows_sent": sent_rows,
            "cycles_on_list_page": [listed, len(ids)], "append_only_refusals": [sum(refused), len(refused)]}


def summary(values):
    if not values:
        return {}
    return {"n": len(values), "min": min(values), "median": round(statistics.median(values), 3), "max": max(values)}


def peak_memory(path):
    """Peak memory per role (coral, bank, bank-db, mailpit, validator) and for the whole stack, from docker stats."""
    if not path.exists():
        return {}
    samples = {}
    for r in csv.DictReader(open(path)):
        samples.setdefault(r["time_utc"], []).append((r["role"], float(r["mem_mib"])))
    peaks, total, with_validator = {}, 0.0, 0.0
    for rows in samples.values():
        s = sum(m for _, m in rows)
        total = max(total, s)
        if any(role == "validator" for role, _ in rows):
            with_validator = max(with_validator, s)
        for role, m in rows:
            peaks[role] = max(peaks.get(role, 0.0), m)
    return {"samples": len(samples), "peak_total_mib": round(total, 1), "peak_total_with_validator_mib": round(with_validator, 1),
            "peak_by_container_mib": {k: round(v, 1) for k, v in sorted(peaks.items())}}


def report(m, cycles):
    lines = ["| Metric | Result | Sample and boundaries |", "|---|---|---|"]
    d = m["detection_s"]
    lines.append(f"| Detection rate | {pct(*m['detection_rate'])} | One fault triggered per scenario run (S4: one injected log line). Detection time, first log entry to Detected: " +
                 (f"median {d['median']} s, max {d['max']} s (n = {d['n']})" if d else "none") + " |")
    lines.append(f"| Localization accuracy | {pct(*m['localization_accuracy'])} | Cycles with a root cause; class and method compared with scenarios/ground-truth.csv. Model: {', '.join(m['models'])} |")
    lines.append(f"| Patch success rate | {pct(*m['patch_success_rate'])} | Cycles whose baseline passed; a patch is accepted when a candidate passed validation |")
    lines.append(f"| Regression rate | {pct(*m['regression_rate_all'])} of deployments rolled back | {m['induced_rollbacks']} rollbacks were induced on purpose (S6, S7, S7b); without them {pct(*m['regression_rate_not_induced'])} |")
    r = m["recovery_s"]
    lines.append(f"| Recovery time | " + (f"median {r['median']} s (min {r['min']}, max {r['max']})" if r else "no healed cycle") +
                 f" | First log entry to Healed, n = {m['recovery_sample']}; includes the 2 min observation and, for S2 and S3, the runner's immediate approval |")
    lines.append(f"| Rollback success rate | {pct(*m['rollback_success_rate'])} | Verified rollbacks of all rollbacks; every rollback here was induced, and S7b's restore was made to fail on purpose |")
    lines.append("")
    lines.append(f"Scenario outcomes as expected: {m['as_expected']}/{m['cycles']}. Unresolved cycles: {', '.join('#' + str(i) for i in m['unresolved']) or 'none'}.")
    if m["memory"]:
        lines.append(f"Peak memory (docker stats, every 2 s): {m['memory']['peak_total_mib']} MiB for the whole stack; "
                     f"{m['memory']['peak_total_with_validator_mib']} MiB while a validator ran. By container: "
                     + ", ".join(f"{k} {v}" for k, v in m["memory"]["peak_by_container_mib"].items()) + ".")
    rec = m.get("records")
    if rec:
        lines.append("")
        lines.append(f"Records: {rec['status_changes']} status changes, illegal transitions {len(rec['illegal_transitions'])} "
                     f"{rec['illegal_transitions'] or ''}, unknown actors {len(rec['unknown_actors'])}; "
                     f"{rec['alerting_changes']} changes into Awaiting Approval, Unresolved or Rolled Back, "
                     f"{rec['mailpit_messages_for_these_cycles']} Mailpit messages and {rec['notification_rows_sent']} sent notification rows; "
                     f"{rec['cycles_on_list_page'][0]}/{rec['cycles_on_list_page'][1]} cycles on the Repair Cycles page; "
                     f"append-only refusals {rec['append_only_refusals'][0]}/{rec['append_only_refusals'][1]} (on a copy of the database).")
    lines.append("")
    lines.append("| Run | Scenario | Cycle | Type | Risk | Root cause | Baseline | Patch requests | Decision | Deploys | Rollbacks (verified) | Final | Detection s | Recovery s |")
    lines.append("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    for c in cycles:
        lines.append(f"| {c['run']} | {c['scenario']} | #{c['cycle_id']} | {c['problem_type']} | {c['risk']} | {c['root_cause']}{'' if c['root_cause_correct'] else ' ✗'} | "
                     f"{'passed' if c['baseline_passed'] else 'failed'} | {c['patch_requests']} | {c['decision']} | {c['deployments']} | "
                     f"{c['rollbacks']} ({c['rollback_verified']}) | {c['final_status']}{'' if c['as_expected'] else ' ✗'} | {c['detection_s']} | {c['recovery_s']} |")
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    main(sys.argv[1])
