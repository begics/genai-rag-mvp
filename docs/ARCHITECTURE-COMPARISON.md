# Architecture Comparison: Option 3 vs Option 4

## Overview

This document compares two recommended architectures for the RAG MVP:
- **Option 3:** Event-driven microservices (complex, resilient, production-ready)
- **Option 4:** Simplified two-tier architecture (operational simplicity, MVP-first)

## Detailed Comparison

| Aspect | Option 3: Event-Driven Microservices | Option 4: Simplified Two-Tier |
|--------|---------------------------------------|-------------------------------|
| **Deployment Model** | Six services + three databases + RabbitMQ + Keycloak | Two tiers (API + Workers) + single PostgreSQL + Keycloak |
| **Database Architecture** | Three separate PostgreSQL instances:<br/>- ApiDB (documents, metadata)<br/>- IngestDB (ingestion logs, job state)<br/>- RagDB (vectors, chunks)<br/>+ Outbox tables for event capture | Single PostgreSQL instance:<br/>- All tables in one database<br/>- Job queue as `job_queue` table<br/>- SELECT...FOR UPDATE locking for worker polling<br/>- Eliminates outbox pattern |
| **Message Queue** | RabbitMQ with durable queues<br/>- Document upload → FileService → IngestService → IndexService<br/>- Each service publishes events to exchange<br/>- Dead letter queues for failed messages | No message broker<br/>- Job queue as PostgreSQL table<br/>- Workers poll with SELECT...FOR UPDATE<br/>- Synchronous approval call-in between async phases |
| **Data Flow** | 1. Upload → 2. Async ingest (screening) → 3. Async approve (async relay) → 4. Async index → 5. Query with RAG | 1. Upload → 2. Async ingest (screening) → 3. **Sync approval call-in** (HTTP) → 4. Async index → 5. Query with RAG |
| **Storage** | RustFS/S3-compatible with zone prefixes:<br/>- `originals/`<br/>- `artifacts/`<br/>- `approved-chunks/` | Same RustFS/S3 zones<br/>(Storage isolation model unchanged) |
| **Delivery Guarantees** | At-least-once delivery<br/>- Event deduplication in service handlers<br/>- Outbox relay pattern ensures events survive service failures<br/>- RabbitMQ persisted messages | Best-effort delivery<br/>- No at-least-once guarantee<br/>- Failed worker jobs must be retried manually or with external task scheduler<br/>- PostgreSQL ACID prevents duplicate approvals on retry |
| **Complexity: Infrastructure** | High: RabbitMQ cluster, three database replicas, event relay coordination | Low: Single PostgreSQL, job queue polling, no message broker |
| **Complexity: Code** | Moderate-High: Event handlers, outbox relay, deduplication logic, distributed state | Low: Synchronous API calls between tiers, job state machine in single database |
| **Local Development** | Requires Docker Compose with RabbitMQ, three databases, three service instances | Requires Docker Compose with single PostgreSQL, two service instances |
| **Operational Cost** | High: Six containers, RabbitMQ memory overhead, database replication/failover, monitoring complexity | Low: Two containers, single database, standard polling model |
| **Scalability** | Excellent: Each service scales independently; RabbitMQ handles load distribution; can add more workers without changing architecture | Good: API tier scales independently from worker tier; job queue can be migrated to Redis or dedicated queue service later |
| **Fault Tolerance** | High: Service failures don't block subsequent services (async); event relay survives failures; dead letter queues for debugging | Moderate: API failures block upload phase; worker failures don't block approvals (sync, independent); manual intervention for failed jobs |
| **Deployment Timeline** | Longer: Requires careful sequencing of service deployments, database schema coordination, event handler validation | Faster: Deploy API tier and workers independently; rollback to synchronous baseline if needed |
| **Migration Path to Scale** | Already at scale; would require tuning RabbitMQ/database replica settings | Clear upgrade path:<br/>1. Add Redis-backed job queue (replace PostgreSQL polling)<br/>2. Separate worker tier into specialized services (ingest, index)<br/>3. Add message broker (RabbitMQ) for at-least-once guarantees<br/>4. Implement event relay if audit requirements emerge |
| **API Endpoints** | - POST `/upload` → FileService<br/>- GET `/documents` → FileService<br/>- POST `/approve` → ApprovalService<br/>- GET `/query` → QueryService | - POST `/upload` → API Tier<br/>- GET `/documents` → API Tier<br/>- POST `/approve` → API Tier (sync, blocks until indexed)<br/>- GET `/query` → API Tier |
| **Approval Workflow** | Async relay: Approval enqueued → ApprovalService polls → publishes `Approved` event → IndexService consumes → indexing starts | Sync call-in: Approval endpoint called → API tier queues job → returns 202 → workers start indexing (can query status via endpoint) |
| **Configuration** | - RabbitMQ host/port/credentials<br/>- Three database URLs<br/>- Event topic/queue names<br/>- Outbox relay intervals | - Single database URL<br/>- S3 endpoint<br/>- Worker pool size<br/>- Job polling interval (ms) |
| **Monitoring/Debugging** | - RabbitMQ management UI<br/>- Event tracing across services<br/>- Deadletter queue analysis<br/>- Distributed transaction logs | - PostgreSQL job_queue table inspection<br/>- Worker logs for each job<br/>- Simple service-tier correlation IDs |
| **Testing Strategy** | Integration tests with embedded RabbitMQ + Testcontainers PostgreSQL; event handler unit tests with mock message brokers | Integration tests with Testcontainers PostgreSQL only; synchronous approval flow enables end-to-end testing without async mocking |
| **Recommended For** | Production at scale; mission-critical document processing; audit/compliance requirements; teams with distributed-system expertise | MVP launch; rapid iteration; small-to-medium document volumes; teams prioritizing simplicity; initial performance validation |

## Decision Framework

### Choose **Option 3** if:
✓ You need at-least-once delivery guarantees now  
✓ You have multiple parallel processing pipelines  
✓ You can operate RabbitMQ cluster + three databases  
✓ You need event-sourcing/audit trail for compliance  
✓ You have distributed-systems expertise on the team  

### Choose **Option 4** if:
✓ You're validating product-market fit  
✓ You want to launch MVP quickly (4-6 weeks)  
✓ You have limited operational expertise  
✓ You prefer debugging synchronous call stacks over async event traces  
✓ You can accept manual retry of failed jobs (initially)  
✓ You want a clear upgrade path to Option 3  

## Implementation Roadmap: Option 4 → Option 3

If you launch with Option 4, here's how to evolve to Option 3:

### Phase 1: Establish Baseline (Months 1-2)
- Deploy Option 4 two-tier architecture
- Implement approval call-in as synchronous HTTP endpoint
- Monitor job queue performance and worker throughput
- Document retry procedures for failed jobs

### Phase 2: Add External Job Queue (Month 3)
- Introduce Redis-backed Celery or similar for `job_queue` table replacement
- Minimal code changes: job state machine remains in PostgreSQL; task IDs stored
- Improves scalability without architectural shift

### Phase 3: Separate Worker Services (Month 4)
- Split Worker tier into:
  - `IngestWorker`: screening + artifact generation
  - `IndexWorker`: vector embedding + chunk indexing
  - `AwaitingApprovalService`: approval endpoint moved here (independent scaling)
- Job queue routes tasks to appropriate worker pool

### Phase 4: Add Message Broker (Month 5)
- Introduce RabbitMQ for event propagation between services
- Publish `Ingested`, `Approved`, `Indexed` events
- Keep approval call-in synchronous initially (gradual async migration)

### Phase 5: Implement Event Relay (Month 6)
- Add outbox tables to each service
- Implement relay pattern for guaranteed delivery
- Add dead-letter queues for debugging

### Phase 6: Final Optimization (Ongoing)
- Separate databases as transaction volume justifies
- Implement event deduplication
- Add distributed tracing and observability

## Risk Mitigation

### Option 4 Risks:
| Risk | Mitigation |
|------|-----------|
| Lost jobs if worker crashes | Implement external task scheduler (Quartz) or Redis retry queue; set worker health checks |
| Single PostgreSQL bottleneck | Monitor `job_queue` polling; migrate to Redis at first sign of contention |
| No audit trail for failed jobs | Log all job state changes to `job_history` table; implement job status webhook callbacks |
| Approval delays block queries | Implement async approval notification via WebSocket; return 202 Accepted instead of blocking |

### Option 3 Risks:
| Risk | Mitigation |
|------|-----------|
| RabbitMQ single point of failure | Deploy RabbitMQ HA cluster (3-node minimum); implement broker failover in clients |
| Outbox relay lag | Monitor relay lag via `outbox_events.created_at` vs current timestamp; tune relay thread pools |
| Event deduplication complexity | Use idempotency keys (request UUID) in handlers; implement idempotent consumer pattern |
| Operational overhead | Invest in distributed tracing (Jaeger); implement comprehensive dashboards for event flow |

## Conclusion

**Recommendation for RAG MVP:** Launch with **Option 4** (simplified two-tier).

Option 4 provides:
- Faster time-to-market (MVP in 4-6 weeks vs 8-10 weeks)
- Simpler operations (single database, no message broker)
- Clear upgrade path to Option 3 as scale increases
- Easier debugging (synchronous call stacks)
- Lower initial infrastructure cost

Once you validate product-market fit and hit job queue performance limits, the roadmap above transitions smoothly to Option 3 without rewriting core logic.

Both architectures use the same:
- Keycloak OIDC for authentication/authorization
- PostgreSQL with pgvector for vector storage
- RustFS/S3-compatible for document storage
- Same API contracts and data models

---

**Visual References:**
- Component diagrams: `architecture-option-3.puml`, `architecture-option-4-simplified.puml`
- Sequence diagrams: `architecture-option-3-sequence.puml`, `architecture-option-4-sequence.puml`
