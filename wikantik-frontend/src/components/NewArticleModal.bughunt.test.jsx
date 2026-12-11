import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';

vi.mock('../api/client', () => ({
  api: { getPageTemplates: vi.fn(), listClusters: vi.fn(), listPages: vi.fn() },
}));
const mockNavigate = vi.fn();
vi.mock('../navigation/NavigationGuardProvider', () => ({ useGuardedNavigate: () => mockNavigate }));

import NewArticleModal from './NewArticleModal';
import { api } from '../api/client';

describe('NewArticleModal date stamp (bughunt)', () => {
  const realTz = process.env.TZ;
  beforeEach(() => {
    vi.clearAllMocks();
    process.env.TZ = 'America/Los_Angeles';
    // 22:00 local on 10 Dec 2026 is already 11 Dec in UTC
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-12-11T06:00:00Z'));
    api.getPageTemplates.mockResolvedValue({ templates: [] });
    api.listClusters.mockResolvedValue({ clusters: [] });
    api.listPages.mockResolvedValue({ pages: [] });
  });
  afterEach(() => {
    vi.useRealTimers();
    if (realTz === undefined) delete process.env.TZ; else process.env.TZ = realTz;
  });

  it('stamps a new page with the viewer\'s local date, not the UTC date', async () => {
    render(<NewArticleModal isOpen onClose={vi.fn()} initialTitle="Evening Note" />);
    await screen.findByDisplayValue('EveningNote');
    fireEvent.click(screen.getByRole('button', { name: /create/i }));
    const state = mockNavigate.mock.calls[0][1].state;
    expect(state.initialMetadata.date).toBe('2026-12-10');
  });
});
