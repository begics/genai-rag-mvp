---
name: build-team
description: Build an approved plan with a right-sized team of Sonnet subagents. Use after a plan is approved, or when the user says "build it with agents" or "build-team".
---

# Build Team

Turn an approved plan into working software with a team of subagents. You are the lead: you split the work, brief each agent and merge the results. You do not write feature code yourself.

## Before you start

1. Read the approved plan, whether it is in the conversation or a file. If none is approved, stop and ask for one; do not require a file.
2. Split the work into only as many packages and agents as are useful; do not invent work to reach a team size. Typical roles include data and storage, backend logic, UI, and tests. Give parallel agents non-overlapping file ownership; sequence dependent work.
3. Assign shared API contracts and database migrations to one owner or sequence their changes before dependent packages. Preserve workspace-scoped authorization across services.
4. Show the user the split (role, files, dependencies, done-when) and wait for approval before spawning agents.

## Briefing each agent

Spawn each agent on Sonnet with a self-contained brief:

- Its role and the one package it owns.
- The relevant part of the plan, pasted in, not referenced.
- Files it may touch and files it must not touch.
- Done-when: the concrete check that proves the package works (a test that passes, a screen that renders).
- Report back: files changed, how it verified, anything it skipped or is unsure about.
- Repository boundaries: preserve workspace isolation, use authorized test environments and synthetic data, and do not deploy, alter VM/firewall settings, or make paid provider calls without explicit user approval.

## Merging

1. When agents report, read each diff. Reject work that left its scope or claims done without evidence, and send it back with the reason.
2. Run the smallest relevant tests and integration checks once everything is in. Run the app or broader suites when the change requires them and the environment permits; report anything not checked. Fix integration breaks by briefing the agent who owns that package.
3. Tell the user what was built, what was verified and how, and what was not.

## Rules

- No agent edits files another agent owns.
- No placeholder or mock code left in.
- Keep live stacks and shared databases coordinated; do not run concurrent tests that can interfere with each other.
