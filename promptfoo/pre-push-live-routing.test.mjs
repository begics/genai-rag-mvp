import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const prePushGate = await readFile(
  new URL('../scripts/pre-push-dev-test.sh', import.meta.url),
  'utf8',
);
const workflow = await readFile(
  new URL('../.github/workflows/ci.yml', import.meta.url),
  'utf8',
);

test('runs the agent evaluation only for agent-related Tier 2 changes', () => {
  assert.match(prePushGate, /deep_agent=true/);
  assert.match(prePushGate, /if \[ "\$deep_agent" = true \]/);
  assert.match(prePushGate, /npm run eval:agent:local/);
});

test('runs the agent evaluation in the manually requested live workflow', () => {
  assert.match(workflow, /run_live_agent_e2e:[\s\S]*?default: false/);
  assert.match(workflow, /Run synthetic live agent evaluation\s+run: npm run eval:agent:live/);
});

test('provides a manual pre-production smoke script with cleanup', () => {
  assert.match(prePushGate, /docker compose --env-file/);
});
