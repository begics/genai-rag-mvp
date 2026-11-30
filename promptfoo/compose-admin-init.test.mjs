import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

test('Keycloak admin init remains safe for an existing realm', async () => {
  const compose = await readFile(
    new URL('../compose.yaml', import.meta.url),
    'utf8',
  );
  assert.match(compose, /realm already initialized; skipping bootstrap updates/s);
  assert.match(compose, /rag\/\.well-known\/openid-configuration/s);
});
