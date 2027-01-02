import { render, screen } from '@testing-library/react';
import { describe, it, expect } from 'vitest';
import Lozenge from './Lozenge';

describe('Lozenge', () => {
  it('shows its word, neutral unless a tone is given', () => {
    render(<Lozenge>disabled</Lozenge>);
    expect(screen.getByText('disabled')).toHaveClass('ui-lozenge', 'ui-lozenge-todo');
  });
  it.each(['todo', 'progress', 'done', 'warning'])('takes the tone %s', (tone) => {
    render(<Lozenge tone={tone}>word</Lozenge>);
    expect(screen.getByText('word')).toHaveClass('ui-lozenge', `ui-lozenge-${tone}`);
  });
  it('knows no product’s statuses: a product maps its own states to a tone and a word', () => {
    const { container } = render(<Lozenge status="in_progress" />);
    expect(container.firstChild).toHaveClass('ui-lozenge-todo');
    expect(container.firstChild).toBeEmptyDOMElement();
  });
});
