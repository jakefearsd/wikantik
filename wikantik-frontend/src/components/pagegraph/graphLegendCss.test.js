import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const css = readFileSync(resolve(process.cwd(), 'src/components/pagegraph/graph.css'), 'utf8');

// No layout engine in vitest: pin the declaration that stops the corpus-sized cluster list from covering the canvas (D8).
describe('Page Graph legend', () => {
  it('caps its height and scrolls, so a long cluster list cannot run the full height of the canvas', () => {
    const rule = css.match(/\.graph-legend\s*\{([^}]*)\}/)[1];
    expect(rule).toMatch(/max-height:\s*\d+vh/);
    expect(rule).toMatch(/overflow-y:\s*auto/);
  });
});
