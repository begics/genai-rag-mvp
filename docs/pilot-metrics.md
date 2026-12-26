# Paired customer outcome scorecard

Run from either repository root with Python 3.9+ and the standard library. The CLI reads a local UTF-8 CSV and prints JSON. Invalid input exits with status 2. It needs no credentials, network or service setup.

```sh
python3 scripts/testing/pilot_scorecard.py scripts/testing/pilot_example.csv
python3 -B -m unittest discover -s scripts/testing -p 'test_pilot_scorecard.py'
```

Keep `scripts/testing/pilot_scorecard.py`, `scripts/testing/test_pilot_scorecard.py`, `scripts/testing/pilot_example.csv` and `docs/pilot-metrics.md` together. The original 11 columns and existing JSON measures still work. You can add any subset of the eight new columns. Each header must appear once. Column order is flexible.

## Collect matched tasks

Use one row per assigned task. Match inputs, base revision or source edition, acceptance criteria, budget and time limit. Alternate which attempt goes first. Keep failed and incomplete attempts. Define serious errors before collecting results and blind the reviewer to the workflow where possible.

Use `engineering` or `document` for `use_case`. Supply a unique `task_id` within each use case and a nonblank pseudonymous `reviewer` ID for both decisions. Prefix each field below with `baseline_` and `assisted_` as in the example.

| Field | Column | What to record |
|---|---|---|
| `seconds` | Required | Elapsed time through review and corrections or until failure. |
| `outcome` | Required | `accepted` for reviewer-approved work, `rejected` for unusable delivered work, `failed` for incomplete or missing delivery. |
| `verifier` | Required | Independent automated result of `pass`, `fail` or `none` if unavailable. |
| `cost_chf` | Required | Whole-attempt cost including retries. Use the same scope on both sides. Leave blank if any charge is unknown. |
| `serious_error` | Optional | `yes` for at least one material violation, `no` for an explicit assessment finding none, `unknown` or blank for unassessed work. |
| `review_seconds` | Optional | Active reviewer time summed over reviewers and review rounds. Leave blank when incomplete. |
| `revision` | Optional | Exact application build or versioned manual procedure used for this attempt. |
| `trace_id` | Optional | Opaque ID of an authorized trace or run report with configuration, input revision, evidence, cost source and decision. |

Enter zero only for a measured zero. Numeric values must be finite, nonnegative, at most 10¹² and have at most nine decimal places. Missing optional columns behave like blank cells.

Assess serious errors independently of delivery, approval and automated checks. An out-of-scope patch can pass tests. A reviewer may discover a wrong-edition answer after approval. Preserve the original decision and record the error. Investigate critical incidents individually before expanding the pilot.

Keep real records outside version control. Use anonymous IDs and omit customer content, credentials and private URLs. `linked_runs` counts attempts with both revision and trace ID. The CLI checks presence only. Add `--include-links` for a local audit to include `links[task_id][arm]` with revision and trace ID, using null for gaps. Default output omits identifiers.

## Interpret each use case separately

- **Acceptance.** Each arm has one attempt per pair. `acceptance_rate` divides accepted work by all assignments. `confirmed_success_rate` counts only accepted work explicitly assessed as free of serious errors, divided by all assignments. The accepted counts with, without and with unknown serious errors sum to all acceptances. With legacy data, zero confirmed successes means no assessments were recorded.
- **Serious errors.** `serious_errors` counts attempts by yes, no and unknown across all outcomes. `serious_error_rate` divides yes by yes plus no. The rate and interval are null without assessments. Check unknowns before comparing rates.
- **Paired outcomes.** Read `paired_outcomes` by baseline row and assisted column. Both accepted, baseline only, assisted only and neither partition all pairs. `acceptance_rate_delta` is assisted-only minus baseline-only acceptances divided by all pairs. Positive values favor assistance.
- **Time.** The nearest-rank p95 uses rank ceil(0.95 × attempts) including failures and rejections. With fewer than 20 attempts this is the maximum. Total and mean seconds saved subtract assisted time from baseline time only on jointly accepted tasks. Slowdowns count negatively. Both values are null without a joint acceptance.
- **Coverage.** `cost_coverage` and `review_coverage` are fractions of all attempts with known cost and recorded reviewer time respectively. Read them alongside `unpriced_runs` and `unknown_review_runs`. Known CHF and review seconds are subtotals. With no measurements the legacy CHF subtotal is zero and known review seconds are null. Each total requires complete coverage for that measure. Review totals use seconds and minutes. Cost per acceptance divides all spending, including failures and rejections, by acceptances. It is null for incomplete prices or zero acceptances.

### Uncertainty

Rate intervals ending in `_ci95` give approximate 95% lower and upper limits as fractions. Each arm uses Wilson score intervals. For the paired acceptance difference, compute separate 97.5% Wilson intervals for assisted-only and baseline-only shares of all pairs (Bonferroni adjustment). Subtract the upper loss bound from the lower gain bound and the lower loss bound from the upper gain bound.

These intervals assume independent task pairs. They do not address missing assessments or repeated runs clustered by reviewer or document family. Use an analysis that accounts for clustering for those studies. Small samples can leave wide intervals even with no observed errors.

## Tested synthetic example

| Use case | Accepted, baseline → assisted | Baseline only / assisted only | Time saved on joint acceptances |
|---|---|---|---|
| Engineering | 3/3 → 2/3 | 1 / 0 | 210 seconds on 2 tasks |
| Document | 2/3 → 2/3 | 1 / 1 | 160 seconds on 1 task |

Engineering includes one serious assisted error despite a verifier pass. Assisted review took three minutes in total. In the document example the two workflows accepted different tasks. One assisted failure lacks a price, review time, error assessment and trace ID. CHF 0.05 and 85 reviewer seconds cover only two of three attempts. Both totals are null.
