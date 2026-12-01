# RAG course architecture graphic

[View the editable vector graphic](assets/rag-course-architecture.svg) or
[download the PNG](assets/rag-course-architecture.png).

![Course RAG architecture: ingestion, hybrid retrieval, grounded generation, optional agents, evaluation and trust controls](assets/rag-course-architecture.png)

For a concrete question traced through ingestion, retrieval, and answer
verification, see the [step-by-step use-case walkthrough](rag-use-case-walkthrough.md)
and its [scenario diagram](assets/rag-use-case-walkthrough.svg).

This is a **conceptual synthesis of the M2 course**, not documentation of a single
deployed application. The solid arrows show the main request path; the dashed
purple arrow represents optional agent iteration. The numbered sources below
match the references printed on the graphic.

## Reading the architecture

| Area | What it explains | Sources |
|---|---|---|
| Ingestion | Inventory sources; parse and chunk documents; build lexical and dense representations; retain source, permission, and trust metadata. Refresh indexes when content changes. | [1], [4], [5] |
| Retrieval | Authenticate and scope the request, optionally rewrite it, run lexical and dense retrieval in parallel, fuse candidates, then rerank a bounded shortlist. Query and corpus vectors must be compatible. Permission and trust predicates belong in retrieval, not merely after top-k selection. | [1], [2], [4], [5] |
| Generation | Assemble evidence within a token budget, preserve source labels, separate retrieved data from instructions, and allow abstention. Check answers against the evidence; citations alone do not prove correctness. | [2], [3], [5] |
| Agentic extension | Use additional search/read/evidence-check steps for questions requiring multiple hops. Bound calls, time, tokens, and spend; preserve identity and tool permissions on every iteration. | [3], [5] |
| Production | Treat retrieval as a DAG; measure critical-path and tail latency; tune index recall, throughput, memory, and freshness together. Evaluate caches and invalidate stale content or permissions. | [4], [5] |
| Quality and governance | Evaluate retrieval separately from generated answers, report corpus/access-tier coverage, minimize sensitive logging, and propagate erasure across source, indexes, caches, and traces. | [2], [4], [5] |

These are logical components, not mandatory separate services. A search engine
may provide lexical search, vectors, metadata filtering, and chunk storage
together. The course discusses reusing a search engine rather than automatically
building a bespoke stack. [4]

## Important distinctions

- **RRF combines ranks**, not raw BM25 and vector scores. Its smoothing constant
  `k` is not the same parameter as the number of retrieved results. A tuned convex
  combination of normalized scores is an alternative, not a required extra
  stage. [2]
- **Reranking cannot restore missing candidates.** Measure the recall of the
  initial retrieval stage before increasing reranker or LLM complexity. [2], [4]
- **Two kinds of recall appear in the course.** ANN recall compares approximate
  neighbors with exact nearest neighbors; relevance recall compares retrieved
  evidence with labeled relevant evidence. High ANN recall does not establish
  that an embedding model retrieves what the question needs. [2], [4]
- **An LLM judge also needs evaluation.** Check its grades against a
  representative human-scored sample and record its model, prompt, and settings.
  Faithfulness to retrieved context and correctness against reality are not
  interchangeable. [2]
- **Access and trust are different predicates.** An authorized document may
  still contain malicious instructions. Tool capability limits and identity
  checks must be enforced outside the LLM; a prompt warning is not an access
  boundary. [5]
- **Streaming is not verification.** The delivery/check box is a logical system
  responsibility. Content that must be blocked before release requires checks
  before that content is streamed; there is no way to retract tokens already
  delivered. This is a design caveat, not a claim that the notebooks implement
  a streaming safety gateway.
- **This is retrieval, not model training.** Documents supply context at query
  time rather than changing the answer model's weights. [1]

## Sources and uncertainty

The current HTML slide sources take precedence over historical summaries.
The updated [M2 overview](m2-rag-overview.md) and
[foundations](m2-rag-foundations-slide-explanations.md) /
[scale-and-trust](m2-scale-and-trustworthy-slide-explanations.md) companions
now follow those sources. After the GitLab merge, the repository contains both
older and newer notebook names; the graphic deliberately avoids practical numbers
and slide counts. Use the [current practical sequence](../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20(RAG)/README.md#current-practicals-and-local-how-to)
and [local how-to](../LOCAL_SETUP.md) to choose which lab to run.
The evaluation notebooks are learning exercises, not evidence that every
production control shown here is implemented.

[1]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20(RAG)/RAG%20Foundations%20(forked%20from%20FS%202026)/Part%201%20-%20Introduction%20to%20RAG/slides/part1_introduction_to_rag.html
[2]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20(RAG)/RAG%20Foundations%20(forked%20from%20FS%202026)/Part%202%20-%20Advanced%20Retrieval%20and%20Production%20RAG/slides/part2_advanced_retrieval_for_rag.html
[3]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20(RAG)/Agentic%20RAG%20and%20Retrieval%20for%20Agents/slides/agentic_rag.html
[4]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20(RAG)/Production%20RAG%20at%20Scale/slides/production_rag_at_scale.html
[5]: ../M2%20Trustworthy%20Knowledge%20Systems/Identity,%20Provenance%20and%20Retention/slides/trustworthy_knowledge_systems.html

1. [Introduction to RAG][1]: document preparation, embeddings, retrieval, generation.
2. [Advanced Retrieval for RAG][2]: hybrid search, fusion, reranking, context assembly,
   evaluation, and debugging.
3. [Agentic RAG and Retrieval for Agents][3]: iterative retrieval, context management,
   routing, stopping, and the cost of extra calls.
4. [Production RAG at Scale][4]: ANN indexes, quantization, ingestion at scale,
   retrieval DAGs, caching, latency, costs, and freshness.
5. [Trustworthy Knowledge Systems][5]: identity, provenance, injection containment,
   retention, erasure, and evaluation scope.

Related pages: [M2 overview](m2-rag-overview.md),
[agentic RAG](m2-agentic-rag-summary.md), and
[scale and trustworthy systems](m2-scale-and-trustworthy-slide-explanations.md).
