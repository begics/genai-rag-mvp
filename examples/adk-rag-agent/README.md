# Google ADK RAG demo

This standalone Java 17 project adds a small Google ADK agent that can query one
operator-selected workspace through the existing `POST /api/query` endpoint.
ADK orchestration uses the Infomaniak OpenAI-compatible endpoint and the
`INFOMANIAK_AI_AGENT_PLANNER_MODEL` setting from `.env.dev_test_2` (falling back
to `INFOMANIAK_AI_CHAT_MODEL`). In the current `dev_test_2` configuration this
is `google/gemma-4-31B-it`, served by Infomaniak; no Google API key is used. The
demo is not part of the root Maven reactor and does not change the RAG service's
model assignments, authorization, retrieval, grounding, or citation behavior.

ADK Web is a local development and debugging UI, not a production chat
frontend. It runs on loopback in the command below. Use only a trusted local RAG
endpoint, a test workspace with synthetic/non-sensitive documents, and a
short-lived Keycloak token with access to that workspace. Never paste a token or
API key into ADK Web chat.

## Prerequisites

- Java 17 or newer and the repository's Maven wrapper.
- A running RAG deployment reachable through its trusted HTTPS URL (for example
  `https://app.localhost:4443` when the local development certificate is trusted).
- A Keycloak access token obtained using the documented Authorization Code +
  PKCE flow and a workspace UUID owned by that user; password grants are not
  supported.
- Infomaniak settings `INFOMANIAK_AI_API_KEY`, `INFOMANIAK_AI_PRODUCT_ID`, and
  `INFOMANIAK_AI_AGENT_PLANNER_MODEL` (or `INFOMANIAK_AI_CHAT_MODEL`), available
  in the local `.env.dev_test_2` used for the RAG deployment.

## Run ADK Web

From the repository root, load the existing Infomaniak settings and export the
RAG API credentials in your shell. Do not commit these values or put them into a
source file:

```sh
set -a
. ./.env.dev_test_2
set +a
export RAG_API_BASE_URL='https://app.localhost:4443'
export RAG_ACCESS_TOKEN='your-raw-keycloak-access-token'
export RAG_WORKSPACE_ID='your-workspace-uuid'
```

The agent derives the Infomaniak chat endpoint from the product ID and uses the
same provider key and model selection as `dev_test_2`; it honors the backend's
`INFOMANIAK_AI_REQUEST_TIMEOUT_MS` and `INFOMANIAK_AI_MAX_RETRIES` settings, with
the same 60-second and one-retry defaults. It does not read or need
`GOOGLE_API_KEY`.

`RAG_API_BASE_URL` is the scheme/host and optional base path, not the full
`/api/query` URL. The client attaches the token and `X-Workspace-ID` header,
sends only `{"question":"..."}`, and does not follow redirects. HTTPS uses the
normal JVM trust store; do not disable certificate verification. For plain HTTP
the client permits only a loopback host for local development.

Start the web UI from this directory:

```sh
cd examples/adk-rag-agent
../../mvnw compile exec:java \
  -Dexec.mainClass=com.google.adk.web.AdkWebServer \
  -Dexec.args='--adk.agents.source-dir=target --adk.agents.confine-to-source-dir=true --server.address=127.0.0.1 --server.port=8000'
```

Open [http://127.0.0.1:8000](http://127.0.0.1:8000), choose
`workspace-rag-agent`, and ask a question answerable by an approved, indexed test
document. The tool returns the existing server-verified answer and citation
identifiers (source, chunk, and page when available); it does not return source
excerpts. It explicitly reports abstentions and service/authentication errors,
and instructs the agent not to fill gaps from general knowledge.

The workspace is fixed by the operator's environment variables for every tool
call. RAG still validates the bearer token and workspace membership on every
request. Use your normal sign-in/token workflow to switch workspaces; do not
expose this development server to a network.

## Verify the HTTP boundary

From the repository root, run the isolated tests without making model calls or
contacting a live RAG deployment:

```sh
./mvnw -f examples/adk-rag-agent/pom.xml test
```

The tests use an in-process HTTP server to check request shape, workspace and
authorization headers, citation handling, abstention, error redaction, and
transport restrictions.
