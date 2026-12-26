# Paired customer outcome scorecard

Run from either repository root with Python 3.9+ and the standard library. The CLI reads one local UTF-8 CSV and writes JSON to standard output. Invalid input exits with status 2. No credentials, network access or service setup are needed.

```sh
python3 scripts/testing/pilot_scorecard.py scripts/testing/pilot_example.csv
python3 -B -m unittest discover -s scripts/testing -p 'test_pilot_scorecard.py'
```

Copy these files together, preserving their relative paths.

- `scripts/testing/pilot_scorecard.py`
- `scripts/testing/test_pilot_scorecard.py`
- `scripts/testing/pilot_example.csv`
- `docs/pilot-metrics.md`

## Collect matched tasks

Copy the example header. Use one row per task with the same inputs, acceptance criteria and time limit for the baseline and assisted attempts. Alternate which attempt goes first. Keep failed attempts. Use anonymous identifiers and leave customer content out of the CSV.

- Set `use_case` to `engineering` or `document`. Supply a unique `task_id` within each use case and a nonblank human `reviewer` ID for both decisions. The CLI checks presence only.
- For each of `baseline_` and `assisted_`, record `seconds` through review and rework or until failure. Record `outcome` as `accepted` for usable work approved by the reviewer, `rejected` for unusable delivered work, or `failed` for no delivery.
- Record the independent automated `verifier` result as `pass`, `fail` or `none` if unavailable. For engineering, tests may pass while a reviewer finds the patch misses a requirement. For documents, citation checks may pass while the answer omits a required exception. A check never grants acceptance.
- Enter `cost_chf` for the entire attempt including retries. Use the same cost scope on both sides. Enter zero only for known zero cost. Leave the cell blank if any charge is unknown. Seconds and CHF must be finite, nonnegative, at most 10¹² and have at most nine decimal places.

## Read the results

Each use case has separate baseline and assisted counts. Acceptance rate divides accepted outcomes by all attempts. The nearest-rank p95 selects the sorted duration at rank ceil(0.95 × attempts), including failures and rejections. With fewer than 20 attempts this is the maximum.

Total and mean seconds saved use baseline minus assisted time only where both outcomes were accepted. Slowdowns count negatively. With no such pairs both values are null. Read these alongside acceptance rates to spot lost outcomes.

Known cost sums fully priced attempts. Any unpriced run makes that arm's total and cost per accepted outcome null. Otherwise cost per accepted outcome divides all spending, including failed and rejected attempts, by accepted count, with null for zero acceptances.

The example is synthetic. Engineering saves 210 seconds across two jointly accepted tasks while acceptance drops from 3/3 to 2/3. Documents save 160 seconds on one jointly accepted task. One assisted document failure is unpriced, so CHF 0.05 is only a subtotal.
