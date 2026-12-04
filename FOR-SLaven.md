# File-Service PostgreSQL integration tests

## What changed

The File-Service had PostgreSQL-backed stores, but its test suite did not yet
start a real database. The new `FileWorkflowStoresIntegrationTest` launches an
ephemeral PostgreSQL Testcontainer and runs the existing
`UploadedObjectStore` and `IndexingJobStore` against it. These tests are tagged
`integration`, so normal quick test runs remain fast and the existing Maven
`integration` profile includes them.

The database test exercises three important workflows:

1. An upload record is written and fetched from PostgreSQL. Repeating an
   idempotent upload for the same workspace and owner does not create another
   row, while an identical key in a different workspace remains independent.
2. An indexing job is persisted, screened, held for owner review, approved,
   and completed. A review action with the wrong workspace cannot approve it.
   The test also confirms that reusing an idempotency key with changed request
   content is rejected rather than silently returning an unrelated job.
3. A transient processing failure persists its retry deadline and attempt
   count. The test moves the deadline into the past, dispatches the retry,
   simulates an interrupted worker, and checks that recovery restores the job
   to the queued state.

## Why use PostgreSQL, not mocks

Unit tests with Mockito are useful for fast checks of service decisions, but
they cannot prove that PostgreSQL accepts the actual SQL or enforces partial
unique indexes, foreign keys, JSONB values, check constraints, timestamps, and
workspace-scoped queries. A disposable Testcontainer provides that database
behavior without relying on a developer's local `dev_test` database or on
network services such as Keycloak, RustFS, malware scanning, or AI providers.

The File-Service deliberately does not own Flyway. `rag-service` owns the
shared database migrations in production, so this test uses a small
test-specific SQL schema instead of introducing a dependency from
File-Service tests back to the `rag-service` application module. That avoids a
reactor dependency cycle and avoids making the File-Service responsible for
running production migrations. The fixture captures the final table columns,
indexes, and state constraints required by the two stores. If those shared
tables change, keep this fixture synchronized with the corresponding
`rag-service` migrations.

Update after the Phase 4A merge: File-Service now lives inside `rag-service`,
so the dependency-cycle reason no longer applies. The hand-written fixture was
removed and these tests run the real Flyway migrations through the
`MigratedDatabase` test helper, so the test schema cannot drift from
production.

## How to run

From the repository root, Docker must be available:

```sh
./mvnw -pl rag-services/rag-service -am test -Pintegration
```

Or run the module's existing integration helper (Phase 4A merged `file-service` into `rag-service`; paths updated):

```sh
./rag-services/rag-service/scripts/test-integration.sh
```

Without Docker, Testcontainers marks these tests disabled instead of failing
the default test suite. To actually verify the database behavior, run the
integration profile on a machine where Docker is available and confirm the
test report includes `FileWorkflowStoresIntegrationTest`.

## Boundaries and next step

These are store/database integration tests, not a full Compose E2E test. They
do not start Keycloak, RustFS, ClamAV, Docling, or `rag-service`, and they do
not verify external HTTP clients. Their purpose is narrower: make sure the
File-Service's persistent upload/job behavior works against PostgreSQL and
preserves workspace and idempotency invariants. A subsequent service-contract
or Compose smoke test would cover those network boundaries separately.

The implementation adds two Testcontainers test dependencies only to
File-Service's test scope. No production dependency, runtime configuration,
database ownership, deployment, or credentials were changed.

## File-Service library UI refresh

The file library was reorganized around the two tasks a person returns to most:
adding sources and deciding which sources are ready for search. The page now
places workspace-wide status and storage context beside the upload workflow,
then shows a searchable library with quick workflow views and a persistent
file-details area. The Assistant and Files pages expose the same two primary
navigation destinations, and both continue to use the existing
`rag-workspace-id` session-storage key. This keeps the active workspace flowing
between the chat and library without adding an API or changing authorization.

The quick views are client-side filters over the already-loaded, workspace-
scoped `/api/storage` response. “Needs review” maps to the explicit
`AWAITING_APPROVAL` state, “In progress” uses the existing active-status set,
and “Searchable” uses the existing `indexed` field. Their counts come from the
same response. Selecting a quick view resets the detailed status dropdown;
changing that dropdown returns to “All files”. This avoids contradictory
filters and keeps each control's effect understandable. Search and file-type
filters continue to work in combination with the selected workflow view.

Upload progress is intentionally indeterminate. The existing upload operation
uses `fetch` with `FormData`, which does not provide the percentage callback
needed for an honest byte-level progress meter. Showing a fabricated
percentage would mislead users; the page instead exposes an animated progress
indicator and an accessible busy state while the request is in flight. Loading
the library likewise marks its rows busy, and a selected file gets a visible
row highlight as well as a details pane.

The visual direction borrows broad interaction patterns rather than copying a
product: Drive-like quick access and file filtering, paired with a
SharePoint-like details/review surface. File screening remains a cue for human
review, not a safety verdict, and only explicit approval makes a document
searchable. Existing batch/folder upload, review actions, comparison, and
document inspection remain on the existing API paths.

One security detail matters whenever the assistant page's inline CSS changes:
the application has a restrictive Content Security Policy with a SHA-256 hash
for that exact style block. The active-workspace navigation highlight changed
the inline style, so the hash in `SecurityConfiguration` must be recalculated
and verified by `FileServiceSecurityTest`; otherwise the new style is blocked
in browsers. Tests should also check the public UI shell and static assets
without weakening the authentication boundary around file data and actions.

Verification for this refresh passed all eight `FileServiceSecurityTest` cases,
including the updated static-page assertions and inline-CSS CSP hash check.
The library JavaScript passed Node's syntax check. A static-page browser smoke
check at desktop and mobile widths confirmed the navigation and page shell
render without horizontal overflow; because that smoke check used a static
file server rather than the Spring application, its API calls returned 404 and
it does not replace a live API/browser workflow test.

## Extracting the browser UI into a frontend service

The Assistant and Files pages are now being separated from the Spring
File-Service into `frontend-service/`. This is a deployment boundary, not a
change in who owns security or application behavior: Nginx serves static files,
while File-Service still owns OIDC login, session cookies, CSRF, workspace
authorization, APIs, and file workflows. The browser continues to call
same-origin `/api/...` URLs because the frontend reverse-proxies those
requests. That is simpler than enabling cross-origin browser requests and
changing cookie and CORS rules.

The frontend routes `/` to `index.html` for the private assistant and `/files`
to `files.html`. For `ai-demo.begic.ch`, it selects `demo.html` at `/` based on
the request hostname. `/api/`, `/oauth2/`, `/login/`, `/logout`, and
`/files/sign-in` are forwarded to File-Service. The sign-in shortcut is
important: File-Service records that the login came from Files and its
existing OIDC success handler can return the browser to `/files` afterward.

Forwarded host and scheme headers connect the public URL to Spring's OIDC
redirect-URI generation. If a reverse proxy replaces the public HTTPS scheme
with its internal HTTP scheme—or overwrites the forwarded port with the
container's port—Spring may build an incorrect Keycloak callback URL. The
frontend therefore preserves the upstream forwarded scheme and does not
replace the forwarded port. Traefik routes local traffic to the frontend;
production ingress and any separate Keycloak hostname are deployment-specific.

Large file uploads cross the frontend proxy before reaching the existing API.
Nginx must allow more than the API's 500 MiB batch limit, and request buffering
is disabled for `/api/` so the proxy can stream request bodies instead of
spooling large uploads to its own disk. The API remains responsible for
validating per-file and total size limits. Nginx also has a ten-minute proxy
timeout to accommodate slow uploads; that does not change application limits.

The static server applies the existing restrictive CSP hashes and common
browser security headers to frontend files. Since inline script/style hashes
are hashes of the exact source text, the UI's CSP test now reads the moved
`index.html` and the Nginx header configuration. File-Service no longer
forwards browser page routes or permits UI asset paths anonymously; its public
`/files/sign-in` and OIDC callbacks remain available. Direct calls to the
backend therefore cannot use its former static-page routes.

Compose starts `frontend` only after File-Service is healthy, and Traefik
routes local browser traffic to it. The frontend has no published host port,
so it remains reachable through Traefik or the internal Compose network. A
minimal Nginx container is used instead of adding a JavaScript build toolchain
because these pages are already static and their browser API contract is
unchanged.

The targeted File-Service security tests passed (8 tests): page routes are
unauthorized when anonymous and return 404 when authenticated, while Files
sign-in still initiates OIDC; the script and style hashes match both Nginx's
static headers and Spring's backend headers. Base Compose validation,
`node --check` for the moved JavaScript, and `git diff --check` also passed.
Docker Engine was unavailable in the sandbox, so the Nginx container image and
runtime configuration could not be built or exercised. This does not
constitute a live browser-to-API smoke test or deployment; the UI has not been
deployed.

## Serializing Maven cache access during parallel image builds

The GitHub Actions `verify` job passed Compose validation and the Maven test
suite, then failed while building the two Spring service images. Both
Dockerfiles run the Maven wrapper inside a build step that mounts
`/root/.m2` as a BuildKit cache. The job log shows the file-service and
rag-service package steps starting at nearly the same time and both reporting
that fetching the same Maven 3.10.0 distribution failed. The log does not
include the HTTP status or enough detail to prove whether Maven Central
rejected a request or the shared cache writes conflicted, so the exact
underlying transport error is uncertain.

The fix gives both Dockerfiles one explicit cache ID and requests
`sharing=locked`. BuildKit now lets only one of those Maven steps use that
cache at a time. The first step can populate the wrapper distribution and
repository artifacts; the second can reuse them instead of concurrently
initializing the same cache. This keeps the existing Maven version, wrapper,
package commands, and image contents unchanged.

A tempting alternative is changing the Maven version or checksum, but the
failure occurred while fetching the distribution and did not report a checksum
mismatch. The versioned distribution URL responded successfully when checked
after the failed run, so changing pinned build inputs would not address the
evidence. Adding retries could mask temporary repository outages, but it
would not prevent duplicate simultaneous cache initialization.

Both Dockerfiles pass BuildKit's `--check` validation, and `git diff --check`
passes. A full local image build could not finish in this environment:
Maven's HTTPS connection from the container failed certificate-chain
validation (`PKIX path building failed`) while downloading the Spring Boot
parent POM. This is separate from the GitHub log's failed Maven distribution
fetch; the images were not deployed.

## Adding a manually invoked `grill-me` skill

This change adds a repository-specific agent skill at
`.github/skills/grill-me/SKILL.md`. Skills are small instruction packages:
their folder identifies the skill, and the required `SKILL.md` file contains
YAML metadata followed by the instructions the agent should follow. The skill
name in the front matter matches the folder name, which makes the name
predictable when someone asks for it.

The new skill guides a structured interview about a feature, bug, or design.
It limits each round to at most five focused questions, asks the agent to use
repository evidence rather than asking questions code can answer, and keeps
assumptions separate from decisions. At the end, it requires a handoff that is
useful to a separate implementer: the desired outcome, confirmed acceptance
criteria, verified code locations, decisions, ordered steps, risks, and test
approach. It also says not to implement the feature or save the handoff file
unless the user requests that. This keeps discovery separate from coding and
avoids presenting unresolved choices as agreed requirements.

The `disable-model-invocation: true` front-matter setting requests manual-only
invocation. The VS Code Agent Skills reference documents that behavior in
VS Code, while GitHub's Copilot CLI skill guide confirms that repository
skills live under `.github/skills/` and that a named skill can be invoked with
a slash, such as `/grill-me`. The CLI guide does not establish whether CLI
enforces this optional field; behavior should be checked in the actual runtime:
[Copilot CLI skills](https://docs.github.com/en/copilot/how-tos/copilot-cli/customize-copilot/add-skills)
and [Agent Skills front matter](https://code.visualstudio.com/docs/agents/reference/agent-skills-reference#_skillmd-file-format).

The repository already had `FOR-SLaven.md`, so this explanation was appended
instead of replacing its earlier learning notes. That preserves prior
documentation while recording the purpose of the new skill, why its boundaries
matter, where it lives, and the distinction between documented invocation and
runtime behavior.

The transferable lesson is to treat agent skills as user-facing workflows, not
just prompt text: keep the interface name stable, state exactly when the skill
applies, give it bounded steps, and define the expected output. When a
front-matter feature is documented by one Copilot surface but not another,
separate the confirmed syntax from the runtime-specific behavior instead of
assuming every product surface interprets it identically.

## Adding a `build-team` skill

This adds a second repository skill at `.github/skills/build-team/SKILL.md`.
It describes a lead agent that takes an already-approved plan, divides it
among Sonnet subagents with distinct file ownership, reviews their changes,
and then runs integration checks. The skill deliberately tells the lead not
to write feature code itself. Before spawning agents, it requires the lead to
show the user the proposed roles, files, and completion checks and wait for
approval. Each agent brief must include the relevant plan text, its allowed
and forbidden files, a concrete definition of done, and a report-back format.

This skill was saved, not invoked: the task was to put the instructions in the
repository, not to start implementation or delegate feature work. The supplied
text visibly ended mid-word in the last rule ("If an agent gets stuck twice
on the same thi"). That incomplete rule was omitted rather than completed by
guessing. All complete instructions before it were retained.

The workflow connects planning to implementation: a plan gives the team shared
intent, role boundaries reduce overlapping edits, and evidence-based review
helps the lead integrate parallel work without assuming that an agent's
"done" message is proof. The user approval gate is important because splitting
work across several agents can change scope, create parallel work, and incur
cost. Explicit file ownership and done-when checks make each package easier to
review and reduce integration ambiguity.

A possible alternative would have been to make this a generic multi-agent
skill that works from any loosely stated request. The supplied workflow
instead requires an approved plan and a user-approved split; preserving those
gates prevents the team from starting implementation on an unreviewed
interpretation. The practical lesson is to preserve complete source
instructions, but never infer the missing end of visibly truncated text.

## Adding a `bug-hunt` skill

This adds `.github/skills/bug-hunt/SKILL.md`, a workflow for testing a freshly
built app against the acceptance criteria in its approved plan. The skill
walks through user-visible behavior and high-risk code paths and, when useful,
asks parallel reviewers for findings with locations and reproduction steps.
The lead distinguishes reproduced bugs from unverified risks, prioritizes data
loss and broken workflows, and, when fixes are authorized, addresses root
causes and adds regression tests. It reports what was checked and what was not.

The skill was saved, not invoked; this task did not ask for an application
review or code fixes. Its destructive edge cases are explicitly limited to
disposable local or test data in an app the user owns or has authorized. This
keeps useful QA checks such as dependent-record deletion focused on a
controlled environment rather than an unrelated third-party system.

The main trade-off is between broad exploratory testing and repeatable,
bounded verification. Walking through the plan criteria gives breadth, while
reproduction and regression tests provide evidence for confirmed fixes without
silently discarding credible unverified risks. A second lesson is to mark destructive test data as disposable
before exercising delete or dependency behavior; a successful bug hunt should
not create real data loss while trying to detect it.

## Making the skills work together safely

The three skills now share a consistent handoff: `grill-me` can deliver an
approved plan in the conversation without creating a file, and `build-team`
can use that approved conversation directly. The build lead still shows its
proposed division of work and waits for approval, but it no longer creates
extra packages or agents just to meet a fixed count. It assigns shared API
contracts and database migrations to one owner or sequences them before
dependent work so the two services do not build against incompatible changes.

`bug-hunt` now distinguishes review from implementation: a request to review
or find bugs does not by itself authorize edits. It labels an issue confirmed
only when reproduced and retains credible, unverified risks with an explanation
instead of silently discarding them. Tests and app runs are selected according
to the change and available environment, with skipped checks reported rather
than claiming a full verification that was not performed.

All three workflows account for this repository's workspace isolation and
cross-service boundaries where relevant. They avoid accidental deployment,
VM/firewall changes, paid provider calls, shared-stack interference, and
destructive testing against real data. The general lesson is that team size,
test breadth, and safety gates should follow the actual work rather than a
fixed template; explicit approvals and accurate reports are more useful than
unnecessary parallelism or claims of certainty.
