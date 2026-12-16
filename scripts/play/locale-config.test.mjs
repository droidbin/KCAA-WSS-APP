// node --test scripts/play/*.test.mjs
// Guards the fix for Play bundles.upload HTTP 400 "languages are not supported for translation: en" (v1.12.5).
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const gradle = readFileSync(join(root, 'app/build.gradle.kts'), 'utf8');
const resDir = join(root, 'app/src/main/res');

describe('release bundle locale configuration', () => {
  it('restricts packaged locales to ko with resourceConfigurations', () => {
    assert.match(gradle, /resourceConfigurations\s*\+=\s*listOf\("ko"\)/);
  });

  it('ships no values-en resource directory or locales_config in the app sources', () => {
    const dirs = readdirSync(resDir).filter((d) => /^values-(en|b\+en)/.test(d));
    assert.deepEqual(dirs, []);
    assert.equal(existsSync(join(resDir, 'xml/locales_config.xml')), false);
  });
});
