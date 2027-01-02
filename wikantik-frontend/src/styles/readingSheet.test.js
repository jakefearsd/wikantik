/** An article's type comes from the design system's reading.css; the wiki's own sheet only adds to it. */
import { describe, it, expect } from 'vitest';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { resolve } from 'node:path';

const SRC = resolve(process.cwd(), 'src');
const text = (file) => readFileSync(resolve(SRC, file), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
const ours = readdirSync(resolve(SRC, 'styles/tools')).map((f) => text(`styles/tools/${f}`)).join('\n');
const tokens = (css) => new Set([...css.matchAll(/(--[\w-]+)\s*:/g)].map((m) => m[1]));

describe('the reading styles', () => {
  it('are loaded after the controls and before the sheets that add to them', () => {
    const order = [...text('styles/design-system.js').matchAll(/import '([^']+)'/g)].map((m) => m[1]);
    const at = order.indexOf('../design-system/styles/reading.css');
    expect(at).toBe(order.indexOf('../design-system/styles/controls.css') + 1);
    expect(order.slice(at + 1).every((f) => f.startsWith('./tools/'))).toBe(true);
  });

  it('set again only those tokens of the system that have a reason to differ', () => {
    const system = [...tokens(text('design-system/styles/tokens.css'))].filter((t) => /^--(?:reading|print|link|code)-/.test(t));
    expect(system).toContain('--reading-measure');
    const again = system.filter((t) => tokens(ours).has(t)).sort();
    // The family adds the face that stands in while the serif loads; the measure gives way in a narrow window, and both
    // measures end outside the reading view; on paper, what the system sets on the article alone holds for the page,
    // and the parts of code and the visited links it leaves coloured are ink.
    expect(again).toEqual(['--code-attr', '--code-title', '--code-type', '--link-visited', '--reading-family', '--reading-measure', '--reading-measure-wide', '--reading-size']);
  });

  it('declare no face the system has', () => {
    const families = [...ours.matchAll(/@font-face\s*\{[^}]*font-family:\s*'([^']+)'/g)].map((m) => m[1]);
    expect([...new Set(families)].sort()).toEqual(['DM Sans stand-in', 'Source Serif stand-in']);
  });
});

describe('the text of a page', () => {
  it('takes its class from proseClass() wherever it is shown', () => {
    const sources = readdirSync(SRC, { recursive: true }).filter((f) => /\.jsx?$/.test(f) && !/\.test\./.test(f) && f !== 'tools/designOn.js');
    const code = (f) => readFileSync(resolve(SRC, f), 'utf8').replace(/\/\*[\s\S]*?\*\/|^\s*\/\/.*$/gm, '');
    expect(sources.filter((f) => code(f).includes('article-prose'))).toEqual([]);
    expect(sources.filter((f) => code(f).includes('proseClass()')).sort())
      .toEqual(['components/DiffViewer.jsx', 'components/PageEditor.jsx', 'components/PageView.jsx', 'utils/livePreview/widgets.js']);
  });
});

describe('the font files', () => {
  const folders = ['styles/fonts', 'design-system/font'].map((f) => resolve(SRC, f));
  const files = folders.flatMap((dir) => readdirSync(dir).filter((f) => f.endsWith('.woff2')).map((f) => resolve(dir, f)));

  it('are each here once', () => {
    const hashes = files.map((f) => createHash('sha256').update(readFileSync(f)).digest('hex'));
    expect(files.filter((_, i) => hashes.indexOf(hashes[i]) !== i)).toEqual([]);
  });

  it('have their licence beside them', () => {
    const licence = (file) => {
      const [dir, name] = [resolve(file, '..'), file.split('/').pop()];
      const family = /^(dm-sans|jetbrains-mono|playfair-display|source-serif-4)-/.exec(name)[1];
      if (dir === folders[0]) return resolve(dir, `${family}-OFL.txt`);
      return resolve(dir, family === 'dm-sans' ? 'LICENSE' : `LICENSE-${family}`);
    };
    expect([...new Set(files.map(licence))].filter((f) => !existsSync(f))).toEqual([]);
  });
});
