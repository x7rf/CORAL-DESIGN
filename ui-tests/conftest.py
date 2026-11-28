"""Shared helpers for CORAL's browser tests (Prompt 08).

The tests drive the real stack started by scripts/ui-tests.sh: an isolated Compose project with its own volumes, the
scripted repair model and two operators. They read settings from the environment and .env, and never print
passwords. Cycle records are read from a copy of CORAL's database (scripts/release-check.py), never changed.
"""
import importlib.util
import json
import os
import pathlib
import re
import subprocess
import time

import pytest

ROOT = pathlib.Path(__file__).resolve().parents[1]
os.chdir(ROOT)  # release-check.py reads .env and runs docker compose from the repository root

_spec = importlib.util.spec_from_file_location("release_check", ROOT / "scripts" / "release-check.py")
rc = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(rc)

BASE = rc.CORAL
ARTIFACTS = ROOT / "ui-tests" / "artifacts"   # screenshots and axe reports of the last run (ignored by Git)
SIZES = {"phone": (390, 844), "tablet": (820, 1180), "laptop": (1366, 900)}


def operator_a():
    """The first operator, from .env."""
    return rc.env("CORAL_FIRST_OPERATOR_USERNAME").lower(), rc.env("CORAL_FIRST_OPERATOR_PASSWORD")


def operator_b():
    """The second operator, created by scripts/ui-tests.sh with a fresh random password."""
    name, password = os.environ.get("CORAL_UI_REVIEWER", ""), os.environ.get("CORAL_UI_REVIEWER_PASSWORD", "")
    if not name or not password:
        pytest.skip("no second operator: run the suite with scripts/ui-tests.sh")
    return name, password


def new_context(browser, size="laptop", theme="light", js=True, os_scheme="light", **extra):
    """A browser context at one of SIZES, with CORAL's saved theme (light, dark or system) and the OS colour scheme."""
    width, height = SIZES[size]
    options = dict(viewport={"width": width, "height": height}, java_script_enabled=js, color_scheme=os_scheme, **extra)
    if size == "phone" and browser.browser_type.name != "firefox":
        options.update(is_mobile=True, has_touch=True, device_scale_factor=2)
    context = browser.new_context(**options)
    context.add_cookies([{"name": "coral-theme", "value": theme, "url": BASE}])
    return context


def sign_in(page, operator):
    name, password = operator
    page.goto(BASE + "/login")
    page.fill("#username", name)
    page.fill("#password", password)
    page.click("button[type=submit]")
    page.wait_for_url(lambda url: "/login" not in url)
    return page


def shot(page, name, full_page=False):
    ARTIFACTS.mkdir(exist_ok=True)
    page.screenshot(path=str(ARTIFACTS / f"{name}.png"), full_page=full_page)


def db():
    return rc.database()


def latest_cycle_id():
    return db().execute("SELECT coalesce(max(id), 0) FROM repair_cycle").fetchone()[0]


def wait_for(cycle_id, statuses, timeout=420):
    """Polls CORAL's records until the cycle has one of the statuses; fails on another final status."""
    deadline = time.time() + timeout
    now = None
    while time.time() < deadline:
        now = rc.status(cycle_id)
        if now in statuses:
            return now
        if now in rc.FINAL and not set(statuses) & rc.FINAL:
            pytest.fail(f"cycle #{cycle_id} ended {now}, expected {statuses}")
        time.sleep(3)
    pytest.fail(f"cycle #{cycle_id} is {now} after {timeout} s, expected {statuses}")


def trigger(scenario):
    out = subprocess.run(["scripts/trigger-fault.sh", scenario], capture_output=True, text=True, timeout=60)
    assert out.returncode == 0, out.stderr


def new_cycle(scenario, statuses, timeout=420):
    """Sends the scenario's request and follows the cycle it opens until it reaches one of the statuses."""
    before = latest_cycle_id()
    trigger(scenario)
    deadline = time.time() + 60
    while latest_cycle_id() == before:
        assert time.time() < deadline, f"no cycle opened within 60 s of {scenario}"
        time.sleep(2)
    cycle_id = latest_cycle_id()
    wait_for(cycle_id, statuses, timeout)
    return cycle_id


def cycle_status_json(page, cycle_id):
    response = page.request.get(f"{BASE}/cycles/{cycle_id}/status")
    assert response.ok, response.status
    return response.json()


def text(page, selector):
    return re.sub(r"\s+", " ", page.inner_text(selector)).strip()


def save_json(name, data):
    ARTIFACTS.mkdir(exist_ok=True)
    (ARTIFACTS / f"{name}.json").write_text(json.dumps(data, indent=2, default=str))


@pytest.fixture(scope="session")
def shared():
    """Cycles created by one test and used by the next (the tests run in file order)."""
    return {}
