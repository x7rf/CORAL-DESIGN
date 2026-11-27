/* CORAL: small progressive enhancements. Every page works without this file. */
(() => {
  const root = document.documentElement;

  // Theme: System (no attribute), Light or Dark. The cookie lets the server render the choice on first paint.
  document.addEventListener('change', (event) => {
    const input = event.target.closest('input[data-theme-choice]');
    if (!input) return;
    const theme = input.value;
    if (theme === 'light' || theme === 'dark') root.dataset.theme = theme; else delete root.dataset.theme;
    document.cookie = 'coral-theme=' + theme + '; Path=/; Max-Age=31536000; SameSite=Lax';
    document.querySelectorAll('input[data-theme-choice]').forEach((i) => { i.checked = i.value === theme; });
  });

  // Sign in: show or hide the password.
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

  // Wrap toggle for diffs and logs.
  document.querySelectorAll('[data-wrap]').forEach((button) => button.addEventListener('click', () => {
    const on = button.getAttribute('aria-pressed') !== 'true';
    button.setAttribute('aria-pressed', String(on));
    document.getElementById(button.dataset.wrap).classList.toggle('no-wrap', !on);
  }));

  // Rejecting: quick reasons fill the field; opening the form focuses it.
  const reason = document.getElementById('reason');
  const reject = document.getElementById('reject');
  if (reason && reject) {
    reject.addEventListener('toggle', () => { if (reject.open) reason.focus(); });
    document.querySelectorAll('[data-reason]').forEach((b) => b.addEventListener('click', () => {
      reason.value = reason.value.trim() ? reason.value.trim() + ' ' + b.dataset.reason : b.dataset.reason;
      reason.focus();
    }));
  }

  // Hide the floating "Decision required" pill while the decision panel is on screen.
  const pill = document.getElementById('jump-pill');
  const decision = document.getElementById('decision');
  if (pill && decision && 'IntersectionObserver' in window) {
    new IntersectionObserver(([entry]) => pill.classList.toggle('is-hidden', entry.isIntersecting), { threshold: 0.2 }).observe(decision);
  }
})();
