import { test } from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync, verify } from 'node:crypto';
import { signature, publish, checkInput } from './rustore.mjs';

const options = { apk: Buffer.from('mock apk'), changes: 'Новые серии', credentials: {}, mode: 'draft' };

function mock({ draft = false, active = true, failed = false } = {}) {
  const calls = [];
  async function call(path, settings) {
    calls.push(path);
    if (path === '/auth/') return { jwe: 'mock' };
    assert.equal(settings.token, 'mock');
    if (path.includes('=ACTIVE&')) return { content: active ? [{ versionStatus: 'ACTIVE' }] : [] };
    if (path.includes('=DRAFT&')) return { content: draft ? [{}] : [] };
    if (path.endsWith('/version')) {
      assert.deepEqual(settings.data, { whatsNew: options.changes, publishType: 'MANUAL' });
      return 123;
    }
    if (path.includes('/123/apk?')) {
      assert.equal(settings.data.get('file').size, options.apk.length);
      if (failed) throw new Error('upload failed');
    } else assert.match(path, /\/123\/commit\?priorityUpdate=0$/);
  }
  return { calls, call };
}

test('check runs without network and rejects invalid input', async () => {
  await publish({ mode: 'check' }, () => assert.fail());
  assert.throws(() => checkInput('../file', 'draft'));
  assert.throws(() => checkInput('1.2.3', 'manual'));
});
test('RuStore signature verifies against a disposable test key', () => {
  const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const key = privateKey.export({ format: 'der', type: 'pkcs8' }).toString('base64');
  const body = signature('42', key);
  assert.ok(verify('RSA-SHA512', Buffer.from('42' + body.timestamp), publicKey, Buffer.from(body.signature, 'base64')));
});
test('do not create a first release or replace a draft', async () => {
  for (const flags of [{ active: false }, { draft: true }]) {
    const server = mock(flags);
    await assert.rejects(publish(options, server.call));
    assert.ok(!server.calls.some(p => p.endsWith('/version')));
  }
});
test('upload and stop at draft by default', async () => {
  const server = mock();
  await publish(options, server.call);
  assert.match(server.calls.at(-1), /apk\?/);
});
test('review only follows a successful upload', async () => {
  const server = mock();
  const review = { ...options, mode: 'review' };
  await publish(review, server.call);
  assert.match(server.calls.at(-1), /commit\?/);
  const fail = mock({ failed: true });
  await assert.rejects(publish(review, fail.call));
  assert.match(fail.calls.at(-1), /apk\?/);
});
