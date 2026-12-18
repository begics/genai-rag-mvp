# GUI redesign brief: expert read, prompt pack and skills

Written 2026-12-18 from the code, `docs/gui-audit.md`, `docs/frontend-baseline.md` and the screenshots taken for earlier
work. It is an analysis of the interface, not user research: before committing to a direction, watch two or three real
users (an administrator and a signed-in asker) do the core journey once.

## 1. Expert read

**What the product is.** A private document-question-answering tool with a mandatory screening and approval gate. The
core journey is *add a document → screen it → review the findings → approve → ask questions → check the sources*. People
fall into two groups: askers (Assistant page) and administrators (Files, Operations).

**What already works, keep it:** answers carry visible sources, grounding and cost; the approval gate is explicit; the
stage vocabulary is consistent; the Next client's prototypes (answer notebook, evidence review desk, search library)
point at a stronger visual identity; accessibility and touch targets have been worked through once.

**Where it is weakest, in order of impact**

1. **Two products on one page.** The Assistant page holds the chat and the whole upload/review wizard. At 2,000 files the
   approval job list is 91 % of the page's DOM although it is hidden most of the time (audit). Asking and administering
   are different tasks with different users.
2. **The Files page is a stack of unrelated panels** (upload, paper import, live processing, budget, charts, library,
   details). Nothing tells the user what to do next; the pipeline is the real structure and the page does not follow it.
3. **No shared design system.** Each client has its own CSS. The audit's missing `.sr-only`, unstyled budget form and Ops
   controls, and the unstyled sign-out button are all symptoms: a component was styled on one page and not on its twin.
4. **Two parallel clients.** Every change is built, tested and shipped twice (live progress needed both). This is the
   largest ongoing cost of any redesign and should be decided first.
5. **Trust cues are present but buried.** Sources, grounding and cost are the product's differentiator, yet they sit
   behind summaries and small controls (answer controls are 25 px high on a phone).
6. **Status language and navigation wording differ between pages** (audit G17).

**My recommendation, labelled as opinion**

- **Decide the client strategy first.** Make the Next client the single product, keep the classic one only until it has
  parity, then retire it. Two designs doubled every earlier piece of work; a redesign done twice is the worst case. This
  reverses an earlier rule (both designs preserved), so it is your decision.
- **Organise around the pipeline.** Three surfaces: *Ask* (chat and sources only), *Library* (a board of files by stage:
  Uploaded → Screening → Needs review → Searchable, with the live progress and one clear next action per file), and
  *Admin* (budget, operations, evaluations, role-gated). Move upload and paper import into the Library as one "Add" flow.
- **One token set and one component kit** (colour, type scale, spacing, buttons, inputs, badges, progress, table, dialog),
  in a single shared stylesheet, with a contrast check in CI.
- **Put the evidence first in the answer.** The answer, its sources and a grounded/not-grounded signal in one block; cost
  and technical details collapsed.
- **Keep the constraints that protect users:** CSP `style-src 'self'` (no inline styles), 44 px touch targets, WCAG 2.2
  AA contrast, keyboard order and focus management, honest progress (never an invented percentage).

## 2. Process I would follow

1. Decide the client strategy and the top three user problems (a short conversation, plus watching users).
2. Write principles and the page map (information architecture) and agree them.
3. Mockups of the three surfaces for desktop and phone, reviewed in a browser tab (the brainstorming skill's visual
   companion), choose one direction.
4. Build the token set and component kit; replace the audit's inconsistencies at the same time.
5. Rebuild one surface at a time behind the existing Playwright tests, then extend the tests.
6. Fresh audit against `docs/gui-audit.md`; compare before and after screenshots.

## 3. Prompt pack

Fill the bracketed parts. Each prompt can be pasted into a new session; they assume the repository is open.

**P1: heuristic review and journeys**
> Review the GUI of this repository as a senior UX designer. Read `docs/gui-audit.md`, `frontend-next-service/public/*.html`
> and the matching CSS, then run the Playwright fixtures to take screenshots at 375, 768 and 1280 px. For the journey
> "add a document, screen it, approve it, ask a question, check the sources" list every point where a first-time
> [administrator | asker] would hesitate. Rank by impact, cite the file and screenshot for each, and separate what is a
> visual problem from what is a structure problem. Do not change any file.

**P2: information architecture**
> Propose a page map for this product with the surfaces Ask, Library and Admin. For each surface give: its user, the one
> task it serves, what is on it, what moves off today's pages (Assistant, Files, Operations, How it works), and the first
> thing the user should see. Show it as a text sketch and list what would be lost or hard. Give two alternatives and
> recommend one.

**P3: visual direction (use with the `frontend-design` skill)**
> Using the frontend-design skill, propose a visual direction for a private, trustworthy document-answering tool used by
> [professionals in X]. Give: three words for the feeling, a type pairing, a colour palette with exact hex values and
> contrast ratios against white and against the surface colour, spacing and radius scale, and how a source citation, a
> status badge and a progress bar look. Constraints: no inline styles (CSP `style-src 'self'`), works at 375 px, 44 px
> touch targets, no dependency on external fonts or CDNs. Produce a static mockup of the Library page.

**P4: one page, end to end** (template, repeat for Ask, Library, Admin)
> Redesign the [Library] page of `frontend-next-service`. Goals: [one sentence]. Keep: [list what must stay, e.g. live
> processing, approval gate]. Constraints: CSP, shared assets listed in `shared-assets.txt`, service-worker shell list,
> WCAG 2.2 AA, existing Playwright tests must still pass or be updated with a stated reason. First show the layout as a
> text sketch and wait for approval. Then write a plan, then build it test-first, then run the frontend lane and a
> screenshot comparison at 375/768/1280 px.

**P5: accessibility pass**
> Audit [page] against WCAG 2.2 AA: contrast of every text and component pair, focus order and visibility, target size,
> label-in-name, live regions, reduced motion, zoom to 200 %, forced colours. Report only verified failures with the
> element and the measured value, and fix them with the smallest change that keeps both the design and the tests.

**P6: red-team the mockup**
> You are a sceptical administrator who approves documents for a regulated team. Use this mockup [attach] and try to
> approve a document without reading the findings, misread a status, or lose a file. List every way the screen allows it
> and propose the smallest change that stops it.

## 4. Skills to use

| Need | Skill | Why |
|---|---|---|
| Agree what and why before building | `superpowers:brainstorming` | Questions, options and a written design; its visual companion shows mockups in a browser tab |
| Visual direction and distinctive UI | `frontend-design:frontend-design` | Aesthetic direction, typography and component styling for new or reshaped UI |
| Turn the design into tasks | `superpowers:writing-plans` | Task-by-task plan with exact files and tests |
| Build it | `superpowers:executing-plans`, `superpowers:test-driven-development` | Test-first implementation per task |
| Charts on Operations and the status chart | `dataviz` | Consistent, accessible chart colours and marks |
| Operations as a dashboard | `data:build-dashboard` | Dashboard structure with KPI tiles and filters |
| Check before claiming done | `superpowers:verification-before-completion`, `code-review` | Run the lanes, then review the diff |
| Simplify the CSS afterwards | `simplify` | Reuse and removal of duplicated rules |

## 5. Benchmark against leading RAG interfaces (2026-12-18)

Sources: NN/g studies of chatbot use, Google PAIR "Explainability + Trust", Microsoft HAX guidelines, Vercel AI Elements
(inline citation and sources components), Perplexity and NotebookLM teardowns, vendor docs for ingestion (Aliyun Model
Studio, VectorShift) and enterprise assistants (Glean, Microsoft 365 Copilot). Vendor comparisons favour their authors.
"Ours" was read from the code of both clients, not from use by real users.

| Dimension | What the best do | Ours | Rating |
|---|---|---|---|
| Evidence in the answer | Numbered inline markers tied to a visible source list or panel; hover/tap preview; passage highlighted | Sources listed under the answer, each collapsed in `<details>`; no inline markers; highlighted passage only after "Open indexed source context" | Weak |
| Reliability signal | Calibrated trust: plain-language signal, warning when weak, reasons over scores (PAIR, HAX) | Server-side grounding check exists; UI shows it only as model id and milliseconds | Weak presentation of a strong feature |
| Iteration and follow-ups | Suggested follow-ups after each answer; clarifying questions; easy refinement (users iterate in most conversations, NN/g) | Suggested questions on the empty state only; agent trace for planner steps | Partial |
| Scope control | Pick which sources/notebook to ask (NotebookLM), filters | Workspace switcher; file-type and file-name filters in search options | Good |
| Explaining the system | Explain the benefit, not the technology; explanations tied to the user's action (PAIR) | Current-models panel, document statistics paragraph and How-it-works page are thorough but technical | Over-complete |
| Ingestion and status | Per-stage status with retry, reindex per document, sort/filter, stated limits | Per-stage live progress with time left, retry, re-screen, bulk actions, CSV export, limits shown | Strong |
| Safety and governance | Permission-aware retrieval (Glean, Copilot); rare in open-source UIs | Mandatory screening and approval, workspace isolation, licence-checked import | Ahead |
| Feedback loop | Per answer and per citation; capture implicit signals | Per answer, collapsed by default; Operations shows helpful rate and quality scores | Partial (good back end, weak front end) |
| Quality and operations | Seldom exposed in the product | Evaluations, incidents, quality metrics, readiness | Ahead |

Roadmap (effort S/M/L; items 1 to 5 were built on 2026-12-18, see the answer-evidence design):

1. **Inline citations and a visible source list** (M, needs the answer to carry markers or structured citations mapped
   to the returned sources; the UI then renders numbered chips and an always-visible source card per citation).
2. **Plain-language reliability line** from the existing grounding result, with a distinct warning state (S).
3. **Suggested follow-ups under each answer** (S if generated client-side from sources, M if model-generated).
4. **Feedback visible by default, plus "this source is wrong" per citation** (S).
5. **Explain for understanding**: one sentence per answer about where it came from; move model ids and statistics into a
   collapsed "technical details" (S).
