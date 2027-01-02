import { describe, it, expect, vi, beforeEach } from 'vitest';
import { screen, fireEvent, within, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { AuthProvider } from '../hooks/useAuth';
import { ToastProvider } from '../components/ui/ToastProvider';
import { renderWithQueryClient } from '../test/queryClient';
import { switchDesignOn } from '../test/toolScreen';
import { DESIGN_MARK } from '../tools/designOn';
import { api } from '../api/client';
import PageView from './PageView';

vi.mock('../utils/math', () => ({ renderMath: vi.fn(() => Promise.resolve()) }));
vi.mock('../utils/fences/renderFences', () => ({ renderFences: vi.fn(() => Promise.resolve()) }));
vi.mock('../api/client', () => ({
  api: {
    getUser: vi.fn(), getPage: vi.fn(), listCommentThreads: vi.fn(), getSimilarPages: vi.fn(), getBacklinks: vi.fn(),
    getHistory: vi.fn(), listMentionableUsers: vi.fn(), listPages: vi.fn(),
  },
}));

const PAGE = {
  name: 'FooBar', title: 'Foo', author: 'Marta', version: 3, lastModified: '2026-12-01T10:00:00Z', content: 'text',
  contentHtml: '<h1 id="foo">Foo</h1><p>Text.</p><h2 id="one">One</h2><p>a</p><h3 id="two">Two</h3><p>b</p><h2 id="three">Three</h2><p>c</p>',
  permissions: { edit: false }, metadata: { title: 'Foo', type: 'article', cluster: 'tools/hand-saws', tags: ['wood'] },
  cluster_status: { path: 'tools/hand-saws', hub_slug: 'HandSawsHub', hub_declared: true, member_count: 4, parent: 'tools' },
};

beforeEach(() => {
  vi.resetAllMocks();
  sessionStorage.clear();
  api.getUser.mockResolvedValue({ authenticated: false });
  api.getPage.mockResolvedValue(PAGE);
  api.listCommentThreads.mockResolvedValue({ threads: [] });
  api.listMentionableUsers.mockResolvedValue({ users: [] });
  api.getSimilarPages.mockResolvedValue({ similar: [{ name: 'BarBaz' }] });
  api.getBacklinks.mockResolvedValue({ backlinks: ['OtherPage'] });
  api.listPages.mockResolvedValue({ pages: [{ name: 'BarBaz', title: 'Bar and Baz' }] });
  api.getHistory.mockResolvedValue({ versions: [{ version: 3, author: 'Marta', changeNote: 'Clearer' }] });
});

async function open(page = PAGE) {
  api.getPage.mockResolvedValue(page);
  const view = renderWithQueryClient(
    <MemoryRouter initialEntries={[`/wiki/${page.name}`]}>
      <AuthProvider><ToastProvider><Routes><Route path="/wiki/:name" element={<PageView />} /></Routes></ToastProvider></AuthProvider>
    </MemoryRouter>,
  );
  await screen.findByRole('heading', { level: 1, name: 'Foo' });
  return view;
}
const outline = () => [...document.querySelectorAll('h1,h2,h3,h4')].map((h) => `${h.tagName}#${h.id} ${h.firstChild.textContent}`);
const isBefore = (a, b) => !!(a.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING);

describe('an article with the design system on', () => {
  it('is set by the reading styles of the system', async () => {
    switchDesignOn();
    await open();
    expect(document.querySelector('article')).toHaveClass('article-prose', 'ui-reading', { exact: true });
  });

  it('names the places above it, without the page itself', async () => {
    switchDesignOn();
    await open();
    const crumbs = screen.getByRole('navigation', { name: 'Breadcrumb' });
    expect(within(crumbs).getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Main page', 'Tools', 'Hand Saws']);
    expect(within(crumbs).getByRole('link', { name: 'Hand Saws' })).toHaveAttribute('href', '/wiki/HandSawsHub');
    expect(screen.queryByRole('navigation', { name: 'Recent pages' })).toBeNull();
  });

  it('does not name a hub as the place above itself', async () => {
    switchDesignOn();
    await open({ ...PAGE, name: 'HandSawsHub' });
    expect(screen.queryByRole('link', { name: 'Hand Saws' })).toBeNull();
    expect(screen.getByRole('navigation', { name: 'Breadcrumb' })).toHaveTextContent('Tools');
  });

  it('shows no breadcrumbs on the main page', async () => {
    switchDesignOn();
    await open({ ...PAGE, name: 'Main' });
    expect(screen.queryByRole('navigation', { name: 'Breadcrumb' })).toBeNull();
  });

  it('puts what is about the page below the text, in sentence case and without typed arrows', async () => {
    switchDesignOn();
    await open();
    const article = document.querySelector('article');
    const notes = screen.getByRole('button', { name: 'Change notes' });
    const properties = screen.getByRole('button', { name: 'Properties' });
    for (const el of [notes, properties, screen.getByRole('link', { name: 'wood' })]) expect(isBefore(article, el)).toBe(true);
    expect(notes).toHaveAttribute('aria-expanded', 'false');
    fireEvent.click(notes);
    expect(notes).toHaveAttribute('aria-expanded', 'true');
    expect(await screen.findByText('Clearer')).toBeInTheDocument();
    expect(document.body.textContent).not.toMatch(/[▸▾]/);
  });

  it('calls the pages around it by their titles', async () => {
    switchDesignOn();
    await open();
    expect(await screen.findByRole('link', { name: 'Bar and Baz' })).toHaveAttribute('href', '/wiki/BarBaz');
    expect(screen.getByRole('link', { name: 'Other Page' })).toHaveAttribute('href', '/wiki/OtherPage');
  });

  it('keeps the headings, their levels and ids as they are with the switch off', async () => {
    const view = await open();
    const off = outline();
    view.unmount();
    switchDesignOn();
    await open();
    expect(outline()).toEqual(off);
    expect(off).toEqual(['H1#foo Foo', 'H2#one One', 'H3#two Two', 'H2#three Three']);
  });
});

describe('an article with the design system off', () => {
  it('has the class of today alone', async () => {
    await open();
    expect(document.querySelector('article').className).toBe('article-prose');
  });

  it('keeps the trail, the order and the words of today', async () => {
    expect(document.documentElement.hasAttribute(DESIGN_MARK)).toBe(false);
    await open();
    await waitFor(() => expect(screen.getByRole('navigation', { name: 'Recent pages' })).toBeInTheDocument());
    const notes = screen.getByRole('button', { name: /Change Notes/ });
    expect(notes.textContent).toBe('Change Notes ▸');
    expect(isBefore(notes, document.querySelector('article'))).toBe(true);
    expect(await screen.findByRole('link', { name: 'BarBaz' })).toBeInTheDocument();
  });
});
