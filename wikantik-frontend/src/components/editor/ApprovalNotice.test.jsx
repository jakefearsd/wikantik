import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import ApprovalNotice from './ApprovalNotice';

const URL = 'https://work.example.com/work/PLAT?item=PLAT-3';
const BASE = { version: 9, at: '2027-01-04T10:30:00Z', by: 'Dana Okafor', item: 'PLAT-3', url: URL };

function renderNotice(approval) {
  return render(
    <MemoryRouter>
      <ApprovalNotice approval={approval} pageName="Foo" currentVersion={12} />
    </MemoryRouter>,
  );
}

describe('ApprovalNotice and the way to the decision (DPA-51, DPA-52)', () => {
  it.each(['changed_since_approval', 'changed_since_built'])('%s links the decision', (state) => {
    renderNotice({ ...BASE, state, changed: [] });
    const link = screen.getByRole('link', { name: 'Decide on PLAT-3' });
    expect(link).toHaveAttribute('href', URL);
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
  });

  it.each(['approved', 'built'])('%s links no decision', (state) => {
    renderNotice({ ...BASE, state });
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
  });

  it('links none when the address is not http(s)', () => {
    renderNotice({ ...BASE, url: '//evil.example.com', state: 'changed_since_approval' });
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
  });
});
