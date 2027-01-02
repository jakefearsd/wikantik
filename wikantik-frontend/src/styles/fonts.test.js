import { describe, expect, it } from 'vitest';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { resolve } from 'node:path';

const css = readFileSync(resolve(__dirname, 'fonts.css'), 'utf8');
const shell = readFileSync(resolve(__dirname, '../../index.html'), 'utf8');
const faces = [...css.matchAll(/@font-face\s*\{([^}]*)\}/g)].map(([, body]) => {
  const get = (name) => new RegExp(`${name}:\\s*([^;]+);`).exec(body)?.[1].trim();
  return {
    family: get('font-family'), style: get('font-style'), weight: get('font-weight'), display: get('font-display'),
    file: /url\('?\.\/fonts\/([^')]+)'?\)/.exec(body)?.[1], latin: /U\+0000-00FF/.test(get('unicode-range')),
  };
});

describe('the fonts (SDS-32: no request leaves the product)', () => {
  it('come from the wiki: every face names a file that is here, and no file is left over', () => {
    expect(css).not.toMatch(/https?:\/\/fonts|url\(\s*'?https?:/);
    const named = new Set(faces.map((f) => f.file));
    named.forEach((file) => expect(existsSync(resolve(__dirname, 'fonts', file)), file).toBe(true));
    expect(readdirSync(resolve(__dirname, 'fonts')).filter((f) => f.endsWith('.woff2')).sort()).toEqual([...named].sort());
  });

  it('cover the families, styles and weights the styles use', () => {
    const latin = faces.filter((f) => f.latin).map((f) => `${f.family} ${f.style} ${f.weight}`).sort();
    expect(latin).toEqual([
      "'DM Sans' italic 100 1000", "'DM Sans' normal 100 1000",
      "'JetBrains Mono' normal 400", "'JetBrains Mono' normal 500", "'JetBrains Mono' normal 600",
      "'Playfair Display' italic 400 900", "'Playfair Display' normal 400 900",
      "'Source Serif 4' italic 200 900", "'Source Serif 4' normal 200 900",
    ]);
    expect(faces.every((f) => f.display === 'swap')).toBe(true);
  });

  it('are not asked of anybody else by the shell', () => {
    expect([...shell.matchAll(/(?:href|src)\s*=\s*"(https?:)?\/\/[^"]*"/g)].map((m) => m[0])).toEqual([]);
  });
});
