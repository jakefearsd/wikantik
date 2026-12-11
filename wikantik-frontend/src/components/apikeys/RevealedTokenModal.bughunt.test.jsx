import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import RevealedTokenModal from './RevealedTokenModal';

const record = { principalLogin: 'alice', label: 'ci' };

describe('RevealedTokenModal (bughunt)', () => {
  it('does not dismiss the show-once token when the backdrop is clicked', () => {
    const onClose = vi.fn();
    const { container } = render(<RevealedTokenModal token="wk_secret" record={record} onClose={onClose} />);
    fireEvent.click(container.querySelector('.modal-overlay'));
    // the plaintext key is shown exactly once; only the explicit "I've saved it" button may close
    expect(onClose).not.toHaveBeenCalled();
  });

  it('tells the user when copying fails instead of staying silent', async () => {
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText: vi.fn().mockRejectedValue(new Error('denied')) }, configurable: true,
    });
    render(<RevealedTokenModal token="wk_secret" record={record} onClose={vi.fn()} />);
    fireEvent.click(screen.getByRole('button', { name: /copy to clipboard/i }));
    await waitFor(() => expect(screen.queryByRole('alert') || screen.queryByText(/could not copy|copy failed|select/i)).toBeTruthy());
  });
});
