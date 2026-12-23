import { describe, it, expect } from 'vitest';
import { anchoredInsertPos, replaceInUnplaced } from './queuedInserts';

describe('anchoredInsertPos', () => {
  it('finds the place between the texts that surrounded it, wherever they moved', () => {
    expect(anchoredInsertPos('new line\nalpha beta', { before: 'alpha', after: ' beta' })).toBe('new line\nalpha'.length);
  });

  it('uses the text after it, then the text before it, when they are no longer adjacent', () => {
    expect(anchoredInsertPos('alpha XX beta', { before: 'alpha', after: ' beta' })).toBe('alpha XX'.length);
    expect(anchoredInsertPos('alpha XX', { before: 'alpha', after: ' beta' })).toBe('alpha'.length);
  });

  it('falls back to a short anchor when the long one was edited', () => {
    const before = 'this long sentence was changed: keep this end';
    expect(anchoredInsertPos('CHANGED: keep this end!', { before, after: '' })).toBe('CHANGED: keep this end'.length);
  });

  it('goes to the end of the document when no anchor is left', () => {
    expect(anchoredInsertPos('other text', { before: 'alpha', after: 'beta' })).toBe('other text'.length);
    expect(anchoredInsertPos('other text', {})).toBe('other text'.length);
  });

  it('does not guess between repeated anchors', () => {
    expect(anchoredInsertPos('alpha\nalpha\n', { before: 'alpha', after: '' })).toBeNull();
  });
});

describe('replaceInUnplaced', () => {
  it('replaces the first match in each text, literally', () => {
    expect(replaceInUnplaced(['a ![up]() b', 'other'], '![up]()', '$& [x](x)')).toEqual(['a $& [x](x) b', 'other']);
  });

  it('drops a text that is left empty', () => {
    expect(replaceInUnplaced(['![up]()', 'kept'], '![up]()', '')).toEqual(['kept']);
  });
});
