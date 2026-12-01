import assert from 'node:assert/strict';
import test from 'node:test';
import { assertLocalModelPipeline } from './local-provider-guard.mjs';

const localPipeline = {
  provider: 'Local Ollama',
  embeddingService: 'Ollama embeddings API',
  rerankService: 'Local llama.cpp reranking API',
  chatService: 'Ollama chat API',
  agentPlanner: 'Local Gemma structured-output planner · gemma4:12b-mlx',
};

test('accepts a fully local model pipeline', () => {
  assert.doesNotThrow(() => assertLocalModelPipeline(localPipeline));
});

test('rejects Infomaniak routing before evaluation setup', () => {
  assert.throws(
    () => assertLocalModelPipeline({ ...localPipeline, rerankService: 'Infomaniak Cohere-compatible Rerank API' }),
    /Infomaniak routing for rerankService/,
  );
});

test('rejects offline demo mode', () => {
  assert.throws(
    () => assertLocalModelPipeline({
      ...localPipeline,
      provider: 'Offline demo mode',
      chatService: 'No external chat LLM call',
    }),
    /requires local Ollama chat\/embeddings/,
  );
});
