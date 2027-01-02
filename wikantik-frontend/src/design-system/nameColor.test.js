import { describe, it, expect } from 'vitest';
import { NAME_PALETTE, hashName, colorForName } from './nameColor';

describe('a colour from a name', () => {
  it('is the same for the same name, every time', () => {
    expect(colorForName('Lena Park')).toBe(colorForName('Lena Park'));
    expect(hashName('Lena Park')).toBe(hashName('Lena Park'));
  });
  it('is one of the eight tokens of the palette, never a colour of its own', () => {
    expect(NAME_PALETTE).toHaveLength(8);
    for (const name of ['a', 'Otto', 'release-agent', '', 'Ζωή']) {
      expect(NAME_PALETTE).toContain(colorForName(name));
      expect(colorForName(name)).toMatch(/^var\(--callout-[a-z]+\)$/);
    }
  });
  it('leaves the reds out, so a name never looks like an error', () => {
    expect(NAME_PALETTE.join(' ')).not.toMatch(/failure|danger|bug/);
  });
  it('spreads different names over the palette', () => {
    const seen = new Set(['Alice', 'Bob', 'Carol', 'Dave', 'Erin', 'Frank', 'Grace', 'Heidi', 'Ivan', 'Judy', 'Mallory', 'Niaj'].map(colorForName));
    expect(seen.size).toBeGreaterThan(3);
  });
});
