import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import Tag from './Tag';

describe('Tag', () => {
  it('shows its text without a remove button by default', () => {
    render(<Tag>api</Tag>);
    expect(screen.getByText('api')).toHaveClass('ui-tag');
    expect(screen.queryByRole('button')).toBeNull();
  });
  // SDS-14: a label is one neutral pill; its colour is a dot before the text, so the text stays the information.
  it('marks with a dot of the colour, and stays a neutral pill itself', () => {
    render(<Tag color="var(--callout-note)">api</Tag>);
    const tag = screen.getByText('api');
    expect(tag.querySelector('.ui-tag-dot').style.background).toBe('var(--callout-note)');
    expect(tag.querySelector('.ui-tag-dot')).toHaveAttribute('aria-hidden', 'true');
    expect(tag.getAttribute('style')).toBeNull();
  });
  it('onRemove renders a labelled button that calls it', () => {
    const onRemove = vi.fn();
    render(<Tag onRemove={onRemove} removeLabel="Remove api">api</Tag>);
    fireEvent.click(screen.getByRole('button', { name: 'Remove api' }));
    expect(onRemove).toHaveBeenCalled();
  });
  it('the remove button is labelled Remove by default', () => {
    render(<Tag onRemove={() => {}}>api</Tag>);
    expect(screen.getByRole('button', { name: 'Remove' })).toBeInTheDocument();
  });
});
