import { describe, it, expect } from 'vitest';
import { readFileSync, readdirSync } from 'node:fs';
import { resolve } from 'node:path';
import { preprocessCSS, resolveConfig } from 'vite';
import { SCOPE, isToolSheet, scopeSelector, toolScope } from './toolScope.js';
import { selectorsOf, unscopedSelectors } from './check-dist.js';

const ROOT = process.cwd();
const config = await resolveConfig({ configFile: false, root: ROOT, css: { postcss: { plugins: [toolScope()] } } }, 'build');
const built = async (file, text) => (await preprocessCSS(text ?? readFileSync(resolve(ROOT, file), 'utf8'), resolve(ROOT, file), config)).code;
const sheets = ['src/design-system/styles', 'src/styles/tools']
  .flatMap((dir) => readdirSync(resolve(ROOT, dir)).filter((n) => n.endsWith('.css')).map((n) => `${dir}/${n}`));

describe('scopeSelector', () => {
  const PAGE = `html${SCOPE}`;
  it.each([
    [':root', PAGE],
    ['html', PAGE],
    ['body', `${PAGE} body`],
    ['body > main', `${PAGE} body > main`],
    ['html:has(dialog.modal-dialog[open])', `${PAGE}:has(dialog.modal-dialog[open])`],
    ['[data-theme="dark"]', `${PAGE}[data-theme="dark"]`],
    ['[data-theme="dark"] .ui-input', `${PAGE}[data-theme="dark"] .ui-input`],
    ['.btn:hover', `${SCOPE} .btn:hover`],
    ['select.ui-select', `${SCOPE} select.ui-select`],
  ])('%s becomes %s', (from, to) => expect(scopeSelector(from)).toBe(to));

  it.each(['*', '*::before', 'a', 'button', 'input[type="checkbox"]', '::selection', ':where(dialog.modal-dialog)'])(
    '%s keeps its weight, so it cannot win over a class of the product', (s) => {
      expect(scopeSelector(s)).toBe(`:where(${SCOPE}) ${s}`);
    });

  it('matches light and dark when the mark and the theme stand on the same element, and nothing without the mark', () => {
    document.body.innerHTML = '<p class="ui-input"></p>';
    const root = document.documentElement;
    const matches = () => ['[data-theme="dark"]', '[data-theme="dark"] .ui-input', ':root', '.ui-input']
      .map((s) => document.querySelectorAll(scopeSelector(s)).length);
    root.setAttribute('data-theme', 'dark');
    expect(matches()).toEqual([0, 0, 0, 0]);
    root.setAttribute('data-design-system', '');
    expect(matches()).toEqual([1, 1, 1, 1]);
    root.setAttribute('data-theme', 'light');
    expect(matches()).toEqual([0, 0, 1, 1]);
    root.removeAttribute('data-theme');
    root.removeAttribute('data-design-system');
  });

  it('refuses a page selector it does not know, rather than let it out', () => {
    for (const s of ['html.no-js', ':root[lang]', ':scope.x', '.a[data-theme="dark"]', '[data-theme="dark"] [data-theme="light"]']) {
      expect(() => scopeSelector(s), s).toThrow(/no rule for the selector/);
    }
  });
});

describe('the scoped sheets', () => {
  it('are the system\'s and the product\'s tool sheets, and no other', () => {
    expect(sheets.length).toBeGreaterThanOrEqual(5);
    for (const sheet of sheets) expect(isToolSheet(resolve(ROOT, sheet)), sheet).toBe(true);
    for (const other of ['globals.css', 'admin.css', 'article.css', 'fonts.css']) {
      expect(isToolSheet(resolve(ROOT, 'src/styles', other)), other).toBe(false);
    }
  });

  it.each(sheets)('%s has no selector that can match outside the scope', async (sheet) => {
    const code = await built(sheet);
    if (!sheet.endsWith('font.css')) expect(selectorsOf(code).length).toBeGreaterThan(1);
    expect(unscopedSelectors(code)).toEqual([]);
  });

  it('does not take over the keyframes of globals.css, whose names are the same', async () => {
    const code = await built('src/design-system/styles/controls.css');
    const globals = readFileSync(resolve(ROOT, 'src/styles/globals.css'), 'utf8');
    const names = (css) => [...css.matchAll(/@keyframes\s+([\w-]+)/g)].map((m) => m[1]);
    expect(names(code).length).toBeGreaterThan(0);
    expect(names(code).filter((n) => names(globals).includes(n))).toEqual([]);
    const used = [...code.matchAll(/animation:\s*([\w-]+)/g)].map((m) => m[1]).filter((n) => n !== 'none');
    expect(used.filter((n) => !names(code).includes(n))).toEqual([]);
  });

  it('leaves every other sheet as it is', async () => {
    const text = ':root { --a: 1px; }\n.btn { color: red; }';
    expect(await built('src/styles/globals.css', text)).toBe(text);
  });
});
