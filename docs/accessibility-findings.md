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

## Limits of this audit

- Text contrast only. Backgrounds that use an image or gradient are skipped, and a transparent
  background is assumed to be white. Hover, disabled, dark-mode and non-text contrast were not checked.
- Screen-reader behaviour of the live regions (repetition, verbosity) was not heard; only DOM rewrites
  were counted.
- Readable source links were not audited.
