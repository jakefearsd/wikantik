import { describe, it, expect, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import RevealedTokenModal from './RevealedTokenModal';

const show = (record) => render(
  <RevealedTokenModal token="wkk_secret" record={{ principalLogin: 'alice', ...record }} onClose={vi.fn()} />,
);

describe('RevealedTokenModal: the address for a program (ICL-04)', () => {
  it('gives the inside address the server names, not the one in the browser', () => {
    show({ internalBaseUrl: 'http://wiki.lan:8080' });
    expect(screen.getByText('http://wiki.lan:8080')).toBeInTheDocument();
    expect(document.body.textContent).not.toContain(window.location.origin);
  });

  it('says nothing about an address when none is set', () => {
    show({});
    expect(screen.queryByText(/address/i)).toBeNull();
  });
});
