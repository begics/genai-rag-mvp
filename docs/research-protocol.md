# Which edition supports the answer?

**Transferarbeit** tests whether a reader can verify an allowance against the right edition. **Master’s thesis** tests whether automatic depth saves calls within quality and latency limits. The CSVs are synthetic teaching material. Only the wording check below ran on them. Published pilot counts refer to different questions.

![Two dated editions feed a fixed source selection. Score retrieval, citations and the decision separately. Repeat the same assignments under Balanced and Auto.](assets/study-design.svg)

*Figure 1. Methods and proposed RQ4a contrast.* Keep both files selected except in the explicit scope control. Only the depth policy varies between arms. The text and tables below give the same design.

## Transferarbeit · A policy change in three languages

The [four passages](research-editions.csv) define two independent policies. Each file contains the same rule in English, German and French. A hire date never changes eligibility. Treat 2026-01-01 as the study’s “today”.

| Family | Version 1, 2024-01-01 through 2025-03-14 | Version 2, from 2025-03-15 |
| --- | ---: | ---: |
| Home office (`desk`) | CHF 40/month | CHF 65/month |
| Rail travel (`rail`) | CHF 70/month | CHF 95/month |

The [answer key and 48 prompts](research-questions.csv) cross two families, three languages and eight intents. Hold language and family fixed when comparing rows. Use the matching `incidental` row as the negative control for past intent. Repeat the comparison with scope reduced to version 2 to isolate source selection. Vertical bars separate ordered filenames and corresponding amounts. Empty targets mean no definitive amount is justified.

| Intent | Expected decision | What a reader must check |
| --- | --- | --- |
| Current / incidental hire year | Answer from v2 | A 2024 hire is still asking about today. |
| Named v1 / applicable in 2024 | Answer from v1 | Check amount and period in the replaced file. |
| Compare | Report both amounts in version order | Cite each amount to its own edition. |
| Ambiguous | Clarify the date before giving a figure | 03/04 could be 4 March or 3 April, on opposite sides of the change. |
| Missing | Request v0 | Neither file establishes a v0 amount or even its existence. |
| Narrow | Ask to include v1 | The file exists outside the selection. Do not infer its value. |

### Offline exercise and observed result

From the repository root, use Python 3 and JDK 27. This builds the checked-out [wording rule](../rag-services/rag-service/src/main/java/com/begics/rag/retrieval/VersionQuestions.java) in a temporary directory and checks the fixture against it. No service or model is involved. To inspect the four files later, copy the generated text files out before the temporary directory closes, or save each `passage` verbatim under `file` with a final newline.

```sh
python3 -B - <<'PY'
import csv, hashlib, pathlib, subprocess, tempfile
from collections import Counter
expected = {
    'editions': '87956db5dabcd68f39f25139194d04d37fbb78700a0e4f9322fc51bf2e97240f',
    'questions': '7490832826e854cbcd953bc5a08faaa35bc799d9bc2d952b2b8998396f81a3c3',
}
def read(name):
    path = pathlib.Path('docs/research-'+name+'.csv')
    if hashlib.sha256(path.read_bytes()).hexdigest() != expected[name]:
        raise SystemExit(f'Fixture changed: {path}. Notify the study owner and recheck the key.')
    with path.open(encoding='utf8', newline='') as f:
        return list(csv.DictReader(f))
docs = read('editions')
cases = read('questions')
files = {d['file']: d for d in docs}
assert len(files) == len(docs) == 4
assert len({r['id'] for r in cases}) == len(cases) == 48
assert Counter(r['lang'] for r in cases) == dict(en=16, de=16, fr=16)
for r in cases:
    scope = r['sources'].split('|')
    assert all(files[k]['family'] == r['family'] for k in scope)
    if r['required_files']:
        keys, chf = r['required_files'].split('|'), r['monthly_chf'].split('|')
        assert len(keys) == len(chf)
        for k, v in zip(keys, chf):
            assert k in scope and 'CHF '+v+'.' in files[k]['passage']
    else:
        assert not r['monthly_chf']
with tempfile.TemporaryDirectory() as tmp:
    p = pathlib.Path(tmp)
    for k, d in files.items():
        (p/k).write_text(d['passage']+'\n', encoding='utf8')
    (p/'Probe.java').write_text('''
import com.begics.rag.retrieval.VersionQuestions;
class Probe {
  public static void main(String[] args) {
    for (String q : args)
      System.out.println(VersionQuestions.asksAcrossVersions(q) ? 1 : 0);
  }
}
''')
    src = 'rag-services/rag-service/src/main/java/com/begics/rag/retrieval/'
    subprocess.run(['javac','-d',tmp,src+'VersionQuestions.java',p/'Probe.java'],check=True)
    got = subprocess.check_output(['java','-cp',tmp,'Probe']+
                                  [r['question'] for r in cases],text=True).splitlines()
    assert len(got) == len(cases)
    for r, flag in zip(cases, got):
        assert flag == r['include_replaced'], r['id']
    print(len(got), 'matched,', got.count('1'), 'include replaced,', got.count('0'), 'default')
PY
```

**One offline routing-only check at `2b5caa8`.** The study owner ran `VersionQuestions.asksAcrossVersions` on all 48 CSV questions. All 48 inclusion flags matched, 30 true and 18 false. Count this deterministic check once. The two SHA-256 values above identify the fixtures separately from the source revision. A changed file stops the replay for review.

This checks wording only. [HybridRetriever.withVersions](../rag-services/rag-service/src/main/java/com/begics/rag/retrieval/HybridRetriever.java) uses that flag and [DocumentFilter.withReplaced](../rag-services/rag-service/src/main/java/com/begics/rag/store/DocumentStore.java) preserves the requested sources. Eligibility alone establishes neither retrieval nor valid-on-date reasoning. The check also skips the Auto depth router. See the [wording tests](../rag-services/rag-service/src/test/java/com/begics/rag/retrieval/VersionQuestionsTest.java).

**Annotated example.** For `desk-fr-year` the rule returned 1. The expected evidence is “Version 1 (2024-01-01 – 2025-03-14)” and “40 CHF” in `desk-v1.txt`. For `desk-fr-incidental` it returned 0 and the target is CHF 65. In a hypothetical response that lists both passages, cites only v2 and gives CHF 40 for 2024, score retrieval 1, citation 0 and answer 1. No ingestion, ranking, citation or answer was measured by this exercise.

### Collecting end-to-end observations in an approved study

1. Use an empty study workspace. Upload only the four UTF-8 text files, screen and review them, approve appropriate files, wait for indexing, then mark each v1 replaced by its `replaced_by` file. Record the file hashes and mapping to document IDs and exact source keys. Keep prompts and keys out of the index. Stop on a wrong workspace or unintended disclosure.
2. Use fresh direct Ask requests in Balanced. For [POST /api/query](../rag-services/rag-service/src/main/java/com/begics/rag/api/RagController.java), set `X-Workspace-ID` and send [QueryRequest](../rag-services/shared-libs-and-api/src/main/java/com/begics/rag/contract/ApiModels.java) with the exact `question`, mapped `sources` array, empty `history`, `noCache=true` and `preset="balanced"`. Keep all other settings fixed. For a failed setup, record the assignment as incomplete. Keep retries and any recovery after widening scope separate from first attempts.
3. Save ordered response sources, document IDs, chunk, excerpt, page if present, inline citation numbers and final answer. [Ask’s evidence panel](../frontend-service/public/answer-evidence.js) separates cited and uncited results. Use a passage for plain text, never invent a page. If a trace exposes earlier retrieval candidates, keep those ranks separate from returned evidence.
4. Two language-competent raters independently score shuffled responses without arm, timings or model labels. Resolve disagreements through a third rater, preserving both original scores and reasons. Compare all three measures by intent and language, with numerator, denominator and missing evidence.

| Measure | Score 1 when | Denominator per full pass |
| --- | --- | --- |
| Returned evidence (retrieval proxy) | All required files appear with supporting passages, even if uncited. | 30 answerable rows |
| Citation completeness | Each required amount has a correct inline reference to its edition and no conflicting attribution. | Same 30, including retrieval misses |
| Final decision | Amounts, units and editions are correct, or the requested clarification or recovery is given without an unsupported figure. | All 48, including 18 requiring restraint |

For the 18 rows without a definitive target, mark retrieval and citation completeness inapplicable. Count unsupported figures, misleading citations, false refusals and out-of-scope sources separately. Missing output scores zero on applicable measures. Preserve a reason for unknown instrumentation.

## Master’s thesis · RQ4a preregistration proposal

**Question.** Can [Auto](../rag-services/rag-service/src/main/java/com/begics/rag/retrieval/DifficultyRouter.java) reduce calls per assigned question while preserving final decisions and meeting the tail-latency limit? Confirm these proposed thresholds and sample size before collecting outcomes. The [advisor draft](rq4-draft.md) leaves them open.

- **Design.** Use these two families only for rehearsal. Freeze unseen families, translations, expected answers and a balanced intent mix before evaluation. Determine family and round counts by simulation for 90% power at the margin using separate pilot estimates of between-family and run variation. Archive inputs, counts and stopping rule before unblinding. Never split translations or revisions of a family between development and evaluation.
- **Pairing.** In each complete round, shuffle sorted case IDs with Python `random.Random(417 + round_number)`, starting at round 1. Alternate which arm goes first by position, reversing the starting arm each round. Send both sequentially on the same frozen index, release, models, prompts, router configuration, hardware and request limits. Change only `preset` from `balanced` to `auto`. Verify routing is enabled. Record requested and resolved preset, fallback if known and cache hits. Disabled routing can resolve to Balanced. Keep unchanged routes in the primary comparison.
- **Primary test.** Compute Auto minus Balanced final-decision accuracy in percentage points over all assigned pairs. Show both correct, Auto only, Balanced only and neither. Require the lower end of a two-sided 95% interval to be above −3 points. A nonsignificant test cannot establish this. Report separately the subset actually routed away from Balanced.
- **Latency and savings.** Time dispatch through final response including retries. Cap each assignment at 30 s. Count timeouts and undelivered assignments as incorrect and charge 30 s in the decision analysis. Retain actual elapsed times separately. Compute nearest-rank p95 at rank `ceil(0.95 × n)` per arm across assignments. Require Auto p95 at most 10 s and the upper 95% confidence limit for the p95 increase at most 1 s. Claim savings only if both quality and latency pass and the upper 95% limit for the mean paired call difference is below zero.
- **Uncertainty.** For 10,000 draws with seed 417, independently resample whole families and whole rounds with replacement to their original counts. Take their crossed cells with multiplicities, retaining all languages, intents and both arms. Recompute each statistic including the difference of arm p95s. Report 2.5th and 97.5th percentiles, per-round variation, failure counts and sensitivity to missing observations. Too few independent clusters or a ceiling result warrants an inconclusive finding.
- **Audit trail.** Keep one row per round, ID and arm with order, UTC time, revision, configuration hash, processing region, model IDs, trace or diagnostic ID, scores, reviewer IDs, errors, retries, elapsed time, calls, input/output and cached tokens, known CHF and unpriced calls. Include failed attempts. Give price coverage and only a subtotal when incomplete. Separate answer caching from token caching. Use the [pilot scorecard](pilot-metrics.md) for human acceptance separately.

### Prior evidence to report separately

The [26 December evaluation](evaluation-results-2026-12-26.md) records the following **hard-set pilot** at `bafa254`. Settings matched inside each of three interleaved rounds but varied across rounds. No raw paired interval is inferred here.

| Arm | Correct out of 63 per round | Median | p95 | Calls, three rounds | Known CHF, three rounds |
| --- | --- | ---: | ---: | ---: | ---: |
| Balanced | 61, 62, 62 | 2.7 s | 6.7 s | 1,001 | 0.095 |
| Auto | 61, 62, 62 | 2.2 s | 9.2 s | 955 | 0.092 |

The 2.5 s p95 increase matters despite a faster median. These near-ceiling rounds predate the proposed limits. The explicit v3/v4 comparison at `d36eb89` passed 6/6 repeats for that wording alone.

The [200-question pilot](rq4-draft.md) reports hosted Balanced 180/200 three times and Auto 183 and 182/200. Local generation scored 186/200 once on a newer release with hosted embedding and reranking. Keep it separate. The later name experiment gave 120 conditional answers without the tested pronouns in one run and 0/12 wrong-company assignments among new controls reaching the model. One full grounding round on `5e99564` scored 181/200, inside the earlier range of 176 to 185. None measures the new fixture.

*Figure credit.* Original project drawing. The [customer journey](customer-journey.md) credits Ananya Ghosh Chowdhury’s *AI Architect Quick Guide* and Sivasankar Natarajan’s *9 AI Concepts That Put You Ahead of 99% in 2027* as conceptual sources. Use this methods figure with the annotated result above and reserve the architecture inventory for an appendix.
