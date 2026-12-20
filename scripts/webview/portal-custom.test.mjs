import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const root = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const portalCustomJs = readFileSync(join(root, 'app/src/main/assets/portal_custom.js'), 'utf8');

class FakeElement {
  constructor(tagName, { id = '', className = '', textContent = '', attrs = {} } = {}) {
    this.tagName = tagName.toUpperCase();
    this.id = id;
    this.className = className;
    this.textContent = textContent;
    this.dataset = {};
    this.attributes = { ...attrs };
    this.children = [];
    this.parentNode = null;
    this.hidden = false;
    this.open = false;
    this.src = '';
    this.href = '';
    this.type = '';
    this.classList = {
      contains: cls => this.className.split(/\s+/).includes(cls),
      add: cls => {
        if (!this.classList.contains(cls)) {
          this.className = (this.className ? this.className + ' ' : '') + cls;
        }
      },
    };
  }

  get nextElementSibling() {
    if (!this.parentNode) return null;
    const idx = this.parentNode.children.indexOf(this);
    return idx >= 0 ? this.parentNode.children[idx + 1] ?? null : null;
  }

  get firstChild() {
    return this.children[0] ?? null;
  }

  setAttribute(name, value) {
    this.attributes[name] = String(value);
  }

  getAttribute(name) {
    return this.attributes[name] ?? null;
  }

  appendChild(child) {
    if (child.parentNode) child.remove();
    child.parentNode = this;
    this.children.push(child);
    return child;
  }

  insertBefore(child, ref) {
    if (!ref) return this.appendChild(child);
    if (child.parentNode) child.remove();
    const idx = this.children.indexOf(ref);
    if (idx < 0) return this.appendChild(child);
    child.parentNode = this;
    this.children.splice(idx, 0, child);
    return child;
  }

  remove() {
    if (!this.parentNode) return;
    const idx = this.parentNode.children.indexOf(this);
    if (idx >= 0) this.parentNode.children.splice(idx, 1);
    this.parentNode = null;
  }

  compareDocumentPosition(other) {
    if (!this.parentNode || this.parentNode !== other.parentNode) return 0;
    const myIdx = this.parentNode.children.indexOf(this);
    const otherIdx = this.parentNode.children.indexOf(other);
    return otherIdx > myIdx ? 4 : 2;
  }

  matchesSingle(selector) {
    const s = selector.trim();
    if (!s) return false;
    const notMatch = s.match(/^(.*):not\(([^)]+)\)$/);
    if (notMatch) {
      return this.matchesSingle(notMatch[1]) && !this.matchesSingle(notMatch[2]);
    }
    if (s.startsWith('#')) return this.id === s.slice(1);
    if (s.startsWith('.')) return this.classList.contains(s.slice(1));
    if (s === 'dialog[open]') return this.tagName === 'DIALOG' && this.open;
    const hrefMatch = s.match(/^a\[href\*="([^"]+)"\]$/);
    if (hrefMatch) return this.tagName === 'A' && this.href.includes(hrefMatch[1]);
    return this.tagName === s.toUpperCase();
  }

  matches(selectorList) {
    return selectorList.split(',').some(sel => this.matchesSingle(sel));
  }

  closest(selectorList) {
    let cur = this;
    while (cur) {
      if (cur.matches(selectorList)) return cur;
      cur = cur.parentNode;
    }
    return null;
  }

  querySelectorAll(selector) {
    const out = [];
    const parts = selector.trim().split(/\s+/);
    const walk = (node, ancestors) => {
      for (const child of node.children) {
        if (parts.length === 1) {
          if (child.matches(parts[0])) out.push(child);
        } else if (parts.length === 2) {
          if (child.matches(parts[1]) && ancestors.some(a => a.matches(parts[0]))) {
            out.push(child);
          }
        }
        walk(child, [...ancestors, child]);
      }
    };
    walk(this, [this]);
    return out;
  }

  querySelector(selector) {
    return this.querySelectorAll(selector)[0] ?? null;
  }
}

function createHarness({ origin, initialTheme = '', prefersDark = false, withPwaOpen = false, hidePwaOpen = false, withThemeToggle = true, exposeAliasBridge = true, exposePortalBridge = true, session, fetchImpl } = {}) {
  const html = new FakeElement('html');
  if (initialTheme) html.dataset.theme = initialTheme;
  const header = new FakeElement('header', { className: 'kc-header' });
  const actions = new FakeElement('nav', { className: 'kc-actions' });
  if (withPwaOpen) {
    actions.appendChild(new FakeElement('button', { id: 'pwa-open', className: 'kc-btn', textContent: '앱 설치 · 알림 설정' }));
  }
  if (withThemeToggle) {
    actions.appendChild(new FakeElement('button', { className: 'kc-btn kc-theme-toggle' }));
  }
  header.appendChild(actions);
  html.appendChild(header);

  const docListeners = {};
  const winListeners = {};
  const mqlListeners = [];
  const observers = [];
  let mediaDark = prefersDark;

  const calls = { openAppSettings: 0, themes: [], aliasThemes: [], sessions: [], fetched: [] };
  const portalBridge = {
    openAppSettings: () => { calls.openAppSettings += 1; },
    onThemeChange: t => { calls.themes.push(t); },
    setModalOpen: () => {},
    setPortalAdmin: () => {},
    setPushRole: () => {},
    setPortalSession: v => { calls.sessions.push(v); },
    setPortalLinks: () => {},
  };
  const aliasBridge = {
    openAppSettings: () => { calls.openAppSettings += 1; },
    onThemeChange: t => { calls.aliasThemes.push(t); },
  };

  class FakeMutationObserver {
    constructor(cb) {
      this.cb = cb;
      this.opts = null;
      this.target = null;
    }
    observe(target, opts) {
      this.target = target;
      this.opts = opts;
      observers.push(this);
    }
  }

  const document = {
    documentElement: html,
    readyState: 'complete',
    hidden: false,
    getElementById: id => html.querySelector('#' + id),
    querySelector: sel => html.querySelector(sel),
    querySelectorAll: sel => html.querySelectorAll(sel),
    createElement: tag => new FakeElement(tag),
    addEventListener: (type, fn) => {
      (docListeners[type] ||= []).push(fn);
    },
  };

  const sandbox = {
    Element: FakeElement,
    Node: { DOCUMENT_POSITION_FOLLOWING: 4 },
    MutationObserver: FakeMutationObserver,
    document,
    location: { origin },
    localStorage: {
      _map: new Map(),
      getItem(k) { return this._map.get(k) ?? null; },
      setItem(k, v) { this._map.set(k, String(v)); },
    },
    fetch: () => Promise.resolve({ ok: false }),
    setInterval: () => 0,
    requestAnimationFrame: fn => fn(),
    console,
    matchMedia: query => ({
      media: query,
      get matches() { return query.includes('dark') ? mediaDark : !mediaDark; },
      addEventListener: (type, fn) => { if (type === 'change') mqlListeners.push(fn); },
    }),
    addEventListener: (type, fn) => {
      (winListeners[type] ||= []).push(fn);
    },
    fetch: async (url, ...rest) => {
      calls.fetched.push(url);
      if (fetchImpl) return fetchImpl(url, ...rest);
      if (url === '/api/kcaa/session' && session !== undefined) {
        return { ok: true, json: async () => session };
      }
      return { ok: false, json: async () => ({}) };
    },
  };
  if (exposePortalBridge) sandbox.AndroidPortalBridge = portalBridge;
  if (exposeAliasBridge) sandbox.AndroidBridge = aliasBridge;
  sandbox.window = sandbox;
  if (hidePwaOpen) sandbox.getComputedStyle = el => ({ display: el.id === 'pwa-open' ? 'none' : 'block' });

  vm.runInNewContext(portalCustomJs, sandbox);

  return {
    html,
    actions,
    calls,
    click(el) {
      let prevented = false;
      let stopped = false;
      for (const fn of docListeners.click || []) {
        fn({
          target: el,
          preventDefault: () => { prevented = true; },
          stopImmediatePropagation: () => { stopped = true; },
        });
      }
      return { prevented, stopped };
    },
    setDataTheme(next) {
      if (next === null) delete html.dataset.theme;
      else html.dataset.theme = next;
      for (const obs of observers) {
        if (obs.opts?.attributeFilter?.includes('data-theme')) obs.cb([]);
      }
    },
    setPrefersDark(next) {
      mediaDark = next;
      for (const fn of mqlListeners) fn({ matches: next });
    },
    triggerPageShow() {
      for (const fn of winListeners.pageshow || []) fn({});
    },
  };
}

test('module screens in INTERNAL_ORIGINS inject 설정 button into .kc-actions before theme toggle', () => {
  const modules = [
    'https://gwangju-orders-migration.pages.dev',
    'https://gwangju-training-migration.pages.dev',
    'https://gwangju-student-certificates.pages.dev',
    'https://gwangju-hr-migration.pages.dev',
    'https://gwangju-inventory.pages.dev',
  ];

  for (const origin of modules) {
    const h = createHarness({ origin, withPwaOpen: false, withThemeToggle: true });
    const btn = h.actions.querySelector('#kc-app-settings-btn');
    assert.ok(btn, `expected settings button on ${origin}`);
    assert.equal(btn.textContent, '설정');
    assert.equal(btn.className, 'kc-btn');
    assert.equal(btn.getAttribute('aria-label'), '앱 설정');
    assert.equal(h.actions.children[0], btn, 'should be inserted before .kc-theme-toggle');
    assert.equal(h.actions.children[1].className, 'kc-btn kc-theme-toggle');

    const res = h.click(btn);
    assert.equal(res.prevented, true);
    assert.equal(res.stopped, true);
    assert.equal(h.calls.openAppSettings, 1);
  }
});

test('portal main renames #pwa-open and does not inject duplicate settings button', () => {
  const h = createHarness({
    origin: 'https://gwangju-work-portal.pages.dev',
    withPwaOpen: true,
    withThemeToggle: true,
  });

  const pwaOpen = h.actions.querySelector('#pwa-open');
  assert.equal(pwaOpen.textContent, '설정');
  assert.equal(h.actions.querySelector('#kc-app-settings-btn'), null);

  h.click(pwaOpen);
  assert.equal(h.calls.openAppSettings, 1);
});

test('non-internal origin does not receive injected settings button', () => {
  const h = createHarness({ origin: 'https://example.com', withPwaOpen: false });
  assert.equal(h.actions.querySelector('#kc-app-settings-btn'), null);
});

test('theme changes are bridged via AndroidBridge.onThemeChange without duplicate emissions', () => {
  const h = createHarness({
    origin: 'https://gwangju-orders-migration.pages.dev',
    initialTheme: 'light',
    prefersDark: false,
  });

  assert.deepEqual(h.calls.aliasThemes, ['light']);

  h.setDataTheme('dark');
  assert.deepEqual(h.calls.aliasThemes, ['light', 'dark']);

  // Repeated same state does not duplicate
  h.setDataTheme('dark');
  assert.deepEqual(h.calls.aliasThemes, ['light', 'dark']);

  h.setDataTheme('light');
  assert.deepEqual(h.calls.aliasThemes, ['light', 'dark', 'light']);

  // BFCache pageshow forces re-sync
  h.triggerPageShow();
  assert.deepEqual(h.calls.aliasThemes, ['light', 'dark', 'light', 'light']);
});

test('unset data-theme follows prefers-color-scheme and falls back to AndroidPortalBridge', () => {
  const h = createHarness({
    origin: 'https://gwangju-work-portal.pages.dev',
    initialTheme: '',
    prefersDark: true,
    exposeAliasBridge: false,
  });

  assert.deepEqual(h.calls.themes, ['dark']);

  h.setPrefersDark(false);
  assert.deepEqual(h.calls.themes, ['dark', 'light']);
});

test('Android theme and WebView configuration enforce DayNight with forced darkening disabled', () => {
  const themesXml = readFileSync(join(root, 'app/src/main/res/values/themes.xml'), 'utf8');
  const mainKt = readFileSync(
    join(root, 'app/src/main/java/kr/or/kcaa/gwangju/portal/MainActivity.kt'),
    'utf8'
  );

  assert.match(themesXml, /Theme\.Material3\.DayNight\.NoActionBar/);
  assert.match(themesXml, /android:forceDarkAllowed[^>]*>false</);
  assert.match(mainKt, /setAlgorithmicDarkeningAllowed\(this,\s*false\)/);
  assert.match(mainKt, /setForceDark\(this,\s*WebSettingsCompat\.FORCE_DARK_OFF\)/);
});

const flush = () => new Promise(resolve => setTimeout(resolve, 0));

test('portal session is reported to native only for authenticated sessions', async () => {
  const cases = [
    [{ loggedIn: true, kind: 'member', name: 'a', role: 'staff' }, true],
    [{ loggedIn: true, kind: 'admin', name: 'a', role: 'unified', admin: true }, true],
    [{ loggedIn: true, kind: 'email', name: 'a', role: '이메일 인증' }, true],
    [{ loggedIn: true, kind: 'email', name: 'a', role: '인증 대기' }, false],
    [{ loggedIn: true, kind: 'office', name: '사내 접속', role: '사내 접속', login: true }, false],
    [{ loggedIn: false }, false],
  ];
  for (const [session, expected] of cases) {
    const h = createHarness({ origin: 'https://gwangju-work-portal.pages.dev', session });
    await flush();
    assert.ok(h.calls.fetched.includes('/api/kcaa/session'));
    assert.deepEqual(h.calls.sessions, [expected], JSON.stringify(session));
  }
});

test('portal session is not reported when the session check fails or is malformed', async () => {
  for (const session of [undefined, { unexpected: true }]) {
    const h = createHarness({ origin: 'https://gwangju-work-portal.pages.dev', session });
    await flush();
    assert.deepEqual(h.calls.sessions, []);
  }
});

test('MainActivity starts PortalPush.sync only through the authenticated-session guard', () => {
  const main = readFileSync(join(root, 'app/src/main/java/kr/or/kcaa/gwangju/portal/MainActivity.kt'), 'utf8');
  const calls = main.split('\n').filter(line => /PortalPush\.sync\(/.test(line) && !line.trim().startsWith('*'));
  assert.equal(calls.length, 1, 'only the guard may call PortalPush.sync');
  assert.match(main, /if \(portalAuthenticated\) PortalPush\.sync\(this\)/);
});

// ---- 오프라인/네트워크 오류 및 브릿지 부재 복원력 (Wave 1 보강) ----

const PORTAL = 'https://gwangju-work-portal.pages.dev';

test('session check survives a network error (fetch rejects) and reports nothing', async () => {
  const h = createHarness({ origin: PORTAL, fetchImpl: async () => { throw new TypeError('Failed to fetch'); } });
  await flush();
  assert.deepEqual(h.calls.sessions, []);
  assert.ok(h.calls.fetched.includes('/api/kcaa/session'));
});

test('session check ignores non-ok HTTP responses (offline cache miss, 5xx) without reporting', async () => {
  for (const status of [401, 403, 500, 503]) {
    const h = createHarness({ origin: PORTAL, fetchImpl: async () => ({ ok: false, status, json: async () => ({ loggedIn: true, kind: 'admin', admin: true }) }) });
    await flush();
    assert.deepEqual(h.calls.sessions, [], `status ${status}`);
  }
});

test('session check ignores a malformed JSON body (json() throws)', async () => {
  const h = createHarness({ origin: PORTAL, fetchImpl: async () => ({ ok: true, json: async () => { throw new SyntaxError('Unexpected token <'); } }) });
  await flush();
  assert.deepEqual(h.calls.sessions, []);
});

test('session check never trusts a non-boolean loggedIn value', async () => {
  for (const loggedIn of ['true', 1, null, {}]) {
    const h = createHarness({ origin: PORTAL, session: { loggedIn, kind: 'admin', admin: true } });
    await flush();
    assert.deepEqual(h.calls.sessions, [], JSON.stringify(loggedIn));
  }
});

test('script does not throw when no native bridge exists (plain browser / failed injection)', async () => {
  const h = createHarness({
    origin: PORTAL,
    exposePortalBridge: false,
    exposeAliasBridge: false,
    session: { loggedIn: true, kind: 'member', name: 'a', role: 'staff' },
  });
  await flush();
  assert.deepEqual(h.calls.sessions, []);
  assert.equal(h.calls.openAppSettings, 0);
});

test('script falls back to AndroidBridge alias when AndroidPortalBridge is absent', () => {
  const h = createHarness({ origin: 'https://gwangju-orders-migration.pages.dev', exposePortalBridge: false, initialTheme: 'dark' });
  assert.deepEqual(h.calls.aliasThemes, ['dark']);
  assert.deepEqual(h.calls.themes, []);
});

test('native side injects portal_custom.js only on trusted hosts (script itself has no origin guard)', () => {
  const main = readFileSync(join(root, 'app/src/main/java/kr/or/kcaa/gwangju/portal/MainActivity.kt'), 'utf8');
  assert.match(main, /private fun injectPortalEnhancements[\s\S]{0,200}if \(!PortalHosts\.isTrusted\(url\)\) return/);
});

// ───────── item 553: "요리광주 업무지원포털" 타이틀 노출 / html.kc-android-app ─────────
const portalCustomCss = readFileSync(join(root, 'app/src/main/assets/portal_custom.css'), 'utf8');
const mainActivitySrc = readFileSync(join(root, 'app/src/main/java/kr/or/kcaa/gwangju/portal/MainActivity.kt'), 'utf8');

test('portal_custom.js marks <html> with kc-android-app on internal origins', () => {
  const h = createHarness({ origin: 'https://gwangju-work-portal.pages.dev' });
  assert.ok(h.html.classList.contains('kc-android-app'));
});

test('portal_custom.js does not mark <html> on non-internal origins', () => {
  const h = createHarness({ origin: 'https://example.com' });
  assert.equal(h.html.classList.contains('kc-android-app'), false);
});

test('MainActivity adds kc-android-app at onPageStarted for trusted pages and sends the KCAAWssAndroid UA token', () => {
  assert.match(mainActivitySrc, /override fun onPageStarted[\s\S]{0,800}ANDROID_APP_CLASS_SCRIPT/);
  assert.match(mainActivitySrc, /ANDROID_APP_CLASS_SCRIPT\s*=\s*[\s\S]{0,120}classList\.add\('kc-android-app'\)/);
  assert.match(mainActivitySrc, /KCAAWssAndroid\/\$\{BuildConfig\.VERSION_NAME\}/);
});

test('portal_custom.css hides #pwa-open only inside html.kc-android-app and never hides the brand title', () => {
  assert.match(portalCustomCss, /html\.kc-android-app #pwa-open\s*\{\s*display:\s*none !important;/);
  assert.match(portalCustomCss, /html\.kc-android-app \.kc-brand span\s*\{[^}]*display:\s*block !important;/);
  // .kc-brand 를 숨기거나 잘라내는 규칙이 없어야 한다 (display:none / visibility:hidden / clip / 고정 폭 max-width)
  const rules = [...portalCustomCss.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^}]*)\}/g)];
  for (const [, selector, body] of rules) {
    if (!/kc-brand|kc-header-inner|\.kc-title/.test(selector)) continue;
    assert.doesNotMatch(body, /display:\s*none/, `${selector.trim()} must not hide the title`);
    assert.doesNotMatch(body, /visibility:\s*hidden|clip(-path)?:/, `${selector.trim()} must not clip the title`);
    assert.doesNotMatch(body, /max-(inline-size|width):\s*\d+px/, `${selector.trim()} must not cap title width`);
  }
});

test('portal_custom.css keeps the legacy 1-line header from clipping at 360/390px (no fixed header height clip)', () => {
  assert.doesNotMatch(portalCustomCss, /@media[^{]*max-width:\s*(3[0-9]{2})px[^{]*\{[^}]*\.kc-brand[^}]*display:\s*none/);
});

test('when #pwa-open is hidden by the portal, the app injects its own settings button', () => {
  const h = createHarness({
    origin: 'https://gwangju-work-portal.pages.dev',
    withPwaOpen: true,
    hidePwaOpen: true,
  });
  assert.ok(h.actions.querySelector('#kc-app-settings-btn'));
});
