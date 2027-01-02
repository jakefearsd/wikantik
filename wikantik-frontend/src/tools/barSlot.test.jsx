/** Edit and Rename of an article stand in the top bar of the design system; the rest of its buttons stay on the page. */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { act, screen, fireEvent, within } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router-dom';
import { AuthProvider } from '../hooks/useAuth';
import { ToastProvider } from '../components/ui/ToastProvider';
import { renderWithQueryClient } from '../test/queryClient';
import { api } from '../api/client';
import PageView from '../components/PageView';
import { setBarSlot } from './barSlot';

vi.mock('../api/client', () => ({
  api: {
    getUser: vi.fn(), getPage: vi.fn(), listCommentThreads: vi.fn(), getSimilarPages: vi.fn(), getBacklinks: vi.fn(),
    getHistory: vi.fn(), listMentionableUsers: vi.fn(), listPages: vi.fn(), renamePage: vi.fn(),
  },
}));

const ALL = { edit: true, rename: true, delete: true };
const matchMedia = window.matchMedia;
const width = (px) => { window.matchMedia = (q) => ({ matches: px <= Number(/max-width: (\d+)px/.exec(q)?.[1] ?? -1), addEventListener() {}, removeEventListener() {} }); };

beforeEach(() => {
  vi.resetAllMocks();
  width(1440);
  api.getUser.mockResolvedValue({ authenticated: false });
  api.listCommentThreads.mockResolvedValue({ threads: [] });
  api.listMentionableUsers.mockResolvedValue({ users: [] });
  api.getSimilarPages.mockResolvedValue({ similar: [] });
  api.getBacklinks.mockResolvedValue({ backlinks: [] });
  api.listPages.mockResolvedValue({ pages: [] });
  api.getHistory.mockResolvedValue({ versions: [] });
});
afterEach(() => { window.matchMedia = matchMedia; });

async function open(permissions, { bar = true } = {}) {
  api.getPage.mockResolvedValue({ name: 'FooBar', version: 3, contentHtml: '<h1>Foo</h1>', permissions, metadata: { title: 'Foo' } });
  const view = renderWithQueryClient(
    <MemoryRouter initialEntries={['/wiki/FooBar']}>
      <AuthProvider><ToastProvider>
        {bar && <header><div ref={setBarSlot} /></header>}
        <Link to="/elsewhere">Away</Link>
        <main><Routes><Route path="/wiki/:name" element={<PageView />} /><Route path="/elsewhere" element={<p>Elsewhere</p>} /></Routes></main>
      </ToastProvider></AuthProvider>
    </MemoryRouter>,
  );
  await screen.findByRole('heading', { level: 1, name: 'Foo' });
  return view;
}
const IDS = { 'edit-page-link': 'Edit', 'rename-page-button': 'Rename', 'delete-page-button': 'Delete' };
const buttons = (place) => [...place.querySelectorAll('[data-testid]')].map((e) => IDS[e.dataset.testid]).filter(Boolean);
const inBar = () => buttons(screen.getByRole('banner'));
const onPage = () => buttons(screen.getByRole('main'));

describe('the buttons of an article with a top bar', () => {
  it('has Edit and Rename in the bar and Delete on the page', async () => {
    await open(ALL);
    expect(inBar()).toEqual(['Edit', 'Rename']);
    expect(onPage()).toEqual(['Delete']);
    expect(within(screen.getByRole('banner')).getByRole('link', { name: 'Edit' })).toHaveAttribute('href', '/edit/FooBar');
  });

  it('shows only what the person may do', async () => {
    await open({ edit: true });
    expect(inBar()).toEqual(['Edit']);
  });

  it('shows nothing to a person who may only read', async () => {
    await open({ edit: false });
    expect([...inBar(), ...onPage()]).toEqual([]);
  });

  it('asks for the new name from the bar as from the page', async () => {
    await open(ALL);
    fireEvent.click(within(screen.getByRole('banner')).getByRole('button', { name: 'Rename' }));
    expect(screen.getByLabelText('New name for "FooBar"')).toHaveValue('FooBar');
  });

  it('takes them away with the article', async () => {
    await open(ALL);
    fireEvent.click(screen.getByRole('link', { name: 'Away' }));
    expect(await screen.findByText('Elsewhere')).toBeInTheDocument();
    expect(inBar()).toEqual([]);
  });

  it.each([[768, ['Edit'], ['Rename', 'Delete']], [360, ['Edit'], ['Rename', 'Delete']], [359, [], ['Edit', 'Rename', 'Delete']]])(
    'in a window of %i pixels has in the bar what fits there', async (px, bar, page) => {
      width(px);
      await open(ALL);
      expect(inBar()).toEqual(bar);
      expect(onPage()).toEqual(page);
    });

  it('leaves them all on the page where there is no bar', async () => {
    await open(ALL, { bar: false });
    expect(onPage()).toEqual(['Edit', 'Rename', 'Delete']);
  });

  it('puts them back on the page when the bar goes', async () => {
    await open(ALL);
    act(() => setBarSlot(null));
    expect(onPage()).toEqual(['Edit', 'Rename', 'Delete']);
  });
});
