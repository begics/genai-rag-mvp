# HOWTO

Common tasks, by role. For what each feature does and where it lives see the [architecture](architecture.md); for
the use cases in detail see the [use case specifications](use-case-specifications.md).

- [For users](#for-users): add documents, ask, check sources, find material in catalogs.
- [For MCP integrators](#for-mcp-integrators): let another AI agent search and ask a workspace.
- [For operators](#for-operators): deploy, check, roll back, evaluate, pause.

## For users

The web client has four pages: **Ask** (questions and chats), **Library** (files and catalogs), **How it works** and,
for administrators, **Admin**. Sign in with your local account or with GitHub (GitHub accounts must be members of the
organization the deployment admits).

### Add documents

1. Open the **Library** and choose **Add files**, or add a whole folder.
   Accepted: text, Markdown, PDF, Word, Excel, PowerPoint, EPUB, RTF, HTML, JSON, PNG and JPEG images, audio and video.
   At most 50 files and 250 MiB per batch, 50 MiB per file.
2. Each file is scanned for malware, its text extracted (audio and video are transcribed), and a model screens it and
   lists what it noticed, with quotes. It gives no safe/unsafe verdict.
3. Review the findings and **approve** the file. Only approved files become searchable; rejecting clears the text.
4. The Library says when screening and indexing have finished; if you are looking at another browser tab, the tab title
   shows it. The file is then marked **Searchable**.

An empty library also offers three short, invented sample files to try the app with. They are ordinary files: you approve them,
and you can delete them.

### Find a passage without asking

Type in the Library's search field and choose **Search inside files** (or press Enter). The best passages of the searchable
files are listed with file, passage and page; no answer is written. A search counts as a question for the per-minute and
daily limits.

File names are stored in ASCII: letters such as ü or é are spelt out ("Prüfung.pdf" becomes "Pruefung.pdf"). The same
file uploaded twice is stored once.

### Ask

1. Open **Ask** and type a question. Scope it to particular files with `@`, or choose a depth. **Auto**, the default, picks one of the
   others for each question by simple rules; the answer's details show which. **Fast** (three
   passages, no second search), **Balanced** (the workspace's settings) or **Deep** (agent mode with more passages
   and surrounding text).
2. The answer cites its passages as [1], [2], …. If the documents do not support an answer, it says so instead.
3. Ask follow-ups in the same chat; they are understood in context. You can stop, copy, regenerate or edit a
   question, and keep chats in your browser.

If you see "The AI model provider is busy" or "is not reachable right now", wait a minute and ask again; nothing is
wrong with your question.

### Check a source

Open a cited source to see the passage in its context; for a PDF, open the original at the cited page. A grounding
check stands behind every answer, but it confirms support in the passages, not that the passages are correct.

### Find material in public catalogs

Accounts with full access can search catalogs in the Library: choose **Add files**, then **Search catalogs**.

1. Enter a topic, optionally an author and years. **Automatic** picks a field from your topic; or choose a group
   (scientific papers, RAG research, theses, books and reference, code, law, medicine, company filings, security), **All**, or
   single catalogs under **Choose catalogs**. **Find links on a webpage** needs only the page's address.
2. Results stream in per catalog and are then merged and ranked; a catalog that does not answer in time is named.
3. **Import** a paper (by arXiv id or DOI) or an open text (for example a Swiss federal act from Fedlex by its SR
   number, such as 235.1 for the Data Protection Act). Imported items go through the same screening and approval as
   uploads. Results without an import link to their source.

### Delete a file

Delete it in the Library. Its text, index entries, cached answers and the diagnostics that cite it are removed; the
audit trail keeps a record of the deletion without its content. See [erasure and audit trail](erasure-and-audit.md).

## For MCP integrators

The service is an MCP server, so another AI agent can search and ask a workspace on a member's behalf.

| | |
|---|---|
| Endpoint | `POST https://<app host>/api/mcp` (for example `https://app.localhost/api/mcp` locally) |
| Protocol | JSON-RPC 2.0, one JSON answer per request (no SSE, no session); protocol version `2025-06-18` |
| Methods | `initialize`, `ping`, `tools/list`, `tools/call`; a notification (no `id`) is answered with HTTP 202 |
| Authentication | `Authorization: Bearer <access token>` from the Keycloak realm `rag`, with audience `rag-api` |
| Workspace | `X-Workspace-ID: <workspace UUID>`; without it, the member's personal workspace |
| Who may call | any signed-in member who owns the workspace; GitHub-brokered tokens only for admitted organization members |
| Limits | 30 MCP requests per minute per client address; all API requests together 300 per minute |

### Tools

| Tool | Arguments | Returns (as JSON text) |
|---|---|---|
| `search_workspace` | `query` (required, up to 2000 characters), `limit` (1–10, default 5) | `results`: document id, source, passage, page, score, text |
| `ask` | `question` (required, up to 10000 characters) | `answer` and its `sources` (file, passage, excerpt), grounded like an answer in Ask |
| `catalog_search` | `topic` (required, up to 300 characters), `limit` (1–10, default 4) | `field` chosen and `results`: source, title, authors, year, url, snippet; not workspace-bound. Full-access accounts only (listed only for them), as on the web |

### Getting a token

There is no ready-made client for outside agents. The app's own Keycloak client (`rag-assistant`) is public, needs
PKCE and accepts only the app's own redirect addresses, and the password grant is off. Register a client for your
agent in the realm `rag` (authorization code with PKCE, your redirect address) and give it an audience mapper that adds
`rag-api`, like `rag-api-audience`; see [the Keycloak README](../platform-core/auth/keycloak/README.md). The token
endpoint is `<issuer>/protocol/openid-connect/token`, with the issuer `https://auth.localhost/realms/rag` locally.

### Example

```sh
MCP=https://app.localhost/api/mcp
H=(-H "Authorization: Bearer $ACCESS_TOKEN" -H "X-Workspace-ID: $WORKSPACE_ID" -H 'Content-Type: application/json')

curl "${H[@]}" -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"my-agent","version":"1"}}}' $MCP
curl "${H[@]}" -d '{"jsonrpc":"2.0","method":"notifications/initialized"}' $MCP
curl "${H[@]}" -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}' $MCP
curl "${H[@]}" -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"ask","arguments":{"question":"How long are audit logs kept?"}}}' $MCP
```

### Errors

- A malformed request is a JSON-RPC error: `-32600` (not JSON-RPC 2.0), `-32601` (unknown method), `-32602` (unknown
  tool).
- A tool that fails returns a result with `isError: true` and a short reason (for example a missing argument).
- A missing or invalid token is HTTP 401; a workspace the member does not own is HTTP 403.
- Too many requests is HTTP 429, and a busy or unreachable model provider HTTP 503, both with `Retry-After`.
- MCP keeps working while the service is read-only, except `catalog_search`, which is paused like the web catalog
  search; when the service is suspended, calls are refused with 503.

The paid `mcp-live` suite exercises this contract end to end; `McpEvaluationClient` in `tests/rag-evaluation` is a
small reference client.

## For operators

Environments: the local stack **`dev_test_2`** (paid tests run only here, on request) and the **integration VM**
(SSH host `infomaniak`, reached through SSH port forwarding only). [HANDOFF](../HANDOFF.md) records what runs where.

### Check before deploying

1. CI is green on the commit (`gh run list --branch main`).
2. Look for new migrations since the running release:
   `git diff --name-only <running sha> HEAD -- '*db/migration*'`.
3. If there is one, back up the database first and check the dump with `pg_restore -l`:
   `docker exec <postgres container> sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > <file>.dump`.

### Deploy

- **dev_test_2:** `sh scripts/local-development/deploy-dev-test-2.sh` builds and starts the stack from the working
  tree (keep it clean and on the commit you mean to deploy).
- **VM:** `sh scripts/local-development/release-integration-test.sh main` uploads the commit as
  `~/releases/integration-<date>-<sha>`, copies the env files from the running release, pulls the images CI built and
  tested for that commit, backs up, deploys them by digest (`images.env` in the release folder) and keeps the previous
  release folder. The commit must be on `main` with a green CI; `--build` builds the images on the VM instead.

### Check after deploying

- The one-shot initializers (`keycloak-admin-init`, `s3-init`) exited 0.
- Signed out, `/api/limits`, `/api/operating-mode` and `/api/ops/audit` return the structured 401.
- The expected Flyway version is applied, the new assets are served, and `rag-service` logs show no errors.
- Record the deploy and its checks in [HANDOFF](../HANDOFF.md).

### Roll back the VM

Run the release's Compose command in the kept release folder:

```sh
cd ~/releases/<previous release>
docker compose --profile ragas --env-file .env --env-file .env.integration_test --env-file images.env \
  -f compose.yaml -f compose.integration_test.yaml up -d --no-build --wait --wait-timeout 1200
```

A release that has no `images.env` (up to `bafa254`, or made with `--build`) is rebuilt instead: leave out
`--env-file images.env` and use `--build`.

This is only safe when no migration ran since; otherwise restore the backup first, as described in
[operations](operations.md).

### Run the tests

- `./mvnw -B verify`: unit and integration tests with the coverage gates (Docker needed for Testcontainers).
- `sh scripts/testing/test.sh frontend`: the browser tests against the static client.
- Opt-in checks against real public services, free: `RAG_FEDLEX_LIVE=1` and `RAG_CATALOG_LIVE=1` with
  `./mvnw -pl rag-services/rag-service -am test`.
- Paid live suites against `dev_test_2`, only with approval of the cost:
  `RAG_CONFIRM_PAID_EVALUATION=YES RAG_LIVE_SUITES="<suites>" sh scripts/testing/live-gate.sh`. Each suite prints its
  calls and known cost; see the [test plan](test-plan.md) and the [evaluation ablation](evaluation-ablation.md).
  On macOS the gate keeps the machine awake while it runs (`caffeinate`); for a longer batch of several gates and
  deploys, run the whole batch under `caffeinate -i`, since a sleeping laptop stalls calls and breaks connections.

### Pause the service

On the Admin page, set the operating mode with a reason: **warn** (a notice only), **read-only** (uploads, imports,
catalog searches and indexing paused; reading and asking go on) or **suspended** (nothing reaches the AI models or
outside services). The audit trail on the same page records every change and download.

### Watch the providers

Micrometer counts provider calls by operation: `rag.provider.calls`, `rag.provider.errors`, `rag.provider.rejected`
(local capacity), `rag.provider.rate_limited` (429) and `rag.provider.unavailable` (provider 5xx, I/O failure or
timeout). A rising `unavailable` count with users seeing "not reachable right now" points at the provider, not at the
service.
