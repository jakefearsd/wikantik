import { describe, it, expect, beforeEach, afterEach } from 'vitest';
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { checkDist, modulePreloads, selectorsOf, unscopedSelectors } from './check-dist.js';

let dir;
const write = (rel, text) => writeFileSync(join(dir, rel), text);
const map = (m) => { write('modules.json', JSON.stringify(m)); return join(dir, 'modules.json'); };
const CLEAN = { 'assets/vendor-a.js': ['/w/node_modules/react-markdown/index.js'], 'assets/vendor-b.js': ['/w/x.js'] };
const SHEET = '<link rel="stylesheet" crossorigin href="/assets/design-system-a.css" data-design-sheet disabled>';
const html = (...hrefs) => `<!doctype html><html lang="en"><head><link rel="icon" href="/favicon.svg">${SHEET}${hrefs.map((h) => `<link rel="modulepreload" crossorigin href="${h}">`).join('')}`
  + '<script type="module" crossorigin src="/assets/index-a.js"></script></head>';

beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), 'check-dist-'));
  mkdirSync(join(dir, 'assets'));
  write('assets/vendor-a.js', 'export const x = 1;');
  write('favicon-design.svg', '<svg/>');
  write('assets/index-a.js', 'import("./mermaidRenderer-a.js")');
});
afterEach(() => { rmSync(dir, { recursive: true, force: true }); });

describe('check-dist', () => {
  it('reads modulepreload hrefs', () => {
    expect(modulePreloads(html('/assets/a.js', '/assets/b.js'))).toEqual(['/assets/a.js', '/assets/b.js']);
    expect(modulePreloads('<link href="/x.css" rel="stylesheet">')).toEqual([]);
  });

  it('passes a clean build (a lazy Mermaid reference in the entry is fine)', () => {
    write('index.html', html('/assets/vendor-a.js'));
    expect(checkDist(dir, map(CLEAN))).toEqual([]);
  });

  it('fails a preload named after Mermaid, one containing Mermaid code, and a missing one', () => {
    write('assets/mermaid-a.js', 'x');
    write('assets/vendor-b.js', 'var mermaidAPI = {};');
    write('index.html', html('/assets/mermaid-a.js', '/assets/vendor-b.js', '/assets/gone.js'));
    const problems = checkDist(dir, map(CLEAN));
    expect(problems).toHaveLength(3);
    expect(problems[0]).toMatch(/mermaid-a\.js, a diagram-library chunk \(by name\)/);
    expect(problems[1]).toMatch(/vendor-b\.js, which contains diagram-library code/);
    expect(problems[2]).toMatch(/gone\.js, which is not in/);
  });

  it('fails a style sheet or a font from another host, in the shell or in a style sheet', () => {
    write('index.html', `${html()}<link rel="stylesheet" href="https://fonts.example/css">`);
    write('assets/index-a.css', "@import 'https://a.example/x.css';@font-face{src:url(//b.example/x.woff2)}a{background:url(./x.svg)}");
    const problems = checkDist(dir, map(CLEAN));
    expect(problems).toEqual([
      expect.stringMatching(/index\.html loads https:\/\/fonts\.example\/css from another host/),
      expect.stringMatching(/index-a\.css loads https:\/\/a\.example\/x\.css from another host/),
      expect.stringMatching(/index-a\.css loads \/\/b\.example\/x\.woff2 from another host/),
    ]);
  });

  it('reads the selectors of a minified sheet, without at-rules, keyframe steps and quoted braces', () => {
    const css = '@font-face{font-family:x}@media (width<=9px){.a,.b>c{top:0}}@keyframes k{0%{top:0}to{top:1px}}.d:after{content:"}{"}e{top:0}';
    expect(selectorsOf(css)).toEqual(['.a,.b>c', '.d:after', 'e']);
  });

  it('knows a selector that can match without the mark', () => {
    const inside = 'html[data-design-system]{}[data-design-system] .a+.b,:where([data-design-system]) a{}html[data-design-system][data-theme=dark] .c{}html[data-design-system] body{}';
    expect(unscopedSelectors(inside)).toEqual([]);
    expect(unscopedSelectors('.a{}[data-design-system]~.b{}[data-design-system] + .c{}.d [data-design-system]{}[data-design-system] .e,.f{}:not([data-design-system]) .g{}[data-theme=dark] .h{}'))
      .toEqual(['.a', '[data-design-system]~.b', '[data-design-system] + .c', '.d [data-design-system]', '.f', ':not([data-design-system]) .g', '[data-theme=dark] .h']);
  });

  it('fails the design system without its mark, or loaded with the switch off', () => {
    write('index.html', `${html()}<link rel="stylesheet" crossorigin href="/assets/index-a.css">`);
    write('assets/index-a.css', '.btn{top:0}');
    write('assets/design-system-a.css', 'html[data-design-system]{--brand-accent:#0b6b7a}[data-design-system] .btn{top:0}');
    expect(checkDist(dir, map(CLEAN))).toEqual([]);
    write('assets/design-system-a.css', ':root{--brand-accent:#0b6b7a}');
    expect(checkDist(dir, map(CLEAN))).toEqual([expect.stringMatching(/design-system-a\.css holds the design system and a selector outside its scope: :root/)]);
    write('assets/design-system-a.css', '');
    write('assets/index-a.css', '[data-design-system] .btn{top:0}');
    expect(checkDist(dir, map(CLEAN))).toEqual([expect.stringMatching(/index\.html loads assets\/index-a\.css/)]);
  });

  it('fails a shell in which the server could not switch the design system on', () => {
    write('index.html', html().replace(' data-design-sheet disabled', '').replace('/favicon.svg', '/icon.svg'));
    rmSync(join(dir, 'favicon-design.svg'));
    expect(checkDist(dir, map(CLEAN))).toEqual([
      expect.stringMatching(/index\.html must have data-design-sheet disabled> exactly once/),
      expect.stringMatching(/index\.html must have href="\/favicon\.svg" exactly once/),
      expect.stringMatching(/favicon-design\.svg is missing/),
    ]);
  });

  it('fails a style sheet that names a file from the server root, which a context path would break', () => {
    write('index.html', html());
    write('assets/index-a.css', '@font-face{src:url(/assets/x.woff2)}@font-face{src:url(./y.woff2)}');
    expect(checkDist(dir, map(CLEAN))).toEqual([expect.stringMatching(/index-a\.css names \/assets\/x\.woff2 from the server root/)]);
  });

  it('fails a chunk over budget unless it is a known monolithic lazy library', () => {
    write('index.html', html());
    write('assets/big-a.js', 'x'.repeat(700 * 1000 + 1));
    write('assets/elk-IJKZ-a.js', 'x'.repeat(700 * 1000 + 1));
    expect(checkDist(dir, map(CLEAN))).toEqual([expect.stringMatching(/assets\/big-a\.js is 700\.00 kB, over the 700 kB chunk budget/)]);
  });

  it('fails a preload holding a Mermaid-family module even when its code never says "mermaid"', () => {
    write('assets/chunk-X.js', 'var a=1;');
    write('index.html', html('/assets/chunk-X.js'));
    const problems = checkDist(dir, map({ 'assets/chunk-X.js': ['/w/node_modules/mermaid/node_modules/dompurify/x.js'] }));
    expect(problems).toEqual([expect.stringMatching(/chunk-X\.js, which holds Mermaid-family module .*dompurify/)]);
    expect(checkDist(dir, map({ 'assets/chunk-X.js': ['/w/node_modules/dagre-d3-es/src/index.js'] }))).toHaveLength(1);
  });

  it('fails a preload the module map does not know, and a missing build or map', () => {
    write('index.html', html('/assets/vendor-a.js'));
    expect(checkDist(dir, map({}))).toEqual([expect.stringMatching(/does not know \(stale map\?\)/)]);
    expect(checkDist(dir, join(dir, 'none.json'))[0]).toMatch(/none\.json not found/);
    expect(checkDist(join(dir, 'nope'), map(CLEAN))[0]).toMatch(/index\.html not found/);
  });
});
