# Historical test and evaluation results

These are historical observations, not current deployment status or a
substitute for rerunning a gate. Results from candidate source do not prove
the candidate was deployed. See [HANDOFF.md](../HANDOFF.md) for deployment
state and [test-plan.md](test-plan.md) for current test contracts and commands.

## Usage attribution

An earlier `dev_test_2` live retest recorded provider calls without their run
or suite even though the browser sent correlation headers. A regression now
exercises authenticated synchronous and streamed queries plus asynchronous
indexing against PostgreSQL, including an untagged follow-up request. The
harness also sends correlation headers explicitly. Do not treat the old run's
zero per-suite totals as evidence that no calls occurred.

## Gemma-only HSLU smoke (2026-12-05)

With Ministral excluded, 8 of 8 queries were correct (4 positives, 4 refusals);
the strict gate passed. There were 36 provider calls, all attributed to Gemma
or the retrieval models, with estimated CHF 0.002433 and known accounting.
This was one four-case subset, not the 100-case HSLU suite.

An earlier unpaced 100-case run issued 102 provider calls in one minute,
encountered an Infomaniak rate limit and stopped after 23 of 200 queries.
One call had unknown cost.

## Diagnostics and p99 contract checks

The diagnostic and metrics changes passed 83 targeted backend checks and 25
stubbed-browser checks on the preprod VM. Those checks verified candidate
source, not the then-active deployment.

The p99 gate's offline verification on preprod passed 894 JUnit checks with
existing coverage floors intact and 27 browser checks, including stream
timing/timeouts and error messages. CI-summary tests also passed, including
exclusion of stale reports. No paid inference run was performed.

## Abstention and feedback-capture checks

The 200-case expansion passed 300 targeted checks on the preprod VM: 214
golden/grading checks and 86 evaluation-support checks, without paid provider
calls. Before the expansion, 207 targeted checks passed: 114 golden/grading
checks, 86 evaluation-support checks and 7 generator tests. The expanded paid
comparison had not been executed at that point.

The feedback-capture implementation passed 25 targeted preprod checks,
including real PostgreSQL persistence, helpful-feedback exclusion, workspace
isolation and deletion, plus existing architecture checks.

## Public-source snapshots

On preprod, all four scraper categories were collected into
`/home/ubuntu/preprod-public-sources-20261205-verified`: eight sources and
32 review-required candidates (16 positive, 16 negative). Twelve offline
scraper contracts passed. These were not approved golden cases and were not
uploaded to a RAG workspace. OpenAlex single-record lookups were documented
as free; actual source API billing and host/network costs were unmeasured.
No Infomaniak calls occurred.

The first PostgreSQL snapshot was retained privately on preprod at
`/home/ubuntu/preprod-documentation-postgres-17-20261205`, with three pages
and 12 candidates. No provider API calls were made; host/network costs were
not measured. As of 2026-12-05, the 32 additional candidates had not been
reviewed and the reviewed-source suite had not been run.

## Local SLM supplied-evidence benchmark (2026-12-05)

On preprod CPU, `gemma4:e4b-it-qat` passed 8/8 strict checks (four positives,
four refusals); `gemma4:e2b-it-qat` passed 2/8. This tiny supplied-evidence
test did not exercise retrieval, screening, the application's grounding
checker or agent planning; it was not a full golden pass or promotion
authorization. The isolated test container was stopped; downloaded models
remained in its dedicated volume. Private report:
`/home/ubuntu/preprod-slm-hslu-20261205.json`. Ollama reported total parameter
sizes of 7.5B (e4b) and 4.6B (e2b).

## HSLU live smoke and Ops guide

The Ops guide candidate passed 30 browser checks and 625 deterministic
evaluation checks on preprod. These are separate from live model quality.

The first bounded live HSLU smoke on preprod made 60 attributed provider calls
(28,359 input and 410 output tokens), with known estimated cost CHF 0.00497807
and no unknown cost/usage or unfinished jobs. It completed 16 application
queries but failed six answer-quality checks. Private report:
`abstention-e1fda48a-ab8c-4b8c-a84d-8ad7c4dd1501.json`.

The 2026-12-05 rerun with a stricter format instruction made 16 queries and 60
provider calls, with estimated CHF 0.004989, known accounting and no cache
hits. Gemma 31B passed 4/4 positives and 4/4 negatives; Ministral 14B passed
2/4 positives and 4/4 negatives. Both Ministral failures answered a yes/no
question with a correct sentence rather than the literal `no`. The strict
suite failed. One run of four cases per model does not establish a measured
effect. Ministral is no longer used.

Earlier Infomaniak smoke failures comprised five format/extra-text violations
and one grounding over-abstention; they do not establish factual hallucination
rates.

## Earlier DOJ seed analysis

Local PDFKit analysis checked 233 PDFs / 1,622 pages and verified every
manifest hash and size without mismatches. Of those pages, 629 had at least
80 non-whitespace extracted characters and 993 fell below that heuristic
threshold. This measured text availability, not OCR correctness; datasets
6–9 had better text availability in the downloaded sample, not necessarily
in all DOJ disclosures. Native extraction reported a CoreGraphics warning.

The seed test validates descriptor integrity only, not end-to-end retrieval.
Together with the synthetic golden and evaluation-support checks, 301 tests
passed on the preprod VM without provider calls. PDFs and full extracted
private/sensitive text were not uploaded to a provider.

## Optimization candidate (2026-12-05)

Commit `4bb190e` passed 655 tests via `-Pall verify` on preprod, including
PostgreSQL migration regressions and existing coverage floors. The candidate
frontend and stream-profiler checks passed 20 Chromium tests twice. Two bounded
provider planner runs passed all three Gemma semantic cases; Ministral did not
pass the complete matrix.

The later paid `preprod-model-comparison` application run failed its correctness
gate after 24 provider calls; it was not a passing model-quality benchmark.
The deployment state recorded at that time has since been superseded.

## Files batch workflow

The complete browser suite passed 23 checks twice for the batch workflow,
using a stubbed backend on preprod without document uploads or paid provider
calls. Coverage included visible-only selection under filters, eligible
screening with workspace/CSRF headers, review acknowledgement and cancellation,
partial approval failure reporting, and unreadable-result exclusion.
