export function assertLocalModelPipeline(pipeline) {
  const externalRoutes = Object.entries(pipeline)
    .filter(([, value]) => typeof value === 'string' && /infomaniak/i.test(value))
    .map(([name]) => name);
  if (externalRoutes.length) {
    throw new Error(
      `Local eval refused: the running API reports Infomaniak routing for ${externalRoutes.join(', ')}.`,
    );
  }

  const missingLocalRoutes = [];
  if (pipeline.provider !== 'Local Ollama') missingLocalRoutes.push('Ollama provider');
  if (pipeline.embeddingService !== 'Ollama embeddings API') missingLocalRoutes.push('Ollama embeddings');
  if (pipeline.chatService !== 'Ollama chat API') missingLocalRoutes.push('Ollama chat');
  if (!['Local llama.cpp reranking API', 'Local Ollama cross-encoder reranking API']
    .includes(pipeline.rerankService)) {
    missingLocalRoutes.push('local reranking');
  }
  if (!pipeline.agentPlanner?.startsWith('Local Gemma')) missingLocalRoutes.push('local Gemma planner');
  if (missingLocalRoutes.length) {
    throw new Error(
      `Local eval requires local Ollama chat/embeddings, local reranking and the local Gemma planner; `
        + `the running API does not provide: ${missingLocalRoutes.join(', ')}.`,
    );
  }
}
