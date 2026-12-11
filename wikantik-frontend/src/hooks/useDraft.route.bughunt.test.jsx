/**
 * Editor-level proof for C2: main.jsx declares `<Route path="/edit/:name" element={<PageEditor />} />`
 * with no key. A stand-in element of the same shape (it reads :name from the route and calls useDraft
 * exactly as PageEditor does: useDraft({ login, pageId: name, enabled })) shows that navigating
 * /edit/A -> /edit/B reuses the instance, so only the hook can supply B's draft.
 */
import { describe, it, expect, beforeEach } from 'vitest';
import { render, screen, act } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useNavigate, useParams } from 'react-router-dom';
import { useEffect } from 'react';
import { useDraft } from './useDraft';
import { draftKey } from '../utils/draftKeys';

let mounts = 0;
let navigateTo;

function EditorStandIn() {
  const { name } = useParams();
  const navigate = useNavigate();
  const { draft } = useDraft({ login: 'alice', pageId: name, enabled: true });
  useEffect(() => { mounts += 1; }, []);
  useEffect(() => { navigateTo = navigate; });
  return <div data-testid="offer">{draft ? draft.content : 'none'}</div>;
}

describe('useDraft across a /edit/:name route change (bughunt C2, editor level)', () => {
  beforeEach(() => {
    mounts = 0;
    localStorage.clear();
    localStorage.setItem(draftKey('alice', 'A'), JSON.stringify({ content: 'draft of A' }));
    localStorage.setItem(draftKey('alice', 'B'), JSON.stringify({ content: 'draft of B' }));
  });

  it('reuses the same element instance and offers B its own draft', async () => {
    render(
      <MemoryRouter initialEntries={['/edit/A']}>
        <Routes><Route path="/edit/:name" element={<EditorStandIn />} /></Routes>
      </MemoryRouter>,
    );
    expect(screen.getByTestId('offer').textContent).toBe('draft of A');
    await act(async () => { navigateTo('/edit/B'); });
    expect(mounts).toBe(1); // no remount: the route element is reused
    expect(screen.getByTestId('offer').textContent).toBe('draft of B');
  });
});
