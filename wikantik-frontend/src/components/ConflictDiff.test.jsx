import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import ConflictDiff from './ConflictDiff';

describe('ConflictDiff', () => {
  it('a CRLF server text against the same LF text shows no changes', () => {
    render(<ConflictDiff serverText={'a\r\nb\r\nc'} myText={'a\nb\nc'} />);
    const diff = screen.getByTestId('conflict-diff');
    expect(diff.querySelector('.work-diff-add')).toBeNull();
    expect(diff.querySelector('.work-diff-del')).toBeNull();
  });
  it('shows only the real change across line endings', () => {
    render(<ConflictDiff serverText={'a\r\nb\r\nc'} myText={'a\nB\nc'} />);
    const diff = screen.getByTestId('conflict-diff');
    expect(diff.querySelectorAll('.work-diff-del')).toHaveLength(1);
    expect(diff.querySelector('.work-diff-add')).toHaveTextContent('B');
  });
});
