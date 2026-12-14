// node --test scripts/ci/*.test.mjs
import assert from 'node:assert/strict';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

import { findCommittedSecrets, listTrackedFiles } from './check-secrets.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const scan = (files) => findCommittedSecrets(Object.keys(files), (path) => files[path]);

describe('committed secrets', () => {
  it('flags signing and Firebase files by name, in any folder', () => {
    const names = [
      'app/google-services.json',
      'keystore.properties',
      'release-upload-key.jks',
      'keys/upload.keystore',
      'upload.p12',
      'kcaa-service-account-key.json',
      'x-firebase-adminsdk-1.json',
    ];
    assert.deepEqual(scan(Object.fromEntries(names.map((n) => [n, '']))), names);
  });

  it('flags a private key pasted into any file, also when JSON escaped', () => {
    const body = 'MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC7VJTUt9Us8cKj';
    const header = '-----BEGIN ' + 'PRIVATE KEY-----';
    assert.deepEqual(scan({ 'a.txt': `${header}\n${body}\n`, 'b.json': `{"k":"${header}\\n${body}"}` }), [
      'a.txt',
      'b.json',
    ]);
  });

  it('allows the public certificate and code that only names the header', () => {
    assert.deepEqual(
      scan({
        'upload_certificate.pem': '-----BEGIN CERTIFICATE-----\nMIID\n',
        'src.mjs': "if (!key.includes('BEGIN PRIVATE KEY')) throw 1;",
      }),
      [],
    );
  });

  it('finds nothing in this repository', () => {
    const files = listTrackedFiles(root);
    assert.ok(files.includes('app/build.gradle.kts'));
    assert.deepEqual(findCommittedSecrets(files, undefined, root), []);
  });
});
