# M2 Study Guide: RAG, Scale, Agents and Trust

**Scope:** This guide synthesizes the five current M2 decks—RAG Foundations Parts 1
and 2, Production RAG, Agentic RAG, and the introductory Trustworthy Knowledge Systems
block—plus the five current M2 RAG notebooks. It is organized by topic, not slide
order. It is not a line-by-line explanation of notebook code, every diagram, or every
cited research paper. It does not cover M1 or M3–M6.

For the module map, see the [M2 overview](m2-rag-overview.md). The
[learning roadmap](learning-roadmap.md) connects M1 and M2, and the
[Agentic RAG summary](m2-agentic-rag-summary.md) explores the agent loop in more detail.
For an external architecture-level companion with PDF page references, see
[RAG: The Architecture of Reliable AI — reading notes](rag-reliable-ai-paper-summary.md).

## 1. Plain-language overview

This material is about building an assistant that **looks for evidence before it
answers**. Retrieval-augmented generation, or **RAG**, combines search over a
collection of documents with an LLM that writes an answer using the retrieved passages.
Later material asks how to make that system fast, when an agent should search more
than once, and how to keep private or untrusted information under control.
[Foundations Part 1][f1] · [Agentic RAG][agent] · [Trustworthy Systems][trust]

It matters because an LLM can give a confident answer without knowing a current or
private fact. Search can supply evidence, but it does not guarantee that the evidence
is correct, that the model uses it properly, or that the user is allowed to see it.
[Foundations Part 1][f1] · [Trustworthy Systems][trust]

After studying, you should be able to:

- Sketch a RAG pipeline from documents to a cited answer.
- Explain the difference between finding the right evidence and answering faithfully
  from that evidence.
- Compare retrieval methods using quality, latency, and cost rather than one number.
- Decide when a bounded agent loop is worth trying and identify its failure modes.
- Explain why access controls, source trust, and safe logging must be designed outside
  the model prompt.

## 2. Structured summary

### Essential concepts

1. **Prepare the knowledge.** Parse documents, preserve source and permission
   metadata, divide the text into useful chunks, and build searchable indexes.
   [Foundations Part 1][f1]
2. **Find evidence.** At question time, search by exact terms, semantic similarity, or
   both. Optionally fuse the result lists and rerank a shortlist before building the
   context. A reranker cannot rescue a passage that never entered any candidate list.
   [Foundations Part 2][f2]
3. **Answer and check.** Supply the relevant, permitted passages to the model. Ask it
   to cite support and admit when evidence is missing; then check whether the cited
   passages actually support its claims. Prompt wording alone is not a guarantee.
   [Foundations Part 1][f1] · [Foundations Part 2][f2]
4. **Measure separate failures.** Evaluate retrieval and generation separately. Missing
   source information, missed retrieval, a wrong answer from good context, and an
   outdated source need different fixes. [Foundations Part 1][f1] ·
   [Foundations Part 2][f2]
5. **Operate within limits.** Measure latency and quality together, apply authorization
   before content reaches the user or model, and treat retrieved documents as data—not
   instructions. Give agents explicit tool and resource limits.
   [Production RAG][scale] · [Agentic RAG][agent] · [Trustworthy Systems][trust]

### Helpful details

- **Hybrid retrieval** combines lexical search, such as BM25, with dense search using
  embeddings. Reciprocal Rank Fusion (RRF) is one way to combine the ranked lists;
  cross-encoder reranking is a separate, optional later step. [Foundations Part 2][f2]
- Approximate nearest-neighbor (**ANN**) indexes such as IVF and HNSW trade search
  work for some loss of exact-neighbor recall. Measure that recall against exact
  search, then compare ANN configurations at similar recall and workload.
  [Production RAG][scale] · [ANN practical][ann]
- The course's shared dataset has **112,666** Simple English Wikipedia articles and
  **120** labeled questions: 40 lead, 40 deep, and 40 multi-hop. The dataset shard is
  about **335 MB** on first download. These are course resources, not figures for a
  production system. [Shared setup][shared]
- The Trustworthy deck is a **first block**, not a complete treatment of every
  governance topic. [Trustworthy module guide][trustguide]

### One example from question to answer

The following is a **made-up teaching example**, not an incident from the course.
Assume the information is current and the user may read all four documents:

| Document | What it says |
|---|---|
| A | Incident `INC-6059` affected service `Orion`. |
| B | Team `Delta` owns service `Orion`. |
| C and D | Unrelated information. |

The question is: **“Which team owns the service affected by INC-6059?”** The answer
requires two facts: A identifies `Orion`, and B connects `Orion` to `Delta`. Neither
document alone establishes both facts. This is a **multi-hop** question.

1. **Prepare:** Index the documents with their source IDs and access metadata.
2. **Search:** Suppose a first search returns `A, C, D`. It found the incident but
   not the owner. More fluent writing cannot supply the missing evidence.
3. **Search again:** Read A, use `Orion` as the bridge to search for its owner, and
   retrieve B. A fixed two-step search can do this; an agent is one possible way to
   decide the next action, not the only way.
4. **Answer:** “Team Delta owns the affected service [A, B].” A supports the incident
   to service link; B supports the service to owner link. Check both citations.
5. **Respect access:** If this user cannot read B, the system must not send B to the
   model or user. If no other permitted evidence supplies the owner, it should say
   it lacks enough accessible evidence, without disclosing restricted content.

For comparison, the [agent practical][agentlab] uses a real course example with the
same structure: Taj Mahal → Uttar Pradesh → Lucknow. It also compares model-free
two-hop approaches with an agent. The security boundary is discussed in the
[Trustworthy Systems deck][trust].

### Deep dive A: RAG Foundations

**The two halves.** Before a question arrives, the system extracts text, splits it
into chunks, preserves metadata, and builds an index. At question time, it searches,
assembles a context, and asks the model to answer. Ingestion is paid for per document;
search and generation recur per question. RAG needs a retriever, but it does not
require embeddings: a keyword index, database query, or another search method can
provide evidence. [Foundations Part 1][f1]

**Chunking is a tradeoff, not a magic setting.** Small chunks can match precisely but
lose surrounding meaning. Large chunks preserve context but can mix unrelated facts
and consume more tokens. Overlap helps when a fact crosses a boundary, but duplicates
text and adds indexing cost. Parent–child retrieval searches small child chunks and
sends their larger parent to the model; if multiple children point to the same parent,
deduplicate it. Compare approaches at a similar **context budget**, not only the same
number of chunks. [Foundations Part 1][f1]

**Match the chunk to the embedding model.** An embedding can represent only the text
the model actually reads. A previous LlamaIndex version of the practical compared
framework chunking defaults with the embedding model's context limit; that notebook
is no longer in the current repository. Inspect the actual tokenizer and truncation
behavior rather than assuming a framework default fits your model.
[Foundations Part 1][f1] · [RAG from Scratch notebook][scratch]

**RAG, long context, and fine-tuning solve different problems.** Retrieval selects
evidence from a larger or changing collection. Long-context prompting can be useful
when reasoning across whole documents matters, but sends more text to the model and
can cost more time and tokens. Fine-tuning changes model behavior or format through
training; it is not a substitute for maintaining a current source of facts. These
are choices to evaluate on your task, not guarantees that one method is best.
[Foundations Part 1][f1]

The current deck makes the long-context cost concrete with one model-specific
illustration: its cited Qwen2.5-14B-Instruct-1M report gives about 20 seconds to first
token at 200K tokens and about seven minutes at 1M with full attention (about 80
seconds with sparse attention). The slide estimates roughly 200 GB of KV cache at 1M
tokens, compared with 29 GB of model weights. These are not universal performance
predictions; hardware, batch size, implementation, and attention mode matter.
[Foundations Part 1][f1] · [Part 1 PDF][f1pdf]

The same slides distinguish **retrieved**, **relevant**, and **used** passages. A
grounding check can map answer claims to supporting passages, but a citation marker or
support score does not itself prove correctness; the deck's “8 retrieved, 3 used”
support-score mock-up is explicitly illustrative. Diagnose four different cases:
missing source material, retrieval failure, generation failure despite good context,
and incorrect or stale source data. Fine-tuning may also increase hallucination when
used to teach new facts, can weaken safety alignment, and must be repeated and
re-evaluated as base models change. [Foundations Part 1][f1] · [Part 1 PDF][f1pdf]

### Deep dive B: Advanced retrieval and evaluation

**Lexical versus dense.** A lexical engine uses an inverted index: each term points to
documents containing it. BM25 gives useful weight to distinctive terms, reduces the
benefit of repetition, and accounts for document length. It is useful for exact names
and error codes, but can miss a synonym. Dense retrieval compares embeddings and can
find paraphrases, but may miss an exact identifier. Learned sparse retrieval is another
option: it predicts sparse term weights while still using an inverted index.
[Foundations Part 2][f2]

**Hybrid, fusion, and reranking.** Run lexical and dense retrieval; combine their
candidates; optionally rerank a shortlist with a model that reads the question and
passage together. RRF adds a contribution based on each result's rank, rather than
adding incompatible raw scores. Its rank constant is separate from the number of
results requested. Treat RRF as a sensible label-free baseline, not a guaranteed
winner: the deck summarizes a study where a tuned convex combination beat RRF
in-domain and out-of-domain, and notes that RRF is sensitive to its parameter. A
cross-encoder reranks a shortlist; ColBERT is a middle ground that preserves token
level matching while precomputing document representations. Neither fusion nor
reranking can recover a document absent from all candidate lists. The hybrid practical
also warns that a reranker can truncate long input, so it selects passages rather than
blindly scoring whole articles. [Foundations Part 2][f2] · [Hybrid practical][hybrid]

**Make the question searchable.** A follow-up like “How tall is it?” may need to be
rewritten using conversation history before retrieval. Multi-query expansion tries
several phrasings; decomposition searches separate parts of a question. HyDE creates
a hypothetical answer to use as a search query: that generated text is a retrieval
aid, **not evidence**. Every rewriting step can introduce errors or cost, so compare
against the unmodified query. [Foundations Part 2][f2]

**Evaluate more than one thing.** Besides recall and precision, MRR asks how early the
first relevant result appears, while nDCG can account for different relevance grades.
For answers, check relevance, completeness, faithfulness, and correctness. Include
unanswerable questions and measure both appropriate abstentions and unnecessary
refusals. The evaluation practical uses an LLM judge for faithfulness and a simple
answer-string check for correctness; both are approximations that need review. The
current deck additionally cautions that LLM judges can favor LLM-based rankers and
disagree with human assessors, so validate a representative sample with human labels
and report the judge model and prompt. The five unanswerable examples in that notebook
are additional local tests, not part of the shared 120-question golden set.
[Foundations Part 2][f2] · [Part 2 PDF][f2pdf] ·
[Evaluation practical][eval]

### Deep dive C: Production RAG at scale

**An index is a speed–quality curve.** Flat search checks every eligible vector and
provides an exact-neighbor baseline. IVF groups vectors and searches selected groups;
`nprobe` controls how many groups are visited. HNSW navigates a proximity graph;
`efSearch` controls the search breadth. Product quantization compresses vectors, and
exact refinement can rerank a shortlist using full vectors. Refinement cannot recover
neighbors omitted from that shortlist. Compare recall, latency, throughput, memory,
build time, and update behavior on the same data and workload.
[Production RAG][scale] · [ANN practical][ann]

**Compression is not free storage.** Smaller vectors can reduce memory and work, but
may change ranking. If exact refinement needs original vectors, those originals still
have to live somewhere. An index that was good on the day it was built can also
degrade as documents change or are deleted; monitor freshness and remeasure recall,
and plan for rebuilding and rollback. [Production RAG][scale] · [ANN practical][ann]

**Filtering affects both security and quality.** A pre-filtered exact scan searches
only the matching set. In-flight filtering applies a predicate during index search.
Post-filtering removes ineligible results after a global search and can leave too few
eligible results. The course's Production deck describes an illustrative crossover
around 5% of the corpus, while the introductory Trustworthy deck says about 1–2%.
Treat these as differing course heuristics, **not a universal threshold**: measure the
crossover for the data, hardware, filtering strategy, and recall target in use.
[Production RAG][scale] · [Trustworthy Systems][trust] · [ANN practical][ann]

**A retrieval pipeline is a DAG.** Independent branches can run in parallel; the
critical path is the longest dependent chain, not necessarily the sum of all node
times. the “slowest branch” approximation assumes real parallel capacity; shared CPU
resources and overhead still require an end-to-end check. A reranker can dominate
the retrieval budget even when it processes
far fewer candidates than the initial search. Record candidates in/out and latency
per stage, then compare quality and cost when dropping or widening a stage.
[Production RAG][scale]

**Tail latency and concurrency.** A fast median does not describe the slowest
requests. Under the simplifying assumption that slow branches are independent,
four branches each slow 1% of the time give `1 - 0.99**4`, or about 3.9%, requests
with at least one slow branch. Real slowdowns can be correlated. Little's Law relates
average in-flight work to arrival rate and time in a stable system: at 500 requests
per second and 0.4 seconds in the service, the illustrative average is 200 in flight.
Use measured p95/p99 and load tests; do not add stage percentiles as if they were
durations from one request. [Production RAG][scale]

**Think of RAG traffic as a queueing system.** The road-traffic analogy is useful:
when demand approaches a road's capacity, small bursts or slowdowns can turn free
flow into a growing queue. In a RAG service, requests may wait at admission,
embedding, retrieval, reranking, or model-generation stages. End-to-end latency
therefore includes both **queue wait** and **service time**; making ANN search faster
will not help much if most time is spent waiting for a saturated model batch.
Reinertsen's *The Principles of Product Development Flow* applies queueing ideas
to product-development flow; use it as a conceptual lens, not as a claim that
software and road traffic are identical. [Book][reinertsen] ·
[Production RAG][scale]

Measure arrival rate, service rate, queue depth, queue wait, and service time at each
stage. Little's Law estimates average in-flight requests as arrival rate multiplied
by time in the system when that system is stable. If sustained arrivals exceed
completions, a queue grows; under bursty arrivals or variable service times, waiting
can rise sharply as capacity fills. Bounded queues, deadlines, backpressure, and
shedding optional work can protect latency, but may trade away throughput or answer
quality. Test those tradeoffs under realistic bursts and concurrency. The deck's
utilization guidance is a workload-specific heuristic, not a universal target.
See the [queueing illustration](illustrated-examples.md#8-traffic-queues-and-rag-latency)
for a visual summary and a practical self-check.

**Caches need correctness boundaries.** An exact cache avoids repeating the same
work; its key and invalidation must account for relevant identity, permission,
configuration, and source changes. A semantic cache treats similar questions as
equivalent, so it can return a plausible answer to the wrong question. Evaluate
false hits as well as hit rate. A high cache-hit rate can improve the median while
slow misses still dominate the tail. [Production RAG][scale] ·
[Trustworthy Systems][trust]

### Deep dive D: Agentic RAG and retrieval for agents

**A loop, not a better index.** A fixed pipeline defines its search steps ahead of
time. An agent observes results and chooses whether to search, read, or answer next.
ReAct is a pattern that interleaves actions with observations; the application still
owns the tools, authorization, error handling, and stopping rules. The course also
describes routed retrieval, Self-Ask, IRCoT, FLARE, Self-RAG, and CRAG as different
ways to choose or check retrieval; they are not interchangeable implementations.
[Agentic RAG][agent]

**First try the simplest method that fits.** A fixed two-step lookup can handle a
known two-hop pattern without a model choosing every step. An agent may help when
the next query depends on what is found; a database join may be better if the
relationship already exists in structured data. The agent practical's “oracle”
bridge uses the gold answer to show an upper bound; it is not a deployable method
for discovering an unknown bridge. [Agentic RAG][agent] · [Agent practical][agentlab]

**Make tools readable and bounded.** Separate concise search results from a read
operation; return stable IDs, titles, short snippets, useful errors, and bounded
result sizes. Validate arguments and enforce the user's permissions on every call.
An agent can be a client of a search engine or be built into the engine; nesting
both planning loops can duplicate model calls and cost. [Agentic RAG][agent] ·
[Trustworthy Systems][trust]

**Watch the trajectory.** Repeated searches, wrong bridge entities, missing evidence,
and premature answers are different failures even if the final answer looks
plausible. Cap steps, elapsed time, tokens, and tool output; stop with supported
partial information when a limit is reached. Repeatedly sending earlier tool results
can make total input tokens grow much faster than the number of steps. Compare a
loop against a single-shot or fixed multi-step baseline on the same questions,
including per-hop evidence, correctness, latency, and cost. Repeat stochastic runs.
[Agentic RAG][agent] · [Agent practical][agentlab]

### Deep dive E: Trustworthy knowledge systems

**Who is asking?** With delegated end-user credentials, retrieval and each agent tool
must respect the user's authority. With a shared service identity, its access needs
to be restricted to material the assistant's entire intended audience may see, or
the application must otherwise enforce equivalent per-user access. An expired
delegated credential is not a reason to silently substitute broader authority.
Even questions against a public corpus may themselves be sensitive.
[Trustworthy Systems][trust]

**Who can write?** Inventory the authors, review process, and provenance of each
source. A malicious instruction can enter through a retrieved document, so stronger
retrieval does not by itself solve prompt injection. Source tiers and permission
filters can limit what reaches the model; they do not prove a source is truthful.
Bound tool capabilities and outbound access, and require appropriate confirmation
for actions with side effects. A prompt labeling text as untrusted is useful context,
not an authorization boundary. [Trustworthy Systems][trust] · [Agentic RAG][agent]

**What can be kept?** Indexes, embeddings, caches, answers, and traces may all
contain or derive from sensitive content. Prefer logging IDs and metrics rather than
full text; where text is necessary, limit access and retention. Plan deletion across
the source, index, caches, and traces, subject to the applicable requirements. For
private data, evaluate against the permitted set for each principal and avoid treating
a public-only test as representative of all users. [Trustworthy Systems][trust]

## 3. Key concepts

Each example below is illustrative unless identified as a course example.

### RAG

**Definition:** Search for relevant external passages, then provide them to a model
when it generates an answer. **Example:** A policy assistant searches the current
travel policy before answering a reimbursement question. **Connection:** Chunking and
retrieval determine what evidence reaches generation. **Avoid:** Assuming a retrieved
passage makes the answer automatically correct. [Foundations Part 1][f1]

### Parsing and chunking

**Definition:** Parsing extracts usable text and structure; chunking divides it into
retrievable pieces. **Example:** A two-column PDF may need layout-aware parsing before
its sections are split into chunks. **Connection:** Bad parsing or a broken chunk
boundary can hide evidence from every later stage. **Avoid:** Treating one chunk size
as best for every document. [Foundations Part 1][f1]

### Embeddings and lexical search

**Definition:** An embedding is a numerical representation used to compare text;
lexical search ranks matching terms. **Example:** Semantic search may connect “vacation”
and “holiday,” while lexical search can preserve an exact error code. **Connection:**
Hybrid retrieval uses both signals. **Avoid:** Assuming similar vectors prove two
passages have the same meaning. [Foundations Part 1][f1] · [Foundations Part 2][f2]

### Fusion and reranking

**Definition:** Fusion combines candidate lists; reranking orders a shortlist again
using another relevance model. **Example:** BM25 and dense search produce two lists,
RRF combines their ranks, and a cross-encoder scores the best candidates against the
question. **Connection:** The shortlist sets the ceiling for reranking. **Avoid:**
Calling RRF and a cross-encoder the same step. [Foundations Part 2][f2]

### Grounding and citations

**Definition:** A grounded claim is supported by evidence in the supplied context.
**Example:** A sentence cites the specific policy passage that supports it.
**Connection:** Grounding checks generation after retrieval. **Avoid:** Assuming a
citation proves the model used the passage or that the passage itself is current and
true. [Foundations Part 1][f1] · [Foundations Part 2][f2]

### Golden sets and recall

**Definition:** A golden set is a collection of questions with expected answers or
evidence. Retrieval **recall@k** measures the fraction of labeled relevant items found
in the first `k` results. **Example:** Finding one of two gold articles in the top
three gives recall@3 of `1/2`. **Connection:** It helps compare chunking and search
settings. **Avoid:** Confusing retrieval recall with answer correctness or
faithfulness. [Shared setup][shared] · [Foundations Part 2][f2]

### Exact and approximate search

**Definition:** Exact vector search compares against the full eligible set; ANN searches
less work and may miss some exact neighbors. **Example:** Measure an HNSW result against
a flat exact index before deciding whether its speed is worth the loss. **Connection:**
This is a quality/latency tradeoff inside the retrieval stage. **Avoid:** Assuming
exact *vector-neighbor* recall means the right factual evidence was retrieved.
[Production RAG][scale] · [ANN practical][ann]

### Tail latency and a retrieval DAG

**Definition:** Tail latency describes slow requests; a DAG is a graph of stages with
dependencies and possible parallel branches. **Example:** A search service with a fast
median can still have occasional long waits; parallel search finishes only when the
needed branches finish. **Connection:** Reranking, fan-out, and agent steps all affect
the user's wait. **Avoid:** Comparing systems only by average latency or adding
percentiles as if they were individual durations. [Production RAG][scale]

### Agentic retrieval

**Definition:** An agent can choose a next search or read action after observing an
earlier result. **Example:** Find an incident's service, then search for the team
responsible for that service. **Connection:** This can help multi-hop questions that a
single fixed search misses. **Avoid:** Assuming an agent is always better: extra
steps can add cost, delay, or errors. [Agentic RAG][agent] · [Agent practical][agentlab]

### Identity, permissions, and source trust

**Definition:** Identity determines whose access rights apply; provenance describes
where a passage came from and who could write it. **Example:** A user's private HR
record must not be put into another user's context merely because it ranked highly.
**Connection:** Permission and trust filters change which evidence is eligible for
retrieval. **Avoid:** Relying on “do not reveal secrets” in a prompt as access control.
[Trustworthy Systems][trust]

### Indirect prompt injection

**Definition:** Untrusted retrieved content contains instructions intended to change
the assistant's behavior. **Example:** A document tells an agent to use a tool for an
unrelated action. **Connection:** A capable agent can act on what it reads, so tools
need least privilege, access checks, and appropriate confirmation. **Avoid:** Treating
an instruction inside a source document as an authorized instruction from the user.
[Trustworthy Systems][trust] · [Agentic RAG][agent]

### Four measurements that answer different questions

| Measurement | Question it answers | What a good score does **not** prove |
|---|---|---|
| Retrieval recall@k | Did the top `k` results include the labeled relevant documents or evidence? | That the answer uses them correctly. |
| ANN neighbor recall@k | How many of exact vector search's top `k` neighbors did the approximate index return? | That those neighbors contain the needed facts. |
| Faithfulness | Are the answer's claims supported by the supplied context? | That the underlying source is correct or current. |
| Answer correctness | Does the answer match the correct answer for the task? | That it was supported by the supplied evidence; it might be a lucky guess. |

For the made-up example, suppose A and B are the only relevant documents and
the first three **unique** results are `A, C, D`. Retrieval recall@3 is `1/2`:
one of two needed documents appeared. Precision@3 is `1/3`: one of the three results
was relevant. A search could have excellent ANN neighbor recall yet still miss B if
the exact vector ranking also missed it. [Foundations Part 2][f2] ·
[Production RAG][scale] · [Shared scoring helper][corpus]

In an access-controlled system, evaluate each user against the evidence they are
allowed to use; a restricted document should not be treated as a retrieval miss that
the system must expose. Test unanswerable cases separately and report which
permission groups a score describes. The course discusses per-principal evaluation
and warns that public-only evaluation can misrepresent restricted users' experience.
[Trustworthy Systems][trust]

## 4. Practical how-to

### A. Explore a retrieval baseline without an LLM key

The [ANN practical][ann] is retrieval-only and says it makes no model calls:

1. Open the notebook in Colab or local Jupyter. In Colab, use **File → Upload
   notebook** and select `practical_4_ann_index_tradeoffs.ipynb`.
2. Use a CPU runtime and run the notebook's setup cells. The first corpus download is
   about 335 MB; the notebook also contains saved reference outputs that can be read
   without executing it.
3. Run the flat exact-search baseline, then the IVF and HNSW sections. Record both
   neighbor recall and latency or throughput; do not compare speed alone.
4. Inspect the golden-question section to see whether retrieval still returns the
   labeled articles. This is a different measure from agreement with exact vector
   neighbors.
5. Change one search setting and repeat the comparison. The GPU section is optional.

**If something fails:** Check that setup cells ran in the same kernel, the required
packages installed successfully, and the runtime can download the dataset and any
needed local embedding model. A keyless section can still require network access for
downloads. Memory and runtime depend on the machine. See [local setup][setup] and the
notebook's own instructions rather than assuming a reference runtime applies everywhere.

### B. Build and improve a small RAG pipeline

This workflow follows the [RAG from Scratch notebook][scratch], the
[hybrid retrieval practical][hybrid], and the [evaluation practical][eval]:

1. **Define the task and permissions.** Decide what questions the system should answer
   and what sources each user may access.
2. **Prepare the documents.** Inspect extracted text, retain source identifiers and
   access metadata, and choose a chunking strategy.
3. **Create a baseline.** Index the chunks, retrieve a few results for each question,
   and save a fixed set of labeled questions and expected evidence.
4. **Measure retrieval first.** Compute recall@k and inspect missed passages. Try a
   lexical, dense, or hybrid search change only after identifying the problem.
5. **Generate with the eligible evidence.** Supply the retrieved passages with
   identifiers and ask for supported claims and citations.
6. **Check the answer.** Verify citations, factual correctness, and whether the system
   abstains when no evidence is available. If the correct passage is present but the
   answer is wrong, investigate generation; if it is missing, investigate the corpus
   or retrieval first.
7. **Compare one change at a time.** Keep the test questions fixed and report quality,
   latency, and cost together. Add an agent loop only if the task and measurements
   justify it; compare multiple runs if the agent is stochastic.

An adapted example of the grounded prompt shown in the course:

```text
Use only the supplied passages as evidence.
Cite the passage ID supporting each claim.
If the answer is not in the passages, say you do not have enough information.

Passages: {context}
Question: {question}
```

This is a starting point, not an access-control mechanism or a guarantee of
abstention. Check the actual citations and enforce permissions in the application.
LLM-calling notebook sections require provider credentials and may incur charges;
model availability and prices can change. [Foundations Part 1][f1] ·
[Foundations Part 2][f2] · [Provider helper][provider]

**Troubleshooting:** First check the source and the actual retrieved context, not only
the final answer. These cases need different fixes:

| What you find | Likely issue | What to check next |
|---|---|---|
| No permitted source contains the fact. | Coverage gap or genuinely unanswerable question. | Verify source ingestion and permissions; otherwise report insufficient evidence. |
| A permitted source contains it, but the passage is absent from the results. | Retrieval failure. | Inspect parsing, chunk boundaries, search terms, filters, and recall on labeled examples. |
| The correct passage is present, but the answer or citation is unsupported. | Generation or citation failure. | Inspect the prompt and context, test abstention, and verify each claim against its cited passage. |
| The answer accurately reflects a source that is out of date. | Source-quality failure. | Check ownership, timestamps, versioning, and the authoritative current source. |

A grounding check can identify unsupported claims, but it does not establish that a
source is true. [Foundations Part 1][f1] · [Trustworthy Systems][trust]

### C. Calculate a simple retrieval score

The course's shared helper computes recall@k from retrieved and gold article IDs. This
standalone Python example uses the hypothetical documents above, assumes the gold
labels are complete, and calculates both recall and precision:

```python
gold = {"A", "B"}
retrieved = ["A", "C", "D"]
top_3 = retrieved[:3]
hits = len(gold.intersection(top_3))

print("recall@3:", hits / len(gold))     # 0.5
print("precision@3:", hits / 3)          # 0.3333333333333333
```

One of the two gold articles appears in the first three results. Save this snippet as
`retrieval_score.py` and run `python3 retrieval_score.py`, or run it in a notebook
cell; it does not need a model or API key. Real evaluation must use consistent,
deduplicated IDs and labels suitable for each user's permitted evidence. An empty gold
set needs a separately defined unanswerable-case policy instead of division by zero.

These scores do **not** say whether an LLM's final answer is correct. The course's
simple answer check looks for an answer string or alias; that is useful for a baseline
but is not a complete semantic or factual evaluation. [Shared scoring helper][corpus]

### D. Choose a practical for each topic

The notebooks share the corpus and golden questions, but may use different slices,
chunk sizes, models, and budgets. Compare their methods and settings before comparing
their numbers. Read saved outputs first when you do not want to run a notebook.

| Notebook | What to do and learn | Model calls |
|---|---|---|
| [RAG from Scratch][scratch] | Build whole-article and chunk retrieval, then compare evidence recall and context size. | Generation cells require a key. |
| [Hybrid Retrieval][hybrid] | Compare BM25, dense retrieval, RRF, and a cross-encoder by question type. | Retrieval scoring makes no model calls; the notebook also has provider setup and an LLM answer section. |
| [Evaluating RAG][eval] | Diagnose deliberately broken chunks, ranking, and prompting; change one stage at a time. | Retrieval metrics make no model calls; the notebook also has provider setup, answer, and judge cells. |
| [ANN Index Tradeoffs][ann] | Compare flat, IVF, compressed indexes, and HNSW; then inspect permission filtering and provenance extensions. | No LLM key; GPU extension is optional. |
| [Retrieval Agents][agentlab] | Compare single-shot and two-hop search; then evaluate an agent's trajectory and budget. | Part A is keyless; Part B requires a key. |

For any notebook: open it, read its objective and setup, and inspect its stated
measurements and assumptions before changing one setting. Follow its cell
dependencies in order. **Do not use “Run all” without checking first:** mixed
notebooks initialize a provider during setup, and their answer cells make model calls
that require credentials and may cost money. For a clearly keyless start, use the ANN
notebook or Part A of the agent notebook. If a cell fails, check the
selected kernel, package installation, download access, and required credentials; see
[local setup][setup]. The shared corpus download can occur even when a notebook uses
only a slice. [Shared setup][shared]

## 5. Study aids

### Glossary

| Term | Plain-language meaning |
|---|---|
| LLM | A language model that can generate text from an input. |
| RAG | Retrieval-augmented generation: search for evidence and supply it to a model. |
| Corpus | The collection of documents the system can search. |
| Chunk | A piece of a document used as a retrieval unit. |
| Embedding | A numerical representation used for similarity comparisons. |
| Index | A structure used to find candidate documents or vectors. |
| Context | The information supplied to the model for a particular request. |
| BM25 | A lexical ranking method based on query terms. |
| RRF | A way to combine rankings using positions rather than raw scores. |
| Reranker | A model that reorders an already-retrieved shortlist. |
| HyDE | A retrieval technique that searches using a generated hypothetical answer, not evidence. |
| Golden set | Labeled questions and expected evidence or answers for evaluation. |
| Recall@k | The fraction of labeled relevant items found in the first `k` results. |
| Precision@k | The fraction of the first `k` results that are relevant. |
| MRR | A ranking metric based on how early the first relevant result appears. |
| nDCG | A ranking metric that can reward highly relevant results appearing early. |
| Faithfulness | Whether answer claims are supported by the supplied context. |
| ANN | Approximate nearest-neighbor search, trading exactness for less search work. |
| IVF | An index that groups vectors and searches selected groups. |
| HNSW | An approximate index that searches a layered graph of nearby vectors. |
| Product quantization | Compression that represents vector parts with learned codes. |
| DAG | A directed acyclic graph: stages connected by dependencies, with no cycle. |
| p99 latency | A latency threshold at or below which approximately 99% of measured requests fall. |
| Multi-hop | A question whose answer requires connecting more than one piece of evidence. |
| Provenance | Information about a source's origin and authorship. |
| ACL | An access-control list specifying who can access a resource. |
| End-user credentials | Authority delegated from the person making a request. |
| Service identity | Authority held by an application or service rather than by the requesting user. |
| Prompt injection | Untrusted content attempting to direct the model's behavior. |

Sources: [Foundations Part 1][f1] · [Foundations Part 2][f2] ·
[Production RAG][scale] · [Agentic RAG][agent] · [Trustworthy Systems][trust]

### Flashcards

1. **Q:** What does RAG add to an LLM?<br>
   **A:** A retrieval step that supplies external passages as context.
2. **Q:** Why can chunking affect answer quality?<br>
   **A:** An incomplete or badly split passage may be difficult to retrieve or use.
3. **Q:** What is the difference between fusion and reranking?<br>
   **A:** Fusion combines lists; reranking reorders a shortlist.
4. **Q:** Can a reranker find a passage absent from all candidate lists?<br>
   **A:** No; retrieval must first supply it.
5. **Q:** What does a faithfulness check compare?<br>
   **A:** The answer's claims with the provided context.
6. **Q:** Why keep an exact-search baseline?<br>
   **A:** It provides a reference for measuring an ANN index's neighbor recall.
7. **Q:** When might an agent need a second search?<br>
   **A:** When the first source reveals an entity needed to find the next source.
8. **Q:** Is a prompt instruction an access-control boundary?<br>
   **A:** No; enforce permissions and tool limits outside the model.
9. **Q:** Why compare chunking at the same context budget?<br>
   **A:** Larger chunks may cover more evidence while sending much more text to the model.
10. **Q:** Is a HyDE-generated answer a source?<br>
    **A:** No; it is a hypothetical search aid and needs independent evidence.
11. **Q:** What can exact refinement of a compressed ANN shortlist fix?<br>
    **A:** It can reorder candidates in the shortlist, but not recover a neighbor absent from it.
12. **Q:** Why can an agent be slower than a fixed two-step lookup?<br>
    **A:** It may need multiple sequential model calls to choose its actions.
13. **Q:** Why protect logs of retrieved text?<br>
    **A:** They can become a second copy of private source material with different access and retention.

### Five quick-check questions

1. What are the two broad phases of a basic RAG pipeline?
2. A correct passage is in the index but absent from the returned results. Which
   stage should you investigate first?
3. How do lexical and dense retrieval differ?
4. Why is a fast ANN benchmark incomplete without its recall level?
5. What should an agent do if it cannot find enough **authorized** evidence before
   its budget expires?

### Quick-check answers

1. Prepare and index documents ahead of time; then retrieve evidence and generate an
   answer at query time.
2. Retrieval, including parsing, chunking, search configuration, and filtering.
3. Lexical retrieval matches terms; dense retrieval compares numerical embeddings.
4. The speed may have been achieved by missing more exact neighbors; compare
   operating points at an appropriate quality level.
5. Stop and report insufficient accessible evidence or uncertainty rather than
   inventing the missing step or accessing a restricted source.

## 6. Practice

### Exercises

1. **Easy — score retrieval.** The only relevant documents are `E`, `F`, and `G`. The
   top four results are `G`, `H`, `E`, and `J`. Without running code, calculate
   recall@4 and precision@4.
2. **Medium — diagnose a wrong answer.** An authorized policy document contains the
   answer, but its passage is absent from the top five results. The assistant gives
   an unsupported answer and cites an irrelevant passage. Identify the failure
   stages and propose one way to measure an improvement.
3. **Challenging — design an evidence-seeking agent.** In this hypothetical system,
   incident `INC-6057` points to service `Atlas`; another document says team `Kestrel`
   owns `Atlas`. A user asks who owns the affected service. Design a bounded search
   process, specify the access checks and evidence needed, and say how you would
   compare it with a single-shot baseline.

### Hints

1. Recall divides found relevant items by all relevant items; precision divides found
   relevant items by the number returned.
2. Separate “the evidence did not arrive” from “the answer was not supported.”
3. Think about the bridge between the two documents, what happens if one is not
   authorized or found, and the cost of each extra step.

### Solutions

1. `G` and `E` are relevant among the four results. Recall@4 is `2/3 ≈ 0.67`;
   precision@4 is `2/4 = 0.5`.
2. There is a **retrieval failure** and an **unsupported generation/citation**.
   Inspect parsing, chunks, search and permission filtering; compare retrieval
   recall@5 on a fixed labeled set. Separately test abstention and citation support
   when evidence is absent.
3. Search for `INC-6057`, read the permitted incident source to identify `Atlas`,
   then search for a permitted source about `Atlas` and its owner. Answer “Kestrel”
   only when both claims are supported, citing both source IDs. Enforce the user's
   permissions on every tool call, set step/token/time limits, and report missing
   evidence if either hop fails. Compare the loop and the single-shot baseline on the
   same questions using answer correctness, per-hop evidence recall, steps, tokens,
   and latency; inspect failures without unnecessarily logging private text.

## 7. Learning plan

### Study in this order

1. **First:** [Foundations Part 1][f1] ([PDF][f1pdf]) through the RAG pipeline, parsing,
   chunking, and grounding. Draw the offline and query-time paths from memory.
2. **Next:** [Foundations Part 2][f2] ([PDF][f2pdf]) on lexical/dense search, fusion,
   reranking, and evaluation. Explain why retrieval and generation need separate scores.
3. **Practice:** Try [RAG from Scratch][scratch]. Work through [Hybrid Retrieval][hybrid] and
   [Evaluating RAG][eval] to identify what each stage changes.
4. **Then:** Study [Production RAG][scale] ([PDF][scalepdf]) and its keyless [ANN][ann]
   practical for quality/latency tradeoffs.
5. **Finally:** Study [Agentic RAG][agent] ([PDF][agentpdf]) and [Retrieval Agents][agentlab]
   for multi-step retrieval. Apply the [Trustworthy Systems][trust] identity and
   source-trust questions throughout, not only after building.

Inspect saved notebook outputs before deciding which cells to run. The five-notebook
table above identifies which sections need provider credentials.

**Safe to skim on a first pass:** Detailed IVF/PQ mathematics, vendor benchmark tables,
and specialized agent-training approaches. Return to them when you can explain the
baseline pipeline, evaluation, and access boundaries.

### Short review plan

- **Next day:** Redraw the pipeline and explain one retrieval failure and one
  generation failure.
- **After three days:** Redo the recall exercise without looking; explain when hybrid
  search or an agent might help.
- **After one week:** Sketch the incident-to-service-to-owner exercise, including
  permissions, citations, budgets, and measurements.

These intervals are a suggested study routine, not a course requirement.

### Gaps and questions for the instructor

- What quality, latency, and cost targets should a real deployment meet, and how
  should they be measured for different users?
- How should the shared golden set be supplemented with domain-specific,
  unanswerable, and permission-sensitive questions?
- The notebook's simple answer-string check is not a complete correctness test. What
  human or automated review is appropriate for the intended application?
- Which identity model and tool actions are allowed in the intended environment, and
  what logging and retention rules apply? The current Trustworthy material is an
  introductory block, not legal or deployment-specific advice.
- Which model IDs, provider prices, and package versions are current before running
  the LLM-dependent cells?

## Sources and uncertainty

This guide covers the text of the five linked decks and the instructional text of
the five linked M2 RAG notebooks. It does not interpret every visual or audit every
code cell, and the Trustworthy deck is an introductory block. The examples, exercise
scenarios, and review intervals are teaching aids, not reported course measurements.
All four committed M2 RAG PDFs ([Part 1][f1pdf], [Part 2][f2pdf],
[Production RAG at Scale][scalepdf], and [Agentic RAG][agentpdf]) were read page by page
and cross-checked against their current HTML slide titles and footer totals (37, 30, 35,
and 34 pages). Notebook execution
and provider calls were not performed for this guide. Older
slide-by-slide explanations in the wiki are explicitly labeled historical where their
numbering no longer matches the current decks.

[f1]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/RAG%20Foundations%20%28forked%20from%20FS%202026%29/Part%201%20-%20Introduction%20to%20RAG/slides/part1_introduction_to_rag.html
[f2]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/RAG%20Foundations%20%28forked%20from%20FS%202026%29/Part%202%20-%20Advanced%20Retrieval%20and%20Production%20RAG/slides/part2_advanced_retrieval_for_rag.html
[f1pdf]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/RAG%20Foundations%20%28forked%20from%20FS%202026%29/Part%201%20-%20Introduction%20to%20RAG/Introduction_to_RAG_Buckley.pdf
[f2pdf]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/RAG%20Foundations%20%28forked%20from%20FS%202026%29/Part%202%20-%20Advanced%20Retrieval%20and%20Production%20RAG/Advanced_Retrieval_for_RAG_Buckley.pdf
[scale]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/Production%20RAG%20at%20Scale/slides/production_rag_at_scale.html
[reinertsen]: https://books.google.com/books?id=aVZEswEACAAJ
[scalepdf]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/Production%20RAG%20at%20Scale/Production_RAG_at_Scale_Buckley.pdf
[agent]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/Agentic%20RAG%20and%20Retrieval%20for%20Agents/slides/agentic_rag.html
[agentpdf]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/Agentic%20RAG%20and%20Retrieval%20for%20Agents/Agentic_RAG_Buckley.pdf
[trust]: ../M2%20Trustworthy%20Knowledge%20Systems/Identity%2C%20Provenance%20and%20Retention/slides/trustworthy_knowledge_systems.html
[trustguide]: ../M2%20Trustworthy%20Knowledge%20Systems/README.md
[shared]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/shared/README.md
[corpus]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/shared/corpus_cell.py
[provider]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/shared/provider_cell.py
[scratch]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/RAG%20Foundations%20%28forked%20from%20FS%202026%29/Part%201%20-%20Introduction%20to%20RAG/practical_1_rag_from_scratch.ipynb
[hybrid]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/RAG%20Foundations%20%28forked%20from%20FS%202026%29/Part%202%20-%20Advanced%20Retrieval%20and%20Production%20RAG/practical_2_hybrid_retrieval.ipynb
[eval]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/RAG%20Foundations%20%28forked%20from%20FS%202026%29/Part%202%20-%20Advanced%20Retrieval%20and%20Production%20RAG/practical_3_evaluating_rag.ipynb
[ann]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/Production%20RAG%20at%20Scale/practical_4_ann_index_tradeoffs.ipynb
[agentlab]: ../M2%20Knowledge%20Systems%20and%20Retrieval-Augmented%20Generation%20%28RAG%29/Agentic%20RAG%20and%20Retrieval%20for%20Agents/practical_5_retrieval_agents.ipynb
[setup]: ../LOCAL_SETUP.md
