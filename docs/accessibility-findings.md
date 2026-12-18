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

## Colour contrast (fixed after the owner's decision)

The text pairs below WCAG AA were found with `RAG_A11Y_AUDIT=1 ./mvnw -B -pl tests/rag-evaluation -Pfrontend test
-Dtest=FrontendAccessibilityDepthTest#printContrastFindings`. Before the fix: Assistant 11 (classic) and 6 (Next)
pairs, Files 14 and 12, Ops 2 and 4, How it works 2 and 2, with a lowest ratio of 1.29:1.

Decided: darken text only. Each failing grey is now the nearest darker value of the same hue that reaches 4.5:1 on
the darkest background it sits on (for example `#718096` is `#5e6b7d`, `#98a2b1` is `#646a74`, the warm `#777166` is
`#6f6a5f`). Backgrounds, layout and brand colours did not change. The "Prepare a document" link text on the Next
assistant is white (5.6:1), the large guide stage numbers are `#78936e` (3.2:1, large text) and the small guide step
numbers `#5a7152`. `FrontendAccessibilityDepthTest.textOnEveryPageMeetsAaContrastInBothClients` now fails on any pair
below AA on the four pages in both clients.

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

Decided by the owner and then done (tests in `FrontendGuiAuditFixesTest` and `FrontendAccessibilityDepthTest`):

- G05 The classic assistant shows one "Choose files" button. It opens the file picker, and becomes "Upload N selected files" once files are chosen. The native input is a hidden helper.
- G07 Classic Files and Ops show the account name and a Sign out button, as in the Next client.
- G09 to G13 Contrast, see above. On a phone (580 px and narrower) every control is at least 44 px high and wide: buttons, links, selects, text fields, summaries, and checkboxes through their label (the file row checkbox sits in a 44 px label). The budget request form and the Operations forms use the Files field, label and button looks; desktop sizes are unchanged. `controlsOnEveryPageAreAtLeast44PixelsOnAPhoneInBothClients` checks the four pages, and the assistant smoke test checks the answer, source, diagnostics and feedback controls.
- G17 One label set everywhere: Ask, How it works, Files, Ops (classic used "Document Knowledge Search" and "Operations" in the navigation).
- G19 Next Ask view has one "Prepare a document" control (the top-bar button); the chat-header copy was removed.
- G20 The classic Q&A panel keeps its own height instead of stretching to the side panel.

Still not done: G18, G21, and windowing the approval-pending job list (owner decided against it). The classic brand links still carry an `aria-label` that does not start with their visible text (part of G15).

## Limits of this audit

- Text contrast only. Backgrounds that use an image or gradient are skipped, and a transparent
  background is assumed to be white. Hover, disabled, dark-mode and non-text contrast were not checked.
- Screen-reader behaviour of the live regions (repetition, verbosity) was not heard; only DOM rewrites
  were counted.
- Readable source links were not audited.
