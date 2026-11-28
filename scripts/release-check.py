#!/usr/bin/env python3
"""Drive and inspect CORAL's release path on the local Docker Compose stack (Prompt 06 checks).

Run from the repository root. Reads operator and demo settings from .env and never prints passwords or keys.

  scripts/release-check.py version                 the bank's /version and /health right now
  scripts/release-check.py wait ID STATUS... [--timeout S]   wait until cycle ID has one of the statuses
  scripts/release-check.py latest                  the newest cycle id
  scripts/release-check.py cycle ID                status history, risk, deployment records, releases, emails
  scripts/release-check.py approve ID | reject ID REASON      as the first operator, bound to the patch shown;
                                                   --twice submits the same form twice, --patch N claims another patch
  scripts/release-check.py pause | resume          automatic deployment (as the first operator)
  scripts/release-check.py unhealthy               turn on the bank's demo health switch (scenario S6)
  scripts/release-check.py flag NAME               fail-next-deploy or fail-next-restore (S7, S7b)
  scripts/release-check.py reset-bank              recreate the bank container: back to the image's release
  scripts/release-check.py mail [ID]               Mailpit messages (subject, recipient), optionally for one cycle
  scripts/release-check.py rows [ID]               bank database row counts (synthetic data survives deployments)

The cycle records are read from a copy of CORAL's SQLite database (docker compose cp), never changed.
"""
import http.cookiejar
import json
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request

CORAL = os.environ.get("CORAL_URL", "http://127.0.0.1:8080")
BANK = os.environ.get("BANK_URL", "http://127.0.0.1:8000")
MAILPIT = os.environ.get("MAILPIT_URL", "http://127.0.0.1:8025")
FINAL = {"HEALED", "UNRESOLVED", "ROLLED_BACK"}


def env(key):
    if os.environ.get(key):
        return os.environ[key]
    try:
        for line in open(".env", encoding="utf-8"):
            if line.startswith(key + "="):
                return line.split("=", 1)[1].strip().strip("'\"")
    except FileNotFoundError:
        pass
    return ""


def http_json(url):
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers={"Accept": "application/json"}), timeout=3) as r:
            return r.status, json.loads(r.read().decode() or "null")
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode() or "null")
        except ValueError:
            return e.code, None
    except (urllib.error.URLError, OSError, ValueError) as e:
        return None, str(e)


def compose(*args, check=True):
    return subprocess.run(["docker", "compose", *args], check=check, capture_output=True, text=True)


def database():
    """A read-only copy of CORAL's database, WAL included."""
    folder = tempfile.mkdtemp(prefix="coral-db-")
    for name in ("coral.db", "coral.db-wal", "coral.db-shm"):
        compose("cp", f"coral:/app/data/{name}", os.path.join(folder, name), check=False)
    db = sqlite3.connect(os.path.join(folder, "coral.db"))
    db.row_factory = sqlite3.Row
    return db


def status(cycle_id):
    row = database().execute("SELECT status FROM repair_cycle WHERE id = ?", (cycle_id,)).fetchone()
    return row["status"] if row else None


class Coral:
    """A signed-in operator session on CORAL's web pages."""

    def __init__(self):
        self.jar = http.cookiejar.CookieJar()
        self.web = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        page = self.get("/login")
        self.post("/login", {"username": env("CORAL_FIRST_OPERATOR_USERNAME"),
                             "password": env("CORAL_FIRST_OPERATOR_PASSWORD"), "_csrf": csrf(page)})
        if "/login" in self.last_url:
            sys.exit("CORAL sign-in failed: check CORAL_FIRST_OPERATOR_USERNAME and _PASSWORD in .env")

    def get(self, path):
        with self.web.open(CORAL + path, timeout=10) as r:
            self.last_url = r.geturl()
            return r.read().decode()

    def post(self, path, form):
        data = urllib.parse.urlencode(form).encode()
        with self.web.open(urllib.request.Request(CORAL + path, data=data), timeout=10) as r:
            self.last_url = r.geturl()
            return r.read().decode()


def csrf(page):
    m = re.search(r'name="_csrf" value="([^"]+)"', page)
    return m.group(1) if m else ""


def banner(page):
    """The notice or error CORAL showed after a decision."""
    for pattern in (r'data-tone="success" role="status".*?<strong>(.*?)</strong>',
                    r'<strong>Your decision was not recorded</strong><span>(.*?)</span>'):
        m = re.search(pattern, page, re.S)
        if m:
            return re.sub(r"\s+", " ", m.group(1)).strip()
    return "(no message)"


def show_cycle(cycle_id):
    db = database()
    c = db.execute("SELECT * FROM repair_cycle WHERE id = ?", (cycle_id,)).fetchone()
    if c is None:
        sys.exit(f"cycle #{cycle_id} not found")
    print(f"Cycle #{c['id']} {c['problem_type']} | status {c['status']} | risk {c['risk_level']} | failed attempts {c['failed_attempts']}")
    print("Status history:")
    for h in db.execute("SELECT * FROM status_change WHERE cycle_id = ? ORDER BY id", (cycle_id,)):
        print(f"  {h['changed_at']}  {h['from_status'] or '-':>17} -> {h['to_status']:<17} by {h['changed_by']}: {h['note'] or ''}")
    p = db.execute("SELECT * FROM patch WHERE cycle_id = ? ORDER BY attempt_no DESC LIMIT 1", (cycle_id,)).fetchone()
    if p:
        print(f"Patch {p['id']} attempt {p['attempt_no']} on {p['base_version']}: {p['changed_files']}")
        for e in db.execute("SELECT * FROM patch_event WHERE patch_id = ? ORDER BY id", (p["id"],)):
            print(f"  {e['kind']}: {e['detail']}")
    for r in db.execute("SELECT * FROM validation_run WHERE cycle_id = ? ORDER BY id", (cycle_id,)):
        print(f"Validation {r['kind']} #{r['id']} on {r['revision']}: {'passed' if r['passed'] else 'failed'}: {r['summary']}")
    n = db.execute("SELECT count(*) FROM baseline_test WHERE cycle_id = ?", (cycle_id,)).fetchone()[0]
    print(f"Baseline tests recorded: {n}")
    for r in db.execute("SELECT * FROM release WHERE cycle_id = ? ORDER BY id", (cycle_id,)):
        print(f"Release {r['origin']} {r['revision']} jar {r['jar_sha256'][:16]}… base {r['base_revision']} patch {r['patch_id']} run {r['validation_run_id']}")
    for e in db.execute("SELECT * FROM deployment_event WHERE cycle_id = ? ORDER BY id", (cycle_id,)):
        print(f"Deployment {e['occurred_at']} {e['kind']:<19} {e['version'] or '':<17} {e['detail'] or ''}")
    for w in db.execute("SELECT * FROM observation_window WHERE cycle_id = ? ORDER BY id", (cycle_id,)):
        print(f"Observation window from {w['started_at']}: {w['reason']}")
    for a in db.execute("SELECT * FROM audit_event WHERE cycle_id = ? AND action NOT IN ('ATTEMPT_FAILED') ORDER BY id", (cycle_id,)):
        print(f"Audit {a['occurred_at']} {a['actor']} {a['action']}: {a['detail'] or ''}")
    for m in db.execute("SELECT * FROM notification WHERE cycle_id = ? ORDER BY id", (cycle_id,)):
        print(f"Email {m['state']} to {m['recipient']} (attempts {m['attempts']}): {m['subject']}")
    q = [r[0] for r in db.execute("SELECT cycle_id FROM work_item WHERE state = 'PENDING' AND kind = 'DEPLOY' ORDER BY created_at, id")]
    if cycle_id in q:
        print(f"Queued #{q.index(cycle_id) + 1}")
    paused = db.execute("SELECT paused, changed_by, changed_at FROM deployment_control").fetchone()
    print(f"Deployment paused: {bool(paused['paused'])} (by {paused['changed_by']} at {paused['changed_at']})")


def health_since(db, since):
    rows = db.execute("SELECT checked_at, ok, detail FROM health_check WHERE julianday(checked_at) >= julianday(?) ORDER BY id",
                      (since,)).fetchall()
    return rows


def main(argv):
    if not argv:
        print(__doc__)
        return
    cmd, args = argv[0], argv[1:]
    if cmd == "version":
        print("version:", http_json(BANK + "/version"))
        print("health: ", http_json(BANK + "/health"))
    elif cmd == "latest":
        row = database().execute("SELECT max(id) FROM repair_cycle").fetchone()
        print(row[0])
    elif cmd == "wait":
        timeout = 900
        if "--timeout" in args:
            i = args.index("--timeout")
            timeout = int(args[i + 1])
            args = args[:i] + args[i + 2:]
        cycle_id, wanted = int(args[0]), set(args[1:])
        deadline = time.time() + timeout
        last = None
        while time.time() < deadline:
            now = status(cycle_id)
            if now != last:
                print(time.strftime("%H:%M:%S"), f"cycle #{cycle_id}:", now, flush=True)
                last = now
            if now in wanted:
                return
            if now in FINAL and not wanted & FINAL:
                sys.exit(f"cycle #{cycle_id} ended {now}")
            time.sleep(3)
        sys.exit(f"timed out waiting for cycle #{cycle_id} to be {' or '.join(sorted(wanted))} (it is {last})")
    elif cmd == "cycle":
        show_cycle(int(args[0]))
    elif cmd in ("approve", "reject"):
        coral = Coral()
        cycle_id = int(args[0])
        page = coral.get(f"/cycles/{cycle_id}")
        m = re.search(r'name="patchId" value="(\d+)"', page)
        if not m:
            sys.exit(f"cycle #{cycle_id} shows no decision form")
        patch = m.group(1)
        if "--patch" in args:  # a stale page: a decision for another patch id
            patch = args[args.index("--patch") + 1]
        form = {"patchId": patch, "_csrf": csrf(page)}
        if cmd == "reject":
            form["reason"] = args[1]
        for _ in range(2 if "--twice" in args else 1):  # --twice: the same form submitted again (a double click)
            print(f"{cmd} patch {patch}:", banner(coral.post(f"/cycles/{cycle_id}/{cmd}", form)))
    elif cmd in ("pause", "resume"):
        coral = Coral()
        page = coral.get("/")
        coral.post(f"/deployment/{cmd}", {"_csrf": csrf(page)})
        print(f"deployment {cmd}d")
    elif cmd == "unhealthy":
        compose("exec", "-T", "bank", "sh", "-c", "touch /tmp/bank-demo-unhealthy")
        print("bank demo health switch on")
    elif cmd == "flag":
        if args[0] not in ("fail-next-deploy", "fail-next-restore"):
            sys.exit("flag: fail-next-deploy or fail-next-restore")
        compose("exec", "-T", "coral", "sh", "-c", f"mkdir -p /app/data/demo && touch /app/data/demo/{args[0]}")
        print("demo flag set:", args[0])
    elif cmd == "reset-bank":
        compose("up", "-d", "--no-build", "--force-recreate", "bank")
        for _ in range(60):
            code, body = http_json(BANK + "/health")
            if code == 200:
                break
            time.sleep(2)
        print("bank recreated from its image:", http_json(BANK + "/version"))
    elif cmd == "mail":
        code, body = http_json(MAILPIT + "/api/v1/messages?limit=200")
        if code != 200:
            sys.exit(f"Mailpit is not answering: {body}")
        messages = body.get("messages", [])
        if args:
            messages = [m for m in messages if f"#{args[0]}" in m["Subject"].split(" ")[-1] or f"cycle #{args[0]} " in m["Subject"] + " "]
        for m in reversed(messages):
            to = ", ".join(t["Address"] for t in m["To"])
            print(f"{m['Created']}  to {to}: {m['Subject']}")
        print(f"{len(messages)} message(s); total in Mailpit: {body.get('total')}")
    elif cmd == "rows":
        sql = ("SELECT 'customers', count(*) FROM banking_customer UNION ALL SELECT 'accounts', count(*) FROM banking_account "
               "UNION ALL SELECT 'postings', count(*) FROM banking_posting")
        out = compose("exec", "-T", "bank-db", "psql", "-U", "bank", "-d", "bank", "-At", "-c", sql, check=False)
        print(out.stdout.strip() or out.stderr.strip())
    else:
        print(__doc__)
        sys.exit(2)


if __name__ == "__main__":
    main(sys.argv[1:])
