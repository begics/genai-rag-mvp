import { spawnSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { isTerminalIndexingFailure, RagSession } from './rag-session.mjs';
import { assertLocalModelPipeline } from './local-provider-guard.mjs';
import { loadEvaluationCorpus, loadRagasQuestions } from './evaluation-corpus.mjs';

const hsluMode = process.argv.includes('--hslu');
const agentMode = process.argv.includes('--agent');
const localMode = process.argv.includes('--local');
const ragasMode = process.argv.includes('--ragas-dataset');
const INDEXING_WAIT_SECONDS = 900;
const evaluationEnvFile = process.env.RAG_EVAL_ENV_FILE;
const evaluationEnvFileName = evaluationEnvFile?.split(/[\\/]/).at(-1);
const composeOverlayByEnvFile = {
  '.env.dev_test': 'compose.dev_test.yaml',
  '.env.dev_test_2': 'compose.dev_test_2.yaml',
};

if (hsluMode && agentMode) {
  throw new Error('The HSLU and agent evaluations must be run separately.');
}
if (ragasMode && (!hsluMode || !localMode || agentMode)) {
  throw new Error('RAGAS dataset collection requires the local HSLU evaluation mode.');
}
if (evaluationEnvFile && !composeOverlayByEnvFile[evaluationEnvFileName]) {
  throw new Error('RAG_EVAL_ENV_FILE must name .env.dev_test or .env.dev_test_2.');
}

function loadDotEnv(contents) {
  const values = {};
  for (const line of contents.split(/\r?\n/)) {
    const match = line.match(/^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*?)\s*$/);
    if (!match || match[1].startsWith('#')) continue;
    values[match[1]] = match[2].replace(/^(['"])(.*)\1$/, '$2');
  }
  return values;
}

function runPsql(sql) {
  const composeArgs = ['compose'];
  if (evaluationEnvFile) {
    composeArgs.push(
      '--env-file', '.env',
      '--env-file', evaluationEnvFile,
      '-f', 'compose.yaml',
      '-f', composeOverlayByEnvFile[evaluationEnvFileName],
    );
  }
  const result = spawnSync('docker', [
    ...composeArgs,
    'exec', '-T', 'postgres', 'sh', '-c',
    'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"',
  ], { input: sql, encoding: 'utf8' });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    throw new Error(`Could not clean up the temporary evaluation data: ${result.stderr.trim()}`);
  }
}

function configureEvaluationEnvironment(env) {
  const telemetryDisabled = {
    PROMPTFOO_DISABLE_TELEMETRY: '1',
    PROMPTFOO_DISABLE_UPDATE: '1',
  };
  if (localMode) {
    if (!env.KEYCLOAK_ADMIN_PASSWORD) {
      throw new Error('Set KEYCLOAK_ADMIN_PASSWORD in the local .env file.');
    }
    Object.assign(process.env, env, telemetryDisabled, { RAG_PROVIDER: 'ollama' });
    for (const name of Object.keys(process.env)) {
      if (name.startsWith('INFOMANIAK_')) delete process.env[name];
    }
    return;
  }

  const required = [
    'KEYCLOAK_ADMIN_PASSWORD',
    'INFOMANIAK_AI_API_KEY',
    'INFOMANIAK_AI_PRODUCT_ID',
    'INFOMANIAK_AI_CHAT_MODEL',
    'INFOMANIAK_AI_EMBEDDING_MODEL',
    'INFOMANIAK_AI_RERANK_MODEL',
  ];
  const missing = required.filter((name) => !env[name] || /^(replace-with|change-me)/i.test(env[name]));
  if (missing.length) {
    throw new Error(`Configure these values in .env before a live eval: ${missing.join(', ')}`);
  }
  if (env.RAG_PROVIDER !== 'infomaniak') {
    throw new Error('Set RAG_PROVIDER=infomaniak in .env before a live eval.');
  }
  Object.assign(process.env, env, telemetryDisabled);
}

async function uploadAndIndexFile(session, workspaceId, source, onUploaded) {
  const csrf = await session.get('/api/csrf');
  const form = new FormData();
  const content = source.content ?? Buffer.from(source.text, 'utf8');
  form.set('file', new Blob([content], { type: source.contentType || 'text/plain' }), source.source);
  const uploadResponse = await session.fetch(new URL('/api/uploads', session.appUrl), {
    method: 'POST',
    headers: {
      'X-XSRF-TOKEN': csrf.token,
      'X-Workspace-ID': workspaceId,
    },
    body: form,
  });
  const uploaded = await session.json(uploadResponse);
  onUploaded(uploaded.key);

  const jobCsrf = await session.get('/api/csrf');
  const job = await session.post('/api/indexing-jobs/s3', { key: uploaded.key }, {
    'X-XSRF-TOKEN': jobCsrf.token,
    'X-Workspace-ID': workspaceId,
  });
  let approvalRequested = false;
  for (let attempt = 0; attempt < INDEXING_WAIT_SECONDS; attempt++) {
    const status = await session.get(`/api/indexing-jobs/${job.id}`, {
      'X-Workspace-ID': workspaceId,
    });
    if (status.status === 'AWAITING_APPROVAL' && !approvalRequested) {
      await session.approveIndexingJob(workspaceId, job.id);
      approvalRequested = true;
    }
    if (status.status === 'COMPLETED') return uploaded.key;
    if (isTerminalIndexingFailure(status.status)) {
      throw new Error(
        `Synthetic S3 indexing ended in ${status.status} for ${source.source}; provider error details are omitted.`);
    }
    if (attempt % 30 === 0) {
      console.log(`Waiting for local indexing of ${source.source} (${status.status}/${status.stage || 'unknown'}).`);
    }
    await new Promise((resolve) => setTimeout(resolve, 1_000));
  }
  throw new Error(`Synthetic S3 indexing timed out for ${source.source}.`);
}

const env = loadDotEnv(await readFile('.env', 'utf8'));
if (process.env.RAG_EVAL_ENV_FILE) {
  Object.assign(env, loadDotEnv(await readFile(process.env.RAG_EVAL_ENV_FILE, 'utf8')));
}
configureEvaluationEnvironment(env);

const workspaceName = `Promptfoo live eval ${randomUUID()}`;
let workspaceId;
let cleanupError;
let session;
const uploadedKeys = [];
let ragasQuestions = [];

try {
  session = new RagSession();
  await session.login();
  const pipeline = await session.get('/api/pipeline-info');
  if (localMode) {
    assertLocalModelPipeline(pipeline);
  } else if (env.RAG_PROVIDER === 'infomaniak') {
    const missingInfomaniakRoutes = [];
    if (pipeline.provider !== 'Infomaniak AI') missingInfomaniakRoutes.push('provider');
    if (pipeline.embeddingService !== 'OpenAI-compatible Embeddings API') {
      missingInfomaniakRoutes.push('embeddings');
    }
    if (pipeline.rerankService !== 'Cohere-compatible Rerank API') {
      missingInfomaniakRoutes.push('reranking');
    }
    if (pipeline.chatService !== 'OpenAI-compatible Chat Completions API') {
      missingInfomaniakRoutes.push('chat');
    }
    if (missingInfomaniakRoutes.length) {
      throw new Error(
        `Infomaniak evaluation refused: pipeline-info does not report Infomaniak for ${missingInfomaniakRoutes.join(', ')}.`,
      );
    }
  }
  const corpusDirectory = new URL('../evaluation-documents/hslu/', import.meta.url);
  const sources = hsluMode
    ? await loadEvaluationCorpus(corpusDirectory)
    : [
        {
          source: 'promptfoo-observatory.txt',
          text: 'The Alpine observatory test marker is ORBIT-731. The project start month is April.',
        },
        {
          source: 'promptfoo-calibration.txt',
          text: 'The telescope calibration interval is exactly 17 days.',
        },
        ...(agentMode
          ? [
              {
                source: 'promptfoo-observatory-operations.txt',
                text: await readFile('tests/promptfoo/evaluation-scenarios/synthetic-planner-seed.txt', 'utf8'),
              },
              {
                source: 'leave-policy-2025.txt',
                text: 'Leave requests must be submitted at least 10 calendar days in advance. Managers approve all leave requests.',
                s3: true,
              },
              {
                source: 'leave-policy-2026.txt',
                text: 'Leave requests must be submitted at least 5 calendar days in advance. Managers approve all leave requests.',
                s3: true,
              },
            ]
          : []),
      ];
  if (ragasMode) {
    const errorsDirectory = new URL('../evaluation-documents/rag-error-cases/', import.meta.url);
    const errorSources = await loadEvaluationCorpus(errorsDirectory);
    ragasQuestions = [
      ...await loadRagasQuestions(corpusDirectory, sources),
      ...await loadRagasQuestions(errorsDirectory, errorSources),
    ];
    sources.push(...errorSources);
  }
  const workspace = await session.createWorkspace(workspaceName);
  if (!/^[0-9a-f-]{36}$/i.test(workspace.id || '')) {
    throw new Error('The local RAG API returned an invalid workspace ID.');
  }
  workspaceId = workspace.id;
  process.env.PROMPTFOO_WORKSPACE_ID = workspaceId;

  for (const source of sources) {
    if (source.s3) {
      await uploadAndIndexFile(session, workspaceId, source, (key) => uploadedKeys.push(key));
    } else {
      await session.indexText(workspaceId, source.source, source.text);
    }
  }

  if (ragasMode) {
    const records = [];
    for (const item of ragasQuestions) {
      const csrf = await session.get('/api/csrf');
      const answer = await session.post('/api/query', { question: item.user_input }, {
        'X-XSRF-TOKEN': csrf.token,
        'X-Workspace-ID': workspaceId,
      });
      const sources = answer.sources || [];
      if (!sources.some((source) => source.source?.endsWith(item.source))) {
        throw new Error(`RAGAS case did not retrieve its expected fixture: ${item.source}.`);
      }
      const retrievedContexts = sources
        .map((source) => source.excerpt)
        .filter((excerpt) => typeof excerpt === 'string' && excerpt.trim());
      if (!answer.answer?.trim() || retrievedContexts.length === 0) {
        throw new Error(`RAGAS case returned no answer or retrieved passage for ${item.source}.`);
      }
      records.push({
        user_input: item.user_input,
        response: answer.answer,
        retrieved_contexts: retrievedContexts,
        reference: item.reference,
      });
      console.log(`Collected local RAGAS case for ${item.source}.`);
    }

    const datasetPath = new URL('../results/ragas/hslu-live-dataset.json', import.meta.url);
    await mkdir(new URL('../results/ragas/', import.meta.url), { recursive: true });
    await writeFile(datasetPath, `${JSON.stringify(records, null, 2)}\n`, 'utf8');
    console.log('Saved the local HSLU RAGAS dataset to tests/results/ragas/hslu-live-dataset.json.');
  } else {
    const npm = process.platform === 'win32' ? 'npm.cmd' : 'npm';
    const config = hsluMode
      ? 'tests/promptfoo/config/promptfoo-hslu.yaml'
      : agentMode
        ? 'tests/promptfoo/config/promptfoo-agent.yaml'
        : 'tests/promptfoo/config/promptfoo.yaml';
    const args = [
      'exec', '--prefix', 'tests/promptfoo', '--', 'promptfoo', 'eval',
      '--config', config, '--no-cache', '--no-share', '--no-write',
      ...(localMode ? ['--max-concurrency', '1'] : []),
      ...process.argv.slice(2).filter((argument) =>
        !['--hslu', '--agent', '--local', '--ragas-dataset'].includes(argument)),
    ];
    const result = spawnSync(npm, args, {
      stdio: 'inherit',
      env: process.env,
    });
    if (result.error) throw result.error;
    if (result.status !== 0) process.exitCode = result.status || 1;
  }
} finally {
  if (workspaceId) {
    for (const key of uploadedKeys) {
      let deletionError;
      for (let attempt = 0; attempt < 3; attempt++) {
        try {
          const csrf = await session.get('/api/csrf');
          const response = await session.fetch(
            new URL(`/api/uploads?${new URLSearchParams({ key })}`, session.appUrl),
            {
              method: 'DELETE',
              headers: {
                'X-XSRF-TOKEN': csrf.token,
                'X-Workspace-ID': workspaceId,
              },
            },
          );
          if (response.status !== 204) {
            throw new Error(`Could not delete a synthetic uploaded object (HTTP ${response.status}).`);
          }
          deletionError = undefined;
          break;
        } catch (error) {
          deletionError = error;
          if (attempt < 2) {
            await new Promise((resolve) => setTimeout(resolve, 500 * (attempt + 1)));
          }
        }
      }
      if (deletionError) cleanupError = deletionError;
    }
    if (!cleanupError) {
      try {
        runPsql([
          'BEGIN;',
          `DELETE FROM indexing_jobs WHERE workspace_id = '${workspaceId}'::uuid;`,
          `DELETE FROM documents WHERE workspace_id = '${workspaceId}'::uuid;`,
          `DELETE FROM workspaces WHERE id = '${workspaceId}'::uuid AND name = '${workspaceName}';`,
          'COMMIT;',
        ].join('\n'));
        console.log('Removed temporary Promptfoo workspace records.');
      } catch (error) {
        cleanupError = error;
      }
    } else {
      console.error('Skipping temporary workspace cleanup because an uploaded object could not be deleted.');
    }
  }
}

if (cleanupError) {
  console.error(cleanupError.message);
  process.exitCode = 1;
}
