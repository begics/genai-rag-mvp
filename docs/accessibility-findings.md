# Accessibility depth checks

Status: measured on 2026-12-17 against the stubbed frontend harness, Chromium, 1280 px wide. Extends the
structural audit in `FrontendAccessibilitySmokeTest`. No axe, screen reader or real assistive technology
was run, so none of this is a conformance claim.

## Enforced in CI (`FrontendAccessibilityDepthTest`, frontend lane)

| Check | Result |
| --- | --- |
| File upload limit below, at and above the boundary, both clients | Enforced as expected (disabled and labelled above the limit) |
| Batch file count and batch bytes below, at and above the boundary, classic client | Enforced as expected. The Next client prepares one document per run, so batch limits do not apply to it |
| Live regions rewritten during 8 s of unchanged refreshes, Files page, both clients | 0 mutations (the `last-updated` stamp is excluded because it is meant to change) |
| Expired session (401 on `/api/storage` and `/api/me`) on Files, both clients | Page status asks the user to sign in and is a `role=status` region |
| Focus indicator on the Assistant question box and the Files search box, both clients | A visible change on focus (border and shadow on the wrapper). The Files search box had none in either client; fixed with `.search-field:focus-within`. The contrast of that indicator against the page was not measured |
| Bulk review dialog: focus moves into it on open and returns to the opening button on Escape, both clients | Passes (native `dialog` with `showModal()`) |
| Positive `tabindex`, and tab stops with no size, on all four pages, both clients | None found; every page's tab order reaches the end |

## Found but not changed: colour contrast (opt-in report)

Run with `RAG_A11Y_AUDIT=1 ./mvnw -B -pl tests/rag-evaluation -Pfrontend test -Dtest=FrontendAccessibilityDepthTest#printContrastFindings`.
It lists distinct text/colour pairs below WCAG AA (4.5:1, or 3:1 for large text).

| Page | Classic: pairs below AA (lowest ratio) | Next: pairs below AA (lowest ratio) |
| --- | --- | --- |
| Assistant | 11 (2.54:1) | 6 (2.54:1) |
| Files | 14 (2.72:1) | 12 (2.67:1) |
| Ops | 2 (3.74:1) | 4 (4.14:1) |
| How it works | 2 (1.29:1) | 2 (1.29:1) |

Typical offenders are secondary grey captions and helper text on a near-white background, plus the
decorative stage numbers on How it works. Fixing them changes colours in both designs, which the plan
says to preserve, so this is a design decision and was not made here.

## GUI audit: safe fixes applied, decisions left open

Fixed (tests in `FrontendGuiAuditFixesTest`, plus focus assertions in `FrontendUserJourneyTest`; the audit ids are G01 to G21):

- G01 Next assistant shows a failed storage load in a visible alert with a Refresh button, not only in the collapsed details.
- G02 Next assistant moves focus to the new view or wizard step heading when the focused control is hidden.
- G03 `.sr-only` is defined in both assistant stylesheets.
- G04 Classic assistant "How this works" box follows the models panel in visual order, matching the DOM.
- G05 Hidden folder inputs are no longer tab stops. The Files `#file-input` stays focusable because it is the keyboard path behind the "Choose files" label.
- G06 Next Files and Ops style the account name and sign-out button like the assistant (rules moved to `app-shell.css`).
- G08 After a failed first library load the Loading placeholders (count, budget, usage status, rows) say "not loaded", both clients.
- G14 Skip-to-content link on every page that has a header, both clients (visible on focus only). The offline, access-denied and login-failed pages have no header and no link.
- G15 `#clear-chat` is named by its visible text. The classic brand links still carry an `aria-label` that does not start with their visible text.
- G16 `aria-label` on generic elements now has a role (`group`, or `img` for the file count).
- G17 Next assistant HTML nav labels equal the labels `app-shell.js` renders ("Ask", "Ops").

Left as DECISION or not done: G07 (sign-out on classic Files and Ops), G09 to G13 (colour, touch targets, unstyled budget and Ops controls), G18, G19, G20, G21, the native file input on the classic assistant (G05), the unified navigation label set (G17), and windowing the approval-pending job list (owner decided against it).

## Limits of this audit

- Text contrast only. Backgrounds that use an image or gradient are skipped, and a transparent
  background is assumed to be white. Hover, disabled, dark-mode and non-text contrast were not checked.
- Screen-reader behaviour of the live regions (repetition, verbosity) was not heard; only DOM rewrites
  were counted.
- Readable source links were not audited.
