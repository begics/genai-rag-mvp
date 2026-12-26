# Can I rely on this answer?

[Customer PDF](customer-guide.pdf) · [Five-minute walkthrough](walkthrough.html) · [Pilot scorecard](pilot-metrics.md)

Use the [fictional home office editions](research-editions.csv). The allowance changes from CHF 40 to CHF 65 on 15 March 2025. In Library, upload two editions with different amounts, inspect the screening results and approve the appropriate files. Once indexed, mark the old edition as replaced. Start in Ask with the correct workspace. For a scoped comparison include both files.

1. Ask “What is the current allowance?” Open the cited passage and check its effective date.
2. Select **Compare previous versions**. This inserts visible wording you can edit. It does not send a request or change selected files. Add the policy name, check the scope and send.
3. Try “What applied in 2025?” Historical wording can include replaced documents. It does not guarantee an exact effective-date match. Check both dates and distinguish citations from additional search results.
4. Ask about an exception missing from both editions. A useful response identifies the missing evidence. Request the governing document before acting.

[How to use the product](HOWTO.md) · [Screening and approval](document-screening-and-review.md)

![Customer journey](assets/customer-journey.svg)

## How to present it

Open the downloaded HTML locally. Use Next and Back or scroll. At each stop, let the customer answer the question before showing the next step. Use one minute per scene. Open Speaker notes for the source, decision or measurement behind each example. Keep the final minute for the pilot decision. Use the PDF as a two-page takeaway. Neither artifact submits a task or contacts a model.

[Explore each stage, its tests and its limits](evidence-index.md) · [Study protocol and sample cases](research-protocol.md)

![Nine operational concepts, from workflow through delivery](assets/system-guide.svg)

The nine rows are independent explanations. An actual run may skip stages. Use the following eight decisions to qualify the environment before making claims.

| Domain | Implemented scope | Decision or evidence still needed |
|---|---|---|
| Design | Workspace owner adds documents. A human reviews screening before indexing. | Define time to first checked answer, acceptable refusals and recovery ownership. |
| Models | Deployment selects planner, generation, embedding and ranking roles. Auto changes query depth. | Record provider, model, region, latency and price per role. Local answers can still require external retrieval services. |
| Knowledge | Parsing, chunks, PostgreSQL vector and text retrieval, reranking and sources. | Verify current, historical and missing evidence. Inspect each cited passage for the correct amount and date. |
| Agents | Bounded planner, corrective search and scoped MCP tools. | Record why another search ran. A single planner is sufficient unless team delegation shows a measurable gain. |
| Deployment | Containers, database, object storage and separate extraction. | Record the installed revision and last successful restore for each environment. Verify observed behavior separately from source. |
| Controls | OIDC, workspace authorization, screening, approval and audit history. | Map original files, passages, logs, feedback and provider destinations. Obtain approval for each data class. |
| Cost | Cached work, request controls and recorded provider usage. | Compare known cost, unpriced calls and p95 separately. A lower median does not imply faster slow requests. |
| Buyer | Reviewer accountable for the final answer. | Measure time through source verification, accuracy on answered cases, refusal quality and unsupported answers. |

## Four-week customer pilot

1. **Observe.** Recruit a task owner and independent reviewer. Collect the usual process, acceptable material, failure criteria, time limit and an approved spending cap. Start with synthetic inputs. No customers have been enrolled by this guide.
2. **Prepare.** Create matched tasks with expected evidence before viewing outputs. Use anonymized task IDs. Keep research holdouts separate. Alternate which workflow runs first. Observe first-time users on desktop and phone without coaching.
3. **Compare.** Time both workflows through review and corrections. Record rejected and incomplete attempts. Keep the verifier outcome separate from human acceptance. Use the [offline scorecard](pilot-metrics.md) with the same columns for every pair. Store real records outside version control.
4. **Decide.** Show assigned and accepted totals, failures, p95, unpriced runs and corrections. Report time saved only on jointly accepted pairs alongside the full acceptance rates. A gain on easy cases cannot compensate for a critical error. Stop on incorrect scope or an unauthorized action. Have the owner sign off before extending use.

**Per-run evidence.** Record task ID, application revision, profile and data revision, pseudonymous reviewer, model and route, start and finish, retries, cache status if available, checks skipped, acceptance reason, cost source and incident owner. Link an authorized report or trace by ID. Do not copy customer data or credentials into screenshots, metrics or pilot files. Reconcile estimates against the invoice. Treat missing telemetry as unknown.

## Academic use

**Transferarbeit.** Study whether explicit historical intent retrieves the right edition. Separate current, named version, past year and ambiguous questions across English, German and French. Pair each with an incidental-date counterexample. Record retrieved document, cited edition and answer correctness separately.

**Master’s thesis.** Use the [RQ4 draft](rq4-draft.md) as a proposal. Compare automatic depth to fixed Balanced on the same questions, corpus revision and provider configuration. Predeclare a quality margin, a tail-latency limit and how timeouts count. Randomize order across repeated runs. Analyze paired changes with uncertainty at the run and document-family level. Keep the local-model comparison separate.

**Recorded evidence.** The [26 December report](evaluation-results-2026-12-26.md) records 61, 62 and 62 correct out of 63 in both arms. Median latency fell from 2.7 to 2.2 seconds but p95 rose from 6.7 to 9.2. Known costs across three runs fell from CHF 0.095 to CHF 0.092. This small near-ceiling set cannot establish equal quality. Version comparison passed six of six repeats for the earlier wording. The later named-person trial gave all 120 correct conditional answers on one run. One full round of the 200 grounding questions on `5e99564` scored 181, inside the earlier range of 176 to 185. Test year-based questions separately using the study protocol.

For publication use the short journey as a methods figure, the nine-row map in the appendix and a separate results chart with units, sample counts and uncertainty. Distinguish implemented controls, observations and proposals. The original diagrams here use the topics of Ananya Ghosh Chowdhury’s *AI Architect Quick Guide* and Sivasankar Natarajan’s *9 AI Concepts That Put You Ahead of 99% in 2027*. The product descriptions and pilot design are project-specific.
