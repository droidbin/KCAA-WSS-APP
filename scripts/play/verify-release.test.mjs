// node --test scripts/play/*.test.mjs
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { after, describe, it } from 'node:test';
import { X509Certificate } from 'node:crypto';
import { fileURLToPath } from 'node:url';

import { verifyRelease } from './verify-release.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const certPath = join(root, 'upload_certificate.pem');
const fingerprint = new X509Certificate(
  (await import('node:fs')).readFileSync(certPath),
).fingerprint256;
const APP_ID = '1:123:android:abc';

const dir = mkdtempSync(join(tmpdir(), 'verify-release-'));
after(() => rmSync(dir, { recursive: true, force: true }));
const googleServicesPath = join(dir, 'google-services.json');
writeFileSync(googleServicesPath, JSON.stringify({
  project_info: { project_number: '123', project_id: 'p' },
  client: [{
    client_info: { mobilesdk_app_id: APP_ID, android_client_info: { package_name: 'kr.or.kcaa.gwangju.portal' } },
    api_key: [{ current_key: 'k' }],
  }],
}));
const bundlePath = join(dir, 'app-release.aab');
writeFileSync(bundlePath, 'aab');

/** Stands in for jarsigner, keytool and unzip. */
const tools = ({ verified = 'jar verified.', signer = fingerprint, resources = `..google_app_id..${APP_ID}..` } = {}) =>
  (command) => {
    if (command === 'jarsigner') return Buffer.from(verified);
    if (command === 'keytool') return Buffer.from(`Signer #1:\n\t SHA256: ${signer}\n`);
    if (command === 'unzip') return Buffer.from(resources);
    throw new Error(`unexpected ${command}`);
  };

const verify = (over = {}, fake = {}) =>
  verifyRelease({ bundlePath, certPath, googleServicesPath, rootDir: root, run: tools(fake), ...over });

describe('verify release bundle', () => {
  it('accepts a bundle signed with the upload key that carries the Firebase app id', () => {
    assert.deepEqual(verify(), { fingerprint, appId: APP_ID });
  });

  it('rejects an unsigned bundle', () => {
    assert.throws(() => verify({}, { verified: 'jar is unsigned.' }), /not signed/);
  });

  it('rejects a bundle signed with another key', () => {
    const other = fingerprint.replace(/^../, fingerprint.startsWith('00') ? '11' : '00');
    assert.throws(() => verify({}, { signer: other }), /upload certificate/);
  });

  it('rejects a bundle built without google-services.json', () => {
    assert.throws(() => verify({}, { resources: 'no firebase here' }), /push/);
  });

  it('fails when a file is missing', () => {
    assert.throws(() => verify({ bundlePath: join(dir, 'none.aab') }), /none\.aab/);
    assert.throws(() => verify({ googleServicesPath: join(dir, 'none.json') }), /none\.json/);
  });
});
