import { RagSession } from './rag-session.mjs';

export default class AgentProvider {
  constructor(options = {}) {
    this.providerId = options.id || 'rag-local-agent-live';
    this.sessionPromise = undefined;
  }

  id() {
    return this.providerId;
  }

  async callApi(question) {
    const workspaceId = process.env.PROMPTFOO_WORKSPACE_ID;
    if (!workspaceId) {
      return { error: 'Run the live agent evaluation through npm --prefix tests/promptfoo run eval:agent:live.' };
    }

    this.sessionPromise ??= (async () => {
      const session = new RagSession();
      await session.login();
      return session;
    })();

    try {
      const session = await this.sessionPromise;
      const result = await session.postWithCsrf('/api/agent/query', { question }, {
        'X-Workspace-ID': workspaceId,
      });
      return {
        output: result.answer,
        metadata: {
          sources: result.sources || [],
          steps: result.steps || [],
          comparison: result.comparison || null,
        },
      };
    } catch (error) {
      this.sessionPromise = undefined;
      return { error: error.message };
    }
  }
}
