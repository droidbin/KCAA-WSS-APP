// Fails when a signing key, Firebase config or private key is committed. This repository is public.
// Usage: node scripts/ci/check-secrets.mjs
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { basename, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const FORBIDDEN_NAMES = [
  /^google-services\.json$/,
  /^keystore\.properties$/,
  /\.(jks|keystore|p12|pfx)$/,
  /service-account.*\.json$/,
  /firebase-adminsdk.*\.json$/,
];
// A header followed by key material, with a real or a JSON escaped line break.
const PRIVATE_KEY = /-----BEGIN [A-Z ]*PRIVATE KEY-----(\r?\n|\\r|\\n)+[A-Za-z0-9+/]{40}/;

export function listTrackedFiles(rootDir = process.cwd()) {
  return execFileSync('git', ['ls-files', '-z'], { cwd: rootDir, encoding: 'utf8' }).split('\0').filter(Boolean);
}

export function findCommittedSecrets(files, read, rootDir = process.cwd()) {
  const content = read ?? ((path) => readFileSync(join(rootDir, path), 'latin1'));
  return files.filter(
    (path) => FORBIDDEN_NAMES.some((name) => name.test(basename(path))) || PRIVATE_KEY.test(content(path)),
  );
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const found = findCommittedSecrets(listTrackedFiles());
  for (const path of found) console.error(`::error file=${path}::Secret file or private key is committed.`);
  if (found.length > 0) process.exitCode = 1;
  else console.log('No committed signing keys or Firebase config.');
}
