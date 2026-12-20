import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { createPrivateKey, sign } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const HOST = 'https://public-api-m.rustore.ru/public';
const VERSIONS = '/v1/application/dev.frame.rezka/version';

export function checkInput(version, mode) {
  if (!/^\d+\.\d+\.\d+$/.test(version) || !['check', 'draft', 'review'].includes(mode)) {
    throw new Error('Usage: node scripts/rustore.mjs X.Y.Z check|draft|review');
  }
}

export function signature(keyId, key, timestamp = new Date().toISOString().replace('Z', '+00:00')) {
  const privateKey = key.includes('BEGIN') ? createPrivateKey(key) :
    createPrivateKey({ key: Buffer.from(key, 'base64'), format: 'der', type: 'pkcs8' });
  if (privateKey.asymmetricKeyType !== 'rsa') throw new Error('RuStore requires an RSA key');
  const bytes = sign('RSA-SHA512', Buffer.from(keyId + timestamp), privateKey);
  return { keyId, timestamp, signature: bytes.toString('base64') };
}

async function api(path, { method = 'POST', data, token } = {}) {
  const headers = {};
  if (token) headers['Public-Token'] = token;
  const multipart = data instanceof FormData;
  if (data && !multipart) headers['Content-Type'] = 'application/json';
  const response = await fetch(HOST + path, {
    method, headers, body: multipart ? data : JSON.stringify(data),
    redirect: 'error', signal: AbortSignal.timeout(multipart ? 180000 : 30000)
  });
  const result = await response.json().catch(() => null);
  if (!response.ok || result?.code !== 'OK') {
    throw new Error(`RuStore ${method} ${path} failed (HTTP ${response.status}). Verify state in Console before retrying.`);
  }
  return result.body;
}

export async function publish({ mode, apk, changes, credentials }, call = api) {
  if (mode === 'check') return;
  if (!['draft', 'review'].includes(mode)) throw new Error('Unknown mode');
  const { jwe: token } = await call('/auth/', { data: credentials });
  if (!token) throw new Error('No token');
  const list = async status => {
    const result = await call(VERSIONS + '?versionStatuses=' + status + '&page=0&size=1', { method: 'GET', token });
    if (!Array.isArray(result?.content)) throw new Error('Unexpected version list');
    return result.content;
  };
  if (!(await list('ACTIVE')).some(v => v.versionStatus === 'ACTIVE')) throw new Error('First release requires RuStore Console');
  if ((await list('DRAFT')).length) throw new Error('An existing draft must be handled in Console first');
  const created = await call(VERSIONS, { data: { whatsNew: changes, publishType: 'MANUAL' }, token });
  const id = created?.versionId ?? created;
  if (!Number.isSafeInteger(id) || id < 1) throw new Error('Check draft ID in Console');
  console.log('RuStore draft', id);
  const form = new FormData();
  form.set('file', new Blob([apk], { type: 'application/vnd.android.package-archive' }), 'Kadr.apk');
  await call(`${VERSIONS}/${id}/apk?isMainApk=true&servicesType=Unknown`, { data: form, token });
  console.log('APK uploaded');
  if (mode === 'review') {
    await call(`${VERSIONS}/${id}/commit?priorityUpdate=0`, { token });
    console.log('Submitted for review. Publication remains manual.');
  }
}

async function main() {
  const [, , version, mode] = process.argv;
  checkInput(version, mode);
  const path = `dist/Kadr-${version}.apk`;
  execFileSync('./scripts/verify-apk.sh', [path, version], { stdio: 'inherit' });
  const changes = readFileSync(`for_release/v${version}/CHANGELOG.md`, 'utf8')
    .replace(/^#.*$/gm, '').replace(/^- /gm, '• ').trim();
  if (!changes || changes.length > 5000) throw new Error('Invalid changelog length');
  if (mode === 'check') return console.log('Local checks passed. No RuStore request was made.');
  const { RUSTORE_KEY_ID: id, RUSTORE_PRIVATE_KEY: key } = process.env;
  if (!id || !key) throw new Error('Missing RuStore credentials');
  let credentials;
  try { credentials = signature(id, key); }
  catch { throw new Error('Invalid RuStore signing key'); }
  await publish({ mode, changes, apk: readFileSync(path), credentials });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch(error => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
