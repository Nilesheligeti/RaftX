# RaftX Console Design System

This is the visual and interaction standard for the new frontend. RaftDB is the
name used by the backend code; the product UI uses "RaftX" with a small "RaftDB
engine" note where it helps. The console is a read/write operations tool for
real Raft nodes, not a marketing site.

## 1. Design Direction

- Mature infrastructure console quality: calm surfaces, sharp typography,
  precise alignment, quiet borders, one clear accent color.
- Inspired by the information density of Grafana and Redis management tools,
  the restraint of Linear, and the neutral surfaces of Vercel dashboards.
- No gradients behind content, no neon glow, no animated backgrounds, no
  decorative charts. Color carries meaning only (role, health, error, action).
- Dark theme is the default. Light theme uses the same structure and tokens.
- Every number on screen comes from a live node or is a clearly derived value
  (for example `lastLogIndex - commitIndex`).

## 2. Color Palette

All colors are CSS variables in `src/app/globals.css` and are exposed to
Tailwind through `@theme inline`. Values use OKLCH for even contrast.

### Core tokens

| Token | Dark | Light | Use |
| --- | --- | --- | --- |
| `background` | near-black `oklch(0.145 0 0)` | `oklch(0.985 0 0)` | Page canvas |
| `foreground` | `oklch(0.985 0 0)` | `oklch(0.145 0 0)` | Primary text |
| `card` | `oklch(0.185 0.004 285)` | `oklch(1 0 0)` | Panels, cards, sidebar |
| `card-foreground` | near-white | near-black | Text on cards |
| `popover` | `oklch(0.205 0.004 285)` | white | Menus, dialogs, tooltips |
| `muted` | `oklch(0.24 0.005 285)` | `oklch(0.96 0 0)` | Subtle fills, code blocks |
| `muted-foreground` | `oklch(0.68 0.012 285)` | `oklch(0.46 0 0)` | Secondary text, labels |
| `border` | `oklch(1 0 0 / 9%)` | `oklch(0.145 0 0 / 11%)` | Card and divider borders |
| `input` | `oklch(1 0 0 / 14%)` | `oklch(0.145 0 0 / 16%)` | Form control borders |
| `ring` | `oklch(0.72 0.14 165)` | `oklch(0.55 0.13 165)` | Keyboard focus ring |
| `primary` | `oklch(0.72 0.13 168)` (emerald-teal) | `oklch(0.52 0.12 168)` | Primary actions, active nav, leader accent |
| `primary-foreground` | `oklch(0.16 0.02 168)` | `oklch(0.985 0 0)` | Text on primary |
| `secondary` | `oklch(0.26 0.006 285)` | `oklch(0.95 0 0)` | Secondary buttons, chips |
| `accent` | `oklch(0.27 0.006 285)` | `oklch(0.95 0 0)` | Hover fills |
| `destructive` | `oklch(0.64 0.21 25)` | `oklch(0.56 0.22 25)` | Delete, danger, errors |

### Semantic status colors

Used only as small badges, dots, icons and thin borders. Never as large fills.

| Meaning | Token | Dark value | Light value |
| --- | --- | --- | --- |
| Leader / healthy / synced | `success` | `oklch(0.75 0.15 158)` | `oklch(0.5 0.13 158)` |
| Candidate / warning / stale heartbeat | `warning` | `oklch(0.8 0.15 80)` | `oklch(0.49 0.12 68)` |
| Down / error / split brain | `danger` | `oklch(0.68 0.19 25)` | `oklch(0.51 0.21 25)` |
| Follower / informational | `info` | `oklch(0.75 0.1 235)` | `oklch(0.5 0.12 235)` |

Badges use a 10-14% tinted background of the same hue, a 20-30% border, and
high-contrast text. Contrast target is WCAG AA (4.5:1 for body text, 3:1 for
large text and UI boundaries) in both themes. The light `warning` and `danger`
values were darkened so small badge text stays above 4.5:1 on its 10% tint.

### Chart color order

`chart-1` = primary, `chart-2` = info blue, `chart-3` = warning amber,
`chart-4` = danger red, `chart-5` = muted violet.

- **Recharts is not installed or used.** The backend has no time-series or
  metrics API, so any chart would need invented data. The Consensus page uses
  simple progress bars built from real log indexes (CSS bars, not a chart
  library).
- **React Flow is used on `/consensus`.** It draws the configured nodes and
  leader-to-peer links from the leader's own peer list. Edge labels show real
  `matchIndex` and lag values, or `no reply` for an unreachable peer. No
  latency or health weights are invented.

## 3. Typography

- Sans: **Geist Sans** (`geist/font/sans`, local font package, no network
  requests at runtime). Fallback: system UI stack.
- Mono: **Geist Mono** (`geist/font/mono`) for indexes, terms, keys, IDs,
  paths, code blocks and log values.
- Scale:
  - Page title: 24 px / 1.25, weight 600, tracking -0.02em.
  - Section title: 15-16 px, weight 600.
  - Card title: 13-14 px, weight 600.
  - Body: 14 px / 1.5.
  - Small / labels: 12 px, muted, often uppercase with 0.04em tracking only
    for table headers and stat labels.
  - Micro: 11 px for badge text and footnote helper text.
- Numeric data uses `tabular-nums` so polling updates do not shift layout.
- Line length in helper text is kept under ~75 characters.

## 4. Spacing, Layout and Radius

- Base unit: 4 px. Common steps: 1 (4), 2 (8), 3 (12), 4 (16), 5 (20), 6 (24),
  8 (32), 10 (40).
- Shell:
  - Desktop sidebar: 248 px fixed, full height, 1 px right border.
  - Top bar: 56 px, 1 px bottom border, sticky.
  - Content max width: 1440 px with 24-32 px horizontal padding.
  - Main content vertical rhythm: 24 px between sections.
- Grid: 12-column mental model; node cards use 3 columns on `xl`, 2 on `md`,
  1 on small screens. Summary stats use 4 columns on `xl`, 2 on `sm`.
- Card radius: 10 px (`rounded-lg` style). Controls and inputs: 8 px. Badges:
  full pill or 6 px depending on use.
- Borders: 1 px with the `border` token. No heavy shadows in dark mode; an
  optional very subtle shadow in light mode. Elevation is mostly border + fill.
- High density: table rows 40-44 px, card padding 16-20 px, compact gaps.

## 5. Component Standards (shadcn/ui)

The UI layer uses shadcn/ui components in `src/components/ui/`. They are copied
into the repo, so they can be styled with the tokens above.

- **Button**: variants `default` (primary), `secondary`, `outline`, `ghost`,
  `destructive`; sizes `sm`, `default`, `icon`. Every icon-only button needs
  an `aria-label`. Focus-visible ring uses `ring`.
- **Card**: header (title + optional description + optional action), content,
  footer. Used for node cards, summary stats, panels.
- **Badge**: role and health states, with a leading status dot where useful.
- **Table**: sticky header optional; monospace for indexes; right-align numeric
  columns; clear headers; empty state is a separate panel, not an empty table.
- **Input / Label / Select / Checkbox**: always paired with a label; helper
  text below; error text in destructive color with `aria-describedby`.
- **Dialog / AlertDialog**: `AlertDialog` is required for destructive actions
  (DELETE key). Focus trap and escape come from Radix.
- **Skeleton**: same shape as the card it replaces, with a subtle pulse.
- **Toast (Sonner)**: success and error notifications after mutations; short
  text; includes real server message on error. Not used for background polling
  failures (those show inline on the node card so they do not spam).
- **Dropdown menu**: theme switch and overflow actions.
- **Sheet**: mobile navigation drawer.
- **Tooltip**: only for icons or truncated values; never the only source of
  important information.

## 6. Motion (Framer Motion)

- Purpose: explain a change, not decorate.
- Duration 120-200 ms, ease-out. Use for sidebar/topbar fade-in, card stagger
  on first load (max 30 ms per card), and result panel reveal.
- No looping, bouncing, parallax or scroll-driven animations.
- Respect `prefers-reduced-motion`: `MotionConfig reducedMotion="user"` in the
  provider or no animated transforms for essential content.
- Polling updates must not animate layout; only the changed value may use a
  brief color/opacity transition if needed.

## 7. Iconography

- Lucide React, 16 px in controls and badges, 18-20 px in section headers.
- Icons always sit beside text except in compact icon buttons.
- Navigation icons: LayoutDashboard (Cluster), Server (Nodes), Database
  (Key-Value), GitBranch or Network (Consensus). Status icons: CircleCheck,
  CircleAlert, WifiOff, Crown, RefreshCw, Sun, Moon, Menu, ArrowRight, Copy.

## 8. State Design

- **Loading**: skeletons that match final dimensions. Never a full-page spinner
  for a dashboard that already has layout.
- **Empty**: a bordered panel with an icon, one-line title, one or two lines of
  help, and a real next action if one exists (for example "Refresh"). No
  illustration bloat.
- **Error**: inline, specific, and truthful. Show the backend message when
  there is one; show timeout text when there is not. A failed node never blanks
  the other two nodes.
- **Write result**: after PUT/GET/DELETE show the request, HTTP status, parsed
  JSON body and a short interpretation. Writes never retry automatically; the
  write-timeout warning explains that the entry may still commit later.
- **Motion + polling**: data refreshes in place without moving controls.

## 9. Accessibility

- HTML landmarks: `aside`, `header`, `main`, `nav`; a skip link to main content.
- Keyboard: visible focus ring on every interactive element; dialogs trap
  focus; menus support arrow keys via Radix.
- Status is never shown by color alone: badges include text, and heartbeat dots
  have a text label.
- Live poll updates use `aria-live="polite"` only for small status text, not
  for every number.
- Labels for forms; `aria-label` for icon buttons; `aria-current="page"` for
  the active nav item.
- Minimum 32 px touch targets on mobile, 36 px in desktop controls.

## 10. Do and Do Not

Do:
- Use one accent color for primary action and leader identity.
- Use monospace for all numeric/log state.
- Keep backgrounds neutral and borders subtle.
- Keep controls consistent across pages.
- Show only real API data.

Do not:
- Do not add charts without real series data.
- Do not hardcode sample nodes, metrics or logs.
- Do not add buttons that have no backend operation.
- Do not use large gradients, neon glows, glassmorphism or heavy shadows.
- Do not animate layout on every one-second poll.
