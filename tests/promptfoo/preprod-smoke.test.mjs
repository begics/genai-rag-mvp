import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

test('provider smoke checks Infomaniak routes and removes its temporary data', async () => {
  const script = await readFile(
    new URL('../../scripts/testing/provider-smoke.cjs', import.meta.url),
    'utf8',
  );
  assert.match(script, /provider: "Infomaniak AI"/);
  assert.match(script, /chatService: "OpenAI-compatible Chat Completions API"/);
  assert.match(script, /apiRequest\(page, `\/api\/uploads\?key=/);
  assert.match(script, /RAG_SMOKE_BASE_URL/);
  assert.match(script, /abstention\.answer\.includes\(syntheticCode\)/);
  assert.match(script, /removeWorkspaceRecords\(workspaceId\)/);
  assert.match(script, /RAG_PREPROD_REMOTE_DIR/);
});

test('environment runner unloads dev_test resources before starting dev_test_2', async () => {
  const script = await readFile(
    new URL('../../scripts/testing/environment-test.sh', import.meta.url),
    'utf8',
  );
  const stopIndex = script.indexOf('stop_dev_test\n\n  echo "Starting isolated Infomaniak-backed dev_test_2 services."');
  const startIndex = script.indexOf('compose_dev_test_2 up -d --build --wait --wait-timeout 1200');
  assert.ok(stopIndex >= 0);
  assert.ok(startIndex > stopIndex);
  assert.match(script, /ollama stop "\$model"/);
  assert.match(script, /-L 127\.0\.0\.1:443:127\.0\.0\.1:443/);
});
