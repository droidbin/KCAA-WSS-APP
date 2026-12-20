// 정적 보안 회귀 테스트 (요리광주 업무지원포털 앱). 소스/매니페스트를 읽어 보안 불변식이 깨지지 않았는지 확인합니다.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const read = rel => readFileSync(join(root, rel), 'utf8').replace(/\r\n/g, '\n');
const P = 'app/src/main/java/kr/or/kcaa/gwangju/portal/';
const main = read(P + 'MainActivity.kt');
const manifest = read('app/src/main/AndroidManifest.xml');
const hostsKt = read(P + 'util/PortalHosts.kt');
const bridgeKt = read(P + 'bridge/PortalJsBridge.kt');
const customJs = read('app/src/main/assets/portal_custom.js');
const messagingKt = read(P + 'push/PortalMessagingService.kt');

function setOf(text, re) {
  return new Set([...text.matchAll(re)].map(m => m[1]));
}

test('WebView hardening settings stay in place', () => {
  assert.match(main, /mixedContentMode = WebSettings\.MIXED_CONTENT_NEVER_ALLOW/);
  assert.match(main, /allowFileAccess = false/);
  assert.doesNotMatch(main, /allowFileAccessFromFileURLs\s*=\s*true|allowUniversalAccessFromFileURLs\s*=\s*true/);
  assert.match(main, /setWebContentsDebuggingEnabled\(BuildConfig\.DEBUG\)/);
});

test('TLS errors are never bypassed (no onReceivedSslError / handler.proceed)', () => {
  const all = [main, bridgeKt, messagingKt, read(P + 'util/BlobFileOpener.kt')].join('\n');
  assert.doesNotMatch(all, /onReceivedSslError/);
  assert.doesNotMatch(all, /handler\??\.proceed\(/);
});

test('manifest: cleartext off, backup off, only MainActivity exported, no dangerous permissions', () => {
  assert.match(manifest, /android:usesCleartextTraffic="false"/);
  assert.match(manifest, /android:allowBackup="false"/);
  assert.doesNotMatch(manifest, /android:debuggable="true"/);
  const exported = [...manifest.matchAll(/<(activity|service|receiver|provider)\s[^>]*?android:name="([^"]+)"[^>]*?android:exported="(true|false)"/gs)]
    .filter(m => m[3] === 'true').map(m => m[2]);
  assert.deepEqual(exported, ['.MainActivity']);
  const permissions = [...setOf(manifest, /<uses-permission[^>]*?android:name="([^"]+)"/gs)].sort();
  assert.deepEqual(permissions, [
    'android.permission.ACCESS_NETWORK_STATE',
    'android.permission.CAMERA',
    'android.permission.INTERNET',
    'android.permission.POST_NOTIFICATIONS',
    'android.permission.WRITE_EXTERNAL_STORAGE',
  ]);
  // WRITE_EXTERNAL_STORAGE 는 Android 9 이하에서만
  assert.match(manifest, /WRITE_EXTERNAL_STORAGE"\s+android:maxSdkVersion="28"/);
});

test('deep link intent-filters are https-only and every host is a TRUSTED_HOST', () => {
  const schemes = setOf(manifest, /<data[^>]*android:scheme="([^"]+)"/gs);
  assert.deepEqual([...schemes], ['https']);
  const trusted = setOf(hostsKt.slice(hostsKt.indexOf('TRUSTED_HOSTS = setOf'), hostsKt.indexOf('NOTIFICATION_HOSTS')), /"([a-z0-9.-]+\.pages\.dev)"/g);
  for (const host of setOf(manifest, /android:host="([^"]+)"/g)) assert.ok(trusted.has(host), host);
});

test('Kotlin TRUSTED_HOSTS and portal_custom.js INTERNAL_ORIGINS stay in sync', () => {
  const kt = setOf(hostsKt.slice(hostsKt.indexOf('TRUSTED_HOSTS = setOf'), hostsKt.indexOf('NOTIFICATION_HOSTS')), /"([a-z0-9.-]+\.pages\.dev)"/g);
  const js = setOf(customJs.slice(customJs.indexOf('INTERNAL_ORIGINS'), customJs.indexOf(']);')), /'https:\/\/([^']+)'/g);
  assert.deepEqual([...kt].sort(), [...js].sort());
  assert.ok(kt.size >= 6);
});

test('trusted/notification host lists contain no wildcard, http, or non-pages.dev entries', () => {
  const block = hostsKt.slice(hostsKt.indexOf('TRUSTED_HOSTS = setOf'), hostsKt.indexOf('fun isNotificationTarget'));
  for (const m of block.matchAll(/^\s*"([^"]+)"/gm)) {
    assert.match(m[1], /^gwangju-[a-z-]+\.pages\.dev$/, m[1]);
  }
});

test('every @JavascriptInterface method either checks trust or is a constant', () => {
  const methods = [...bridgeKt.matchAll(/@JavascriptInterface\s+fun (\w+)\(([^)]*)\)[^\n]*\n?([^\n]*)/g)];
  assert.ok(methods.length >= 15);
  for (const [whole, name] of methods) {
    const idx = bridgeKt.indexOf(whole);
    const body = bridgeKt.slice(idx, idx + 400).split('@JavascriptInterface')[1];
    const ok = /runTrusted|isTrustedContext\(\)/.test(body) || name === 'isNativeApp';
    assert.ok(ok, `${name} must be gated by isTrustedContext`);
  }
});

test('bridge inputs are bounded', () => {
  assert.match(bridgeKt, /json\.take\(4000\)/);
  assert.match(bridgeKt, /message\.take\(120\)/);
});

test('web permission requests are granted only to trusted origins', () => {
  assert.match(main, /onPermissionRequest[\s\S]{0,300}!PortalHosts\.isTrusted\(request\.origin\)[\s\S]{0,60}request\.deny\(\)/);
});

test('intent: URLs cannot target app-internal components', () => {
  assert.match(main, /Intent\.parseUri\(uri\.toString\(\), Intent\.URI_INTENT_SCHEME\)[\s\S]{0,300}component = null[\s\S]{0,60}selector = null/);
});

test('deep link / push target is accepted only if trusted', () => {
  assert.match(main, /candidate\?\.takeIf \{ PortalHosts\.isTrusted\(it\) \}/);
});

test('FCM service: type gate, URL allowlist with portal-home fallback, immutable PendingIntent, text truncation', () => {
  assert.match(messagingKt, /if \(!PortalPush\.isTypeEnabled\(this, PortalPush\.settingTypeFor\(type\)\)\) return/);
  assert.match(messagingKt, /PortalHosts\.isNotificationTarget\(it\)\s*\}\s*\?:\s*BuildConfig\.PORTAL_BASE_URL/);
  assert.match(messagingKt, /PendingIntent\.FLAG_IMMUTABLE/);
  assert.match(messagingKt, /title\.take\(80\)/);
  assert.match(messagingKt, /body\.take\(200\)/);
  assert.match(messagingKt, /catch \(e: SecurityException\)/);
  // SMB 관리자 링크는 외부 브라우저 전용, 정확한 호스트 검사 통과 시에만
  assert.match(messagingKt, /type == "smbAdmin" && PortalHosts\.isSmbAdminTarget\(it\)/);
});

test('no tokens, cookies or message payloads are written to logs', () => {
  const files = ['MainActivity.kt', 'push/PortalPush.kt', 'push/PortalMessagingService.kt', 'push/PortalNotifications.kt',
    'bridge/PortalJsBridge.kt', 'util/PortalDownloadHelper.kt', 'util/BlobFileOpener.kt'];
  for (const f of files) {
    const text = read(P + f);
    for (const line of text.split('\n')) {
      if (!/\bLog\.[dviwe]\(|println\(|Timber\./.test(line)) continue;
      assert.doesNotMatch(line, /token(?!\s+(unavailable))|cookie|password|secret|authorization|deviceId/i, `${f}: ${line.trim()}`);
    }
  }
  assert.doesNotMatch(read(P + 'push/PortalPush.kt'), /Log\.[dvie]\(/, 'only warnings with static text/HTTP status are allowed');
});

test('portal_custom.js sends nothing outside its own origin and never touches cookies', () => {
  const customJs = read('app/src/main/assets/portal_custom.js').split('\n').filter(l => !l.trim().startsWith('//')).join('\n');
  assert.doesNotMatch(customJs, /document\.cookie/);
  assert.doesNotMatch(customJs, /fetch\(\s*['"`]https?:/);
  assert.doesNotMatch(customJs, /\beval\(|new Function\(|innerHTML\s*=/);
  assert.doesNotMatch(customJs, /XMLHttpRequest|sendBeacon|WebSocket/);
});

test('release build is minified and signing material is not in the repo tree sources', () => {
  assert.match(read('app/build.gradle.kts'), /isMinifyEnabled = true/);
  assert.doesNotMatch(read('app/build.gradle.kts'), /storePassword\s*=\s*"[^"]+"|keyPassword\s*=\s*"[^"]+"/);
});

test('Wave 1 hardening: external scheme allowlist, partial web permission grant, download guard, 5xx error view, JS origin guard', () => {
  // Low #2: 알 수 없는 스킴은 allowlist 로만 ACTION_VIEW, BROWSABLE 부착
  assert.match(main, /ALLOWED_EXTERNAL_SCHEMES = setOf\("tel", "mailto", "sms", "smsto", "market"\)/);
  assert.match(main, /scheme in ALLOWED_EXTERNAL_SCHEMES\) \{\s*startActivity\(Intent\(Intent\.ACTION_VIEW, uri\)\.addCategory\(Intent\.CATEGORY_BROWSABLE\)\)/);
  // Low #3: 요청 리소스 전체 grant 금지 (VIDEO_CAPTURE 만 부분 grant)
  assert.doesNotMatch(main, /request\.grant\(request\.resources\)/);
  assert.match(main, /filter \{ it == PermissionRequest\.RESOURCE_VIDEO_CAPTURE \}/);
  // Low #6: 다운로드 URL 신뢰 호스트 확인
  const dl = read(P + 'util/PortalDownloadHelper.kt');
  assert.match(dl, /if \(!PortalHosts\.isTrusted\(url\)\)/);
  assert.ok(dl.indexOf('PortalHosts.isTrusted(url)') < dl.indexOf('downloadManager.enqueue'));
  // Info #7: 메인 프레임 HTTP >= 500 은 오류 화면
  assert.match(main, /onReceivedHttpError[\s\S]*request\.isForMainFrame && errorResponse\.statusCode >= 500[\s\S]*showErrorView\(\)/);
  // Info #8: portal_custom.js 선검사
  assert.match(customJs, /if \(!INTERNAL_ORIGINS\.has\(location\.origin\)\) return;/);
});
