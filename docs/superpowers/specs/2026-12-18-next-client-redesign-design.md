# Next client redesign: design

Status: approved by the owner, 2026-12-18 (Library access: option a). Inputs: `docs/gui-redesign-brief.md` (expert read and benchmark),
`docs/gui-audit.md`, and four choices the owner made on browser mockups (kept in `.superpowers/brainstorm/`).

## Intent

Make the Next client the single product and give it a structure that follows what people do: ask questions and check
the evidence, look after the documents, and run the system. The classic client is retired once the Next client has
parity, so every later GUI change is built once.

## Decisions made by the owner

| Topic | Decision | Alternatives that were shown |
|---|---|---|
| Client strategy | Converge on the Next client; retire the classic one | Keep both |
| Frame | **Side navigation** with Ask, Library, Admin and the recent questions | Top tabs; sources beside the chat |
| Library | **One table** with stage filter chips and a "Next" column | Board per stage; "Needs you" inbox first |
| Admin | **One long page** with section links in the side navigation | Overview with tabs; dashboard of tiles |
| Ask | **Source panel beside the answer** when a citation is clicked | Sources only under the answer |

## Goals

- One shell for every page: a left navigation (Ask, Library, Admin for administrators), the workspace switcher and the
  account at its foot, and under Ask a list of recent questions with "New question". On a phone it becomes a menu.
- **Ask** keeps the answer evidence already built (numbered citations, the check sentence, follow-ups, visible feedback,
  folded technical details). Clicking a citation opens a side panel with the passage in its surrounding text, the quote
  highlighted, "Wrong source", and previous/next between the answer's sources; on a phone the panel is a bottom sheet.
  The answer keeps a compact numbered source list.
- **Library** is one table: filter chips (All, Needs you, Running, Searchable, Failed) with counts; columns File, Stage,
  Next, Size, Updated; the live progress shown in the Stage cell; the Next column holds the single action (Screen,
  Review, Approve, Retry, or none); choosing a row opens the existing details panel. Search, sort, bulk actions and CSV
  export stay. "Add" opens one flow for upload and paper import.
- **Admin** is today's Operations content plus the budget, as one page with sections Health, Quality, Evaluations,
  Incidents, Budget and Settings; the side navigation lists the sections and jumps to them.
- **How it works** stays as a help page linked from the navigation foot.

## Non-goals

New back-end features (other than access, see the open question), connectors, saved conversations on the server,
generated outputs, a design-token build step, dark mode.

## Anti-goals

- Losing a capability a user has today (adding documents, budget requests, evaluations, cancel, CSV export).
- An invented percentage, inline styles (CSP `style-src 'self'`), touch targets under 44 px on phones, contrast below
  WCAG 2.2 AA.
- A big-bang switch: the classic client keeps serving until the Next client passes the parity checklist.

## Constraints

- API changes only additive. Workspace boundaries and the approval gate unchanged.
- The answer DOM problem from the audit (91 % of the Ask page's nodes were the hidden approval list) must go: the
  preparation wizard leaves the Ask page.
- Existing browser tests move to the Next client; every capability listed under anti-goals keeps a test.

## Approaches considered (structure)

- **A. Rebuild the Next client page by page inside a new shell (chosen).** Shell first, then Ask, Library, Admin, each
  behind its tests; the classic client is untouched until the switch.
- B. Restyle the existing pages without changing their structure. Cheaper, but keeps the Ask-page wizard and the
  stacked Files panels, the two biggest problems in the brief.
- C. A new single-page app with a framework and a build step. Most flexible, but adds a toolchain, conflicts with the
  static pages, CSP and service-worker setup the project relies on, and throws away tested code.

## Design

- **Shell.** Extend the existing `app-shell.js`/`app-shell.css` (today a top navigation) into the side navigation.
  Recent questions are stored in the browser (`localStorage`, per workspace, at most 50, with "Clear history"); nothing
  new is stored on the server (my call, see below).
- **Routes stay** (`/assistant`, `/files`, `/ops`, `/how-it-works`) so bookmarks keep working; the labels become Ask,
  Library and Admin.
- **Ask.** `answer-evidence.js` gains the side panel: it reuses the existing `/api/documents/{id}/content` call that
  "Open indexed source context" makes today. The preparation wizard and the approval job list leave this page.
- **Library.** The table builds on `files-library.js`; `progress-model.js` renders the progress inside the row instead
  of the separate Live processing panel; the budget panel moves to Admin. "Add" combines the drop zone and the paper
  import.
- **Admin.** `ops.html` gains the budget section and section anchors; content and API calls stay as they are.
- **Retiring the classic client** happens after the parity checklist passes: point Traefik's main entry point at the
  Next client, move the assets the Next client still borrows from `frontend-service` (see `shared-assets.txt`), move the
  browser tests, then remove the classic service, its CI lane and its code. That switch changes the deployment and gets
  its own go-ahead.

## Phases

1. Shell with side navigation and recent questions (small). **Done 2026-12-18.**
2. Ask: source side panel and bottom sheet; How it works moved into the Next client (medium). **Done 2026-12-18.** The wizard leaves Ask in
   phase 3 instead, together with opening the Library, so non-administrators never lose the way to add documents.
3. Library table with chips, Next column and in-row progress; Add flow; budget moved out; the Library opens to
   signed-in users and the preparation wizard leaves Ask (large). **Done 2026-12-19.**
4. Admin long page with sections and budget (medium). **Done 2026-12-19.**
5. Parity checklist, then the switch and the classic retirement (medium, separate go-ahead). **Built 2026-12-19, deployed to dev_test_2 only (VM later).**

Each phase ends with its browser tests, a mutation check, the full verify, the frontend and load lanes, screenshots at
375/768/1280 px and a merge; deployment follows the usual go-ahead.

## Library access (decided: option a)

The Library opens to every signed-in user for their own workspaces; actions only administrators may take stay hidden
for others, and the server keeps enforcing them. Today non-administrators add documents through the wizard on the Ask
page; once the wizard leaves Ask, the Library is where they do it. The list, approve, reject and delete APIs already
accept signed-in users; the change is the page-access policy for `/files` (both the gateway's page policy and the
Nginx page check), made in phase 3 with tests for a non-administrator's view. Rejected: keeping a separate "Add a
document" flow on the Ask page for non-administrators.

## Calls I made (change any)

- Recent questions are kept in the browser only (private, no server change); you did not answer this one.
- The separate Live processing panel is replaced by progress inside the table row.
- The budget moves from Files to Admin.
- How it works stays, linked from the navigation foot.
- Routes keep their paths; only the labels change.
