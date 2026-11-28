#!/usr/bin/env python3
"""Scenario runner for CORAL's evaluation (docs/requirements.md §6): S1 -> S4 -> S2 -> S3 -> S5 -> S6 -> S7 -> S7b.

Run from the repository root, against the Compose project in COMPOSE_PROJECT_NAME (use an isolated one, as in
docs/evaluation.md, so the team's records are not mixed in):

  scenarios/run.py                     # the documented sequence once
  scenarios/run.py --repeat 2          # twice in a row
  scenarios/run.py --only S1,S4        # a subset, in the documented order

What it does, per requirements §6: before each scenario except S4 it resets the bank to the tagged faulty release;
it sends the scenario's request (scripts/trigger-fault.sh), or for S4 writes one matching log line; it follows the
cycle CORAL opens; it acts as the operator where the scenario says so (approve S2 and S3, reject S5, as the first
operator in .env); while a cycle is Observing it repeats the request every 20 s; for S6 it turns on the demo health
switch, for S7 and S7b the demo deployment flags; after S7b it restarts the bank by hand and resumes deployment.

It writes scenarios/results/<UTC time>/runs.csv (one row per scenario run) and memory.csv (docker stats every 2 s),
then prints the path. scenarios/evaluate.py computes the metrics from that folder and CORAL's own records.
It never prints passwords or keys.
"""
import csv
import datetime
import importlib.util
import json
import pathlib
import subprocess
import sys
import threading
import time

ROOT = pathlib.Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("release_check", ROOT / "scripts" / "release-check.py")
rc = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(rc)

ORDER = ["S1", "S4", "S2", "S3", "S5", "S6", "S7", "S7b"]
TRIGGER = {"S1": "s1", "S2": "s2", "S3": "s3", "S5": "s2", "S6": "s1", "S7": "s1", "S7b": "s1"}
REJECT_REASON = "Scenario S5: rejected by the evaluation runner to exercise the rejection path."
CYCLE_TIMEOUT = 900


def utc_now():
    return datetime.datetime.now(datetime.timezone.utc)


def log(message):
    print(time.strftime("%H:%M:%S"), message, flush=True)


def latest():
    return rc.database().execute("SELECT coalesce(max(id), 0) FROM repair_cycle").fetchone()[0]


def trigger(scenario):
    out = subprocess.run(["scripts/trigger-fault.sh", TRIGGER[scenario]], capture_output=True, text=True, timeout=60)
    if out.returncode != 0:
        raise RuntimeError(f"trigger {TRIGGER[scenario]} failed: {out.stderr.strip()}")
    return out.stdout.strip()


def write_s4_log_line():
    """S4: one ERROR entry that matches STATEMENT_MONTH_ROLLOVER, appended to the bank's JSON log (synthetic)."""
    now = datetime.datetime.now().astimezone().isoformat()
    trace = ("java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13\n"
             "\tat java.base/java.time.temporal.ValueRange.checkValidValue(ValueRange.java:319)\n"
             "\tat java.base/java.time.temporal.ChronoField.checkValidValue(ChronoField.java:718)\n"
             "\tat java.base/java.time.LocalDate.of(LocalDate.java:272)\n"
             "\tat bank.admin.StatementService.periodEnd(StatementService.java:51)\n"
             "\tat bank.admin.StatementService.statement(StatementService.java:30)\n"
             "\tat bank.admin.AdminPages.statement(AdminPages.java:171)\n")
    entry = {"@timestamp": now, "@version": "1",
             "message": "Servlet.service() for servlet [dispatcherServlet] in context with path [] threw exception "
                        "[Request processing failed: java.time.DateTimeException: Invalid value for MonthOfYear "
                        "(valid values 1 - 12): 13] with root cause",
             "logger_name": "org.apache.catalina.core.ContainerBase.[Tomcat].[localhost].[/].[dispatcherServlet]",
             "thread_name": "scenario-runner-S4", "level": "ERROR", "level_value": 40000, "stack_trace": trace}
    line = json.dumps(entry) + "\n"
    out = subprocess.run(["docker", "compose", "exec", "-T", "bank", "sh", "-c", "cat >> /var/log/bank/bank.log"],
                         input=line, capture_output=True, text=True, timeout=30)
    if out.returncode != 0:
        raise RuntimeError("could not write the S4 log line: " + out.stderr.strip())
    return "wrote one STATEMENT_MONTH_ROLLOVER log line (thread scenario-runner-S4)"


def new_cycle_after(before, timeout=90):
    deadline = time.time() + timeout
    while time.time() < deadline:
        now = latest()
        if now > before:
            return now
        time.sleep(1)
    raise RuntimeError(f"no cycle opened within {timeout} s")


def follow(cycle_id, scenario, decision=None):
    """Follows the cycle to a final status, acting as the operator and repeating the request while Observing."""
    deadline = time.time() + CYCLE_TIMEOUT
    last, last_repeat, decided, unhealthy, repeats, notes = None, 0.0, False, False, 0, ""
    while time.time() < deadline:
        status = rc.status(cycle_id)
        if status != last:
            log(f"  cycle #{cycle_id}: {status}")
            last = status
        if status in rc.FINAL:
            return status, repeats, notes
        if status == "AWAITING_APPROVAL" and scenario == "S3" and not notes:
            notes = duplicate_check(cycle_id)
            log("  " + notes)
        if status == "AWAITING_APPROVAL" and decision and not decided:
            args = ["approve", str(cycle_id)] if decision == "approve" else ["reject", str(cycle_id), REJECT_REASON]
            rc.main(args)
            decided = True
        if status == "OBSERVING":
            if scenario == "S6" and not unhealthy:
                time.sleep(5)  # a few healthy checks first, so the rollback starts from a running observation
                rc.main(["unhealthy"])
                unhealthy = True
            elif scenario in TRIGGER and scenario != "S6" and time.time() - last_repeat >= 20:
                trigger(scenario)  # requirements §3: the fault's request again, every 20 s while Observing
                last_repeat = time.time()
                repeats += 1
        time.sleep(2)
    raise RuntimeError(f"cycle #{cycle_id} not final after {CYCLE_TIMEOUT} s (it is {last})")


def duplicate_check(cycle_id):
    """FR-04: the same fault again while its cycle is unfinished adds evidence to that cycle and opens no new one."""
    count = lambda: rc.database().execute("SELECT count(*) FROM evidence WHERE cycle_id = ?", (cycle_id,)).fetchone()[0]
    before, evidence = latest(), count()
    trigger("S3")
    time.sleep(15)
    ok = latest() == before and count() > evidence
    return f"duplicate check {'passed' if ok else 'FAILED'}: evidence {evidence} -> {count()}, newest cycle #{latest()}"


def recover_after_unverified_rollback():
    """Runbook: start the bank by hand, wait until it is healthy, then resume automatic deployment."""
    rc.compose("start", "bank")
    for _ in range(90):
        if rc.http_json(rc.BANK + "/health")[0] == 200:
            break
        time.sleep(2)
    rc.main(["resume"])


class MemorySampler(threading.Thread):
    """docker stats every 2 s: every container of this Compose project, plus validator containers."""

    def __init__(self, path):
        super().__init__(daemon=True)
        self.path, self.stop = path, threading.Event()

    def run(self):
        with open(self.path, "w", newline="") as f:
            out = csv.writer(f)
            out.writerow(["time_utc", "container", "role", "mem_mib"])
            while not self.stop.is_set():
                validators = set(subprocess.run(["docker", "ps", "--filter", "label=coral.validator=true", "--format", "{{.Names}}"],
                                                capture_output=True, text=True).stdout.split())
                res = subprocess.run(["docker", "stats", "--no-stream", "--format", "{{.Name}}\t{{.MemUsage}}"],
                                     capture_output=True, text=True)
                stamp = utc_now().isoformat(timespec="seconds")
                for row in res.stdout.splitlines():
                    name, usage = row.split("\t")
                    role = "validator" if name in validators or name.startswith("coral-validate") else next(
                        (svc for svc in ("bank-db", "bank", "coral", "mailpit") if name.endswith(f"-{svc}-1")), name)
                    out.writerow([stamp, name, role, round(to_mib(usage.split("/")[0].strip()), 1)])
                f.flush()
                self.stop.wait(2)


def to_mib(text):
    units = {"B": 1 / 2**20, "KiB": 1 / 1024, "kB": 1 / 1024, "MiB": 1, "MB": 1, "GiB": 1024, "GB": 1024}
    for unit in sorted(units, key=len, reverse=True):
        if text.endswith(unit):
            return float(text[: -len(unit)]) * units[unit]
    return 0.0


def main(argv):
    repeat, only = 1, ORDER
    if "--repeat" in argv:
        repeat = int(argv[argv.index("--repeat") + 1])
    if "--only" in argv:
        wanted = argv[argv.index("--only") + 1].split(",")
        only = [s for s in ORDER if s in wanted]
    folder = ROOT / "scenarios" / "results" / utc_now().strftime("%Y%m%dT%H%M%SZ")
    folder.mkdir(parents=True)
    sampler = MemorySampler(folder / "memory.csv")
    sampler.start()
    rows = []
    try:
        for run in range(1, repeat + 1):
            for scenario in only:
                log(f"Run {run}, {scenario}")
                if scenario != "S4":
                    rc.main(["reset-bank"])
                    time.sleep(3)
                if scenario == "S7":
                    rc.main(["flag", "fail-next-deploy"])
                if scenario == "S7b":
                    rc.main(["flag", "fail-next-deploy"])
                    rc.main(["flag", "fail-next-restore"])
                before = latest()
                sent = utc_now()
                detail = write_s4_log_line() if scenario == "S4" else trigger(scenario)
                log("  " + detail)
                cycle_id = new_cycle_after(before)
                decision = {"S2": "approve", "S3": "approve", "S5": "reject"}.get(scenario)
                final, repeats, notes = follow(cycle_id, scenario, decision)
                rows.append({"run": run, "scenario": scenario, "cycle_id": cycle_id, "sent_utc": sent.isoformat(),
                             "decision": decision or "", "observing_repeats": repeats, "final_status": final,
                             "finished_utc": utc_now().isoformat(), "notes": notes})
                log(f"  {scenario} -> cycle #{cycle_id} {final}")
                if scenario == "S7b":
                    recover_after_unverified_rollback()
    finally:
        sampler.stop.set()
        sampler.join(5)
        with open(folder / "runs.csv", "w", newline="") as f:
            out = csv.DictWriter(f, fieldnames=["run", "scenario", "cycle_id", "sent_utc", "decision", "observing_repeats",
                                                "final_status", "finished_utc", "notes"])
            out.writeheader()
            out.writerows(rows)
    print(folder.relative_to(ROOT))


if __name__ == "__main__":
    main(sys.argv[1:])
