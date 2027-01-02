import { describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { resolve } from 'node:path';

const css = readFileSync(resolve(__dirname, 'fonts.css'), 'utf8');
const shell = readFileSync(resolve(__dirname, '../../index.html'), 'utf8');
const faces = [...css.matchAll(/@font-face\s*\{([^}]*)\}/g)].map(([, body]) => {
  const get = (name) => new RegExp(`${name}:\\s*([^;]+);`).exec(body)?.[1].trim();
  return {
    family: get('font-family'), style: get('font-style'), weight: get('font-weight'), display: get('font-display'),
    file: /url\('?([^')]+)'?\)/.exec(body)?.[1], latin: /U\+0000-00FF/.test(get('unicode-range')),
  };
});

/** The files both looks use, held by the design system's copy: the first 16 digits of each SHA-256. */
const SHARED = {
  'dm-sans-latin-ext-wght-italic.woff2': 'b72f7226650dcbc6',
  'dm-sans-latin-wght-italic.woff2': 'd5c53a5053653697',
  'source-serif-4-latin-ext-wght-italic.woff2': '2078240cee94e627',
  'source-serif-4-latin-ext-wght-normal.woff2': '155f6e701097cc26',
  'source-serif-4-latin-wght-italic.woff2': '96e6393209728ab9',
  'source-serif-4-latin-wght-normal.woff2': 'f2ea9c12d2fe9bd3',
};

describe('the fonts (SDS-32: no request leaves the product)', () => {
  it('come from the wiki: every face names a file that is here, and no file is left over', () => {
    expect(css).not.toMatch(/https?:\/\/fonts|url\(\s*'?https?:/);
    const named = new Set(faces.map((f) => f.file));
    named.forEach((file) => expect(existsSync(resolve(__dirname, file)), file).toBe(true));
    const own = [...named].filter((f) => f.startsWith('./fonts/')).map((f) => f.slice('./fonts/'.length)).sort();
    expect(readdirSync(resolve(__dirname, 'fonts')).filter((f) => f.endsWith('.woff2')).sort()).toEqual(own);
  });

  it('are the files Google Fonts served, also where the design system holds them (today\'s look must not change with its version)', () => {
    const shared = [...new Set(faces.map((f) => f.file))].filter((f) => !f.startsWith('./fonts/')).sort();
    const sum = (f) => createHash('sha256').update(readFileSync(resolve(__dirname, f))).digest('hex').slice(0, 16);
    expect(Object.fromEntries(shared.map((f) => [f.replace('../design-system/font/', ''), sum(f)]))).toEqual(SHARED);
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
