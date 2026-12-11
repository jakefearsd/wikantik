import { describe, it, expect, beforeEach } from 'vitest';
import { renderHook } from '@testing-library/react';
import { useDraft } from './useDraft';
import { draftKey } from '../utils/draftKeys';

describe('useDraft when the edited page changes under a mounted editor (bughunt)', () => {
  beforeEach(() => localStorage.clear());

  it('offers the draft of the page now being edited, not the previous page', () => {
    localStorage.setItem(draftKey('alice', 'PageA'), JSON.stringify({ content: 'draft of A' }));
    localStorage.setItem(draftKey('alice', 'PageB'), JSON.stringify({ content: 'draft of B' }));
    const { result, rerender } = renderHook((p) => useDraft(p), {
      initialProps: { login: 'alice', pageId: 'PageA', enabled: true },
    });
    expect(result.current.draft.content).toBe('draft of A');
    rerender({ login: 'alice', pageId: 'PageB', enabled: true });
    expect(result.current.draft?.content).toBe('draft of B');
  });
});
