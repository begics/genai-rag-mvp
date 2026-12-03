---
name: grill-me
description: Interview the user in rounds to clarify a feature, bug, or design and produce an actionable implementation handoff for another coding agent. Use when the user asks to be grilled on a plan or to prepare a feature for implementation.
disable-model-invocation: true
---

# Grill Plan

Turn the user's idea into an agreed, implementable plan for a separate agent. Do not implement the feature during this skill.

## Interview

1. Start from the user's problem and desired outcome. Inspect relevant code and existing docs when available; distinguish observed facts from assumptions. Do not ask questions the code can answer.
2. Ask 4 to 5 numbered, focused questions per round, then wait for answers. Never exceed 5 questions in a round. Ask fewer only when fewer unresolved decisions remain or the user requests it. Avoid repeating answered questions.
3. Aim for 3 to 5 rounds, adapting each round to the user's answers. Follow the user's request to stop, skip, or change the pace. Do not invent questions to hit a quota; if crucial decisions remain after round 5, identify them and ask whether to continue or leave them open.
4. Cover the problem, users and success criteria; current behavior and relevant existing code; scope and non-goals; edge cases, constraints, trade-offs, dependencies, and verification as relevant. Offer a concise recommendation for difficult choices, and challenge contradictions without inventing requirements.
5. Summarize material decisions as they settle. Flag uncertainty and explicitly record assumptions. Never present an unanswered question as a decision.

## Handoff

After the interview, deliver a self-contained plan for an agent with no access to the conversation. Include:

- Problem, desired outcome, and measurable acceptance criteria.
- Current behavior and verified code locations, with sources or paths where available.
- Agreed scope, non-goals, constraints, decisions, and rationale.
- Ordered implementation steps, reuse opportunities, dependencies, and migration or rollout considerations when applicable.
- Important edge cases, risks, and a focused test and verification plan.
- Explicit assumptions, unresolved questions, and anything the next agent must investigate before implementation.

For changes spanning services, identify ownership and the order of shared API
contracts and database migrations. Cover workspace isolation, safe test data,
deployment approval, and potential provider costs when relevant.

Do not invent file paths, commands, or repository facts. Distinguish proposals from confirmed decisions. Ask the user to resolve blocking questions before describing the plan as ready to execute. Present the handoff in the conversation; save it to a file only when requested. A user-approved conversational handoff can be passed directly to the implementing agent; no plan file is required unless requested.
