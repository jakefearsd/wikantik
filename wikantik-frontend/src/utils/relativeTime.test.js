import { describe, it, expect } from 'vitest';
import { whenText } from './relativeTime';

const at = (d, h, m) => new Date(2026, 10, d, h, m).toISOString();

describe('relativeTime', () => {
  it('whenText adds the year only outside the current year and is empty for bad input', () => {
    expect(whenText(at(16, 13, 0), new Date(2026, 10, 20))).toBe('Nov 16 13:00');
    expect(whenText(new Date(2025, 11, 31, 8, 5).toISOString(), new Date(2026, 10, 20))).toBe('Dec 31 2025 08:05');
    expect(whenText(null)).toBe('');
    expect(whenText('nonsense')).toBe('');
  });
});
