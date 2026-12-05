import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import DraftRestoreBanner from './DraftRestoreBanner';

const props = (over = {}) => ({
  draft: { content: 'a\nB\nc\nd', savedAt: Date.now() - 12 * 60 * 1000 },
  serverText: 'a\nb\nc',
  onRestore: vi.fn(), onDiscard: vi.fn(), onDismiss: vi.fn(),
  ...over,
});

describe('DraftRestoreBanner', () => {
  it('says how old the draft is and how many lines differ', () => {
    render(<DraftRestoreBanner {...props()} />);
    const text = screen.getByTestId('draft-restore-text').textContent;
    expect(text).toMatch(/12m ago/);
    expect(text).toMatch(/2 lines added, 1 line removed/);
  });
  it('says nothing differs in lines when only line endings differ', () => {
    render(<DraftRestoreBanner {...props({ draft: { content: 'a\nb\nc', savedAt: Date.now() }, serverText: 'a\r\nb\r\nc' })} />);
    expect(screen.getByTestId('draft-restore-text').textContent).toMatch(/no line differences/);
  });
  it('View differences toggles a draft-vs-server diff', () => {
    render(<DraftRestoreBanner {...props()} />);
    expect(screen.queryByTestId('conflict-diff')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'View differences' }));
    const diff = screen.getByTestId('conflict-diff');
    expect(diff.querySelector('.work-diff-del')).toHaveTextContent('b');
    expect(diff.querySelector('.work-diff-add')).toHaveTextContent('B');
    fireEvent.click(screen.getByRole('button', { name: 'Hide differences' }));
    expect(screen.queryByTestId('conflict-diff')).toBeNull();
  });
  it('wires Restore, Discard and Dismiss', () => {
    const p = props();
    render(<DraftRestoreBanner {...p} />);
    fireEvent.click(screen.getByRole('button', { name: 'Restore' }));
    fireEvent.click(screen.getByRole('button', { name: 'Discard' }));
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss draft notice' }));
    expect(p.onRestore).toHaveBeenCalled();
    expect(p.onDiscard).toHaveBeenCalled();
    expect(p.onDismiss).toHaveBeenCalled();
  });
  it('shows no counts before the server text has loaded', () => {
    render(<DraftRestoreBanner {...props({ serverText: null })} />);
    expect(screen.getByTestId('draft-restore-text').textContent).not.toMatch(/added|removed|no line differences/);
  });
  it('shows no counts when the diff falls back to remove-all / add-all', () => {
    const big = (t) => Array.from({ length: 2100 }, (_, i) => `${t}${i}`).join('\n');
    render(<DraftRestoreBanner {...props({ draft: { content: big('x'), savedAt: Date.now() }, serverText: big('y') })} />);
    expect(screen.getByTestId('draft-restore-text').textContent).not.toMatch(/added|removed/);
  });
});
