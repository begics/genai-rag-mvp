# Next redesign phase 4: Admin as one long page

**Spec:** `docs/superpowers/specs/2026-12-18-next-client-redesign-design.md` (phase 4; Admin = today's Operations plus the budget, no API changes).

**Goal:** `/ops` in the Next client becomes the Admin page: six sections in a fixed order (Health, Quality, Evaluations,
Incidents, Budget, Settings), each with an anchor id, and the side navigation lists them under the Admin link.

**Decisions:** the workspace and period selectors stay at the top of the page (they scope Quality, Incidents and
Settings). Headings: each section has one `h2`; metric tiles become `h3`. The section list is built by `app-shell.js`
from `[data-section-label]` elements, so any page can opt in. No scroll-spy (YAGNI). The author credit stays last.

### Task 1: Sections, anchors and the section list

**Files:** `frontend-next-service/public/ops.html`, `app-shell.js`, `app-shell.css`, `ops-metrics.css`, `sw.js` if needed.
Test: `FrontendAdminSectionsTest`.

- [ ] Failing tests: the page is titled Admin; six `[data-section-label]` sections exist in the order above with the ids
  `health`, `quality`, `evaluations`, `incidents`, `budget`, `settings`; the rail shows `nav[aria-label="Admin sections"]`
  with six links to them, only on Admin; clicking a link brings its section into view and closes the phone menu; the
  author credit is the last thing in `main`; every control in the rail list and the section form controls is at least
  44 px high on a phone; no horizontal overflow at 375 and 1280 px.
- [ ] Implement, run the Admin tests (`FrontendOpsSmokeTest`, shell, charts, accessibility), commit.

### Task 2: Verification

- [ ] Mutation checks, screenshots, full verify, frontend, load and frontend-auth lanes, docs, merge, push, CI, deploy.
