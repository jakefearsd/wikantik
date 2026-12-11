import { describe, it, expect } from 'vitest';
import { readingTime } from './readingTime';

describe('readingTime frontmatter stripping (bughunt)', () => {
  it('does not swallow body text between two horizontal rules when the page has no frontmatter', () => {
    const middle = Array.from({ length: 400 }, () => 'word').join(' ');
    const text = `Intro paragraph here.\n\n---\n\n${middle}\n\n---\n\nOutro.`;
    // the 400 words between the rules are body text; frontmatter only exists at the very start
    expect(readingTime(text).words).toBeGreaterThanOrEqual(400);
  });
});
