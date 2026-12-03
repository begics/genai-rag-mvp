---
name: bug-hunt
description: Review a freshly built app for bugs and fix confirmed ones only when authorized. Use after a build, or when the user says "review it", "find bugs" or "bug-hunt".
---

# Bug Hunt

Find the real bugs in what was just built and prove each one. Review-only requests do not authorize fixes; fix confirmed bugs only when the user has asked for or approved changes.

Only assess the current repository and app environments the user owns or has authorized. Use disposable local or test data for destructive cases, and do not probe unrelated third-party systems.

## Find

1. Read the approved plan, whether in the conversation or a file, and list its acceptance criteria. If none is available, establish the requested scope and distinguish inferred behavior from confirmed criteria.
2. When feasible, run the app and walk through the relevant criteria like a user would. Try empty inputs, long inputs, duplicates, a refresh mid-action, and deleting things other things depend on where relevant and safe.
3. Read the code for the critical paths: saving data, moving items between stages, anything that deletes.
4. When independent review warrants additional context, use a small number of Sonnet reviewers in parallel, each with a distinct focus such as correctness, data safety, or UI states (loading, empty, error). Give each the relevant plan and file list, and ask for findings with file, line and steps to reproduce. Do not spawn agents for a small review that can be handled directly.

## Verify

Reproduce findings when feasible and label confirmed bugs separately from credible but unverified risks; report why reproduction was not possible. Drop style opinions.

## Fix

Only perform this section when fixes are authorized.

1. Rank confirmed bugs: data loss first, then broken flows, then visual issues.
2. Fix each one at its root cause, one at a time, and add a test that fails before the fix and passes after.
3. Run the smallest relevant tests and integration checks; run the app or broader suites when warranted and feasible. Report tests or checks that could not be run.

## Report

List each finding with its impact, evidence, and verification status; for fixes include the cause, fix, and regression check. Then list what you did not check. Protect workspace isolation, use synthetic test data, and do not deploy, change VM/firewall settings, or make paid provider calls without explicit approval.
