/* CORAL: small progressive enhancements. Every page, and the whole review flow, works without this file. */
(() => {
  const root = document.documentElement;
  const app = document.querySelector('.app');
  const store = {
    get: (k) => { try { return sessionStorage.getItem(k); } catch { return null; } },
    set: (k, v) => { try { sessionStorage.setItem(k, v); } catch { /* private mode: nothing kept */ } },
    del: (k) => { try { sessionStorage.removeItem(k); } catch { /* ignore */ } },
  };

  // Theme: System (no attribute), Light or Dark. The cookie lets the server render the choice on first paint.
  document.addEventListener('change', (event) => {
    const input = event.target.closest('input[data-theme-choice]');
    if (!input) return;
    const theme = input.value;
    if (theme === 'light' || theme === 'dark') root.dataset.theme = theme; else delete root.dataset.theme;
    document.cookie = 'coral-theme=' + theme + '; Path=/; Max-Age=31536000; SameSite=Lax';
    document.querySelectorAll('input[data-theme-choice]').forEach((i) => { i.checked = i.value === theme; });
  });

  // Sign in: show or hide the password; a busy label while the form is sent.
  const reveal = document.getElementById('reveal');
  const password = document.getElementById('password');
  if (reveal && password) {
    reveal.addEventListener('click', () => {
      const show = password.type === 'password';
      password.type = show ? 'text' : 'password';
      reveal.setAttribute('aria-pressed', String(show));
      reveal.querySelector('span').textContent = show ? 'Hide' : 'Show';
    });
  }

  // Decision and sign-in forms: one submission per click; the server also ignores repeats.
  document.querySelectorAll('form[data-decision-form], form[data-busy-form]').forEach((form) => form.addEventListener('submit', (event) => {
    const button = form.querySelector('button[type="submit"]');
    if (!button || button.disabled) { event.preventDefault(); return; }
    setTimeout(() => {
      button.disabled = true;
      button.dataset.busy = 'true';
      if (button.dataset.busyLabel) button.textContent = button.dataset.busyLabel;
    }, 0);
  }));

  // Wrap toggle for diffs and logs (the buttons only appear when this script runs).
  document.querySelectorAll('[data-wrap]').forEach((button) => {
    button.hidden = false;
    button.addEventListener('click', () => {
      const on = button.getAttribute('aria-pressed') !== 'true';
      button.setAttribute('aria-pressed', String(on));
      document.getElementById(button.dataset.wrap).classList.toggle('no-wrap', !on);
    });
  });

  // Rejecting: quick reasons fill the field; opening the form focuses it; the typed reason is kept in this tab,
  // so a reload (or a refused, stale decision) never loses it.
  const reason = document.getElementById('reason');
  const reject = document.getElementById('reject');
  const reasonKey = reason ? reason.dataset.reasonKey : app && app.dataset.cycleId ? 'coral-reason-' + app.dataset.cycleId : null;
  if (reason && reject) {
    if (!reason.value.trim() && store.get(reasonKey)) { reason.value = store.get(reasonKey); reject.open = true; }
    reason.addEventListener('input', () => { if (reason.value.trim()) store.set(reasonKey, reason.value); else store.del(reasonKey); });
    reject.addEventListener('toggle', () => { if (reject.open) reason.focus(); });
    document.querySelectorAll('[data-reason]').forEach((b) => b.addEventListener('click', () => {
      reason.value = reason.value.trim() ? reason.value.trim() + ' ' + b.dataset.reason : b.dataset.reason;
      store.set(reasonKey, reason.value);
      reason.focus();
    }));
  } else if (reasonKey && store.get(reasonKey)) {
    const kept = store.get(reasonKey);
    const record = document.querySelector('[data-review-reason]');
    if (record && record.dataset.reviewReason === kept) {
      store.del(reasonKey); // it was recorded
    } else {
      const box = document.querySelector('[data-kept-reason]');
      if (box) {
        box.querySelector('[data-kept-reason-text]').textContent = kept;
        box.hidden = false;
        box.querySelector('[data-kept-reason-discard]').addEventListener('click', () => { store.del(reasonKey); box.hidden = true; });
      }
    }
  }

  // After a decision, focus its outcome; after a reload, restore the scroll position and focus.
  const outcome = document.getElementById('decision-error') || document.getElementById('decision-notice');
  const restore = store.get('coral-restore');
  if (restore) {
    store.del('coral-restore');
    try {
      const state = JSON.parse(restore);
      if (state.path === location.pathname + location.search) {
        window.scrollTo(0, state.y);
        const el = state.focus && document.getElementById(state.focus);
        if (el) el.focus({ preventScroll: true });
      }
    } catch { /* ignore */ }
  } else if (outcome) {
    outcome.focus();
  }
  const reloadKeepingPlace = () => {
    const active = document.activeElement;
    store.set('coral-restore', JSON.stringify({ path: location.pathname + location.search, y: window.scrollY,
      focus: active && active.id && active !== document.body ? active.id : null }));
    location.reload();
  };

  // Hide the floating "Decision required" pill while the decision panel is on screen.
  const pill = document.getElementById('jump-pill');
  const decision = document.getElementById('decision');
  if (pill && decision && 'IntersectionObserver' in window) {
    new IntersectionObserver(([entry]) => pill.classList.toggle('is-hidden', entry.isIntersecting), { threshold: 0.2 }).observe(decision);
  }

  // ---- Live updates (docs/design.md §6): read-only facts refresh in place, once per health-check interval. ----
  if (!app || !app.dataset.liveUrl) return;
  const interval = Math.max(2, Number(app.dataset.liveInterval) || 10) * 1000;
  const live = (name) => document.querySelectorAll('[data-live="' + name + '"]');
  const setText = (name, text) => live(name).forEach((el) => { if (text != null && el.textContent !== String(text)) el.textContent = text; });
  const notice = (name) => document.querySelector('[data-live-notice="' + name + '"]');
  const noticeText = (name, text) => { const el = document.querySelector('[data-live-text="' + name + '"]'); if (el) el.textContent = text; };
  let lastSuccess = Date.now();
  let lastObserved = null;
  let timer = null;

  // Showing a notice must not move what the operator is looking at: the focused field (or, without focus, the
  // first visible heading) keeps its place on screen, whichever box scrolls: the page or the review rail.
  const scrollerOf = (el) => {
    for (let n = el.parentElement; n && n !== document.body; n = n.parentElement) {
      const o = getComputedStyle(n).overflowY;
      if ((o === 'auto' || o === 'scroll') && n.scrollHeight > n.clientHeight) return n;
    }
    return null;
  };
  const keepInPlace = (change) => {
    const focused = document.activeElement;
    const anchor = focused && focused !== document.body ? focused
      : [...document.querySelectorAll('main h2, main h1')].find((h) => h.getBoundingClientRect().top >= 0);
    const before = anchor ? anchor.getBoundingClientRect().top : 0;
    change();
    if (!anchor) return;
    let delta = anchor.getBoundingClientRect().top - before;
    const box = scrollerOf(anchor);
    if (box && Math.abs(delta) >= 1) {
      const start = box.scrollTop;
      box.scrollTop = start + delta;
      delta -= box.scrollTop - start;
    }
    if (Math.abs(delta) >= 1) window.scrollBy({ top: delta, behavior: 'instant' });
  };

  const markChanged = (title, body) => {
    noticeText('changed-title', title);
    noticeText('changed-body', body);
    if (notice('changed').hidden) keepInPlace(() => { notice('changed').hidden = false; });
  };

  const staleReview = (data) => {
    const panel = document.getElementById('decision');
    if (panel) {
      panel.classList.add('is-stale');
      panel.querySelectorAll('[data-decision-action]').forEach((b) => { b.disabled = true; b.title = 'This review is out of date: reload first'; });
    }
    const parts = [];
    if (data.decision && !app.dataset.decision) parts.push((data.decision === 'APPROVED' ? 'Approved' : 'Rejected') + ' by ' + data.decidedBy + ' while you were reviewing.');
    if (data.patchId != null && String(data.patchId) !== app.dataset.patch) parts.push('A new patch (attempt ' + data.attemptNo + ') replaced the one shown.');
    if (data.status !== app.dataset.status) parts.push('The cycle is now ' + data.statusLabel + '.');
    const body = (parts.join(' ') + ' The decision buttons are off until you reload; your typed reason is kept.').trim();
    // The same notice inside the decision panel, where the operator is looking, with its own Reload button.
    noticeText('changed-inline-body', body);
    const inline = notice('changed-inline');
    if (inline) inline.hidden = false; // fixed position: it covers a corner of the page and shifts nothing
    app.dataset.stale = 'true';
    markChanged('This review is out of date', body);
  };

  const apply = (data) => {
    lastObserved = data.observedText;
    setText('observed', data.observedText);
    live('observed').forEach((el) => el.setAttribute('datetime', data.observedAt));
    setText('live-state', '· refreshes every ' + data.intervalSeconds + ' s');
    app.dataset.liveState = data.health.state === 'stale' ? 'stale' : 'live';
    notice('unavailable').hidden = true;

    // Health (Overview): what was checked, when, and whether that is still recent.
    const h = data.health;
    live('health').forEach((el) => { el.dataset.state = h.state; });
    live('health-state').forEach((el) => { el.dataset.tone = h.tone; });
    live('health-icon').forEach((el) => el.setAttribute('href', '/icons/sprite.svg#i-' + h.icon));
    setText('health-label', h.label);
    setText('health-checked', h.checkedText || 'None yet');
    setText('health-age', h.ageText);
    setText('health-detail', h.detail || '—');
    if (h.recent && h.recent.length) {
      setText('health-summary', h.recentOk + ' of ' + h.recent.length + ' recent checks passed, oldest on the left');
      live('health-bars').forEach((bar) => {
        bar.setAttribute('aria-label', 'Last ' + h.recent.length + ' checks: ' + h.recentOk + ' passed, ' + (h.recent.length - h.recentOk) + ' failed');
        if (bar.children.length === h.recent.length) h.recent.forEach((ok, i) => { bar.children[i].className = ok ? 'good' : 'bad'; });
      });
    }

    // Pause state on every page.
    if (data.paused) app.dataset.paused = 'true'; else delete app.dataset.paused;
    setText('paused-by', 'Paused by ' + data.pausedBy + ' · ' + data.pausedAtText + '.');
    if (data.attentionCount != null) {
      live('attention-count').forEach((el) => { el.hidden = data.attentionCount === 0; el.firstElementChild.textContent = data.attentionCount; });
    }

    // Has what this page shows changed?
    if (app.dataset.cycleId) {
      const changed = data.status !== app.dataset.status || String(data.patchId ?? '') !== app.dataset.patch
        || String(data.decision ?? '') !== app.dataset.decision;
      if (changed) staleReview(data);
      else if (data.activity !== app.dataset.activity) markChanged('New records for this cycle', 'Reload to see the latest deployment, validation or history records.');
    } else if (data.activity !== app.dataset.activity) {
      markChanged('New activity', 'Cycles changed since this page was loaded. Reload to see them.');
    }
  };

  const unavailable = (message) => {
    app.dataset.liveState = 'unavailable';
    noticeText('unavailable-body', message + (lastObserved ? ' The page still shows data read at ' + lastObserved + '.' : ''));
    notice('unavailable').hidden = false;
  };

  const poll = async () => {
    clearTimeout(timer);
    try {
      const response = await fetch(app.dataset.liveUrl, { headers: { Accept: 'application/json' }, cache: 'no-store', redirect: 'manual', credentials: 'same-origin' });
      if (response.type === 'opaqueredirect' || response.status === 401 || response.status === 403) {
        unavailable('Your session ended. Sign in again to continue.');
        return; // stop polling: nothing more can be read
      }
      if (!response.ok) throw new Error('the server answered ' + response.status);
      apply(await response.json());
      lastSuccess = Date.now();
    } catch (error) {
      unavailable('The last refresh failed (' + error.message + ').');
    }
    if (Date.now() - lastSuccess > interval * 3) app.dataset.liveState = 'unavailable';
    timer = setTimeout(poll, interval);
  };

  document.querySelectorAll('[data-live-reload]').forEach((b) => b.addEventListener('click', reloadKeepingPlace));
  document.querySelectorAll('[data-live-retry]').forEach((b) => b.addEventListener('click', poll));
  document.addEventListener('visibilitychange', () => { if (!document.hidden) poll(); });
  timer = setTimeout(poll, interval);
})();
