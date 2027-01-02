/** Every var(--token) read anywhere under src/ must be declared in globals.css (or be a known dynamic family). The design
 * system and the tool screens' own sheets apply only where the system's tokens do, so they may read those as well. */
import { describe, it, expect } from 'vitest';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, resolve } from 'node:path';

const SRC = resolve(process.cwd(), 'src');
const css = readFileSync(join(SRC, 'styles/globals.css'), 'utf8');
const declared = new Set([...css.matchAll(/(--[\w-]+)\s*:/g)].map((m) => m[1]));
// Built at runtime from a callout kind, e.g. `--callout-${kind}`; declared per kind in globals.css.
// Declared locally rather than in globals.css: --c / --callout-icon are set per .callout-* rule in article.css;
// --selection-bar-* are set on the selection bar in admin.css; --lp-col-<n> (a grid table's column widths) are set on
// each of the table's row lines by utils/livePreview/tableGrid.js.
const DYNAMIC = [/^--callout-$/, /^--cm-callout-tint$/, /^--c$/, /^--callout-icon$/, /^--selection-bar-(bg|border|accent)$/, /^--lp-col-$/];

const toolSheets = ['design-system/styles/tokens.css', 'design-system/styles/reading.css', 'styles/tools/wiki.css', 'styles/tools/reading.css', 'styles/tools/frame.css'].map((f) => readFileSync(join(SRC, f), 'utf8')).join('');
const toolTokens = new Set([...toolSheets.matchAll(/(--[\w-]+)\s*:/g)].map((m) => m[1]));
const isTool = (f) => /^(?:design-system|styles\/tools|tools)\//.test(f);

function walk(dir) {
  return readdirSync(dir).flatMap((name) => {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) return walk(p);
    return /\.(css|jsx?|tsx?)$/.test(name) && !/\.test\./.test(name) ? [p] : [];
  });
}

describe('CSS custom property usage', () => {
  const used = new Map();
  const usedByTools = new Map();
  for (const file of walk(SRC)) {
    for (const m of readFileSync(file, 'utf8').matchAll(/var\(\s*(--[\w-]+)/g)) {
      const name = file.slice(SRC.length + 1);
      const by = isTool(name) ? usedByTools : used;
      if (!by.has(m[1])) by.set(m[1], name);
    }
  }

  it('finds usages', () => {
    expect(used.size).toBeGreaterThan(50);
  });

  it('reads only tokens globals.css declares', () => {
    const undefinedTokens = [...used.entries()]
      .filter(([t]) => !declared.has(t) && !DYNAMIC.some((re) => re.test(t)))
      .map(([t, f]) => `${t} (${f})`)
      .sort();
    expect(undefinedTokens).toEqual([]);
  });

  it('a tool screen reads only tokens the design system or its own sheets declare', () => {
    expect(usedByTools.size).toBeGreaterThan(40);
    // --avatar-color is set by Avatar on its own element and by the rule that reads it.
    expect([...usedByTools.entries()].filter(([t]) => !toolTokens.has(t) && t !== '--avatar-color').map(([t, f]) => `${t} (${f})`)).toEqual([]);
  });
});
