import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const css = readFileSync(resolve(process.cwd(), 'src/styles/article.css'), 'utf8');

/** The declaration block of the first rule whose selector list contains `selector`. */
function ruleFor(selector) {
  const re = /([^{}]+)\{([^}]*)\}/g;
  let m;
  while ((m = re.exec(css)) !== null) {
    if (m[1].split(',').some((s) => s.trim().endsWith(selector))) return m[2];
  }
  return null;
}

describe('server diff rows', () => {
  it('styles additions with the success tokens', () => {
    const rule = ruleFor('td.diffadd');
    expect(rule).not.toBeNull();
    expect(rule).toContain('var(--success-bg)');
  });

  it('styles removals with the danger tokens', () => {
    const rule = ruleFor('td.diffrem');
    expect(rule).not.toBeNull();
    expect(rule).toContain('var(--danger-bg)');
  });

  it('gives additions and removals different looks', () => {
    expect(ruleFor('td.diffadd')).not.toEqual(ruleFor('td.diffrem'));
  });
});
