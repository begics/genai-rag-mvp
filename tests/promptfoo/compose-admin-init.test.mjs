import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

test('Keycloak admin init remains safe for an existing realm', async () => {
  const compose = await readFile(
    new URL('../../compose.yaml', import.meta.url),
    'utf8',
  );
  const adminInit = await readFile(
    new URL('../../platform-core/auth/keycloak/init/admin-init.sh', import.meta.url),
    'utf8',
  );
  assert.match(compose, /keycloak-admin-init:[\s\S]*?admin-init\.sh/);
  assert.match(adminInit, /realm already initialized; skipping bootstrap updates/s);
  assert.match(adminInit, /rag\/\.well-known\/openid-configuration/s);
});
