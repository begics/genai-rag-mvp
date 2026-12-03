---
name: bmad-customize
description: Tune this repository's Copilot skills and prompts to project conventions. Use when asked to add, change, or tailor agent workflows.
---

# Customize agent workflows

Inspect `.github/skills/`, `.github/instructions/`, and the project docs. There
is no repository-wide `.github/copilot-instructions.md`. Put project-wide rules
in path-scoped instruction files or in the skill that needs them. Keep skills
self-contained, task-specific, and free of references to absent `_bmad` scripts
or framework files. Avoid duplicating large instructions across skills; link to
a sibling skill for specialized work. Validate front matter and paths after
changes.

## Architecture sync

Run this in the same change as any architecture change. That is: adding,
removing, renaming, or merging a service or Maven module; changing which service
owns an API, data, schema, or Flyway migrations; changing inter-service
contracts or call style; or changing the Compose/`platform-core` topology.

1. Search `.github/skills/` and `.github/instructions/` for the affected
   service, module, and component names (currently `bmad-architecture` and
   `bmad-spec` describe the topology).
2. Update each stale statement so it matches the code, `compose.yaml`, and the
   module READMEs. Do not describe planned work as current.
3. Update the project docs the same way: `docs/architecture.md`, `README.md`
   (intro and layout), `HANDOFF.md`, and the image list built in
   `.github/workflows/ci.yml`.
4. Report which skills and docs changed, or state that none needed changes.
