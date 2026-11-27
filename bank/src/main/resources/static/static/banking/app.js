const layout = document.getElementById("layout");
const sidebarToggle = document.querySelector("[data-sidebar-toggle]");
const mobile = window.matchMedia("(max-width: 850px)");

if (layout && sidebarToggle) {
  let desktopCollapsed = false;
  try {
    desktopCollapsed = localStorage.getItem("bank-sidebar-collapsed") === "true";
  } catch {
    // The control still works when browser storage is unavailable.
  }
  const syncSidebar = () => {
    const expanded = mobile.matches ? layout.dataset.mobileOpen === "true" : !desktopCollapsed;
    sidebarToggle.setAttribute("aria-expanded", String(expanded));
  };
  layout.dataset.js = "true";
  layout.dataset.collapsed = String(desktopCollapsed);
  sidebarToggle.hidden = false;
  syncSidebar();

  sidebarToggle.addEventListener("click", () => {
    if (mobile.matches) {
      const opening = layout.dataset.mobileOpen !== "true";
      layout.dataset.mobileOpen = String(opening);
      if (opening) layout.querySelector(".sidebar nav a").focus();
    } else {
      desktopCollapsed = !desktopCollapsed;
      layout.dataset.collapsed = String(desktopCollapsed);
      try {
        localStorage.setItem("bank-sidebar-collapsed", String(desktopCollapsed));
      } catch {
        // Keep the current page preference.
      }
    }
    syncSidebar();
  });
  mobile.addEventListener("change", () => {
    layout.dataset.mobileOpen = "false";
    syncSidebar();
  });
  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape" && layout.dataset.mobileOpen === "true") {
      layout.dataset.mobileOpen = "false";
      syncSidebar();
      sidebarToggle.focus();
    }
  });
}

for (const menu of document.querySelectorAll("details.popover")) {
  menu.addEventListener("keydown", (event) => {
    if (event.key === "Escape" && menu.open) {
      event.stopPropagation();
      menu.open = false;
      menu.querySelector("summary").focus();
    }
  });
  document.addEventListener("click", (event) => {
    if (menu.open && !menu.contains(event.target)) menu.open = false;
  });
}

const passwordToggle = document.querySelector("[data-password-toggle]");
if (passwordToggle) {
  const password = document.getElementById(passwordToggle.getAttribute("aria-controls"));
  passwordToggle.hidden = false;
  passwordToggle.addEventListener("click", () => {
    const visible = password.type === "password";
    password.type = visible ? "text" : "password";
    passwordToggle.setAttribute("aria-pressed", String(visible));
    passwordToggle.setAttribute("aria-label", visible ? "Hide password" : "Show password");
  });
}

const postingForm = document.querySelector("[data-posting-form]");
if (postingForm) {
  const submit = postingForm.querySelector('button[type="submit"]');
  const status = postingForm.querySelector("[data-posting-status]");
  const original = submit.textContent;
  postingForm.addEventListener("submit", () => {
    submit.disabled = true;
    submit.textContent = "Submitting…";
    status.textContent = "Submitting transaction.";
  });
  window.addEventListener("pageshow", () => {
    submit.disabled = false;
    submit.textContent = original;
    status.textContent = "";
  });
}
