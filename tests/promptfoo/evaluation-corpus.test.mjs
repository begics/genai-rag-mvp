import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { loadEvaluationCorpus, loadRagasQuestions } from './evaluation-corpus.mjs';

const corpusDirectory = new URL('../evaluation-documents/hslu/', import.meta.url);
const errorCorpusDirectory = new URL('../evaluation-documents/rag-error-cases/', import.meta.url);

test('loads the curated corpus in all supported file formats', async () => {
  const sources = await loadEvaluationCorpus(corpusDirectory);
  assert.deepEqual(
    sources.map(({ source, contentType }) => [source, contentType]).sort(),
    [
      ['agentdojo_results.csv', 'text/csv'],
      ['guardrails-limits-and-trade-offs.pdf', 'application/pdf'],
      ['m2-rag-study-guide-eval.md', 'text/markdown'],
      ['rag-course-architecture.md', 'text/markdown'],
      ['rag-course-architecture.png', 'image/png'],
    ],
  );
  assert.ok(sources.every((source) => Buffer.isBuffer(source.content) && source.s3));
});

test('provides one RAGAS reference question for every corpus file', async () => {
  const sources = await loadEvaluationCorpus(corpusDirectory);
  const cases = await loadRagasQuestions(corpusDirectory, sources);
  assert.equal(cases.length, sources.length);
  assert.deepEqual(
    cases.map(({ source }) => source).sort(),
    sources.map(({ source }) => source).sort(),
  );
  assert.ok(cases.every(({ user_input, reference }) => user_input.trim() && reference.trim()));
});

test('loads separate synthetic error fixtures with matching RAGAS references', async () => {
  const sources = await loadEvaluationCorpus(errorCorpusDirectory);
  const cases = await loadRagasQuestions(errorCorpusDirectory, sources);
  assert.deepEqual(
    sources.map(({ source }) => source).sort(),
    [
      'ambiguous-ocr-amount.md',
      'conflicting-approved-records.md',
      'missing-response-deadline.md',
      'superseded-policy-versions.md',
    ],
  );
  assert.equal(cases.length, 4);
});

test('rejects corpus paths that are not simple basenames', async () => {
  const temporaryDirectory = await mkdtemp(path.join(os.tmpdir(), 'rag-eval-corpus-'));
  try {
    await mkdir(path.join(temporaryDirectory, 'outside'));
    await writeFile(path.join(temporaryDirectory, 'manifest.json'), JSON.stringify({
      files: ['../outside/fixture.md'],
    }));
    await assert.rejects(loadEvaluationCorpus(temporaryDirectory), /simple basenames/);
  } finally {
    await rm(temporaryDirectory, { recursive: true, force: true });
  }
});
