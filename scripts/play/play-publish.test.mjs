// node --test scripts/play/*.test.mjs
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createVerify, generateKeyPairSync } from 'node:crypto';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { after, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

import {
  ANDROID_PUBLISHER_SCOPE,
  TOKEN_URI,
  createServiceAccountJwt,
  parseReleaseNotes,
  parseServiceAccountKey,
  readAppVersion,
  redactSecrets,
  resolveReleaseNotes,
  runPlayPublish,
  validateRunGuard,
} from './play-publish.mjs';
import { cleanupSigningFiles, writeSigningFiles } from './signing-files.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const PKG = 'kr.or.kcaa.gwangju.portal';
const TOKEN = 'ya29.test-access-token-value-0123456789';
const { publicKey, privateKey } = generateKeyPairSync('rsa', {
  modulusLength: 2048,
  publicKeyEncoding: { type: 'spki', format: 'pem' },
  privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
});
const KEY_JSON = JSON.stringify({
  type: 'service_account',
  private_key_id: 'kid-abcdef123456',
  private_key: privateKey,
  client_email: 'play-publisher@example.iam.gserviceaccount.com',
  token_uri: 'https://attacker.example/token',
});

const temps = [];
const tempDir = () => {
  const dir = mkdtempSync(join(tmpdir(), 'play-test-'));
  temps.push(dir);
  return dir;
};
after(() => temps.forEach((d) => rmSync(d, { recursive: true, force: true })));

function fakeProject({ versionCode = 31, versionName = '1.12.4', notes = '<ko-KR>\n노트 내용\n</ko-KR>\n' } = {}) {
  const dir = tempDir();
  mkdirSync(join(dir, 'app'), { recursive: true });
  mkdirSync(join(dir, 'docs'));
  writeFileSync(
    join(dir, 'app/build.gradle.kts'),
    `android {\n  defaultConfig {\n    applicationId = "${PKG}"\n    versionCode = ${versionCode}\n    versionName = "${versionName}"\n  }\n}\n`,
  );
  if (notes !== null) writeFileSync(join(dir, `docs/play_release_notes_v${versionName}.txt`), notes);
  writeFileSync(join(dir, 'app.aab'), Buffer.from('PK\x03\x04fake-bundle'));
  return dir;
}

const json = (body, status = 200) =>
  new Response(typeof body === 'string' ? body : JSON.stringify(body), { status });

/** Fake Play API. `tracks` maps track name to releases, `bundles` lists uploaded versionCodes. */
function fakePlay({ tracks = {}, bundles = [], uploadedCode = 31, fail = {} } = {}) {
  const calls = [];
  const fetchImpl = async (url, init = {}) => {
    const method = init.method ?? 'GET';
    calls.push({ url: String(url), method, body: init.body, headers: init.headers });
    for (const [needle, make] of Object.entries(fail)) {
      if (`${method} ${url}`.includes(needle)) {
        const response = make();
        if (response) return response;
      }
    }
    const u = String(url);
    if (u === TOKEN_URI) return json({ access_token: TOKEN });
    if (u.includes('/upload/')) return json({ versionCode: uploadedCode, sha256: 'abc' });
    if (u.endsWith('/edits') && method === 'POST') return json({ id: 'edit1' });
    if (u.includes(':commit')) return json({ id: 'edit1' });
    if (u.endsWith('/bundles')) return json({ bundles: bundles.map((versionCode) => ({ versionCode })) });
    if (u.endsWith('/tracks')) {
      return json({ tracks: Object.entries(tracks).map(([track, releases]) => ({ track, releases })) });
    }
    const track = u.match(/\/tracks\/(\w+)$/)?.[1];
    if (track && method === 'PUT') return json(JSON.parse(init.body));
    if (track) return tracks[track] ? json({ track, releases: tracks[track] }) : json({ error: 'nf' }, 404);
    if (method === 'DELETE') return new Response(null, { status: 204 });
    return json({ error: 'unexpected' }, 500);
  };
  return {
    calls,
    fetchImpl,
    find: (method, needle) => calls.filter((c) => c.method === method && c.url.includes(needle)),
    putReleases: () => JSON.parse(calls.find((c) => c.method === 'PUT').body).releases,
  };
}

function run(overrides = {}, play = fakePlay()) {
  const dir = overrides.rootDir ?? fakeProject();
  const out = [];
  const promise = runPlayPublish({
    mode: 'upload_draft',
    track: 'internal',
    eventName: 'workflow_dispatch',
    packageName: PKG,
    serviceAccountKeyRaw: KEY_JSON,
    rootDir: dir,
    aabPath: join(dir, 'app.aab'),
    summaryPath: join(dir, 'summary.md'),
    fetchImpl: play.fetchImpl,
    isGitHubActions: true,
    writeOut: (line) => out.push(line),
    ...overrides,
  });
  return { promise, play, dir, out };
}

describe('safety guard', () => {
  const base = { mode: 'publish_release', track: 'production', eventName: 'workflow_dispatch' };

  it('defaults to a draft on the internal track', () => {
    const g = validateRunGuard({ eventName: 'workflow_dispatch' });
    assert.equal(g.mode, 'upload_draft');
    assert.equal(g.track, 'internal');
    assert.equal(g.releaseStatus, 'draft');
  });

  it('requires confirm_publish=true for publish_release', () => {
    for (const confirmPublish of [undefined, false, 'false', '', '1', 'yes']) {
      assert.throws(() => validateRunGuard({ ...base, confirmPublish }), /confirm_publish=true/);
    }
    assert.equal(validateRunGuard({ ...base, confirmPublish: 'true' }).releaseStatus, 'completed');
  });

  it('allows only upload_draft outside workflow_dispatch', () => {
    for (const eventName of ['release', 'push', 'pull_request', '']) {
      for (const mode of ['publish_release', 'status_only']) {
        assert.throws(() => validateRunGuard({ mode, eventName, confirmPublish: true }), /workflow_dispatch/);
      }
    }
    assert.equal(validateRunGuard({ mode: 'upload_draft', eventName: 'release' }).releaseStatus, 'draft');
    assert.throws(() => validateRunGuard({ mode: 'upload_draft', eventName: 'push' }), /event/);
  });

  it('stages a rollout only for production with a fraction between 0 and 1', () => {
    const g = validateRunGuard({ ...base, confirmPublish: true, userFraction: '0.1' });
    assert.equal(g.releaseStatus, 'inProgress');
    assert.equal(g.userFraction, 0.1);
    for (const userFraction of ['0', '1', '1.5', 'abc']) {
      assert.throws(() => validateRunGuard({ ...base, confirmPublish: true, userFraction }), /user_fraction/);
    }
    assert.throws(
      () => validateRunGuard({ ...base, track: 'beta', confirmPublish: true, userFraction: '0.1' }),
      /production/,
    );
  });

  it('rejects unknown modes and tracks', () => {
    assert.throws(() => validateRunGuard({ mode: 'ship_it', eventName: 'workflow_dispatch' }), /mode/);
    assert.throws(() => validateRunGuard({ track: 'prod', eventName: 'workflow_dispatch' }), /track/);
  });

  it('blocks before any network call', async () => {
    const { promise, play } = run({ mode: 'publish_release', confirmPublish: false });
    await assert.rejects(promise, /confirm_publish/);
    assert.equal(play.calls.length, 0);
  });
});

describe('auth and redaction', () => {
  it('signs an RS256 JWT for the androidpublisher scope against the fixed token URL', () => {
    const account = parseServiceAccountKey(KEY_JSON);
    const [header, payload, signature] = createServiceAccountJwt(account, { nowSec: 1000 }).split('.');
    const decode = (s) => JSON.parse(Buffer.from(s, 'base64url').toString());
    assert.deepEqual(decode(header), { alg: 'RS256', typ: 'JWT', kid: 'kid-abcdef123456' });
    assert.deepEqual(decode(payload), {
      iss: 'play-publisher@example.iam.gserviceaccount.com',
      scope: ANDROID_PUBLISHER_SCOPE,
      aud: TOKEN_URI,
      iat: 1000,
      exp: 4600,
    });
    assert.equal(ANDROID_PUBLISHER_SCOPE, 'https://www.googleapis.com/auth/androidpublisher');
    assert.equal(TOKEN_URI, 'https://oauth2.googleapis.com/token');
    const verifier = createVerify('RSA-SHA256').update(`${header}.${payload}`);
    assert.ok(verifier.verify(publicKey, Buffer.from(signature, 'base64url')));
  });

  it('rejects a missing or malformed key without echoing it', () => {
    assert.throws(() => parseServiceAccountKey(''), /GOOGLE_PLAY_SERVICE_ACCOUNT_KEY/);
    assert.throws(
      () => parseServiceAccountKey('{"private_key": sekret-value'),
      (e) => /not valid JSON/.test(e.message) && !e.message.includes('sekret'),
    );
    assert.throws(() => parseServiceAccountKey('{"client_email":"a@b"}'), /private_key/);
  });

  it('accepts BOM, double encoded and Base64 forms of the key', () => {
    const expected = parseServiceAccountKey(KEY_JSON);
    const base64 = (text) => Buffer.from(text, 'utf8').toString('base64');
    const forms = {
      bom: `﻿  ${KEY_JSON}\r\n`,
      doubleEncoded: JSON.stringify(KEY_JSON),
      doubleEncodedWithBom: JSON.stringify(`﻿${KEY_JSON}`),
      base64: base64(KEY_JSON),
      base64WithBom: `﻿${base64(`﻿${KEY_JSON}\n`)}\n`,
      base64Wrapped: base64(KEY_JSON).replace(/.{76}/g, '$&\n'),
      base64DoubleEncoded: base64(JSON.stringify(KEY_JSON)),
    };
    for (const [name, raw] of Object.entries(forms)) {
      assert.deepEqual(parseServiceAccountKey(raw), expected, name);
    }
  });

  it('turns literal \\n in the PEM into line breaks', () => {
    const key = { ...JSON.parse(KEY_JSON), private_key: privateKey.replace(/\n/g, '\\n') };
    assert.equal(parseServiceAccountKey(JSON.stringify(key)).private_key, privateKey);
  });

  const parseFailure = (raw) => {
    try {
      parseServiceAccountKey(raw);
    } catch (error) {
      return error.message;
    }
    return assert.fail('expected the key to be rejected');
  };

  it('describes an unparsable key with non secret diagnostics only', () => {
    const raw = '{\n"client_email":"sekret@example.com" "private_key":"SEKRETKEY"}';
    const message = parseFailure(raw);
    assert.match(message, /not valid JSON/);
    assert.ok(message.includes(`len=${raw.length}, firstCode=123, lastCode=125, lines=2`), message);
    assert.match(message, /SyntaxError: Expected ',' or '\}' after property value at position 38 \(line 2 column 37\)/);
    assert.ok(!/sekret|example\.com|client_email|private_key"/i.test(message), message);
  });

  it('never quotes the input, whatever the parser says', () => {
    const inputs = [
      'sekret-value',
      '{"private_key": sekret-value}',
      '"sekret-value',
      '{"a":1} sekret-value',
      JSON.stringify('sekret-value'),
      Buffer.from('sekret-value').toString('base64'),
      `${KEY_JSON}sekret-value`,
      KEY_JSON.slice(0, -20),
    ];
    for (const raw of inputs) {
      const message = parseFailure(raw);
      assert.ok(message.includes(`len=${raw.length},`), message);
      assert.match(message, /SyntaxError: /);
      for (const secret of ['sekret', raw.slice(0, 8), 'BEGIN', 'iam.gserviceaccount', privateKey.split('\n')[1]]) {
        assert.ok(!message.includes(secret), message);
      }
    }
  });

  it('masks the private key, JWT and access token', async () => {
    const { promise, play, out } = run();
    await promise;
    const assertion = new URLSearchParams(play.calls[0].body).get('assertion');
    const masked = out.filter((l) => l.startsWith('::add-mask::'));
    assert.ok(masked.includes(`::add-mask::${assertion}`));
    assert.ok(masked.includes(`::add-mask::${TOKEN}`));
    assert.ok(masked.includes(`::add-mask::${privateKey.split('\n')[1]}`));
    assert.ok(!out.some((l) => !l.startsWith('::add-mask::') && (l.includes(TOKEN) || l.includes(assertion))));
  });

  it('redacts secrets from API errors', async () => {
    const play = fakePlay({
      fail: { 'PUT ': () => json({ error: `bad ${TOKEN} Bearer abcdefghijkl ${privateKey}` }, 400) },
    });
    const { promise } = run({}, play);
    await assert.rejects(promise, (e) => {
      assert.match(e.message, /tracks\.update.*400/);
      assert.ok(!e.message.includes(TOKEN));
      assert.ok(!e.message.includes('abcdefghijkl'));
      assert.ok(!e.message.includes(privateKey.split('\n')[1]));
      return true;
    });
    assert.equal(play.find('DELETE', '/edits/edit1').length, 1);
  });

  it('redacts tracked values and token shaped text', () => {
    assert.equal(redactSecrets('x sekret-123 y', ['sekret-123']), 'x [REDACTED] y');
    assert.ok(!redactSecrets('{"access_token":"ya29.zzz"}').includes('ya29.zzz'));
  });
});

describe('version and release notes', () => {
  it('reads the version from the real build.gradle.kts', () => {
    const version = readAppVersion(root);
    assert.equal(version.applicationId, PKG);
    assert.ok(Number.isInteger(version.versionCode));
    assert.match(version.versionName, /^\d+\.\d+\.\d+$/);
  });

  it('parses language tagged notes and plain text', () => {
    assert.deepEqual(parseReleaseNotes('<ko-KR>\n가\n</ko-KR>\n<en-US>\nA\n</en-US>'), [
      { language: 'ko-KR', text: '가' },
      { language: 'en-US', text: 'A' },
    ]);
    assert.deepEqual(parseReleaseNotes('첫 줄\\n둘째 줄'), [{ language: 'ko-KR', text: '첫 줄\n둘째 줄' }]);
    assert.deepEqual(parseReleaseNotes('  '), []);
  });

  it('prefers the input, then the docs file, and enforces 500 characters', () => {
    const dir = fakeProject();
    assert.equal(resolveReleaseNotes({ input: '직접', rootDir: dir, versionName: '1.12.4' })[0].text, '직접');
    assert.equal(resolveReleaseNotes({ rootDir: dir, versionName: '1.12.4' })[0].text, '노트 내용');
    assert.deepEqual(resolveReleaseNotes({ rootDir: dir, versionName: '9.9.9' }), []);
    assert.throws(() => resolveReleaseNotes({ input: '가'.repeat(501), rootDir: dir, versionName: '1' }), /500/);
  });

  it('accepts the committed notes file for the current version', () => {
    const { versionName } = readAppVersion(root);
    if (!existsSync(join(root, `docs/play_release_notes_v${versionName}.txt`))) return;
    assert.equal(resolveReleaseNotes({ rootDir: root, versionName })[0].language, 'ko-KR');
  });
});

describe('API flow', () => {
  const live = { status: 'completed', versionCodes: ['30'], name: '1.12.3' };

  it('upload_draft: insert, upload, update as draft, commit, keeping the live release', async () => {
    const play = fakePlay({ tracks: { internal: [live, { status: 'draft', versionCodes: ['29'] }] } });
    const { promise, dir } = run({ eventName: 'release' }, play);
    await promise;
    const steps = play.calls.slice(1).map((c) => `${c.method} ${c.url.split(PKG)[1]}`);
    assert.deepEqual(steps, [
      'POST /edits',
      'GET /edits/edit1/bundles',
      'POST /edits/edit1/bundles?uploadType=media',
      'GET /edits/edit1/tracks/internal',
      'PUT /edits/edit1/tracks/internal',
      'POST /edits/edit1:commit',
    ]);
    assert.ok(play.find('POST', 'uploadType=media')[0].url.startsWith('https://androidpublisher.googleapis.com/upload/'));
    assert.deepEqual(play.putReleases(), [
      { status: 'draft', versionCodes: ['31'], name: '1.12.4', releaseNotes: [{ language: 'ko-KR', text: '노트 내용' }] },
      live,
    ]);
    const summary = readFileSync(join(dir, 'summary.md'), 'utf8');
    assert.match(summary, /실행 요약 \/ Execution Summary/);
    assert.match(summary, /draft/);
    assert.ok(!summary.includes(TOKEN));
  });

  it('upload_draft works on a track with no releases yet', async () => {
    const { promise, play } = run();
    await promise;
    assert.equal(play.putReleases().length, 1);
  });

  it('upload_draft refuses a versionCode that is already uploaded', async () => {
    const play = fakePlay({ bundles: [31] });
    await assert.rejects(run({}, play).promise, /already uploaded/);
    assert.equal(play.find('POST', 'uploadType').length, 0);
    assert.equal(play.find('POST', ':commit').length, 0);
    assert.equal(play.find('DELETE', '/edits/edit1').length, 1);
  });

  it('upload_draft retries the commit without review submission when Play asks', async () => {
    const play = fakePlay({
      fail: {
        ':commit': () =>
          play.find('POST', ':commit').length === 1
            ? json({ error: { message: 'set the query parameter changesNotSentForReview to true' } }, 400)
            : null,
      },
    });
    await run({}, play).promise;
    assert.match(play.find('POST', ':commit')[1].url, /changesNotSentForReview=true$/);
  });

  it('publish_release promotes the uploaded bundle without uploading, keeping draft notes', async () => {
    const notes = [{ language: 'ko-KR', text: '콘솔에서 고친 노트' }];
    const play = fakePlay({
      bundles: [31],
      tracks: { production: [{ status: 'draft', versionCodes: ['31'], releaseNotes: notes }, live] },
    });
    const dir = fakeProject({ notes: null });
    await run({ rootDir: dir, mode: 'publish_release', track: 'production', confirmPublish: true }, play).promise;
    assert.equal(play.find('POST', 'uploadType').length, 0);
    assert.deepEqual(play.putReleases(), [
      { status: 'completed', versionCodes: ['31'], name: '1.12.4', releaseNotes: notes },
    ]);
    assert.equal(play.find('POST', ':commit').length, 1);
  });

  it('publish_release with user_fraction keeps the completed release', async () => {
    const play = fakePlay({ bundles: [31], tracks: { production: [live] } });
    await run(
      { mode: 'publish_release', track: 'production', confirmPublish: true, userFraction: '0.2' },
      play,
    ).promise;
    const [staged, previous] = play.putReleases();
    assert.equal(staged.status, 'inProgress');
    assert.equal(staged.userFraction, 0.2);
    assert.deepEqual(previous, live);
  });

  it('publish_release refuses a versionCode that was never uploaded', async () => {
    const play = fakePlay({ bundles: [30] });
    const { promise } = run({ mode: 'publish_release', confirmPublish: true }, play);
    await assert.rejects(promise, /upload_draft first/);
    assert.equal(play.find('PUT', '/tracks/').length, 0);
  });

  it('publish_release never retries a refused commit', async () => {
    const play = fakePlay({ bundles: [31], fail: { ':commit': () => json('changesNotSentForReview', 400) } });
    await assert.rejects(run({ mode: 'publish_release', confirmPublish: true }, play).promise, /commit/);
    assert.equal(play.find('POST', ':commit').length, 1);
  });

  it('status_only lists every track and discards the edit', async () => {
    const play = fakePlay({ tracks: { internal: [live], production: [] } });
    const { promise, dir } = run({ mode: 'status_only', serviceAccountKeyRaw: KEY_JSON, aabPath: '' }, play);
    await promise;
    assert.equal(play.find('PUT', '/').length, 0);
    assert.equal(play.find('POST', ':commit').length, 0);
    assert.equal(play.find('DELETE', '/edits/edit1').length, 1);
    assert.match(readFileSync(join(dir, 'summary.md'), 'utf8'), /\| internal \| completed \| 30 \|/);
  });

  it('refuses a package name that is not the applicationId', async () => {
    const { promise, play } = run({ packageName: 'com.other.app' });
    await assert.rejects(promise, /PLAY_PACKAGE_NAME/);
    assert.equal(play.calls.length, 0);
  });

  it('refuses a missing bundle before any network call', async () => {
    const { promise, play } = run({ aabPath: '/nonexistent.aab' });
    await assert.rejects(promise, /AAB/);
    assert.equal(play.calls.length, 0);
  });

  it('CLI exits non-zero when the release event asks for a publish', () => {
    const result = spawnSync(process.execPath, [join(root, 'scripts/play/play-publish.mjs')], {
      env: { PLAY_MODE: 'publish_release', PLAY_CONFIRM_PUBLISH: 'true', GITHUB_EVENT_NAME: 'release' },
      encoding: 'utf8',
    });
    assert.equal(result.status, 1);
    assert.match(result.stderr, /workflow_dispatch/);
  });
});

describe('signing files', () => {
  const b64 = (v) => Buffer.from(v).toString('base64');
  const keystore = Buffer.from([0xfe, 0xed, 0xfe, 0xed, 1, 2, 3]);
  const googleServices = (over = {}) => ({
    project_info: { project_number: '123', project_id: 'p' },
    client: [{
      client_info: { mobilesdk_app_id: '1:123:android:abc', android_client_info: { package_name: PKG } },
      api_key: [{ current_key: 'k' }],
    }],
    ...over,
  });
  const env = (dir) => ({
    ANDROID_KEYSTORE_BASE64: b64(keystore),
    ANDROID_KEYSTORE_PASSWORD: 'pa\\ss=#:!word',
    ANDROID_KEY_ALIAS: '업로드',
    ANDROID_KEY_PASSWORD: ' lead',
    GOOGLE_SERVICES_JSON_BASE64: b64(JSON.stringify(googleServices())),
    RUNNER_TEMP: dir,
  });

  it('writes the keystore and an escaped keystore.properties, then removes both', () => {
    const dir = tempDir();
    mkdirSync(join(dir, 'app'));
    const { keystorePath, propertiesPath, googleServicesPath } = writeSigningFiles({ env: env(dir), rootDir: dir });
    assert.ok(readFileSync(googleServicesPath, 'utf8').includes(PKG));
    assert.deepEqual(readFileSync(keystorePath), keystore);
    assert.equal(statSync(keystorePath).mode & 0o777, 0o600);
    const text = readFileSync(propertiesPath, 'latin1');
    assert.match(text, /^RELEASE_STORE_FILE=/m);
    assert.ok(text.includes('RELEASE_STORE_PASSWORD=pa\\\\ss=#:!word\n'));
    assert.ok(text.includes('RELEASE_KEY_ALIAS=\\uc5c5\\ub85c\\ub4dc\n'));
    assert.ok(text.includes('RELEASE_KEY_PASSWORD=\\ lead\n'));
    cleanupSigningFiles({ env: env(dir), rootDir: dir });
    assert.ok([keystorePath, propertiesPath, googleServicesPath].every((p) => !existsSync(p)));
    cleanupSigningFiles({ env: env(dir), rootDir: dir });
  });

  it('names a missing secret', () => {
    const dir = tempDir();
    assert.throws(
      () => writeSigningFiles({ env: { ...env(dir), ANDROID_KEY_ALIAS: '' }, rootDir: dir }),
      /ANDROID_KEY_ALIAS/,
    );
    assert.throws(
      () => writeSigningFiles({ env: { ...env(dir), GOOGLE_SERVICES_JSON_BASE64: '' }, rootDir: dir }),
      /GOOGLE_SERVICES_JSON_BASE64/,
    );
    const other = Buffer.from('{"package_name":"com.other"}').toString('base64');
    assert.throws(
      () => writeSigningFiles({ env: { ...env(dir), GOOGLE_SERVICES_JSON_BASE64: other }, rootDir: dir }),
      /google-services\.json/,
    );
    assert.ok(!existsSync(join(dir, 'keystore.properties')));
  });

  const rejects = (over, pattern) => {
    const dir = tempDir();
    mkdirSync(join(dir, 'app'));
    assert.throws(() => writeSigningFiles({ env: { ...env(dir), ...over }, rootDir: dir }), pattern);
    assert.ok(!existsSync(join(dir, 'keystore.properties')));
    assert.ok(!existsSync(join(dir, 'app/google-services.json')));
  };

  it('accepts a PKCS12 keystore and base64 wrapped over several lines', () => {
    const dir = tempDir();
    mkdirSync(join(dir, 'app'));
    const p12 = Buffer.concat([Buffer.from([0x30, 0x82]), Buffer.alloc(90, 7)]);
    const wrapped = b64(p12).replace(/(.{60})/g, '$1\n');
    const { keystorePath } = writeSigningFiles({ env: { ...env(dir), ANDROID_KEYSTORE_BASE64: wrapped }, rootDir: dir });
    assert.deepEqual(readFileSync(keystorePath), p12);
  });

  it('rejects a keystore secret that is not a keystore', () => {
    rejects({ ANDROID_KEYSTORE_BASE64: b64('just text') }, /ANDROID_KEYSTORE_BASE64/);
    rejects({ ANDROID_KEYSTORE_BASE64: '-----BEGIN CERTIFICATE-----' }, /ANDROID_KEYSTORE_BASE64/);
  });

  it('rejects a google-services.json that cannot enable push', () => {
    const secret = (v) => ({ GOOGLE_SERVICES_JSON_BASE64: b64(typeof v === 'string' ? v : JSON.stringify(v)) });
    rejects(secret(`{"package_name":"${PKG}"`), /not valid JSON/);
    rejects(secret(googleServices({ project_info: {} })), /project_number/);
    const noKey = googleServices();
    noKey.client[0].api_key = [];
    rejects(secret(noKey), /api_key/);
    const noId = googleServices();
    delete noId.client[0].client_info.mobilesdk_app_id;
    rejects(secret(noId), /mobilesdk_app_id/);
  });
});

describe('workflow file', () => {
  const yml = readFileSync(join(root, '.github/workflows/publish-google-play.yml'), 'utf8');
  const triggers = yml.slice(yml.indexOf('\non:'), yml.indexOf('\npermissions:'));
  const job = (name) => yml.match(new RegExp(`\\n  ${name}:\\n[\\s\\S]*?(?=\\n  \\w+:\\n|$)`))[0];

  it('triggers only on workflow_dispatch and published releases', () => {
    assert.deepEqual([...triggers.matchAll(/^  (\w+):/gm)].map((m) => m[1]), ['workflow_dispatch', 'release']);
    assert.match(triggers, /types:\s*\n\s*- published/);
    assert.ok(!yml.includes('pull_request'));
    assert.match(yml, /permissions:\n  contents: read/);
  });

  it('uses the agreed secrets and variable', () => {
    const secrets = new Set([...yml.matchAll(/secrets\.(\w+)/g)].map((m) => m[1]));
    assert.deepEqual([...secrets].sort(), [
      'ANDROID_KEYSTORE_BASE64',
      'ANDROID_KEYSTORE_PASSWORD',
      'ANDROID_KEY_ALIAS',
      'ANDROID_KEY_PASSWORD',
      'GOOGLE_PLAY_SERVICE_ACCOUNT_KEY',
      'GOOGLE_SERVICES_JSON_BASE64',
    ]);
    assert.deepEqual([...new Set([...yml.matchAll(/vars\.(\w+)/g)].map((m) => m[1]))], ['PLAY_PACKAGE_NAME']);
  });

  it('refuses to build or upload a release without signing and push config', () => {
    const build = job('build');
    assert.match(build, /bundleRelease -PrequireReleaseConfig=true/);
    const verify = build.indexOf('verify-release.mjs');
    assert.ok(verify > build.indexOf('bundleRelease'));
    assert.match(build, /verify-release\.mjs[\s\S]*--cert upload_certificate\.pem/);
    // google-services.json is still needed by the check, so cleanup comes after it.
    assert.ok(verify < build.indexOf('signing-files.mjs cleanup'));
    assert.ok(verify < build.indexOf('play-publish.mjs\n', verify));
  });

  it('cleans signing files even on failure and overrides the Windows java home', () => {
    const build = job('build');
    assert.match(build, /if: always\(\)\n\s+run: node scripts\/play\/signing-files\.mjs cleanup/);
    assert.ok(build.indexOf('signing-files.mjs cleanup') < build.indexOf('actions/upload-artifact'));
    assert.match(build, /-Dorg\.gradle\.java\.home="\$JAVA_HOME"/);
    assert.match(build, /bundleRelease/);
  });

  it('gates the publish job on a confirmed manual dispatch', () => {
    const publish = job('publish');
    assert.match(publish, /github\.event_name == 'workflow_dispatch'/);
    assert.match(publish, /inputs\.confirm_publish == true/);
    assert.match(publish, /environment: google-play-publish/);
  });

  it('never interpolates inputs into shell scripts', () => {
    for (const script of runScripts(yml)) assert.ok(!script.includes('${{'), script);
  });

  describe('guard step', () => {
    const guard = runScripts(job('guard'))[0];
    const exec = (env) => {
      const dir = tempDir();
      const result = spawnSync('bash', ['-c', guard], {
        env: {
          PATH: process.env.PATH,
          GITHUB_OUTPUT: join(dir, 'out'),
          GITHUB_STEP_SUMMARY: join(dir, 'sum'),
          INPUT_MODE: '',
          INPUT_TRACK: '',
          INPUT_CONFIRM_PUBLISH: 'false',
          ...env,
        },
        encoding: 'utf8',
      });
      const output = existsSync(join(dir, 'out')) ? readFileSync(join(dir, 'out'), 'utf8') : '';
      return { status: result.status, output };
    };

    it('forces upload_draft on the internal track for a release, ignoring inputs', () => {
      const r = exec({ EVENT_NAME: 'release', INPUT_MODE: 'publish_release', INPUT_TRACK: 'production', INPUT_CONFIRM_PUBLISH: 'true' });
      assert.equal(r.status, 0);
      assert.match(r.output, /mode=upload_draft\ntrack=internal\n/);
    });

    it('blocks an unconfirmed publish_release', () => {
      const env = { EVENT_NAME: 'workflow_dispatch', INPUT_MODE: 'publish_release', INPUT_TRACK: 'production' };
      assert.equal(exec(env).status, 1);
      assert.equal(exec({ ...env, INPUT_CONFIRM_PUBLISH: 'true' }).status, 0);
    });

    it('rejects other events, modes and tracks', () => {
      assert.equal(exec({ EVENT_NAME: 'push' }).status, 1);
      assert.equal(exec({ EVENT_NAME: 'workflow_dispatch', INPUT_MODE: 'x', INPUT_TRACK: 'internal' }).status, 1);
      assert.equal(exec({ EVENT_NAME: 'workflow_dispatch', INPUT_MODE: 'upload_draft', INPUT_TRACK: 'x' }).status, 1);
    });
  });
});

/** Bodies of every `run:` step, dedented. */
function runScripts(text) {
  const lines = text.split('\n');
  const scripts = [];
  for (let i = 0; i < lines.length; i += 1) {
    const m = lines[i].match(/^(\s*)(?:- )?run: (.*)$/);
    if (!m) continue;
    if (m[2] !== '|') {
      scripts.push(m[2]);
      continue;
    }
    const body = [];
    while (i + 1 < lines.length && (lines[i + 1] === '' || lines[i + 1].search(/\S/) > m[1].length)) body.push(lines[++i]);
    const indent = body[0].search(/\S/);
    scripts.push(body.map((l) => l.slice(indent)).join('\n'));
  }
  return scripts;
}
