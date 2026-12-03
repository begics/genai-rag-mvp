---
name: grill-me
description: Interview the user in rounds to clarify a feature, bug, or design and produce an actionable implementation handoff for another coding agent. Use when the user asks to be grilled on a plan or to prepare a feature for implementation.
disable-model-invocation: true
---

# Grill Plan

Turn the user's idea into an agreed, implementable plan for a separate agent. Do not implement the feature during this skill.

## Start

1. Restate the proposed outcome in one sentence and identify the kind of work:
   feature, bug, design, migration, or a mix.
2. Inspect only the relevant code and existing docs; in this repository, read
   `README.md`, `HANDOFF.md`, and affected source/tests before recommending
   behavior. Separate confirmed facts, inferences, proposals, and unanswered
   questions. Do not ask questions whose answer is already in the repository or
   the user's request.
3. Establish a stopping rule at the outset: stop once no blocking unknowns
   remain, once the user asks to stop, or once 3 to 5 rounds have been reached.
   A conversational handoff may be completed before round 3 when the request is
   already implementable.

## Interview

1. Ask up to 5 numbered questions per round, then wait for answers. Use fewer
   questions when fewer decisions remain. Ask at most one question for each
   unresolved decision, avoid compound questions, and do not repeat answered
   questions.
2. Cover only categories that can change behavior, scope, architecture, security,
   data, cost, or verification:
   - problem, users, desired outcome, and measurable success;
   - current behavior and relevant code;
   - scope, non-goals, constraints, and edge cases;
   - trade-offs, dependencies, migration or rollout needs, and verification.
3. Prefer concrete options and consequences over open-ended prompts. For a
   difficult choice, recommend one option and provide a short rationale plus
   the default to use if the answer is deferred.
4. Challenge contradictions and scope expansion; do not invent requirements.
   When a question is low-impact or can be deferred, mark it non-blocking rather
   than extending the interview.
5. After each answer, update a concise decision ledger:
   `confirmed`, `assumption`, `non-blocking unresolved`, and `blocking unresolved`.
   Summarize only material decisions and explicitly label every assumption.
   Never present an unanswered question as a decision.
6. If 3 to 5 rounds have been reached and blocking unknowns remain, stop and ask
   whether to continue or leave specific unknowns open. Do not invent questions
   solely to fill a round.

## Handoff

After the interview, deliver a self-contained plan for an agent with no access
to the conversation. Mark it `Ready to execute` only when every blocking
unknown is resolved; otherwise mark it `Not ready - blocking decisions remain`
and list what the next agent must ask or discover.

Include:

- Problem, desired outcome, and measurable acceptance criteria.
- Current behavior and verified code locations, with sources or paths where available.
- Agreed scope, non-goals, constraints, decisions, and rationale.
- Ordered implementation steps, reuse opportunities, dependencies, and migration or rollout considerations when applicable.
- Important edge cases, risks, and a focused test and verification plan.
- Explicit assumptions, unresolved questions, and anything the next agent must investigate before implementation.

For changes spanning services, identify ownership and the order of shared API
contracts and database migrations. Cover workspace isolation, safe test data,
deployment approval, and potential provider costs when relevant.

Preserve existing boundaries and conventions:
`controller -> service -> store/provider`, workspace-scoped authorization,
JUnit 5/Mockito/Testcontainers tests, loopback-published Compose services,
offline provider usability, and secrets excluded from source and logs.

Do not invent file paths, commands, or repository facts. Distinguish proposals
from confirmed decisions. Ask the user to resolve blocking questions before
describing the plan as ready to execute. Present the handoff in the
conversation; save it to a file only when requested. A user-approved
conversational handoff can be passed directly to the implementing agent; no
plan file is required unless requested.
