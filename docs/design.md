# CORAL Operator Experience: Design Specification

| | |
|---|---|
| **Stage** | Prompt 02: visual design and browser preview. The working backend comes in later prompts. |
| **Preview** | [`docs/design-preview.html`](design-preview.html). Open it in any current browser; it works offline. |
| **Inputs** | Requirements: [`requirements.md`](requirements.md), [`traceability.md`](traceability.md) and [`decisions.md`](decisions.md).<br>Stack: [`AGENTS.md`](../AGENTS.md).<br>Brand: the team's private brand guide, *CORAL Brand Identity, UI and Iconography*. It is **not** committed; this document records only the values taken from it. |
| **Stack** | **Java is a team requirement for the backend.**<br>Java 21, Spring Boot MVC, Spring Security, Maven Wrapper, SQLite via JDBC.<br>Thymeleaf, CSS custom properties and minimal JavaScript.<br>The web app and the worker run in one JVM; candidate builds run in the separate isolated validator. |
| **Data** | Every name, time, version and code line in the preview is synthetic. The review case is scenario S2 from `requirements.md` §6. |

---

## 1. Design principles

1. **Decision first.** Cycle History answers four questions above the fold, in this order:
   - What failed?
   - What does Gemini propose changing?
   - Did the tests pass?
   - Is a decision required?

   On desktop, the Approve and Reject controls never leave the screen while the operator reads the diff.
2. **Quiet when done, loud when it needs you.** Healed cycles use a neutral chip. Amber marks work waiting for an operator, and red marks failures.
3. **Colour is never alone.** Every status and risk colour comes with an icon and a text label. Risk also has a 1–3 bar meter.
4. **Glass for navigation, solid for evidence.**
   - *Glass:* the navigation tabs, theme switch, phone dock and floating "Decision required" pill.
   - *Solid:* logs, diffs, test output and approval controls.
5. **AI and human actions are distinguishable.**
   - Gemini's diagnosis and patch carry a dashed **Written by Gemini** tag.
   - Operator actions carry the operator's username.
   - System transitions are labelled **System**.
6. **Server-rendered and small.** Every screen is plain Thymeleaf HTML. JavaScript only adds conveniences, and everything important works without it.

**From the team's UI/UX technique reference** (selected, not exhaustive):

| | Techniques |
|---|---|
| **Adopted** | Liquid Glass used selectively<br>Semantic colour tokens<br>System, Light and Dark themes<br>Bento-style "at a glance" answer cards<br>Human-in-the-loop approval<br>AI action preview (the diff)<br>Human vs AI action indicators<br>Execution timeline<br>Data-freshness indicators<br>Skeleton loading<br>Smart empty states<br>Sticky table headers<br>Reduced-motion support<br>Keyboard-first focus |
| **Left out on purpose** | Command palette<br>Drag-and-drop or configurable dashboards<br>Parallax<br>Animated counters<br>An AI copilot chat<br>Glass on content surfaces |

The left-out techniques add work or distraction, and none of them helps the one decision this console exists for.

---

## 2. Brand foundations

### 2.1 Logo

The mark has three layers, and only their colours change between variants:
- **Ring:** an open "C".
- **Gauge and key:** the arc segment, plus the dot and stem.
- **Wordmark:** "CORAL".

| Variant | Ring | Gauge and key | Wordmark | Used on |
|---|---|---|---|---|
| Primary (light) | Deep Emerald `#064E3B` | Primary Green `#10B981` | Dark Charcoal `#111827` | Light theme |
| Dark background | Primary Green `#10B981` | White | White | Dark theme |
| App icon / favicon | Bright Green `#34D399` on a Deep Emerald tile | White | none | Browser tab, 24–160 px |

**How the preview draws it.** The preview uses one inline SVG `<symbol>`, and each layer is filled by a token (`--logo-ring`, `--logo-accent`, `--logo-word`). The logo therefore switches with the theme without a second file.

**Source of the artwork.** The brand guide supplies the logo only as raster artwork; its SVG kit was not provided. The paths were therefore **traced from the guide's primary logo**, and the brand colours were applied exactly. Replace them with the official SVG from the kit when it arrives: keep the three layers and the token fills.

**Rules**
- Minimum height: 28 px for the full logo in the header and 34 px on the sign-in card.
- On phones, use the mark alone at 32 px.
- Keep clear space of at least the ring's stroke width on every side.
- Never recolour the logo outside the three variants.

### 2.2 Colour

All brand colours are taken from the guide.

| Name | Hex | Role |
|---|---|---|
| Deep Emerald | `#064E3B` | Primary action, focus and links in Light |
| Primary Green | `#10B981` | Decorative accents only on white |
| Bright Green | `#34D399` | Primary action, focus and links in Dark |
| Dark Charcoal | `#111827` | Text in Light; surfaces in Dark |
| White | `#FFFFFF` | Surfaces in Light; text on Deep Emerald |
| *Canvas (sampled)* | `#F4F6F5` | The guide's page background, used as the Light canvas |

**Brand pairings honoured:**
- Dark Charcoal on White, 17.74:1.
- White on Deep Emerald, 9.72:1.
- Dark Charcoal on Bright Green, 9.23:1.
- Deep Emerald focus rings on light surfaces, and Bright Green on dark ones.
- Primary Green is never used for text on white.

The brand palette has no warning or danger hues, so we added amber and red for semantic states (§3).

### 2.3 Typography

| Use | Family | Fallbacks |
|---|---|---|
| Interface | **Avenir Next** (brand) | Avenir, Segoe UI Variable, Segoe UI, system-ui, Roboto, Helvetica Neue, Arial |
| Code, IDs, problem types, times | **PT Mono** (brand) | ui-monospace, SF Mono, Menlo, Consolas, Liberation Mono |

**No font files are shipped (CON-06).**
- Avenir Next is a licensed Apple system font; other devices use the fallbacks.
- PT Mono is under the OFL, so the team may self-host it later under `static/fonts/`. Never load it from a third-party CDN, because the demo must run offline.

### 2.4 Icons

**Construction** (brand rules):
- 24 × 24 master frame with a 20 × 20 live area.
- 2 px centred stroke with round caps and joins.
- Drawn at 16, 20 or 24 px from the same SVG.
- Icon-only controls are 44 × 44 px and have an accessible name.
- Decorative icons have `aria-hidden="true"`.

**Names.** The preview uses kit names wherever the kit has the icon:

`overview`, `repairs`, `check-circle`, `alert-circle`, `info-circle`, `clock`, `activity`, `pause-circle`, `arrow-right`, `arrow-left`, `chevron-down`, `close`, `user`, `shield`, `notifications`, `documentation`

**Proposed additions to the kit** (drawn to the same rules):

`sun`, `moon`, `monitor`, `eye`, `eye-off`, `sparkle` (AI), `rollback`, `x-circle`, `play-circle`, `file-code`, `terminal`, `wrap`, `log-out`, `refresh`, `release`, `chevron-right`, `arrow-down`

In the app, all of them live in one sprite (`static/icons/sprite.svg`) referenced with `<use href>`.

### 2.5 Motifs

| Motif | Where | Notes |
|---|---|---|
| Route map | Fixed behind the top 260 px of the canvas | Gives the glass something to refract. It fades out, is decorative, and is hidden from assistive tech. |
| Focus grid | Empty states | none |

Both use the `--motif-*` tokens.

---

## 3. Theme tokens

**How the theme is chosen**
- `:root` holds every token as `light-dark(<light>, <dark>)`, with `color-scheme: light dark`, so **System** follows the OS.
- `<html data-theme="light">` or `data-theme="dark"` forces a theme.
- The switch is a native radio group (System, Light, Dark).
- The app stores the choice in a `coral-theme` cookie, and Thymeleaf renders it on the `<html>` element (`th:attr="data-theme=${theme}"`) so there is no flash. When the choice is System, the attribute is omitted.
- The preview stores the choice in `localStorage` instead.

Values below are the exact values used in the preview's CSS.

| Group | Token | Light | Dark | Use |
|---|---|---|---|---|
| Brand | `--brand-deep-emerald` | `#064E3B` | `#064E3B` | Brand colour (fixed) |
| Brand | `--brand-primary-green` | `#10B981` | `#10B981` | Brand colour (fixed) |
| Brand | `--brand-bright-green` | `#34D399` | `#34D399` | Brand colour (fixed) |
| Brand | `--brand-dark-charcoal` | `#111827` | `#111827` | Brand colour (fixed) |
| Brand | `--brand-white` | `#FFFFFF` | `#FFFFFF` | Brand colour (fixed) |
| Canvas & surface | `--canvas` | `#F4F6F5` | `#0B1019` | Page background (light value sampled from the brand guide) |
| Canvas & surface | `--surface` | `#FFFFFF` | `#111827` | Cards, panels, approval controls |
| Canvas & surface | `--surface-muted` | `#EEF2F0` | `#182131` | Table headers, chips, quiet fills |
| Canvas & surface | `--surface-sunken` | `#F7F9F8` | `#0D131E` | Logs, code diffs, test output |
| Glass | `--glass-bg` | `rgba(255,255,255,0.72)` | `rgba(17,24,39,0.70)` | Liquid Glass fill (nav tabs, floating controls) |
| Glass | `--glass-border` | `rgba(255,255,255,0.85)` | `rgba(255,255,255,0.12)` | Glass inner edge |
| Glass | `--glass-edge` | `rgba(17,24,39,0.10)` | `rgba(0,0,0,0.45)` | Glass outer hairline |
| Glass | `--glass-highlight` | `rgba(255,255,255,0.95)` | `rgba(255,255,255,0.10)` | Top specular highlight (inset) |
| Glass | `--glass-selected` | `#FFFFFF` | `#243044` | Selected tab lens (solid) |
| Glass | `--glass-fallback` | `#FFFFFF` | `#141C2B` | Solid fill when glass is unavailable or reduced |
| Text | `--text` | `#111827` | `#F3F4F6` | Body text, headings, glass labels |
| Text | `--text-muted` | `#4B5563` | `#A9B2BF` | Secondary text |
| Text | `--text-subtle` | `#5D6673` | `#8E98A6` | Metadata, line numbers (min 4.5:1) |
| Text | `--text-on-accent` | `#FFFFFF` | `#111827` | Text on the primary action |
| Text | `--text-link` | `#064E3B` | `#34D399` | Links, eyebrows, active nav label |
| Border | `--border` | `#DDE3E0` | `#253043` | Separators (decorative) |
| Border | `--border-strong` | `#C3CCC7` | `#334055` | Card emphasis, table frame |
| Border | `--border-control` | `#6B7280` | `#7C8798` | Inputs and control boundaries (min 3:1) |
| Focus | `--focus-ring` | `#064E3B` | `#34D399` | 2 px focus ring (brand rule: Deep Emerald on light, Bright Green on dark) |
| Focus | `--focus-halo` | `rgba(16,185,129,0.35)` | `rgba(52,211,153,0.35)` | Outer halo so focus also reads on glass |
| Accent | `--accent` | `#064E3B` | `#34D399` | Primary action fill |
| Accent | `--accent-hover` | `#053B2D` | `#6EE7B7` | Primary action hover |
| Accent | `--accent-soft` | `#E3F7EE` | `#12302A` | Selected rows, soft highlights |
| Accent | `--accent-decor` | `#10B981` | `#10B981` | Decorative accents and motifs only (not text) |
| State · success | `--success-fg` | `#065F46` | `#6EE7B7` | Passed checks, Healed |
| State · success | `--success-bg` | `#E3F5EC` | `#10291F` |  |
| State · success | `--success-border` | `#9EDCC0` | `#1E5A45` |  |
| State · success | `--success-icon` | `#047857` | `#34D399` |  |
| State · info | `--info-fg` | `#064E3B` | `#6EE7B7` | Repair work in progress (brand “In progress”) |
| State · info | `--info-bg` | `#E8FAF2` | `#0F2A2A` |  |
| State · info | `--info-border` | `#A7F3D0` | `#1D5148` |  |
| State · info | `--info-icon` | `#047857` | `#34D399` |  |
| State · warning | `--warning-fg` | `#92400E` | `#FCD34D` | Awaiting approval, Medium risk, stale data, paused |
| State · warning | `--warning-bg` | `#FEF3C7` | `#2E2410` |  |
| State · warning | `--warning-border` | `#F2C46B` | `#6B5217` |  |
| State · warning | `--warning-icon` | `#B45309` | `#FBBF24` |  |
| State · danger | `--danger-fg` | `#991B1B` | `#FCA5A5` | High risk, Unresolved, Rolled Back, failed checks, errors |
| State · danger | `--danger-bg` | `#FDE8E6` | `#351A1F` |  |
| State · danger | `--danger-border` | `#F1A9A2` | `#7A2E36` |  |
| State · danger | `--danger-icon` | `#B91C1C` | `#F87171` |  |
| State · neutral | `--neutral-fg` | `#374151` | `#D1D5DB` | Low risk, Healed chip fill, not-yet-classified |
| State · neutral | `--neutral-bg` | `#EEF2F0` | `#1D2636` |  |
| State · neutral | `--neutral-border` | `#D3DAD6` | `#354157` |  |
| Diff | `--diff-add-bg` | `#E6F6EE` | `#0F2A21` | Added line |
| Diff | `--diff-add-marker` | `#047857` | `#34D399` | “+” marker |
| Diff | `--diff-del-bg` | `#FDECEA` | `#331A1E` | Removed line |
| Diff | `--diff-del-marker` | `#B91C1C` | `#F87171` | “−” marker |
| Diff | `--diff-hunk-bg` | `#EEF2F0` | `#182131` | Hunk header |
| Elevation | `--shadow-color` | `rgba(17,24,39,0.08)` | `rgba(0,0,0,0.50)` | Card shadow colour |
| Elevation | `--shadow-float-color` | `rgba(6,78,59,0.16)` | `rgba(0,0,0,0.55)` | Floating glass shadow colour |
| Motif | `--motif-dot` | `rgba(6,78,59,0.16)` | `rgba(52,211,153,0.14)` | Dot grid behind glass (decorative) |
| Motif | `--motif-line` | `#10B981` | `#34D399` | Route-map strong line (decorative) |
| Motif | `--motif-line-soft` | `rgba(16,185,129,0.45)` | `rgba(16,185,129,0.55)` | Route-map secondary line (decorative) |
| Motif | `--motif-gray` | `rgba(75,85,99,0.35)` | `rgba(169,178,191,0.30)` | Route-map thin line (decorative) |
| Logo | `--logo-ring` | `#064E3B` | `#10B981` | Logo ring |
| Logo | `--logo-accent` | `#10B981` | `#FFFFFF` | Logo gauge and key |
| Logo | `--logo-word` | `#111827` | `#FFFFFF` | Wordmark |

**Non-colour tokens**

| Token | Value |
|---|---|
| `--font-sans` / `--font-mono` | see §2.3 |
| `--text-xs` / `sm` / `md` / `lg` / `xl` | `.75rem` / `.875rem` / `1rem` / `1.125rem` / `1.375rem` |
| `--text-2xl` (page titles) | `clamp(1.5rem, 1.15rem + 1.4vw, 2rem)` |
| `--text-display` (fault title on Cycle History) | `clamp(1.75rem, 1.3rem + 2vw, 2.5rem)` |
| `--text-code` | `.8125rem` |
| Line height | `1.2` headings · `1.35` snug · `1.5` body · `1.6` code |
| Weights | 400 body · 500 pending labels · 600 labels and buttons · 700 headings, chips, eyebrows |
| `--tracking-eyebrow` | `.08em`, uppercase |
| `--space-1` … `--space-16` | 4 · 8 · 12 · 16 · 20 · 24 · 32 · 40 · 48 · 64 px |
| `--radius-sm` / `md` / `lg` / `xl` / `pill` | 6 / 10 / 14 / 20 / 999 px |
| `--target-min` | 44 px (brand touch target) |
| `--glass-blur` / `--glass-saturate` | 18 px / 160 % |
| `--shadow-card` | `0 1px 2px` and `0 2px 6px` in `--shadow-color` |
| `--shadow-float` | `0 12px 32px --shadow-float-color`, plus `0 2px 8px --shadow-color` |
| `--dur-fast` / `--dur-base` / `--ease` | 120 ms / 200 ms / `cubic-bezier(.2,0,0,1)`. Both durations are 0 under reduced motion. |
| `--header-h` | 84 px (72 px on phones). This is also the `scroll-padding-top` base, so focused elements never hide under the sticky header. |
| `--content-max` / `--rail-w` | 1320 px / 380 px |

**Contrast** (WCAG 2.2 AA). This table is computed from the token values above; it is the lowest ratio for each pair across every surface it is used on.

| Pair | Needs | Light (min) | Dark (min) |
|---|---|---|---|
| Body text (`--text`) on canvas, surface, muted, sunken and tone fills | 4.5:1 | 15.09:1 | 12.07:1 |
| `--text-muted` on canvas, surfaces | 4.5:1 | 6.69:1 | 7.54:1 |
| `--text-subtle` on canvas, surfaces, diff fills | 4.5:1 | 5.08:1 | 5.24:1 |
| `--text-link` on canvas, surfaces, selected tab | 4.5:1 | 8.61:1 | 6.91:1 |
| `--text-on-accent` on `--accent` / hover | 4.5:1 | 9.72:1 | 9.23:1 |
| `--success-fg` on its fill and on surface | 4.5:1 | 6.78:1 | 10.14:1 |
| Success icon on its fill and surface | 3:1 | 4.84:1 | 8.04:1 |
| `--info-fg` on its fill and on surface | 4.5:1 | 8.97:1 | 9.95:1 |
| Info icon on its fill and surface | 3:1 | 5.06:1 | 7.89:1 |
| `--warning-fg` on its fill and on surface | 4.5:1 | 6.37:1 | 10.58:1 |
| Warning icon on its fill and surface | 3:1 | 4.51:1 | 9.14:1 |
| `--danger-fg` on its fill and on surface | 4.5:1 | 7.07:1 | 8.39:1 |
| Danger icon on its fill and surface | 3:1 | 5.50:1 | 5.76:1 |
| `--neutral-fg` on its fill and on surface | 4.5:1 | 9.13:1 | 10.31:1 |
| `+` marker on added line | 3:1 | 4.90:1 | 7.95:1 |
| `−` marker on removed line | 3:1 | 5.66:1 | 5.81:1 |
| Input / control border on canvas and surfaces | 3:1 | 4.28:1 | 4.44:1 |
| Focus ring on canvas and surfaces | 3:1 | 8.61:1 | 8.40:1 |
| Primary button against surface | 3:1 | 9.72:1 | 9.23:1 |
| Text on glass (worst case underneath) | 4.5:1 | 9.57:1 | 6.29:1 |
| Focus ring on glass (worst case underneath) | 3:1 | 5.24:1 | 3.60:1 |

**How the contrast numbers were produced**
- 150 token pairs were checked, and all pass: at least 4.5:1 for text and at least 3:1 for icons, borders and focus rings.
- "Text on glass" is the worst case of glass composited over the most extreme content that can scroll beneath it. That covers canvas, surface, the primary button, charcoal text, Bright Green, and the danger and warning fills.

---

## 4. Liquid Glass

**Used on**
- The floating header bar that holds the navigation tabs.
- The theme switch on the sign-in page.
- The phone bottom dock.
- The floating "Decision required" pill, at every width while a decision is required and the decision panel is off screen.

**Never used on** logs, stack traces, diffs, test output, validation results, decision controls, tables or cards.

**Recipe**

```css
.glass {
  background: var(--glass-bg);
  border: 1px solid var(--glass-border);
  backdrop-filter: blur(18px) saturate(160%);
  box-shadow: inset 0 1px 0 var(--glass-highlight), 0 0 0 1px var(--glass-edge), var(--shadow-float);
}
```

The selected tab uses a solid "lens" (`--glass-selected`) so the current page never depends on what scrolls behind the glass. Labels on glass use `--text` only, never muted text.

**Solid fallback**

The glass becomes `--glass-fallback` with no blur in any of these cases:
- `backdrop-filter` is unsupported (`@supports not`);
- `prefers-reduced-transparency: reduce`;
- `forced-colors: active` (system colours and visible borders);
- `data-glass="off"` on `<html>`. This is the switch the preview's "Show solid glass fallback" button uses, and a future user setting can use it too.

---

## 5. Components

Each component lists its Thymeleaf fragment name; implementation is in §8.

| Component | Fragment | Notes |
|---|---|---|
| App header | `layout :: header` | Floating glass bar: logo, tabs, theme switch, avatar with username, Sign out. Sign out is a POST form with a CSRF token (FR-28). |
| Nav tabs | `layout :: tabs` | Links with `aria-current="page"`. Repair cycles shows a count of cycles needing attention. On phones the tabs move to the bottom dock. |
| Theme switch | `layout :: theme` | A `fieldset` of three radios, so arrow keys work natively. Labels collapse to icons below 1080 px but keep their accessible names. |
| Status chip | `chips :: status(s)` | See the mapping below. |
| Risk chip | `chips :: risk(r)` | Low: neutral, 1 bar. Medium: amber, 2 bars. High: red, 3 bars. Before classification it shows "Not classified" as muted text. |
| Problem type | `chips :: ptype(t)` | PT Mono, bold. Line breaks are allowed after `_`. |
| AI / human / system tag | `chips :: actor(a)` | Dashed **Written by Gemini** tag with a sparkle icon; solid tag with the username; plain **System** tag. |
| Buttons | none | **Primary** (accent fill). **Secondary** (outlined). **Danger** (outlined, red text). **Ghost**. **Small** is 36 px; all others are 44 px. Disabled is 50 % opacity with `not-allowed`. |
| Banner | `ui :: banner(tone, title, body)` | Tones: info, success, warning, danger, neutral. Errors use `role="alert"`; stale, paused and info use `role="status"`. |
| Answer card | `cycle :: glance` | Four linked cards: What failed, Gemini proposes, Tests, Decision. The Decision card is amber while a decision is required. |
| Lifecycle stepper | `cycle :: stepper` | The 8 stages with actual times and notes such as attempt counts. Done: filled with a check. Current: ring in the status tone. Pending: dashed. Failed: red with ×. Desktop shows one row; phones show 2 columns × 4 rows. |
| Validation checklist | `cycle :: checks` | Protected files, Build, Regression suite, Targeted test and Release. Each row has an icon, a label and a detail. |
| Decision panel | `cycle :: decision` | Explains why approval is required and what Approve will do (deploy now, or queue while paused). **Approve** is primary. **Reject with a reason** is a `<details>` disclosure: quick-reason chips, a required textarea (max 500 characters), and an inline error. Ends with "Recorded as ‹username›". |
| Decision record | `cycle :: record` | "Approved by" or "Rejected by", with username, full timestamp and the reason in a quote. |
| Diff viewer | `code :: diff` | **Layout:** file header with the path (breaks only after `/`), `+n −m`, and a money-class tag. Each line has old number, new number, a `+`/`−` marker and code. **Colour:** tint plus marker plus a screen-reader prefix ("Added:"/"Removed:"). **Wrapping:** wrap is on by default; with "Wrap lines" off, the block scrolls inside itself. **Phones:** the old-line column is hidden. |
| Stack trace | `code :: trace` | Exception line in red. Bank frames (`com.bank.*`) are bold; framework frames are muted and collapsed into "… n frames hidden". Hanging indent of 8 ch; very long tokens break anywhere. |
| Evidence log | `cycle :: log` | Columns: time, level and message. On phones the message takes its own full-width row. |
| Status history | `cycle :: history` | Newest first. Each row shows time, from → to, actor tag and note (FR-23). |
| Cycle table / cards | `cycles :: table` | A real `<table>` with a caption and a sticky header (≥ 1080 px). The whole row is clickable through the first cell's link, which is also the keyboard focus target. Below 1080 px each row becomes a card. |
| Empty state | `ui :: empty` | Focus-grid motif, a title, one sentence and an optional link. |
| Skeleton | `ui :: skeleton` | `role="status"` with a screen-reader message. The shimmer stops under reduced motion. |
| Freshness | `ui :: freshness` | "Updated hh:mm:ss" with a refresh icon. It turns into a stale banner after 3 × the check interval. |
| Jump pill | `cycle :: jump` | Glass, only while a decision is required. It links to `#decision` and hides once the decision panel is on screen. On desktop it sits over the rail column; on a phone it sits above the dock. (Prompt 07: shown on desktop too, because the first screen of a long case head does not reach the pinned decision panel.) |

**Status chips: one mapping, used everywhere**

| Status (v14) | Tone | Icon | Label |
|---|---|---|---|
| Detected | info | clock | Detected |
| Localized | info | activity | Localized |
| Repairing | info | activity | Repairing |
| Validating | info | activity | Validating |
| Awaiting Approval | **warning** | alert-circle | Awaiting approval |
| Deploying | info | activity | Deploying |
| Observing | info | eye | Observing |
| Healed | done (neutral fill, green check) | check-circle | Healed |
| Unresolved | **danger** | x-circle | Unresolved |
| Rolled Back | **danger** | rollback | Rolled back |
| Flag: queued (D-05) | neutral | clock | Queued #n |
| Flag: rollback not verified (D-04) | **danger** | alert-circle | Rollback not verified |

---

## 6. Screens

The breakpoints are mobile-first:

| Name | Width |
|---|---|
| Phone | below 640 px |
| Tablet | 640–1079 px |
| Desktop | 1080 px and wider |

Content keeps the same DOM order at every size, so the reading order and keyboard order always match.

### 6.1 Cycle History (`GET /cycles/{id}`) · FR-14, FR-21–FR-25, NFR-01

**Purpose.** One page where the operator sees what failed, what Gemini changed, whether the tests passed, and decides.

```
DESKTOP ≥ 1080
┌─ glass header: CORAL · [Overview] [Repair cycles 4] ·············· [System|Light|Dark]  OR ops.reviewer  Sign out ─┐
  Repair cycles › Cycle #12
  ① REPAIR CYCLE #12 · KNOWN PROBLEM TYPE                                       (eyebrow, Deep Emerald)
  ② TransferService.fee() throws ArithmeticException                            (display size: the fault)
  ③ Non-terminating decimal expansion… · 3 occurrences since 10:15:02          (mono, muted)
  ④ [TRANSFER_FEE_DIVISION] [! Awaiting approval] [▮▮▮ High risk]  ⏱ Last update 10:18:47
  ⑤ 🛡 Why High risk: the patch changes TransferService, a transfer class…
  ⑥ ●──●──●──●──◉──○──○──○   Detected … Awaiting approval (since 10:18:47) … Outcome
  ⑦ [WHAT FAILED] [GEMINI PROPOSES] [TESTS ✓ All passed] [DECISION ! Required from you]   ← amber
  ┌─ main column ─────────────────────────────┐  ┌─ rail: sticky, solid ────────┐
  │ ⑧ Diagnosis              [Written by Gemini]│  │ ⑪ Validation  ✓ All passed  │
  │   faulty method · cause · evidence cited    │  │   ✓ Protected files          │
  │ ⑨ Proposed change  [Written by Gemini · 2/3]│  │   ✓ Build 41 s               │
  │   summary · path +3 −1 [Transfer class]     │  │   ✓ Regression 40/40         │
  │   ┌ diff (solid, wrap toggle) ┐             │  │   ✓ Targeted test            │
  │   earlier attempt (collapsed)               │  │   ⊸ Release a1b2c3d          │
  │ ⑬ Evidence: log entries + stack trace       │  │ ⑫ Your decision  (amber bar) │
  │ ⑭ Test output (collapsed)                   │  │   why · what Approve does    │
  │ ⑮ Status history (time · from→to · actor)   │  │   [✓ Approve and deploy]     │
  └─────────────────────────────────────────────┘  │   [⊗ Reject with a reason ▾] │
                                                    │   Recorded as ops.reviewer   │
                                                    └──────────────────────────────┘
TABLET 640–1079: one column. ⑪ and ⑫ sit side by side in one card, right after ⑨,
                 then ⑬ ⑭ ⑮. A glass "Decision required ↓" pill floats until ⑫ is on screen.
PHONE  < 640   : one column. Stepper in 2 × 4. Answer cards stacked. Diff hides old line numbers
                 and wraps. ⑪ then ⑫ stacked. Glass dock at the bottom, with the pill just above it.
```

**Annotations**
- **② The title.** It is the largest type on the page and is built as `<Exception> in <Class>.<method>()`, derived from the top bank frame. No AI is needed for it.
- **④ Facts.** Problem type, status and risk are always chips with a text label.
- **⑤ Risk reason.** This line comes from the rule that fired (FR-13):
  - Unmatched;
  - money class `‹name›`;
  - multiple files.
- **⑥ Stepper.** It shows the *actual* path: attempt counts, the failed validation, and skipped stages. For a Low-risk patch, Awaiting approval shows "skipped (Low risk)". The full log is ⑮.
- **⑦ At a glance.** Each card is a link to its section. The Decision card is amber while action is required, and green or red once decided.
- **⑨ Proposed change.** The one-line summary is Gemini's own explanation. It needs a small backend addition (§8.4).
- **⑪ and ⑫ sit together, on solid surfaces.**
  - *Desktop:* while a decision is required, the rail is sticky and the decision panel is pinned to its foot, so after scrolling to the diff, the test result and the Approve button are still on screen (verified in §9). Otherwise the rail scrolls with the page, so nothing in it is out of reach.
  - *Where Approve sends the patch:* approval puts the reviewed patch in the deployment queue, and CORAL deploys it automatically, at once when nothing else is deploying, being observed or rolling back (FR-15, FR-17). The button reads **Approve and queue patch n**. While deployment is paused it reads **Approve patch n: it waits while paused**, the panel says the patch would wait as Queued #n until an operator resumes, and after approval the record and the queue chip say "waiting (paused)". (Prompt 08: the earlier text "High-risk patches are never deployed automatically" was wrong: approved patches deploy automatically.)
  - *Rejecting:* the reason field is required, and quick-reason chips fill it with one tap. The decision and the reason are recorded with the username (D-06).
- **After a decision.** ⑫ is replaced by a decision record: "Approved by ops.reviewer · 27 Nov 2026, 10:24:51 AST", or "Rejected by …" with the reason in a quote. ⑮ gains the transition with the operator's tag.

**States**

| State | Treatment |
|---|---|
| Loading | Header skeleton, plus skeleton cards for ⑧, ⑨ and ⑪. |
| No patch yet (Detected, Localized, Repairing) | ⑨ is an empty state: "Gemini hasn't proposed a patch yet", with the current status. ⑪ shows the baseline once it has run. ⑫ is hidden. |
| Unmatched | Neutral banner: "No targeted test for this fault". It explains why risk is always High. |
| Decision required | Amber Decision card, amber bar on ⑫, and the jump pill. |
| Approved, queued | Decision record plus "Queued #n". The status stays Awaiting approval until deployment starts (D-05). |
| Stale | The page polls the cycle's status every check interval. If the status, the patch or the decision changed, a fixed warning notice reads "This review is out of date" and says what changed (for example "Approved by ops.check while you were reviewing"), with a **Reload** button. The decision controls are disabled; a typed rejection reason stays in the field and in the tab's session storage; focus and the field's place on screen do not move. After Reload, the page returns to the same scroll position and offers the unsent reason if the form is gone. |
| Decision not saved | The server answers 409 when the status is no longer Awaiting Approval. A danger banner reads "Your decision was not recorded… Nothing was deployed." |
| Rollback not verified | A danger banner "Action needed: rollback not verified" explains what failed and notes that deployment was paused (D-04). |
| Not found | Empty state "Cycle #n doesn't exist", with a link back to the list. |

### 6.2 Sign in (`GET /login`) · FR-27, NFR-03, NFR-04

```
           ┌──────────────────────────────┐           [◻ System|☼ Light|☾ Dark]  ← glass, top-right
           │  CORAL logo                  │
           │  Sign in                     │
           │  Operator console for CORAL… │
           │  (state banner, if any)      │
           │  Username  [ops.reviewer   ] │
           │  Password  [••••••   👁 Show]│
           │  [        Sign in          ] │
           │  Only CORAL operators…       │
           └──────────────────────────────┘
```

**Layout**
- The card is centred on the canvas, with the route-map motif behind it.
- It is 440 px wide at most and full width on phones.

**Fields**
- Labels are visible and sit above the fields.
- Username uses `autocomplete="username"` and password `current-password`.
- The password field has a **Show** toggle (`aria-pressed`).

**States**

| State | Treatment |
|---|---|
| Default | none |
| Submitting | The button is disabled, with the label "Signing in…". |
| **Invalid credentials** | A danger banner (`role="alert"`, focused) reads "Sign-in failed. The username or password is incorrect." Both inputs get `aria-invalid`. The username is kept and the password cleared. The message never says which field was wrong. |
| Session ended | Warning banner. |
| Signed out | Success banner: "Detection and repair keep running without you." |

### 6.3 Overview (`GET /`) · FR-02, FR-18, FR-24, NFR-02

```
DESKTOP
  OPERATOR CONSOLE · Overview · ⟳ Updated 10:21:34 · checks every 10 s
  ┌ ① NEXT ACTION (amber edge) ─────────────────────────────────────────────────────────┐
  │ Review the patch for cycle #12 · High risk · all tests passed · waiting since 10:18 [Review patch →] │
  ┌ ② Target health ───────────────┐ ┌ ③ Automatic deployment        [Running] ──────────┐
  │ ✓ Healthy                      │ │ Low-risk and approved patches deploy one at a time  │
  │ Last check 10:21:30 · 4 s ago  │ │ ✓ Keeps running: detection, diagnosis, patching,    │
  │ Every 10 s · release a1b2c3d   │ │   validation, approvals                            │
  │ ▮▮▮▮▮▮▮▮▮▮ 30 of 30 checks OK   │ │ ⏸ Waits: new deployments only (queue)             │
  └────────────────────────────────┘ │ [⏸ Pause deployment]                               │
  ┌ ④ Needs attention 4 ───────────────────────┐ ┌ ⑤ Active repair work 2 ───────────┐
  │ #12 … [Awaiting approval][High risk]  10:18 ›│ │ #13 … [Validating] attempt 1 of 3 │
  │ #9  … [Rolled back] rollback verified 09:12 ›│ │ ▬▬▭▭▭ stage 0:42 of 5:00           │
  │ #8  … [Unresolved] baseline failed    08:55 ›│ │ #14 … [Detected] waiting for worker│
  └──────────────────────────────────────────────┘ └────────────────────────────────────┘
TABLET: ② | ③ side by side; ④ and ⑤ full width. PHONE: one column in the same order.
```

**Annotations**
- **① Next action.** Shown only when an operator decision exists. With several, it shows the oldest and adds "+n more". When nothing needs anyone, it is replaced by a quiet line: "Nothing needs you right now".
- **② Health strip.** Each bar is one of the last 30 checks: green for OK, red for failed. A text summary follows. Health failures alone never open a cycle (D-08).
- **③ Pause and resume (FR-18).**
  - The card always explains that **pausing stops new deployments only**. Detection, diagnosis, patch generation, validation and approvals continue; ready patches queue.
  - While paused, every app page shows a warning banner: "Automatic deployment is paused — Paused by ‹user› at ‹time›… CORAL is still detecting, diagnosing and validating", with a **Resume** button.
  - Pausing needs no confirmation, because it is safe and reversible. Resume is the primary button.
- **④ Needs attention.** This means Awaiting approval, plus Unresolved or Rolled back in the last 24 h (see §10, Q3). Rows are links to Cycle History.
- **⑤ Active repair work.** Detected through Observing, with the attempt number and the stage time against the stage limit (FR-12).

**States**

| State | Treatment |
|---|---|
| Loading | Skeletons. |
| Empty | Focus-grid empty state: "No repair cycles yet — CORAL is watching the Banking System." |
| **Stale health** | No check result for 3 × the interval. Warning banner: "Health data is 2 min old." |
| Target not answering | Danger state "No reply", with the time-out and how many checks failed in a row. |
| Refresh failed | Danger banner with **Try again**. The last data stays visible. |
| Paused | See ③. |

### 6.4 Repair Cycles (`GET /cycles?filter=`) · FR-24

```
DESKTOP ≥ 1080
  REPAIR CYCLES · All repair cycles · ⟳ Updated 10:21:34
  (All 8) (Needs attention 4) (Active 2) (Healed 2)          ← filter links, aria-current
  ┌ 8 cycles · newest update first · select a cycle to open its history ───────────────────┐
  │ CYCLE                               PROBLEM TYPE            RISK        STATUS              LAST UPDATE   │  ← sticky
  │ #12 TransferService.fee() throws…   TRANSFER_FEE_DIVISION   [▮▮▮ High]  [! Awaiting approval] 10:18:47  › │
  │     Synthetic review case · all tests passed                                                              │
  │ …                                                                                                          │
TABLET 640–1079: each row is a card. The title is on line 1; type · risk · status · time · › on line 2.
PHONE < 640    : card. Title; problem type; risk ← → status; time ← → ›.
```

**Annotations**
- **The row link.** The first cell's link (`#id` plus the title) stretches over the whole row, so the click target is the full row. Keyboard focus outlines the whole row.
- **The note line.** It carries the most useful detail for that status, for example "Waiting for the repair worker", "Attempt 1 of 3" or "Baseline failed: fault not reproducible".
- **Order.** Newest update first, as the caption states.
- **Filters.** They are server-side links (`?filter=attention|active|healed`).

**States**

| State | Treatment |
|---|---|
| Loading | Skeleton rows. |
| Empty | "No repair cycles yet". |
| Filter with no match | "No cycles need attention — Show all 8 cycles". |
| Refresh failed | Danger banner. The last list stays visible, with its time. |

---

## 7. Accessibility and interaction

**Keyboard**
- **Skip link.** "Skip to main content" is the first tab stop.
- **Tab order on Cycle History:** logo → tabs → theme (one stop; arrow keys move within it) → Sign out → breadcrumb → the four answer cards → Wrap lines → diff region → earlier attempt → Test output link → **Approve** → **Reject with a reason** → evidence → validator log.
- **Scroll regions.** Code blocks are focusable regions (`tabindex="0"` plus `aria-label`), so they scroll with the arrow keys.
- **Reject form.** It is a native `<details>`: Enter opens it, and focus moves to the reason field.
- **Focus ring.** 2 px solid `--focus-ring` with a 2 px offset, plus a 6 px `--focus-halo`, so it also reads on glass.
- **Grouped targets.** Radios show the ring on their label. Table rows and list rows show it on the whole row.
- **Sticky header.** `scroll-padding-top` keeps focused elements clear of it.

**Screen readers**
- **Landmarks:** `header`, `nav` "Main" (and "Main (mobile)" for the dock), `main` and named `section`s.
- **Chips** carry hidden prefixes, "Status:" and "Problem type:".
- **Diff lines** are announced as "Added:" or "Removed:".
- **The attention count** reads "4 need attention".
- **Banners:** errors are `role="alert"`; stale, paused and loading are `role="status"`.
- **After a decision,** focus moves to the decision record.

**Reduced motion.** Under `prefers-reduced-motion: reduce`:
- all transitions and animations drop to about 0;
- the skeleton shimmer stops;
- smooth scrolling is turned off.

No motion carries meaning.

**Touch.** Every interactive control is at least 44 × 44 px (36 px for small buttons inside cards).

**Forced colours.** Glass becomes solid `Canvas`. Chips, buttons, cards and code blocks get visible borders, and selected tabs and filters get a `Highlight` outline.

**Right-to-left.** Not designed in this stage. Adding Arabic means three changes:
1. Set `dir="rtl"`.
2. Replace physical properties such as `left`, `right` and `padding-left` with logical ones (`inset-inline-start`, `padding-inline-start`).
3. Mirror the directional icons (arrows, chevrons, rollback).

---

## 8. Implementation notes (Spring Boot MVC and Thymeleaf)

### 8.1 Files

```
src/main/resources/
  templates/layout.html             header, tabs, theme switch, pause banner, dock, <main>
  templates/login.html              Sign in
  templates/overview.html           Overview
  templates/cycles/list.html        Repair Cycles
  templates/cycles/detail.html      Cycle History
  templates/fragments/{chips,ui,code,cycle}.html
  static/css/coral.css              everything in the preview's <style> above "PREVIEW CHROME"
  static/js/coral.js                theme cookie, wrap toggle, reject helpers, freshness polling (< 150 lines)
  static/icons/sprite.svg           icon symbols (§2.4)
  static/brand/coral-logo.svg       three-layer logo symbol (§2.1); favicon.svg
```

The preview's `.pv-*` styles, the case-state switcher and its hash routing are **not** shipped. In the app, each screen is its own URL.

### 8.2 Routes and forms

All POST forms carry Spring Security's CSRF token and follow Post/Redirect/Get.

| Route | Purpose |
|---|---|
| `GET /login`, `POST /login`, `POST /logout` | Spring Security form login. The query parameters `?error`, `?expired` and `?logout` select the banner. |
| `GET /` | Overview |
| `GET /cycles?filter=` | Repair Cycles |
| `GET /cycles/{id}` | Cycle History |
| `POST /cycles/{id}/approve` | Body: `expectedStatus`. Answers 409 if the cycle is no longer Awaiting Approval. |
| `POST /cycles/{id}/reject` | Body: `reason` (1–500 characters, required) and `expectedStatus`. Same 409 rule. |
| `POST /deployment/pause`, `POST /deployment/resume` | Logged with the username (D-07) |
| `GET /cycles/{id}/status`, `GET /status` | Small JSON (`status`, `lastUpdate`, `paused`, `lastHealth`) polled once per check interval for the freshness and stale states |

### 8.3 Fragment example

```html
<span th:fragment="status(s)" class="chip" th:attr="data-tone=${s.tone}">
  <svg class="icon" aria-hidden="true"><use th:href="@{/icons/sprite.svg} + '#i-' + ${s.icon}"/></svg>
  <span class="sr-only">Status: </span><span th:text="${s.label}">Awaiting approval</span>
</span>
```

Here `s` is a `StatusView` enum that holds the tone, icon and label from §5. The mapping lives in one place, in Java.

### 8.4 Data the screens need

Most fields come from the v14 class diagram and `decisions.md`. Fields marked † are additions:

| Field | Source |
|---|---|
| Problem type, status, risk level, last update | `RepairCycle` |
| Fault title | Derived: exception simple name plus the top `com.bank.*` frame (class and method). |
| Exception message, occurrence count, first and last time | `Evidence` |
| Root cause: class, method, cause, evidence | `RepairCycle.rootCause` (D-13 JSON) |
| † Risk reason | The rule that fired: `UNMATCHED`, `MONEY_CLASS:<name>` or `MULTIPLE_FILES` |
| Patch: attempt, diff, changed files, base version | `Patch` plus D-03 |
| † Patch summary | One sentence. Ask Gemini for a `summary` field next to `files` (D-13). Hide the line when it is absent. |
| Validation checks with durations, counts and the baseline result | Validator result records |
| Decision: who, when, reason | `PatchReview` (D-06) |
| Status history with actor and note | `StatusChange` (+ `note`, D-06) |
| Queue position; paused-by and paused-at | Queue table (D-05) and the pause state (D-07) |
| Last 30 health results; running release | Health log and `/version` (D-11) |

### 8.5 Time

Times are shown in the operator's zone (AST, UTC+3). `<time datetime>` carries ISO 8601 with the offset. Today's events show the time only; older events show the date as well.

---

## 9. Verification of this stage

I opened `docs/design-preview.html` in headless Chrome (Playwright) and checked it with axe-core 4.14.

| Check | Result |
|---|---|
| **Pages render** | All 5 preview screens load in Light and Dark at 1366, 820, 390 and 320 px, with no JavaScript errors. |
| **Same-page decision** | On Cycle History, the diff, the validation result and the Approve and Reject controls are all on the same page. At 1366 × 900, scrolling the diff into view keeps the test result and the Approve button on screen (sticky rail). At 390 px, the "Decision required" pill lands the decision panel below the header. |
| **No horizontal overflow** | No page-level horizontal scroll, and no element past the viewport, on any screen, theme or width. This includes the 186-character stack frame and the long file path. With wrapping on, diff and trace fit (scroll width equals client width at 320 px). With wrapping off, they scroll inside their own region while the page stays put. |
| **Contrast** | 150 token pairs pass WCAG 2.2 AA (§3). axe-core found no contrast violations across 20 runs (5 screens × 2 themes × desktop and phone). |
| **axe-core** | 0 violations for the `wcag2a`, `wcag2aa`, `wcag21a`, `wcag21aa`, `wcag22aa` and `best-practice` tags. Remaining "needs review" items: text near the stepper's decorative connector, the decision panel's 4 px top band, the glass dock, and the `aria-hidden` diff markers (symbols only). All are covered by the token-level glass and surface calculations. |
| **Keyboard** | Tabbing through Cycle History reached 29 stops. Every stop showed a visible ring, and none was hidden under the sticky header. The order matched §7. By keyboard: Enter opened Reject and focused the reason field; an empty submit was refused with an inline error; a quick reason, then submit, recorded "Rejected by ops.reviewer" and moved focus to the record. |
| **Theme** | System follows the OS. Light and Dark override it and survive a reload. Returning to System follows the OS again. |
| **Glass fallback** | Default: `blur(18px) saturate(1.6)` over `rgba(17,24,39,.7)`. With the fallback switch, or `prefers-reduced-transparency: reduce`, the result is `backdrop-filter: none` over a solid `#141C2B`. |
| **Reduced motion** | Skeleton animation and tab transitions drop to about 0 s, and scroll behaviour becomes `auto`. |

---

## 10. Open questions for the team

1. **Official artwork.** Please add the brand SVG kit (logo, and icons named in lowercase with hyphens) to `static/`. The traced logo and the hand-drawn icons are stand-ins.
2. **New Overview screen.** v14 lists only the cycle list and history. This design adds Overview to host health and pause (FR-18 says "from the dashboard"). Please confirm it as the landing page after sign-in.
3. **What "Needs attention" includes.** Final cycles stay forever. The proposal: Awaiting approval, plus Unresolved or Rolled back cycles whose last update is under 24 h old. The alternative is an "acknowledge" action (new scope).
4. **Patch summary field** (§8.4). It is a small change to the Gemini patch prompt in the repair module only (NFR-06).
5. **Arabic (RTL).** It is not in v14. Say if the demo needs it; the conversion is listed in §7.
