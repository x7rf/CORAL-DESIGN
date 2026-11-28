"""The operator workflows that matter most, driven through the running stack (Prompt 08).

1. Accessibility scan of the four operator screens, while a High-risk patch awaits a decision (cycle A); then
   keyboard-only access to the decision, and reflow at 320 CSS px (400 % zoom).
2. On a phone with JavaScript off: Needs attention -> cycle A -> review the diff and tests -> reject with a reason
   -> back to the same filtered list.
3. Two operators on one patch (cycle B): A types a rejection reason while B approves. A's page goes stale: actions
   off, draft, focus and scroll kept; one decision recorded. Deployment is paused first, so the approval queues.
4. Cycle B queued while paused, resumed, healed: the page's release facts match the persisted deployment records.
5. A deployment and its restore both fail (cycle D, S7b): "Rollback not verified" warning, deployment paused.

The tests run in this order and share cycles through the `shared` fixture. Each new cycle comes from the bank's
synthetic faults (scripts/trigger-fault.sh); nothing is injected into CORAL's database.
"""
import re

import pytest
from axe_playwright_python.sync_playwright import Axe

from conftest import (BASE, cycle_status_json, db, new_context, new_cycle, operator_a, operator_b, rc, save_json,
                      shot, sign_in, text, wait_for)

REASON = "UI test: the patch needs a second look before release (synthetic check)."
STALE_DRAFT = "UI test draft: typed while another operator decided (synthetic check)."

pytestmark = pytest.mark.slow


def visible_in_viewport(page, selector):
    return page.evaluate("""(s) => { const e = document.querySelector(s); if (!e) return false;
        const r = e.getBoundingClientRect(); return r.top >= 0 && r.bottom <= innerHeight && r.width > 0; }""", selector)


def test_accessibility_scan_of_the_four_screens(browser, shared):
    shared["a"] = cycle_a = new_cycle("s3", {"AWAITING_APPROVAL"})
    screens = {"sign-in": "/login", "overview": "/", "repair-cycles": "/cycles?filter=attention",
               "cycle-history": f"/cycles/{cycle_a}"}
    axe = Axe()
    findings = {}
    # Light, Dark, and System following a dark OS setting; at laptop, tablet and phone widths.
    for theme, os_scheme in (("light", "light"), ("dark", "light"), ("system", "dark")):
        for size in ("laptop", "tablet", "phone"):
            context = new_context(browser, size, theme, os_scheme=os_scheme)
            page = context.new_page()
            page.goto(BASE + "/login")
            for name, path in screens.items():
                if name == "overview":
                    sign_in(page, operator_a())
                page.goto(BASE + path)
                page.wait_for_load_state("networkidle")
                if theme == "system":
                    assert page.evaluate("getComputedStyle(document.body).colorScheme.includes('dark') || "
                                         "matchMedia('(prefers-color-scheme: dark)').matches")
                shot(page, f"{name}-{theme}-{size}-{browser.browser_type.name}")
                result = axe.run(page)
                serious = [v for v in result.response["violations"] if v["impact"] in ("serious", "critical")]
                key = f"{name}-{theme}-{size}"
                findings[key] = [{"id": v["id"], "impact": v["impact"], "nodes": len(v["nodes"]),
                                  "target": v["nodes"][0]["target"]} for v in result.response["violations"]]
                assert not serious, f"{key}: {[(v['id'], v['nodes'][0]['target']) for v in serious]}"
            context.close()
    save_json(f"axe-{browser.browser_type.name}", findings)


def test_keyboard_reaches_the_decision_and_pages_reflow(browser, shared):
    cycle_a = shared.get("a") or pytest.skip("needs cycle A from the accessibility test")
    context = new_context(browser, "laptop", "light")
    page = sign_in(context.new_page(), operator_a())
    page.goto(f"{BASE}/cycles/{cycle_a}")
    page.wait_for_load_state("networkidle")
    # Keyboard only: the first Tab reaches the skip link; the decision pill moves focus to the decision panel,
    # and the next Tab lands on Approve, with a visible focus indicator.
    page.keyboard.press("Tab")
    assert page.evaluate("document.activeElement.textContent.trim()") == "Skip to main content"
    page.focus("#jump-pill")
    page.keyboard.press("Enter")
    page.wait_for_timeout(800)
    assert page.evaluate("document.activeElement.id") == "decision"
    page.keyboard.press("Tab")
    focused = page.evaluate("""(() => { const a = document.activeElement, cs = getComputedStyle(a), r = a.getBoundingClientRect();
        return {text: a.textContent.trim(), outline: cs.outlineStyle, shadow: cs.boxShadow, inView: r.top >= 0 && r.bottom <= innerHeight}; })()""")
    assert focused["text"].startswith("Approve and queue patch") and focused["inView"]
    assert focused["outline"] != "none" or focused["shadow"] != "none"
    context.close()

    # Reflow (WCAG 1.4.10): at 320 CSS px, the width of a 1280 px window zoomed to 400 %, no screen scrolls sideways.
    context = browser.new_context(viewport={"width": 320, "height": 640})
    page = context.new_page()
    page.goto(BASE + "/login")
    widths = {"sign-in": page.evaluate("document.documentElement.scrollWidth")}
    sign_in(page, operator_a())
    for name, path in {"overview": "/", "repair-cycles": "/cycles?filter=attention", "cycle-history": f"/cycles/{cycle_a}"}.items():
        page.goto(BASE + path)
        page.wait_for_load_state("networkidle")
        widths[name] = page.evaluate("document.documentElement.scrollWidth")
    shot(page, f"reflow-320-cycle-{browser.browser_type.name}", full_page=False)
    assert all(w <= 320 for w in widths.values()), widths
    context.close()


def test_phone_without_javascript_rejects_from_needs_attention(browser, shared):
    cycle_a = shared.get("a") or pytest.skip("needs cycle A from the accessibility test")
    context = new_context(browser, "phone", "light", js=False)
    page = context.new_page()
    sign_in(page, operator_a())
    page.goto(BASE + "/cycles?filter=attention")
    assert text(page, "h1") == "Cycles that need attention"
    page.click(f"a[href='/cycles/{cycle_a}?from=attention']")
    page.wait_for_load_state()

    # Review: the four answers, the risk and its reason, the diff, and the test results, all without JavaScript.
    assert "Approve or reject" in text(page, ".glance")
    assert "High risk" in text(page, "#patch") and "the fault is Unmatched" in text(page, "#patch")
    assert page.locator("#patch .dl").count() > 0 and "Math.min" in text(page, "#patch")
    assert text(page, "#validation .result-line") == "All checks passed"
    assert page.locator("#validation .checks li").count() >= 4

    page.click("#reject summary")
    page.fill("#reason", REASON)
    page.locator("form.reject-form button[type=submit]").scroll_into_view_if_needed()
    shot(page, f"nojs-reject-{browser.browser_type.name}")
    page.click("form.reject-form button[type=submit]")
    page.wait_for_load_state()
    assert "Rejected. The cycle is now Unresolved." in text(page, "main")
    assert f"Rejected by {operator_a()[0]}" in text(page, "#decision")
    assert REASON in text(page, "#decision")

    page.click("a[href='/cycles?filter=attention']")
    page.wait_for_load_state()
    assert page.url == BASE + "/cycles?filter=attention"
    assert "Unresolved" in text(page, f"tr:has(a[href='/cycles/{cycle_a}?from=attention'])")
    reviews = db().execute("SELECT decision, reviewed_by, reason FROM patch_review WHERE cycle_id = ?", (cycle_a,)).fetchall()
    assert [tuple(r) for r in reviews] == [("REJECTED", operator_a()[0], REASON)]
    context.close()


def test_two_operators_on_one_patch_leave_one_decision(browser, shared):
    # Deployment is paused first (from the Overview), so the approval waits in the queue for the next test.
    a_context = new_context(browser, "laptop", "light")
    a = sign_in(a_context.new_page(), operator_a())
    a.goto(BASE + "/")
    a.click("form[action='/deployment/pause'] button")
    a.wait_for_load_state("networkidle")
    assert "Monitoring continues" in text(a, ".live-notices")

    shared["b"] = cycle_b = new_cycle("s3", {"AWAITING_APPROVAL"})
    a.goto(f"{BASE}/cycles/{cycle_b}")
    a.wait_for_load_state("networkidle")
    patch_id = a.get_attribute("form[action$='/approve'] input[name=patchId]", "value")
    assert f"Approve patch {patch_id}: it waits while paused" in text(a, "form[action$='/approve'] button")
    assert "waits in the queue as #1" in text(a, "#decision")

    # Operator A reads the diff and starts typing a rejection reason.
    a.evaluate("document.getElementById('patch').scrollIntoView({block: 'start'})")
    a.click("#reject summary")
    a.fill("#reason", STALE_DRAFT)
    a.focus("#reason")
    a.wait_for_timeout(300)
    before = a.evaluate("({y: scrollY, top: document.getElementById('reason').getBoundingClientRect().top})")

    # Operator B approves the same patch.
    b_context = new_context(browser, "laptop", "dark")
    b = sign_in(b_context.new_page(), operator_b())
    b.goto(f"{BASE}/cycles/{cycle_b}")
    b.click("form[action$='/approve'] button")
    b.wait_for_load_state("networkidle")
    assert f"Approved by {operator_b()[0]}" in text(b, "#decision")

    # A's next poll (one health-check interval) marks the review stale without moving anything.
    a.wait_for_selector("[data-live-notice=changed-inline]:not([hidden])", timeout=30_000)
    after = a.evaluate("""({y: scrollY, top: document.getElementById('reason').getBoundingClientRect().top,
        focus: document.activeElement.id, draft: document.getElementById('reason').value,
        disabled: [...document.querySelectorAll('[data-decision-action]')].map(x => x.disabled),
        role: document.querySelector('[data-live-notice=changed-inline]').getAttribute('role')})""")
    assert after["disabled"] == [True, True]
    assert after["draft"] == STALE_DRAFT and after["focus"] == "reason"
    assert after["y"] == before["y"] and abs(after["top"] - before["top"]) < 1
    assert after["role"] == "alert"
    assert f"Approved by {operator_b()[0]} while you were reviewing" in text(a, "[data-live-notice=changed-inline]")
    # Screen readers announce it: an alert with the explanation, and a Reload button in the same notice.
    announced = a.locator("[data-live-notice=changed-inline]").aria_snapshot()
    assert "alert" in announced and "This review is out of date" in announced and 'button "Reload"' in announced
    assert visible_in_viewport(a, "[data-live-notice=changed-inline]")
    shot(a, f"stale-review-{browser.browser_type.name}")

    # A forced submission of the outdated form is refused by the server and records nothing.
    a.evaluate("document.querySelectorAll('[data-decision-action]').forEach(x => x.disabled = false)")
    a.click("form.reject-form button[type=submit]")
    a.wait_for_load_state("networkidle")
    assert "Your decision was not recorded" in text(a, "main")
    assert "This patch was already approved by " + operator_b()[0] in text(a, "main")
    reviews = db().execute("SELECT decision, reviewed_by FROM patch_review WHERE cycle_id = ?", (cycle_b,)).fetchall()
    assert [tuple(r) for r in reviews] == [("APPROVED", operator_b()[0])]

    # Reload keeps the place and offers the unsent draft, since the form is gone.
    a.goto(f"{BASE}/cycles/{cycle_b}")
    a.wait_for_load_state("networkidle")
    assert not a.is_hidden("[data-kept-reason]") and STALE_DRAFT in text(a, "[data-kept-reason]")
    a_context.close()
    b_context.close()


def test_paused_queue_resume_and_the_persisted_release(browser, shared):
    cycle_b = shared.get("b") or pytest.skip("needs cycle B from the two-operator test")
    context = new_context(browser, "laptop", "light")
    page = sign_in(context.new_page(), operator_a())
    page.goto(f"{BASE}/cycles/{cycle_b}")
    status = cycle_status_json(page, cycle_b)
    assert status["queuePosition"] == 1 and status["paused"] is True and status["status"] == "AWAITING_APPROVAL"
    assert "Queued #1 and waiting: automatic deployment is paused" in text(page, "#decision")
    assert "waiting (paused)" in text(page, ".case-head")
    rows = db().execute("SELECT count(*) FROM deployment_event WHERE cycle_id = ?", (cycle_b,)).fetchone()[0]
    assert rows == 0, "nothing may deploy while paused"
    page.goto(BASE + "/cycles")
    assert "Queued #1" in text(page, f"tr:has(a[href='/cycles/{cycle_b}'])")

    page.goto(f"{BASE}/cycles/{cycle_b}")
    page.click(".pause-banner form button")
    page.wait_for_load_state("networkidle")
    assert page.url == f"{BASE}/cycles/{cycle_b}"
    assert "Automatic deployment resumed" in text(page, ".live-notices")
    wait_for(cycle_b, {"HEALED"}, timeout=420)

    page.goto(f"{BASE}/cycles/{cycle_b}")
    facts = {page.locator(f"#release .release-facts > div:nth-child({i}) dt").text_content().strip():
             text(page, f"#release .release-facts > div:nth-child({i}) dd") for i in (1, 2)}
    outcomes = [text(page, "#release .outcomes li:nth-child(%d) .o-label" % i) for i in (1, 2)]
    timeline = [re.sub(r"\s+", " ", t).strip() for t in page.locator("#release .timeline .t-move").all_inner_texts()]
    events = db().execute("SELECT kind, version FROM deployment_event WHERE cycle_id = ? ORDER BY id", (cycle_b,)).fetchall()
    kinds = [e["kind"] for e in events]
    assert kinds == ["BACKUP_SAVED", "DEPLOY_STARTED", "DEPLOY_OK", "HEALED"]
    backup, deployed = events[0]["version"], events[1]["version"]
    assert facts["Backed up before deploying"].startswith(backup)
    assert facts["Deployed"].startswith(deployed)
    assert outcomes == ["Observation: Healed", "Rollback not needed"]
    assert len(timeline) == len(events) and all(e["version"] in t for e, t in zip(events, timeline))
    running = rc.http_json(rc.BANK + "/version")[1]
    release = db().execute("SELECT jar_sha256 FROM release WHERE cycle_id = ? AND revision = ? AND origin = 'VALIDATED'",
                           (cycle_b, deployed)).fetchone()
    assert running["version"] == deployed and running["jarSha256"] == release["jar_sha256"]
    assert release["jar_sha256"][:12] in facts["Deployed"]
    save_json("release-record", {"cycle": cycle_b, "facts": facts, "outcomes": outcomes, "timeline": timeline,
                                 "events": [tuple(e) for e in events]})
    context.close()


def test_rollback_that_cannot_be_verified_is_the_first_thing_shown(browser, shared):
    for flag in ("fail-next-deploy", "fail-next-restore"):
        rc.main(["flag", flag])
    shared["d"] = cycle_d = new_cycle("s1", {"ROLLED_BACK"}, timeout=420)
    context = new_context(browser, "laptop", "light")
    page = sign_in(context.new_page(), operator_a())
    page.goto(f"{BASE}/cycles/{cycle_d}")
    html = page.content()
    assert html.index("Rollback not verified: action needed") < html.index("What failed?")
    banner = text(page, "#rollback-alert")
    assert "CORAL could not confirm that the bank runs" in banner
    assert "Automatic deployment is paused (by system" in banner
    assert "Check the bank by hand" in text(page, ".glance")
    assert text(page, "#rollback-alert").count("Rollback not verified") == 1
    event = db().execute("SELECT version FROM deployment_event WHERE cycle_id = ? AND kind = 'ROLLBACK_UNVERIFIED'",
                         (cycle_d,)).fetchone()
    assert event and event["version"] in banner
    page.goto(BASE + "/cycles?filter=attention")
    assert "Rollback not verified" in text(page, f"tr:has(a[href='/cycles/{cycle_d}?from=attention'])")
    shot(page, f"rollback-not-verified-{browser.browser_type.name}")

    # Recovery, as the runbook says: start the bank by hand, check it, then resume deployment.
    rc.compose("start", "bank")
    for _ in range(60):
        if rc.http_json(rc.BANK + "/health")[0] == 200:
            break
        page.wait_for_timeout(2000)
    page.goto(f"{BASE}/cycles/{cycle_d}")
    page.click(".pause-banner form button")
    page.wait_for_load_state("networkidle")
    assert "Automatic deployment was resumed by " + operator_a()[0] in text(page, "#rollback-alert")
    context.close()
