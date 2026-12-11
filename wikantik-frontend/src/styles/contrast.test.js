/** WCAG AA (4.5:1) for the small-text token pairings the accessibility audit flagged (D14), in both themes. */
import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const css = readFileSync(resolve(process.cwd(), 'src/styles/globals.css'), 'utf8');

function block(selector) {
  const start = css.indexOf(`${selector} {`);
  return css.slice(start, css.indexOf('\n}', start));
}

function tokens(selector) {
  return Object.fromEntries([...block(selector).matchAll(/(--[\w-]+)\s*:\s*(#[0-9a-fA-F]{6})\b/g)].map((m) => [m[1], m[2]]));
}

const channel = (c) => (c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4);
function luminance(hex) {
  const [r, g, b] = [1, 3, 5].map((i) => channel(parseInt(hex.slice(i, i + 2), 16) / 255));
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}
function ratio(a, b) {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
}

const light = tokens(':root');
const dark = { ...light, ...tokens('[data-theme="dark"]') };
const SURFACES = ['--bg', '--bg-elevated', '--bg-sidebar', '--code-bg'];

describe.each([['light', light], ['dark', dark]])('%s theme contrast', (_name, t) => {
  it.each([...SURFACES, '--sage-light'])('--text-muted on %s is at least 4.5:1', (surface) => {
    expect(ratio(t['--text-muted'], t[surface])).toBeGreaterThanOrEqual(4.5);
  });

  it.each(SURFACES)('--accent text on %s is at least 4.5:1', (surface) => {
    expect(ratio(t['--accent'], t[surface])).toBeGreaterThanOrEqual(4.5);
  });
});

describe('light theme primary button', () => {
  it('white text on --accent (and --accent-hover) is at least 4.5:1', () => {
    expect(ratio('#FFFFFF', light['--accent'])).toBeGreaterThanOrEqual(4.5);
    expect(ratio('#FFFFFF', light['--accent-hover'])).toBeGreaterThanOrEqual(4.5);
  });
});
