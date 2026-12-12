import { describe, it, expect, beforeEach, afterEach } from 'vitest';
import { mkdtempSync, mkdirSync, writeFileSync, rmSync, utimesSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join, resolve, relative, sep } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { computeBuildVersion, isTestOnly } from './buildVersion.js';

// A minimal tree shaped like wikantik-frontend. `order` lets a test create the same files in another sequence.
const TREE = {
  'src/main.jsx': 'import "./App.jsx";',
  'src/App.jsx': 'export default 1;',
  'src/utils/a.js': 'export const a = 1;',
  'src/utils/__fixtures__/f.json': '{}',
  'public/favicon.svg': '<svg/>',
  'index.html': '<html></html>',
  'package-lock.json': '{}',
  'vite.config.js': "import { X } from './scripts/bundleFamilies.js'",
  'scripts/bundleFamilies.js': 'export const X = 1;',
  'scripts/buildVersion.js': '// self',
  'scripts/check-dist.js': '// not imported by vite.config.js',
};

let dir;
const write = (rel, text, root = dir) => {
  mkdirSync(dirname(join(root, rel)), { recursive: true });
  writeFileSync(join(root, rel), text);
};
const populate = (root, order = Object.keys(TREE)) => order.forEach((rel) => write(rel, TREE[rel], root));
const version = (appVersion = '1.0.0', root = dir) => computeBuildVersion({ root, appVersion });

beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), 'build-version-'));
  populate(dir);
});
afterEach(() => { rmSync(dir, { recursive: true, force: true }); });

describe('computeBuildVersion', () => {
  it('is 16 lowercase hex characters, and the same for the same tree twice', () => {
    expect(version()).toMatch(/^[0-9a-f]{16}$/);
    expect(version()).toBe(version());
  });

  it('does not depend on file creation order or mtimes', () => {
    const other = mkdtempSync(join(tmpdir(), 'build-version-'));
    try {
      populate(other, Object.keys(TREE).reverse());
      expect(version('1.0.0', other)).toBe(version());
      const old = new Date('2001-01-01T00:00:00Z');
      utimesSync(join(dir, 'src/App.jsx'), old, old);
      expect(version()).toBe(version('1.0.0', other));
    } finally {
      rmSync(other, { recursive: true, force: true });
    }
  });

  it.each([
    ['changing a source file', () => write('src/App.jsx', 'export default 2;')],
    ['adding a source file', () => write('src/new.js', 'export {};')],
    ['renaming a source file', () => { rmSync(join(dir, 'src/utils/a.js')); write('src/utils/b.js', TREE['src/utils/a.js']); }],
    ['changing package-lock.json', () => write('package-lock.json', '{"a":1}')],
    ['changing index.html', () => write('index.html', '<html>x</html>')],
    ['changing vite.config.js', () => write('vite.config.js', TREE['vite.config.js'] + '\n// x')],
    ['changing a public file', () => write('public/favicon.svg', '<svg id="x"/>')],
    ['adding a public file', () => write('public/robots.txt', 'x')],
    ['changing a script vite.config.js imports', () => write('scripts/bundleFamilies.js', 'export const X = 2;')],
    ['changing the build version script itself', () => write('scripts/buildVersion.js', '// self 2')],
    ['a line-ending change (bytes are not normalised)', () => write('src/App.jsx', 'export default 1;\r\n')],
  ])('changes with %s', (_name, mutate) => {
    const before = version();
    mutate();
    expect(version()).not.toBe(before);
  });

  it('changes with the app version', () => {
    expect(version('1.0.0')).not.toBe(version('1.0.1'));
  });

  it.each([
    ['a test file', () => write('src/App.test.jsx', 'test')],
    ['a changed js test file', () => { write('src/utils/a.test.js', 'one'); write('src/utils/a.test.js', 'two'); }],
    ['a file under src/test/', () => write('src/test/helper.js', 'x')],
    ['src/setupTests.js', () => write('src/setupTests.js', 'x')],
    ['a file under src/bench/', () => write('src/bench/x.bench.js', 'x')],
    ['a fixture', () => write('src/utils/__fixtures__/g.json', '[]')],
    ['a snapshot', () => write('src/utils/__snapshots__/a.test.js.snap', 'x')],
    ['a node_modules file under src', () => write('src/node_modules/.vite/r.json', 'x')],
    ['a script vite.config.js does not import', () => write('scripts/check-dist.js', '// changed')],
    ['dist, coverage and node_modules at the root', () => {
      write('dist/index.html', 'x'); write('coverage/a.html', 'x'); write('node_modules/p/i.js', 'x');
    }],
  ])('ignores %s', (_name, mutate) => {
    const before = version();
    mutate();
    expect(version()).toBe(before);
  });

  it('works without a public directory', () => {
    rmSync(join(dir, 'public'), { recursive: true });
    expect(version()).toMatch(/^[0-9a-f]{16}$/);
  });

  it('is stable on the real wikantik-frontend tree', () => {
    const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
    const first = computeBuildVersion({ root, appVersion: 'dev' });
    expect(first).toMatch(/^[0-9a-f]{16}$/);
    expect(computeBuildVersion({ root, appVersion: 'dev' })).toBe(first);
  });
  // The hash leaves test-only paths out, which is only right while nothing shipped imports them: such an import
  // would let the bundle change without the build version changing.
  it('no shipped source file imports a path the hash leaves out', () => {
    const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
    const files = readdirSync(join(root, 'src'), { recursive: true, withFileTypes: true })
      .filter((e) => e.isFile() && /\.(js|jsx)$/.test(e.name))
      .map((e) => relative(root, join(e.parentPath, e.name)).split(sep).join('/'))
      .filter((rel) => !rel.includes('node_modules/') && !isTestOnly(rel));
    expect(files.length).toBeGreaterThan(100);
    const offenders = [];
    for (const rel of files) {
      const text = readFileSync(join(root, rel), 'utf8');
      for (const m of text.matchAll(/(?:from\s*|import\s*\(\s*|import\s+)['"](\.{1,2}\/[^'"]+)['"]/g)) {
        const target = relative(root, resolve(root, dirname(rel), m[1])).split(sep).join('/');
        if (isTestOnly(target) || isTestOnly(target + '.js') || isTestOnly(target + '/index.js')) {
          offenders.push(rel + ' -> ' + m[1]);
        }
      }
    }
    expect(offenders).toEqual([]);
  });
});
