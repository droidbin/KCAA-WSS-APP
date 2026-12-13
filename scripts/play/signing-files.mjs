// Writes the temporary signing files for `bundleRelease`, and removes them again.
// Usage: node scripts/play/signing-files.mjs write|cleanup
import { chmodSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const REQUIRED = [
  'ANDROID_KEYSTORE_BASE64',
  'ANDROID_KEYSTORE_PASSWORD',
  'ANDROID_KEY_ALIAS',
  'ANDROID_KEY_PASSWORD',
  // Without it the bundle builds, but push notifications are silently switched off.
  'GOOGLE_SERVICES_JSON_BASE64',
];

function paths({ env, rootDir }) {
  return {
    keystorePath: join(env.RUNNER_TEMP || tmpdir(), 'play-upload-key.jks'),
    propertiesPath: join(rootDir, 'keystore.properties'),
    googleServicesPath: join(rootDir, 'app/google-services.json'),
  };
}

/** java.util.Properties reads Latin-1 and treats backslashes and leading spaces specially. */
function escapeProperty(value) {
  return value
    .replace(/\\/g, '\\\\')
    .replace(/\n/g, '\\n')
    .replace(/\r/g, '\\r')
    .replace(/^ /, '\\ ')
    .replace(/[^\x20-\x7e]/g, (c) => `\\u${c.charCodeAt(0).toString(16).padStart(4, '0')}`);
}

function writePrivate(path, content) {
  writeFileSync(path, content, { mode: 0o600 });
  chmodSync(path, 0o600);
}

export function writeSigningFiles({ env = process.env, rootDir = process.cwd() } = {}) {
  const missing = REQUIRED.filter((name) => !env[name]);
  if (missing.length > 0) {
    throw new Error(`Missing required secret(s): ${missing.join(', ')}`);
  }

  const googleServices = Buffer.from(env.GOOGLE_SERVICES_JSON_BASE64, 'base64').toString('utf8');
  const gradle = join(rootDir, 'app/build.gradle.kts');
  let applicationId = 'kr.or.kcaa.gwangju.portal';
  try {
    applicationId = readFileSync(gradle, 'utf8').match(/applicationId\s*=\s*"([^"]+)"/)?.[1] ?? applicationId;
  } catch {
    // keep the default
  }
  if (!googleServices.includes(`"${applicationId}"`)) {
    throw new Error(`Decoded google-services.json has no entry for ${applicationId}.`);
  }

  const files = paths({ env, rootDir });
  writePrivate(files.keystorePath, Buffer.from(env.ANDROID_KEYSTORE_BASE64, 'base64'));
  writePrivate(files.googleServicesPath, googleServices);
  const properties = {
    RELEASE_STORE_FILE: files.keystorePath,
    RELEASE_STORE_PASSWORD: env.ANDROID_KEYSTORE_PASSWORD,
    RELEASE_KEY_ALIAS: env.ANDROID_KEY_ALIAS,
    RELEASE_KEY_PASSWORD: env.ANDROID_KEY_PASSWORD,
  };
  writePrivate(
    files.propertiesPath,
    Object.entries(properties).map(([k, v]) => `${k}=${escapeProperty(v)}\n`).join(''),
  );
  return files;
}

export function cleanupSigningFiles({ env = process.env, rootDir = process.cwd() } = {}) {
  for (const path of Object.values(paths({ env, rootDir }))) {
    rmSync(path, { force: true });
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const command = process.argv[2];
  try {
    if (command === 'write') writeSigningFiles();
    else if (command === 'cleanup') cleanupSigningFiles();
    else throw new Error('Usage: signing-files.mjs write|cleanup');
  } catch (error) {
    console.error(`::error::${error.message}`);
    process.exitCode = 1;
  }
}
