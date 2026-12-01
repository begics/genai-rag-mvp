import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const prePushGate = await readFile(
  new URL('../../scripts/testing/pre-push-dev-test.sh', import.meta.url),
  'utf8',
);
test('uses the relocated package path for the agent evaluation in the pre-push gate', () => {
  assert.match(prePushGate, /deep_agent=true/);
  assert.match(prePushGate, /if \[ "\$deep_agent" = true \]/);
  assert.match(prePushGate, /npm --prefix tests\/promptfoo run eval:agent:local/);
});

test('pre-push gate runs the compose config check', () => {
  assert.match(prePushGate, /docker compose --env-file/);
});
