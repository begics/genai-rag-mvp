---
name: build-team
description: Build an approved plan with a right-sized team of subagents. Use after a plan is approved, or when the user says "build it with agents" or "build-team".
---

# Build Team

Turn an approved plan into working software with a right-sized team of
subagents. You are the lead: split the work, brief agents, integrate their
results, and verify the outcome.

## Before you start

1. Read the approved plan, whether it is in the conversation or a file. If none
   is approved, stop and ask for one; do not require a file. Identify acceptance
   criteria, constraints, and unresolved blockers. Do not treat assumptions or
   open blocking decisions as approved requirements.
2. Read repository instructions, `README.md`, `HANDOFF.md`, affected source
   and tests; inspect the worktree before assigning files. Preserve unrelated
   user changes.
3. Split the work into only as many packages and agents as are useful; do not
   invent work to reach a team size. Assign non-overlapping file ownership and
   sequence dependent work. Assign shared API contracts and database migrations
   to one owner before dependent packages; preserve workspace authorization
   across services.
4. Show the user the split (role, owned files, dependencies, and done-when) and
   wait for approval before spawning agents, unless the user has already
   approved that specific split. Include any work retained by the lead.

## Briefing each agent

Prefer Sonnet agents when available and permitted by the active tooling and
model-selection instructions; otherwise use the harness default model. If the
user explicitly requires a model, do not silently substitute another. If the requested team cannot be launched, report the
blocker rather than claiming the team was used.

Give each agent a self-contained brief:

- Its role and the one package it owns.
- The relevant acceptance criteria, decisions, dependencies, and constraints
  from the approved plan, pasted in rather than referenced.
- Files it may touch and shared files it must not touch; ask it to report
  ownership conflicts instead of editing outside its scope.
- Done-when: the concrete behavior and focused checks that prove the package works.
- Report back: files changed, checks and results, blockers, and anything
  skipped or uncertain.
- Repository boundaries: preserve workspace isolation, use authorized test environments and synthetic data, and do not deploy, alter VM/firewall settings, or make paid provider calls without explicit user approval.

## Integration and verification

1. Review each agent's changes against its ownership, the approved plan, and
   existing worktree changes. Return incomplete or out-of-scope work to its
   owner with specific findings. Do not revert unrelated user changes.
2. Coordinate cross-package integration after relevant agents finish. The lead
   may make small integration fixes when no agent owns the affected files, or
   after coordinating with the owner; do not edit an agent's files concurrently.
3. Run the smallest relevant tests and integration checks on the combined
   result. Expand verification when the change requires it and the environment
   permits. An agent's isolated check does not replace combined verification.
4. Report what was built, verification results, and anything blocked, skipped,
   or not checked. Do not claim completion while acceptance criteria remain
   unmet or relevant failures remain unresolved.

## Rules

- No agent edits files another agent owns.
- Do not leave placeholder production behavior; use test doubles only where
  appropriate to the existing test conventions.
- Keep live stacks and shared databases coordinated; do not run concurrent tests that can interfere with each other.
