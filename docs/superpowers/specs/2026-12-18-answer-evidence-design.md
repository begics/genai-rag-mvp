# Answer evidence: design

Status: approved in advance by the owner ("do it and automatically approved") and implemented, 2026-12-18. Source: the benchmark in
`docs/gui-redesign-brief.md` section 5.

## Intent

Make the evidence and verification the back end already produces visible in every answer, in plain language, so people
can check an answer instead of trusting its tone (NN/g: people rarely open citations; PAIR and HAX: calibrate trust).

## Goals (roadmap items 1 to 5)

1. **Inline citations.** Answers carry numbered markers `[n]` that refer to the returned sources; each marker is a
   focusable chip that jumps to and highlights its source card. Source cards are visible by default (file, passage,
   page, excerpt), not folded.
2. **Reliability line.** One plain sentence per answer from a new verdict: checked against N passages from M documents;
   reused from an earlier checked answer; or a warning that the evidence did not support an answer.
3. **Follow-ups.** Under each answer: "Ask only in <file>" for up to two cited files (sets the existing file filter and
   focuses the question box) and "Explain in more detail" (asks again with that prefix).
4. **Feedback in view.** "Helpful" / "Not helpful" visible under every answer; each source card has "Wrong source",
   which sends not-helpful feedback with the source named in the comment (existing feedback API, no schema change).
5. **Explain for understanding.** The provenance sentence replaces the visible technical text; model ids, durations and
   document statistics move into one folded "Technical details".

## Non-goals

Model-generated follow-ups, a side panel layout, per-claim highlighting inside the answer, changes to versioned prompt
instructions, any change to how grounding decides.

## Design

- **Server.** `GroundedGenerator.context` prefixes each passage with `[n]` (1-based, the order of `sources`) and appends one
  rule: cite the passage numbers you rely on in square brackets, only those numbers. `ExecutionMetadata` gains an additive
  `grounding` string: `SUPPORTED` (fresh, accepted), `NOT_SUPPORTED` (rejected), `REUSED` (cache hit). Older cached
  answers without it are shown as `REUSED`. The answer cache key already includes the context, so old cached answers
  without markers are not reused for the new prompt.
- **Clients (both).** One shared pure module `answer-evidence.js` (classic-owned, in `shared-assets.txt` and both
  service-worker lists) turns answer text plus sources into text and citation segments (`[n]` with 1 ≤ n ≤ sources;
  anything else stays text), builds the reliability sentence and the follow-up list. Each client's
  `assistant-answers.js` renders with it. No `innerHTML`; answer text stays text.
- **Risk.** The new rule changes what the real model writes. Grounding still decides; the effect on answer quality is
  unmeasured until a real-provider evaluation, which the owner runs.

## Testing

Unit tests for numbering, rule and verdicts (including the cache path); browser tests in both clients for chips, visible
cards, focus jump, invalid markers left as text, the three reliability sentences, follow-ups, visible feedback and
"Wrong source", technical details folded; a hostile answer text with HTML stays text. Mutation checks, full verify,
frontend and load lanes.
