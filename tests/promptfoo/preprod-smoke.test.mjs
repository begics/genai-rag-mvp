import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

test('pre-production smoke checks routing and cleans up its upload', async () => {
  const script = await readFile(
    new URL('../../scripts/testing/preprod-smoke.cjs', import.meta.url),
    'utf8',
  );
  assert.match(script, /pipeline\.provider !== "infomaniak"/);
  assert.match(script, /apiRequest\(page, `\/api\/uploads\?key=/);
  assert.match(script, /PREPROD_SMOKE_BASE_URL/);
});
