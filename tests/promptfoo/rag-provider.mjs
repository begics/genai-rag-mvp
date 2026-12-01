import { RagSession } from './rag-session.mjs';

export default class RagProvider {
  constructor(options = {}) {
    this.providerId = options.id || 'rag-local-live';
    this.sessionPromise = undefined;
  }

  id() {
    return this.providerId;
  }

  async callApi(question) {
    const workspaceId = process.env.PROMPTFOO_WORKSPACE_ID;
    if (!workspaceId) {
      return { error: 'Run the live evaluation through npm --prefix tests/promptfoo run eval:rag:live.' };
    }

    this.sessionPromise ??= (async () => {
      const session = new RagSession();
      await session.login();
      return session;
    })();

    try {
      const session = await this.sessionPromise;
      const result = await session.postWithCsrf('/api/query', { question }, {
        'X-Workspace-ID': workspaceId,
      });
      return {
        output: result.answer,
        metadata: { sources: result.sources || [] },
      };
    } catch (error) {
      this.sessionPromise = undefined;
      return { error: error.message };
    }
  }
}
