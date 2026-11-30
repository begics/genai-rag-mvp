import assert from 'node:assert/strict';
import test from 'node:test';
import { isTerminalIndexingFailure, RagSession } from './rag-session.mjs';

test('recognizes all terminal indexing failure states', () => {
  for (const status of ['FAILED', 'DEAD_LETTER', 'REJECTED']) {
    assert.equal(isTerminalIndexingFailure(status), true);
  }
  for (const status of ['QUEUED', 'PROCESSING', 'RETRY_WAIT', 'AWAITING_APPROVAL', 'COMPLETED']) {
    assert.equal(isTerminalIndexingFailure(status), false);
  }
});

test('stops text indexing immediately when a job reaches the dead-letter queue', async () => {
  const session = new RagSession();
  session.post = async () => ({ id: 'job-id' });
  session.get = async (path) => path === '/api/csrf'
    ? { token: 'csrf-token' }
    : { status: 'DEAD_LETTER', stage: 'DEAD_LETTER' };

  await assert.rejects(
    session.indexText('workspace-id', 'sample.md', 'sample content'),
    /Indexing failed for sample\.md during DEAD_LETTER/,
  );
});
