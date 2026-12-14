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

/** Buffer.from() silently drops invalid characters, so the secret is checked before decoding. */
function decodeKeystore(base64) {
  const compact = base64.replace(/\s/g, '');
  const bytes = Buffer.from(compact, 'base64');
  const isJks = bytes.length > 4 && bytes.readUInt32BE(0) === 0xfeedfeed;
  const isPkcs12 = bytes.length > 2 && bytes[0] === 0x30; // DER SEQUENCE
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(compact) || !(isJks || isPkcs12)) {
    throw new Error('ANDROID_KEYSTORE_BASE64 is not a base64 encoded JKS or PKCS12 keystore.');
  }
  return bytes;
}

export function readApplicationId(rootDir) {
  const fallback = 'kr.or.kcaa.gwangju.portal';
  try {
    const gradle = readFileSync(join(rootDir, 'app/build.gradle.kts'), 'utf8');
    return gradle.match(/applicationId\s*=\s*"([^"]+)"/)?.[1] ?? fallback;
  } catch {
    return fallback;
  }
}

/** Returns the Firebase app id, or throws when the file could not enable push for this app. */
export function validateGoogleServices(text, applicationId) {
  let config;
  try {
    config = JSON.parse(text);
  } catch {
    // The parser message would quote the file content.
    throw new Error('google-services.json is not valid JSON.');
  }
  const client = config?.client?.find(
    (c) => c?.client_info?.android_client_info?.package_name === applicationId,
  );
  if (!client) {
    throw new Error(`google-services.json has no entry for ${applicationId}.`);
  }
  const required = {
    project_number: config.project_info?.project_number,
    project_id: config.project_info?.project_id,
    mobilesdk_app_id: client.client_info.mobilesdk_app_id,
    api_key: client.api_key?.[0]?.current_key,
  };
  const missing = Object.keys(required).filter((key) => !required[key]);
  if (missing.length > 0) {
    throw new Error(`google-services.json is missing: ${missing.join(', ')}.`);
  }
  return required.mobilesdk_app_id;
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

  const keystore = decodeKeystore(env.ANDROID_KEYSTORE_BASE64);
  const googleServices = Buffer.from(env.GOOGLE_SERVICES_JSON_BASE64, 'base64').toString('utf8');
  validateGoogleServices(googleServices, readApplicationId(rootDir));

  const files = paths({ env, rootDir });
  writePrivate(files.keystorePath, keystore);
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
