// Fails unless a release bundle is signed with the expected upload key and carries the Firebase config.
// Usage: node scripts/play/verify-release.mjs <app-release.aab> --cert <certificate.pem>
import { execFileSync } from 'node:child_process';
import { X509Certificate } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { readApplicationId, validateGoogleServices } from './signing-files.mjs';

const runTool = (command, args) => execFileSync(command, args, { maxBuffer: 64 * 1024 * 1024 });

export function verifyRelease({
  bundlePath,
  certPath,
  rootDir = process.cwd(),
  googleServicesPath = join(rootDir, 'app/google-services.json'),
  run = runTool,
}) {
  for (const path of [bundlePath, certPath, googleServicesPath]) {
    if (!existsSync(path)) throw new Error(`File not found: ${path}`);
  }

  // jarsigner exits 0 for an unsigned file, so its output is what counts.
  if (!run('jarsigner', ['-verify', bundlePath]).toString().includes('jar verified')) {
    throw new Error(`${bundlePath} is not signed.`);
  }

  const { fingerprint256: fingerprint } = new X509Certificate(readFileSync(certPath));
  const printed = run('keytool', ['-J-Duser.language=en', '-printcert', '-jarfile', bundlePath]).toString();
  if (!printed.toUpperCase().includes(fingerprint)) {
    throw new Error(`${bundlePath} is not signed with the upload certificate ${certPath} (${fingerprint}).`);
  }

  const appId = validateGoogleServices(readFileSync(googleServicesPath, 'utf8'), readApplicationId(rootDir));
  // Without the google-services plugin the bundle builds, but has no Firebase string resources.
  if (!run('unzip', ['-p', bundlePath, 'base/resources.pb']).includes(appId)) {
    throw new Error(`${bundlePath} has no Firebase app id, so push would be switched off.`);
  }
  return { fingerprint, appId };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [bundlePath, flag, certPath] = process.argv.slice(2);
  try {
    if (!bundlePath || flag !== '--cert' || !certPath) {
      throw new Error('Usage: verify-release.mjs <bundle.aab> --cert <certificate.pem>');
    }
    const { fingerprint } = verifyRelease({ bundlePath, certPath });
    console.log(`Verified ${bundlePath}: signed with ${fingerprint}, Firebase config present.`);
  } catch (error) {
    console.error(`::error::${error.message}`);
    process.exitCode = 1;
  }
}
