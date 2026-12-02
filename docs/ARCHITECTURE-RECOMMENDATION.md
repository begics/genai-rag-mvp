# Architecture Decision Record: RAG MVP Design

**Date:** 2025-01-13  
**Status:** Recommended  
**Stakeholders:** Product, Engineering, Operations  

## Context

The RAG MVP requires a document management and retrieval system that:
1. Accepts document uploads with security screening
2. Performs semantic indexing (vector embeddings via pgvector)
3. Enables retrieval-augmented generation (RAG) queries
4. Authenticates users via Keycloak OIDC
5. Scales from MVP (1-10k documents) to production (100k+ documents)

Three architectures were evaluated:
- **Option 1:** Monolithic Spring Boot (too simple for growth)
- **Option 2:** Serverless AWS Lambda (vendor lock-in, cold starts)
- **Option 3:** Event-driven microservices (complex, production-ready)
- **Option 4:** Simplified two-tier (MVP-focused, upgrade-path)

## Decision

**We recommend Option 4 (Simplified Two-Tier) for the MVP launch, with an explicit upgrade path to Option 3 as usage scales.**

### MVP Phase (Months 1-2): Option 4

| Component | Technology | Rationale |
|-----------|-----------|-----------|
| **API Tier** | Spring Boot 4.2 controller layer | Single Spring Boot process; handles uploads, queries, approvals via synchronous HTTP endpoints |
| **Worker Tier** | Spring Boot background service | Runs in separate container; polls `job_queue` PostgreSQL table for async work (ingestion, indexing) |
| **Database** | Single PostgreSQL 16 with pgvector | All data in one schema; `job_queue` table replaces message broker; SELECT...FOR UPDATE for worker coordination |
| **Storage** | RustFS via S3-compatible API | Zone-based isolation: `originals/`, `artifacts/`, `approved-chunks/` |
| **Authentication** | Keycloak OIDC | Existing setup; workspace-scoped authorization via Spring Security |
| **Deployment** | Docker Compose (local dev); Kubernetes (production) | No RabbitMQ; two-container minimum; rapid iteration |

### Key Design Decisions

#### 1. Synchronous Approval Call-In
**Decision:** Approval endpoint returns 202 Accepted and queues indexing job, rather than blocking.

**Tradeoff:**
- ✓ Prevents timeout on large batches
- ✓ Enables client polling for job status
- ✗ No at-least-once delivery guarantee
- **Mitigation:** Log all state changes to `job_history` table; implement external retry mechanism later

#### 2. Job Queue as PostgreSQL Table
**Decision:** Use `job_queue(id, type, state, payload, created_at, started_at, completed_at, error)` with SELECT...FOR UPDATE polling.

**Tradeoff:**
- ✓ No additional infrastructure (RabbitMQ)
- ✓ ACID guarantees prevent duplicate work
- ✓ Simple to debug (inspect table directly)
- ✗ Polling latency (500ms intervals typical)
- ✗ Not persistent if PostgreSQL instance fails
- **Mitigation:** Upgrade to Redis-backed queue at ~100 jobs/sec throughput; implement external task scheduler for critical jobs

#### 3. Single Database Schema
**Decision:** All data (documents, metadata, vectors, chunks, job state, audit logs) in one PostgreSQL instance.

**Tradeoff:**
- ✓ Single connection string; simplified ops
- ✓ No distributed transaction coordination
- ✓ ACID guarantees across all tables
- ✓ Backup/restore is straightforward
- ✗ Cannot scale read replicas per service (all read same schema)
- **Mitigation:** Add read replicas for query service; implement connection pooling; monitor query performance

#### 4. No Message Broker
**Decision:** No RabbitMQ; communication is synchronous (HTTP) or job-queue-based (async via polling).

**Tradeoff:**
- ✓ Eliminates RabbitMQ operational overhead
- ✓ Simpler deployment (fewer containers)
- ✓ Easier debugging (direct HTTP call stacks)
- ✗ Lost flexibility for one-to-many event distribution
- **Mitigation:** Upgrade to RabbitMQ + event relay when multi-service coordination needed (Phase 4)

### Data Flow

```
USER SUBMITS DOCUMENT
    ↓
API Tier (POST /upload)
    ├─ Save document metadata → PostgreSQL
    ├─ Upload document → S3 original zone
    ├─ Queue ingest job → job_queue (state: PENDING)
    └─ Return 202 Accepted
    ↓
Worker Tier (Polling loop, 500ms interval)
    ├─ SELECT * FROM job_queue WHERE state='PENDING' FOR UPDATE LIMIT 1
    ├─ Run screening (ML model check)
    ├─ Save artifacts → S3 artifact zone
    ├─ UPDATE job_queue SET state='AWAITING_APPROVAL'
    └─ Notify API tier (via webhook or status endpoint)
    ↓
USER APPROVES DOCUMENT
    ↓
API Tier (POST /approve/:jobId)
    ├─ Verify user has workspace access
    ├─ UPDATE documents SET status='APPROVED'
    ├─ Move document → S3 approved zone
    ├─ Queue indexing job → job_queue (state: PENDING)
    └─ Return 202 Accepted
    ↓
Worker Tier (Polling loop)
    ├─ SELECT * FROM job_queue WHERE state='PENDING' FOR UPDATE LIMIT 1
    ├─ Generate embeddings (OpenAI/local model)
    ├─ Store vectors + chunks → PostgreSQL pgvector
    ├─ UPDATE job_queue SET state='COMPLETED'
    └─ No notification needed (implicit completion)
    ↓
USER QUERIES DOCUMENTS
    ↓
API Tier (POST /query)
    ├─ Encode query → embedding
    ├─ SELECT chunks, vectors FROM pgvector WHERE ... (cosine_similarity > 0.75)
    ├─ Augment LLM prompt with top-k chunks
    └─ Return RAG response
```

### Configuration & Secrets

**Environment Variables (MVP):**
```
# PostgreSQL
DATABASE_URL=jdbc:postgresql://localhost:5432/rag
DATABASE_USERNAME=postgres
DATABASE_PASSWORD=<secure>

# S3-Compatible Storage
S3_ENDPOINT=http://localhost:9000
S3_ACCESS_KEY=<secure>
S3_SECRET_KEY=<secure>

# Keycloak OIDC
KEYCLOAK_URL=http://localhost:8080
KEYCLOAK_CLIENT_ID=rag-mvp
KEYCLOAK_CLIENT_SECRET=<secure>

# Worker Settings
WORKER_POOL_SIZE=4
JOB_POLL_INTERVAL_MS=500
MAX_RETRY_COUNT=3

# Document Processing
MAX_UPLOAD_SIZE_MB=100
SCREENING_MODEL_URL=http://localhost:8000
EMBEDDING_MODEL_URL=http://localhost:8001
```

**No secrets in source code.** Use `.env` file (ignored by git) or environment variable injection via Docker/Kubernetes.

## Approval Workflow Details

### Why Synchronous Call-In?

Option 3 uses async relay: document approved → event published → IndexService consumes → indexing starts.

Option 4 uses sync call-in:
1. User calls POST `/approve/:jobId`
2. API tier immediately returns 202 Accepted
3. API tier queues indexing job
4. Worker tier picks up job from queue
5. User can poll GET `/jobs/:jobId` for status

**Benefit:** Simpler state machine. Approval call doesn't wait for indexing; client manages async via polling.

## Testing Strategy

### Unit Tests
- Job state machine (PENDING → APPROVED → INDEXED)
- Approval authorization (workspace-scoped ACLs)
- Embedding generation (mocked external model)

### Integration Tests
- Full upload → approve → index → query flow
- Testcontainers PostgreSQL for real database tests
- S3Mock for storage tests
- Worker polling behavior (simulate job_queue transitions)

### End-to-End Tests
- Real Keycloak instance (via Docker Compose)
- Real PostgreSQL and S3
- Document upload → approval → RAG query

**No RabbitMQ integration tests needed** (removed).

## Operational Runbook

### MVP Launch Checklist
- [ ] PostgreSQL instance with pgvector extension
- [ ] S3-compatible storage (Minio, real S3, or Infomaniak)
- [ ] Keycloak OIDC realm configured
- [ ] API tier and Worker tier deployed in Docker Compose
- [ ] Job queue polling tested (verify worker picks up jobs)
- [ ] Monitoring in place (job_queue table size, worker lag)

### Common Operations
| Task | Command/Steps |
|------|---|
| Inspect pending jobs | `SELECT * FROM job_queue WHERE state='PENDING' ORDER BY created_at;` |
| Retry failed job | `UPDATE job_queue SET state='PENDING', error=NULL WHERE id='xxx';` |
| View worker logs | `docker logs rag-worker` |
| Restart worker tier | `docker-compose restart rag-worker` |
| Backup user documents | `s3 sync s3://rag-bucket/ ./backup/` |

## Upgrade Path: Option 4 → Option 3

**Timeline:** As usage grows and infrastructure expertise increases.

### Phase 1: Redis Job Queue (Month 3+)
- Replace PostgreSQL polling with Redis-backed Celery
- Reduces database load; improves polling latency
- Minimal code changes; task state remains in PostgreSQL

### Phase 2: Service Separation (Month 4+)
- Split Worker tier into IngestWorker and IndexWorker
- Scale services independently
- Approval service remains in API tier (high-volume, low-latency)

### Phase 3: Message Broker (Month 5+)
- Introduce RabbitMQ for event propagation
- Publish `Ingested`, `Approved`, `Indexed` events
- Keep approval synchronous initially

### Phase 4: Outbox Pattern (Month 6+)
- Add outbox tables to each service
- Implement event relay for guaranteed delivery
- Add dead-letter queues

### Backward Compatibility
- All changes maintain existing API contracts
- Database schema is additive (no breaking migrations)
- Clients continue polling job status during upgrade

## Success Criteria

| Criterion | MVP Target | Phase 2+ Target |
|-----------|-----------|-----------------|
| Deployment time | 10 mins (Docker Compose) | 30 mins (K8s + RabbitMQ) |
| Job throughput | 10 jobs/sec | 100+ jobs/sec |
| Query latency (p99) | 2 seconds | <1 second |
| Approval turnaround | 5 mins (async processing) | Same |
| Uptime | 99.0% | 99.9% |

## Risks & Mitigations

| Risk | Probability | Impact | Mitigation |
|------|-----------|--------|-----------|
| PostgreSQL job_queue polling creates bottleneck | Medium | High | Implement Redis queue at 50+ jobs/sec; monitor `job_queue` table size daily |
| Worker crashes lose pending jobs | Medium | Medium | Log job start/end; implement external task scheduler; add worker health checks |
| Single database becomes hot spot | Low (MVP) | High | Add read replicas for query service; implement connection pooling |
| Approval latency blocks user workflows | Low | Low | Implement WebSocket status updates; return 202 immediately |
| No at-least-once guarantee causes lost documents | Low | High | Implement idempotent job handlers; add manual retry UI for failed jobs |

## Approval from Stakeholders

- [ ] Product: Confirms MVP scope and launch timeline acceptable
- [ ] Engineering: Confirms team can operate PostgreSQL polling model
- [ ] Operations: Confirms Docker Compose + single database manageable

## References

- **Comparison:** See `docs/ARCHITECTURE-COMPARISON.md` for detailed Option 3 vs Option 4 analysis
- **Component Diagram:** `docs/architecture-option-4-simplified.puml`
- **Sequence Diagram:** `docs/architecture-option-4-sequence.puml`
- **Code:** `src/main/java/com/example/rag/` (controller, service, store layers)

---

**Next Review:** After 100 jobs processed or 2 weeks, whichever comes first.
