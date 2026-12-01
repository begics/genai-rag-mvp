import { readFile, realpath, stat } from 'node:fs/promises';
import path from 'node:path';

const MAX_FILE_BYTES = 20 * 1024 * 1024;
const MAX_CORPUS_FILES = 12;
const FILE_TYPES = new Map([
  ['md', 'text/markdown'],
  ['csv', 'text/csv'],
  ['pdf', 'application/pdf'],
  ['png', 'image/png'],
]);

export async function loadEvaluationCorpus(directory) {
  const root = await realpath(directory);
  const manifestPath = path.join(root, 'manifest.json');
  const manifest = JSON.parse(await readFile(manifestPath, 'utf8'));
  if (!Array.isArray(manifest.files) || manifest.files.length === 0
      || manifest.files.length > MAX_CORPUS_FILES) {
    throw new Error(`Evaluation corpus manifest must list between 1 and ${MAX_CORPUS_FILES} files.`);
  }

  const sources = [];
  const names = new Set();
  for (const filename of manifest.files) {
    if (typeof filename !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9._-]*$/.test(filename)) {
      throw new Error('Evaluation corpus filenames must be simple basenames.');
    }
    if (names.has(filename)) throw new Error(`Duplicate evaluation corpus file: ${filename}.`);
    names.add(filename);

    const extension = path.extname(filename).slice(1).toLowerCase();
    const contentType = FILE_TYPES.get(extension);
    if (!contentType) throw new Error(`Unsupported evaluation corpus file type: ${filename}.`);

    const resolved = await realpath(path.join(root, filename));
    if (!resolved.startsWith(`${root}${path.sep}`)) {
      throw new Error(`Evaluation corpus file must stay inside its directory: ${filename}.`);
    }
    const metadata = await stat(resolved);
    if (!metadata.isFile() || metadata.size === 0 || metadata.size > MAX_FILE_BYTES) {
      throw new Error(`Evaluation corpus file must be a non-empty regular file no larger than 20 MiB: ${filename}.`);
    }
    sources.push({
      source: filename,
      content: await readFile(resolved),
      contentType,
      s3: true,
    });
  }
  return sources;
}

export async function loadRagasQuestions(directory, sources) {
  const root = await realpath(directory);
  const questions = JSON.parse(await readFile(path.join(root, 'ragas-questions.json'), 'utf8'));
  const sourceNames = new Set(sources.map(({ source }) => source));
  if (!Array.isArray(questions) || questions.length !== sources.length) {
    throw new Error('RAGAS questions must provide exactly one case per corpus file.');
  }
  const referencedSources = new Set();
  for (const item of questions) {
    if (!item || typeof item.user_input !== 'string' || !item.user_input.trim()
        || typeof item.reference !== 'string' || !item.reference.trim()
        || typeof item.source !== 'string' || !sourceNames.has(item.source)) {
      throw new Error('Each RAGAS question must include non-empty input, reference, and a manifested source.');
    }
    if (referencedSources.has(item.source)) {
      throw new Error(`RAGAS questions must not repeat a corpus source: ${item.source}.`);
    }
    referencedSources.add(item.source);
  }
  return questions;
}
