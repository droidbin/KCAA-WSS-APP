// Google Play Android Developer API v3 publisher. No dependencies.
import { createSign } from 'node:crypto';
import { appendFileSync, existsSync, readFileSync, statSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const ANDROID_PUBLISHER_SCOPE = 'https://www.googleapis.com/auth/androidpublisher';
// Fixed on purpose: the signed assertion is never sent to a URL taken from the key file.
export const TOKEN_URI = 'https://oauth2.googleapis.com/token';
const API = 'https://androidpublisher.googleapis.com/androidpublisher/v3/applications';
const UPLOAD_API = 'https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications';

const MODES = ['upload_draft', 'publish_release', 'status_only'];
const TRACKS = ['internal', 'alpha', 'beta', 'production'];
const NOTES_LIMIT = 500;

export function validateRunGuard({ mode, track, confirmPublish, userFraction, eventName } = {}) {
  const guard = { mode: mode || 'upload_draft', track: track || 'internal', releaseStatus: 'draft' };
  if (!MODES.includes(guard.mode)) {
    throw new Error(`Invalid mode "${guard.mode}". Expected: ${MODES.join(', ')}.`);
  }
  if (!TRACKS.includes(guard.track)) {
    throw new Error(`Invalid track "${guard.track}". Expected: ${TRACKS.join(', ')}.`);
  }
  if (guard.mode !== 'upload_draft' && eventName !== 'workflow_dispatch') {
    throw new Error(`Safety guard: mode "${guard.mode}" is only allowed on workflow_dispatch.`);
  }
  if (eventName !== 'workflow_dispatch' && eventName !== 'release') {
    throw new Error(`Safety guard: unsupported event "${eventName ?? ''}".`);
  }
  if (guard.mode !== 'publish_release') return guard;

  if (confirmPublish !== true && confirmPublish !== 'true') {
    throw new Error('Safety guard blocked publish: mode "publish_release" requires confirm_publish=true.');
  }
  guard.releaseStatus = 'completed';
  if (userFraction !== undefined && String(userFraction).trim() !== '') {
    const fraction = Number(userFraction);
    if (!(fraction > 0 && fraction < 1)) {
      throw new Error('Invalid user_fraction: must be greater than 0 and less than 1.');
    }
    if (guard.track !== 'production') {
      throw new Error('user_fraction (staged rollout) is only supported on the production track.');
    }
    guard.releaseStatus = 'inProgress';
    guard.userFraction = fraction;
  }
  return guard;
}

export function emitMask(value, writeOut) {
  for (const line of String(value ?? '').split(/\r?\n/)) {
    const text = line.trim();
    if (text.length >= 8 && !text.startsWith('-----')) writeOut(`::add-mask::${text}`);
  }
}

export function redactSecrets(text, secrets = []) {
  let out = String(text ?? '');
  const known = secrets
    .flatMap((s) => [s, ...String(s ?? '').split(/\r?\n/)])
    .filter((s) => typeof s === 'string' && s.length >= 8 && !s.startsWith('-----'))
    .sort((a, b) => b.length - a.length);
  for (const secret of known) out = out.split(secret).join('[REDACTED]');
  return out
    .replace(/-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----/g, '[REDACTED]')
    .replace(/("(?:private_key|access_token|assertion)"\s*:\s*")[^"]*"/g, '$1[REDACTED]"')
    .replace(/(Bearer\s+)[A-Za-z0-9._~+/=-]{8,}/g, '$1[REDACTED]')
    .replace(/ya29\.[A-Za-z0-9._-]+/g, '[REDACTED]');
}

// trim() also removes a UTF-8 BOM. A JSON string that itself holds JSON is unwrapped once.
function parseKeyJson(text) {
  const value = JSON.parse(text.trim());
  return typeof value === 'string' ? JSON.parse(value.trim()) : value;
}

// The parser message can quote the input, so only known phrases and numbers are copied out of it.
function describeSyntaxError(message) {
  const reason =
    message.match(
      /^(?:Unexpected (?:token|end of JSON input|number|string|non-whitespace character after JSON)|Expected (?:',' or '[\]}]'|':'|property name or '\}'|double-quoted property name)(?: after (?:property value|array element|property name))?|Unterminated string|Bad (?:control character|escaped character|Unicode escape))/,
    )?.[0] ?? 'unrecognized parser error';
  const position = message.match(/at position (\d+)(?: \(line \d+ column \d+\))?$/)?.[0] ?? '(position not reported)';
  return `${reason} ${position}`;
}

function describeUnparsableKey(raw, error) {
  return [
    `len=${raw.length}`,
    `firstCode=${raw.length ? raw.charCodeAt(0) : null}`,
    `lastCode=${raw.length ? raw.charCodeAt(raw.length - 1) : null}`,
    `lines=${raw.split(/\r\n|\r|\n/).length}`,
    `SyntaxError: ${describeSyntaxError(error.message)}`,
  ].join(', ');
}

export function parseServiceAccountKey(raw) {
  if (!raw?.trim()) throw new Error('Missing required secret GOOGLE_PLAY_SERVICE_ACCOUNT_KEY.');
  let key;
  try {
    key = parseKeyJson(raw);
  } catch (error) {
    try {
      key = parseKeyJson(Buffer.from(raw.trim(), 'base64').toString('utf8'));
    } catch {
      // The diagnostics describe the secret as stored, not the Base64 attempt.
      throw new Error(
        `Invalid GOOGLE_PLAY_SERVICE_ACCOUNT_KEY: not valid JSON or Base64 JSON (${describeUnparsableKey(raw, error)}).`,
      );
    }
  }
  if (!key?.client_email || !String(key.private_key ?? '').includes('PRIVATE KEY')) {
    throw new Error('Invalid GOOGLE_PLAY_SERVICE_ACCOUNT_KEY: missing client_email or private_key.');
  }
  return {
    client_email: key.client_email,
    private_key: key.private_key.replace(/\\n/g, '\n'),
    private_key_id: key.private_key_id,
  };
}

export function createServiceAccountJwt(account, { nowSec = Math.floor(Date.now() / 1000) } = {}) {
  const encode = (value) => Buffer.from(JSON.stringify(value)).toString('base64url');
  const header = { alg: 'RS256', typ: 'JWT', kid: account.private_key_id };
  const claims = {
    iss: account.client_email,
    scope: ANDROID_PUBLISHER_SCOPE,
    aud: TOKEN_URI,
    iat: nowSec,
    exp: nowSec + 3600,
  };
  const input = `${encode(header)}.${encode(claims)}`;
  return `${input}.${createSign('RSA-SHA256').update(input).sign(account.private_key, 'base64url')}`;
}

export function readAppVersion(rootDir) {
  const text = readFileSync(join(rootDir, 'app/build.gradle.kts'), 'utf8');
  const read = (pattern, name) => {
    const value = text.match(pattern)?.[1];
    if (!value) throw new Error(`Could not read ${name} from app/build.gradle.kts.`);
    return value;
  };
  return {
    applicationId: read(/^\s*applicationId\s*=\s*"([^"]+)"/m, 'applicationId'),
    versionCode: Number(read(/^\s*versionCode\s*=\s*(\d+)/m, 'versionCode')),
    versionName: read(/^\s*versionName\s*=\s*"([^"]+)"/m, 'versionName'),
  };
}

/** `<ko-KR>…</ko-KR>` blocks, or plain Korean text. A literal "\n" becomes a line break. */
export function parseReleaseNotes(raw) {
  const text = String(raw ?? '').replace(/^﻿/, '').replace(/\r\n/g, '\n').trim();
  if (!text) return [];
  const blocks = [...text.matchAll(/<([a-z]{2,3}(?:-[A-Za-z0-9]+)?)>([\s\S]*?)<\/\1>/g)];
  if (blocks.length > 0) {
    return blocks.map(([, language, body]) => ({ language, text: body.trim() }));
  }
  return [{ language: 'ko-KR', text: text.replace(/\\n/g, '\n') }];
}

export function resolveReleaseNotes({ input, rootDir, versionName }) {
  const file = join(rootDir, `docs/play_release_notes_v${versionName}.txt`);
  let notes = parseReleaseNotes(input);
  if (notes.length === 0 && existsSync(file)) notes = parseReleaseNotes(readFileSync(file, 'utf8'));
  for (const note of notes) {
    if ([...note.text].length > NOTES_LIMIT) {
      throw new Error(`Release notes for ${note.language} exceed ${NOTES_LIMIT} characters.`);
    }
  }
  return notes;
}

function createClient({ fetchImpl, accessToken, packageName, secrets }) {
  return async function call(label, path, { method = 'GET', body, upload, allow404 = false } = {}) {
    const headers = { Authorization: `Bearer ${accessToken}` };
    if (upload) headers['Content-Type'] = 'application/octet-stream';
    else if (body) headers['Content-Type'] = 'application/json';
    const response = await fetchImpl(`${upload ? UPLOAD_API : API}/${packageName}${path}`, {
      method,
      headers,
      body: upload ?? (body ? JSON.stringify(body) : undefined),
    });
    const raw = await response.text();
    if (allow404 && response.status === 404) return null;
    if (!response.ok) {
      throw new Error(`Google Play API ${label} failed (HTTP ${response.status}): ${redactSecrets(raw, secrets)}`);
    }
    return raw.trim() ? JSON.parse(raw) : {};
  };
}

async function getAccessToken(account, { fetchImpl, secrets, mask, nowSec }) {
  const assertion = createServiceAccountJwt(account, { nowSec });
  mask(assertion);
  const response = await fetchImpl(TOKEN_URI, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion }).toString(),
  });
  const raw = await response.text();
  let token;
  try {
    token = JSON.parse(raw).access_token;
  } catch {
    token = undefined;
  }
  if (!response.ok || !token) {
    throw new Error(`Google OAuth2 token exchange failed (HTTP ${response.status}): ${redactSecrets(raw, secrets)}`);
  }
  mask(token);
  return token;
}

const holds = (release, versionCode) => (release.versionCodes ?? []).map(Number).includes(versionCode);

async function updateTrack(call, editId, { guard, version, notes }) {
  const path = `/edits/${editId}/tracks/${guard.track}`;
  const current = (await call('tracks.get', path, { allow404: true }))?.releases ?? [];
  const draftNotes = current.find((r) => r.status === 'draft' && holds(r, version.versionCode))?.releaseNotes;
  const releaseNotes = notes.length > 0 ? notes : (draftNotes ?? []);
  const release = {
    status: guard.releaseStatus,
    versionCodes: [String(version.versionCode)],
    name: version.versionName,
    ...(releaseNotes.length > 0 ? { releaseNotes } : {}),
    ...(guard.userFraction ? { userFraction: guard.userFraction } : {}),
  };
  // tracks.update replaces the whole list, so what users already have is sent back.
  let kept = [];
  if (guard.releaseStatus === 'draft') kept = current.filter((r) => r.status !== 'draft');
  if (guard.releaseStatus === 'inProgress') kept = current.filter((r) => r.status === 'completed');
  await call('tracks.update', path, { method: 'PUT', body: { track: guard.track, releases: [release, ...kept] } });
  return releaseNotes;
}

async function commit(call, editId, { guard }) {
  try {
    await call('edits.commit', `/edits/${editId}:commit`, { method: 'POST' });
    return false;
  } catch (error) {
    // Only a draft may be committed without sending it for review.
    if (guard.releaseStatus !== 'draft' || !error.message.includes('changesNotSentForReview')) throw error;
    await call('edits.commit', `/edits/${editId}:commit?changesNotSentForReview=true`, { method: 'POST' });
    return true;
  }
}

function summary({ guard, eventName, packageName, version, notes, tracks, notSentForReview }) {
  const lines = [
    '## Google Play 실행 요약 / Execution Summary',
    '',
    '| 항목 / Field | 값 / Value |',
    '| --- | --- |',
    `| 실행 모드 / Mode | \`${guard.mode}\` |`,
    `| 트리거 / Event | \`${eventName}\` |`,
    `| 패키지 / Package | \`${packageName}\` |`,
  ];
  if (guard.mode === 'status_only') {
    lines.push('', '| 트랙 / Track | 상태 / Status | versionCode | 이름 / Name |', '| --- | --- | --- | --- |');
    for (const { track, releases = [] } of tracks) {
      if (releases.length === 0) lines.push(`| ${track} | - | - | - |`);
      for (const r of releases) {
        const rollout = r.userFraction ? ` (${r.userFraction * 100}%)` : '';
        lines.push(`| ${track} | ${r.status}${rollout} | ${(r.versionCodes ?? []).join(', ')} | ${r.name ?? '-'} |`);
      }
    }
  } else {
    lines.push(
      `| 트랙 / Track | \`${guard.track}\` |`,
      `| 릴리스 상태 / Status | \`${guard.releaseStatus}\`${guard.userFraction ? ` (${guard.userFraction * 100}%)` : ''} |`,
      `| 버전 / Version | \`${version.versionName}\` (versionCode \`${version.versionCode}\`) |`,
      `| 출시 노트 / Release notes | ${notes.map((n) => n.language).join(', ') || '없음 / none'} |`,
      '',
      guard.releaseStatus === 'draft'
        ? '> 초안만 저장했으며 사용자에게 출시되지 않았습니다. / Saved as a draft only; nothing was released to users.'
        : '> 출시를 Google Play에 반영했습니다(심사 대상일 수 있음). / Release committed to Google Play (it may still be reviewed).',
    );
    if (notSentForReview) {
      lines.push(
        '',
        '> Play Console에서 "검토를 위해 전송"을 직접 눌러야 합니다. / Send the change for review from Play Console.',
      );
    }
  }
  return `${lines.join('\n')}\n`;
}

export async function runPlayPublish({
  mode,
  track,
  confirmPublish,
  userFraction,
  eventName,
  packageName,
  serviceAccountKeyRaw,
  releaseNotesInput = '',
  rootDir = process.cwd(),
  aabPath = join(rootDir, 'app/build/outputs/bundle/release/app-release.aab'),
  summaryPath = '',
  fetchImpl = fetch,
  isGitHubActions = process.env.GITHUB_ACTIONS === 'true',
  writeOut = (line) => process.stdout.write(`${line}\n`),
  nowSec,
}) {
  // Everything that can be refused is checked before the first network call.
  const guard = validateRunGuard({ mode, track, confirmPublish, userFraction, eventName });
  const version = readAppVersion(rootDir);
  if (packageName !== version.applicationId) {
    throw new Error(`PLAY_PACKAGE_NAME must equal the applicationId "${version.applicationId}".`);
  }
  if (guard.mode === 'upload_draft' && !(aabPath && existsSync(aabPath) && statSync(aabPath).size > 0)) {
    throw new Error(`AAB not found or empty: ${aabPath}`);
  }
  const notes =
    guard.mode === 'status_only'
      ? []
      : resolveReleaseNotes({ input: releaseNotesInput, rootDir, versionName: version.versionName });
  const account = parseServiceAccountKey(serviceAccountKeyRaw);

  const secrets = [serviceAccountKeyRaw, account.private_key];
  const mask = (value) => {
    secrets.push(value);
    if (isGitHubActions) emitMask(value, writeOut);
  };
  mask(account.private_key);
  if (account.private_key_id) mask(account.private_key_id);

  try {
    const accessToken = await getAccessToken(account, { fetchImpl, secrets, mask, nowSec });
    const call = createClient({ fetchImpl, accessToken, packageName, secrets });
    const { id: editId } = await call('edits.insert', '/edits', { method: 'POST' });

    let committed = false;
    let tracks = [];
    let releaseNotes = notes;
    let notSentForReview = false;
    try {
      if (guard.mode === 'status_only') {
        tracks = (await call('tracks.list', `/edits/${editId}/tracks`)).tracks ?? [];
      } else {
        const { bundles = [] } = await call('bundles.list', `/edits/${editId}/bundles`);
        const uploaded = bundles.some((b) => Number(b.versionCode) === version.versionCode);
        if (guard.mode === 'upload_draft') {
          if (uploaded) {
            throw new Error(
              `versionCode ${version.versionCode} is already uploaded. Raise versionCode, or use publish_release.`,
            );
          }
          const bundle = await call('bundles.upload', `/edits/${editId}/bundles?uploadType=media`, {
            method: 'POST',
            upload: readFileSync(aabPath),
          });
          if (Number(bundle.versionCode) !== version.versionCode) {
            throw new Error(`Uploaded versionCode ${bundle.versionCode} does not match ${version.versionCode}.`);
          }
        } else if (!uploaded) {
          throw new Error(`versionCode ${version.versionCode} is not on Google Play. Run upload_draft first.`);
        }
        releaseNotes = await updateTrack(call, editId, { guard, version, notes });
        notSentForReview = await commit(call, editId, { guard });
        committed = true;
      }
    } finally {
      if (!committed) {
        await call('edits.delete', `/edits/${editId}`, { method: 'DELETE' }).catch(() => {});
      }
    }

    const markdown = redactSecrets(
      summary({ guard, eventName, packageName, version, notes: releaseNotes, tracks, notSentForReview }),
      secrets,
    );
    if (summaryPath) appendFileSync(summaryPath, markdown);
    return { ...guard, version, summary: markdown };
  } catch (error) {
    const message = redactSecrets(error.message, secrets);
    if (summaryPath) {
      appendFileSync(summaryPath, `## Google Play 실행 실패 / Execution Failed\n\n\`\`\`\n${message}\n\`\`\`\n`);
    }
    throw new Error(message);
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const env = process.env;
  const options = {
    mode: env.PLAY_MODE,
    track: env.PLAY_TRACK,
    confirmPublish: env.PLAY_CONFIRM_PUBLISH,
    userFraction: env.PLAY_USER_FRACTION,
    eventName: env.GITHUB_EVENT_NAME,
  };
  try {
    validateRunGuard(options);
    const result = await runPlayPublish({
      ...options,
      packageName: env.PLAY_PACKAGE_NAME,
      serviceAccountKeyRaw: env.GOOGLE_PLAY_SERVICE_ACCOUNT_KEY,
      releaseNotesInput: env.PLAY_RELEASE_NOTES_KO,
      summaryPath: env.GITHUB_STEP_SUMMARY,
    });
    console.log(`[play] ${result.mode} done.`);
  } catch (error) {
    console.error(`[play] ERROR: ${error.message}`);
    process.exitCode = 1;
  }
}
