# Local chat and embedding models

P6 adds an opt-in host-JVM provider for local OpenAI-compatible chat and embedding servers. The default remains `RAG_PROVIDER=infomaniak`; selecting `RAG_PROVIDER=local` requires both endpoints and model IDs, and the application refuses non-loopback URLs. Local chat must support OpenAI chat completions with JSON-schema structured output for grounding verification. Chat and embedding servers may be different processes, and may use different model families.

Run the RAG service on the host so `127.0.0.1` resolves to the model servers. Keep the existing local infrastructure (PostgreSQL, Redis, object storage, and document extraction) available. For example, set these values in the service environment:

```sh
RAG_PROVIDER=local
RAG_LOCAL_CHAT_BASE_URL=http://127.0.0.1:8080/v1
RAG_LOCAL_CHAT_MODEL=your-chat-model
RAG_LOCAL_CHAT_API_KEY=local
RAG_LOCAL_EMBEDDING_BASE_URL=http://127.0.0.1:8081/v1
RAG_LOCAL_EMBEDDING_MODEL=your-embedding-model
RAG_LOCAL_EMBEDDING_API_KEY=local
RAG_LOCAL_REQUEST_TIMEOUT_MS=60000
RAG_LOCAL_MAX_RETRIES=0
RAG_EMBEDDING_DIMENSIONS=768
DATABASE_URL=jdbc:postgresql://localhost:5432/rag_local_models
```

Replace the sample model names, endpoint ports, API keys, and embedding dimensions with values accepted by the chosen servers. Both model URLs must be HTTP(S) loopback URLs (`localhost`, `127.0.0.1`, or `::1`) without embedded credentials, query strings, or fragments. The optional API keys default to `local`; set a server-specific token when required. `RAG_LOCAL_REQUEST_TIMEOUT_MS` is bounded to 1–300000 ms and `RAG_LOCAL_MAX_RETRIES` to 0–2.

Use a separate database/index and reindex the corpus when changing embedding models. Equal vector dimensions do not imply compatible embedding spaces. The configured dimension must match every returned vector and the database vector column; use a fresh isolated database if the existing schema was created for another size. No automatic migration, hosted fallback, model download, deployment, or paid inference is performed by this provider.

Local mode still uses the deterministic single-query agent planner and pass-through reranker. Audio/video transcription is unavailable, and document risk screening remains disabled; these are not silently sent to a hosted provider. This is a local development/evaluation path, not a production provider or a benchmark result.