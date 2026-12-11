import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const css = readFileSync(resolve(process.cwd(), 'src/styles/globals.css'), 'utf8');

// No layout engine in vitest, so this pins the two declarations that were verified (headless Chrome, a card holding a
// 100-character unbroken token: document scrollWidth 710 before, equal to the viewport after) to stop the narrow-screen
// search overflow (D10) coming back.
describe('search results at narrow widths', () => {
  it('stretches the stacked column instead of shrink-wrapping it to its widest token', () => {
    const media = css.slice(css.indexOf('@media (max-width: 768px) {\n  .search-layout'));
    const block = media.slice(0, media.indexOf('.search-facets'));
    expect(block).toMatch(/align-items:\s*stretch/);
  });

  it('lets a long unbroken token wrap inside the results column', () => {
    const rule = css.match(/\.search-results-column\s*\{([^}]*)\}/)[1];
    expect(rule).toMatch(/overflow-wrap:\s*anywhere/);
  });
});
