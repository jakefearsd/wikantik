import { describe, it, expect, beforeEach } from 'vitest';
import { renderHook, act } from '@testing-library/react';
import { useRecentSearches } from './useRecentSearches';

describe('useRecentSearches with a malformed stored value (bughunt)', () => {
  beforeEach(() => localStorage.clear());

  it('still records a search when localStorage holds a non-array JSON value', () => {
    localStorage.setItem('wikantik:recent-searches', '{"a":1}');
    const { result } = renderHook(() => useRecentSearches());
    act(() => { result.current.record('hello'); });
    expect(result.current.searches).toEqual(['hello']);
  });
});
