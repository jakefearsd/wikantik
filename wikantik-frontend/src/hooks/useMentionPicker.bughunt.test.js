import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { renderHook, act } from '@testing-library/react';
import { useMentionPicker } from './useMentionPicker';

vi.mock('../utils/caretCoords', () => ({ getCaretCoordinates: vi.fn(() => ({ top: 1, left: 1 })) }));

function ta(value) {
  const el = document.createElement('textarea');
  el.value = value;
  el.selectionStart = value.length;
  el.selectionEnd = value.length;
  document.body.appendChild(el);
  return el;
}

describe('useMentionPicker stale responses (bughunt S4)', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('drops a response for the previous query that lands inside the next debounce window', async () => {
    let resolveA;
    const fetchCandidates = vi.fn((q) => (q === 'a'
      ? new Promise((r) => { resolveA = r; })
      : Promise.resolve([{ id: 'u-ab', displayName: 'ab person' }])));
    const textareaRef = { current: ta('hi @a') };
    const { result } = renderHook(() => useMentionPicker({ textareaRef, fetchCandidates }));
    await act(async () => { result.current.onChange({ target: textareaRef.current }); });
    await act(async () => { await vi.advanceTimersByTimeAsync(150); }); // fetch('a') in flight
    textareaRef.current.value = 'hi @ab';
    textareaRef.current.selectionStart = 6;
    textareaRef.current.selectionEnd = 6;
    await act(async () => { result.current.onChange({ target: textareaRef.current }); });
    // 'a' answers before the 'ab' debounce timer fires
    await act(async () => { resolveA([{ id: 'u-a', displayName: 'a-stale' }]); await Promise.resolve(); });
    expect(result.current.candidates).toEqual([]);
  });
});
