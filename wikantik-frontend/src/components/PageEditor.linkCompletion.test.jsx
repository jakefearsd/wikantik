/**
 * PageEditor link-completion wiring (heading cache). CodeEditor is stubbed to expose its
 * `linkCompletion` prop, because CodeMirror cannot run under happy-dom.
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
// eslint-disable-next-line testing-library/no-manual-cleanup -- flush async state between tests
import { screen, act, cleanup } from '@testing-library/react';
import { renderWithQueryClient as render } from '../test/queryClient';
import { fireEvent } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';

vi.mock('./CodeEditor', async () => {
  const React = (await vi.importActual('react')).default;
  return {
    default: React.forwardRef(function CodeEditorStub({ linkCompletion, value }, ref) {
      React.useImperativeHandle(ref, () => ({
        getSelection: () => ({ selStart: 0, selEnd: 0 }),
        setSelection() {}, focus() {}, getViewport: () => null, scrollToLine: (...args) => { (globalThis.__scrollCalls ||= []).push(args); },
        scrollGeometry: () => ({ scrollTop: 0, maxScroll: 100, height: 200, lineTop: (n) => (n - 1) * 20, caret: { line: 1, top: 0 } }),
        setScrollTop: (top) => { (globalThis.__setScrollTops ||= []).push(top); },
        getScrollerRect: () => null, jumpToLineAligned() {},
      }));
      globalThis.__linkCompletion = linkCompletion;
      return React.createElement('pre', { 'data-testid': 'body-value' }, value);
    }),
  };
});

vi.mock('../api/client', () => ({
  api: {
    getProfile: vi.fn().mockResolvedValue({ editorMode: null }),
    updateProfile: vi.fn().mockResolvedValue({}),
    getPage: vi.fn(),
    getBacklinks: vi.fn(() => Promise.resolve({ backlinks: [] })),
    savePage: vi.fn(),
    uploadAttachment: vi.fn(),
    listAttachments: vi.fn(),
    listPages: vi.fn(() => Promise.resolve({ pages: [] })),
    scanMentions: vi.fn(() => Promise.resolve({ mentions: [] })),
    getFrontmatterSchema: vi.fn(() => Promise.resolve({ fields: [] })),
    listTags: vi.fn(() => Promise.resolve({ tags: [] })),
    validateFrontmatter: vi.fn(() => Promise.resolve({ metadata: {}, violations: [] })),
    search: vi.fn(() => Promise.resolve({ results: [] })),
  },
}));
vi.mock('../hooks/useAuth', () => ({ useAuth: vi.fn() }));
vi.mock('../hooks/useDraft', () => ({ useDraft: vi.fn() }));
vi.mock('../hooks/useAttachments', () => ({ useAttachments: vi.fn() }));
vi.mock('../hooks/useEditorDrop', () => ({ useEditorDrop: vi.fn() }));
vi.mock('../hooks/useToast', () => ({ useToast: vi.fn() }));

import PageEditor from './PageEditor';
import { NavigationGuardProvider } from '../navigation/NavigationGuardProvider';
import { api } from '../api/client';
import { useAuth } from '../hooks/useAuth';
import { useDraft } from '../hooks/useDraft';
import { useAttachments } from '../hooks/useAttachments';
import { useToast } from '../hooks/useToast';

function renderEditor(pageName) {
  return render(
    <MemoryRouter initialEntries={[`/edit/${pageName}`]}>
      <NavigationGuardProvider>
      <Routes>
        <Route path="/edit/:name" element={<PageEditor />} />
        <Route path="/wiki/:name" element={<div data-testid="wiki-view">WIKI VIEW</div>} />
      </Routes>
</NavigationGuardProvider>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  vi.clearAllMocks();
  localStorage.clear();
  localStorage.setItem('wikantik.editor.mode', 'source'); // these tests exercise source mode; the default is live
  useAuth.mockReturnValue({ user: { authenticated: true, loginPrincipal: 'alice', roles: ['Admin'] } });
  useDraft.mockReturnValue({ draft: null, saveDraft: vi.fn(), clearDraft: vi.fn() });
  useAttachments.mockImplementation((pageName) => ({
    list: [],
    uploadAttachment: (f, n) => api.uploadAttachment(pageName, f, n),
    renameAttachment: vi.fn(),
    deleteAttachment: vi.fn(),
  }));
  useToast.mockReturnValue({ success: vi.fn(), error: vi.fn(), info: vi.fn() });
  api.getPage.mockResolvedValue({ content: '# P', metadata: {}, version: 1, markupSyntax: 'markdown' });
  api.savePage.mockResolvedValue({ success: true, version: 1 });
  api.uploadAttachment.mockResolvedValue({ success: true });
  api.listAttachments.mockResolvedValue({ attachments: [] });
});

afterEach(async () => {
  cleanup();
  await act(async () => { await Promise.resolve(); });
});

describe('link completion heading cache', () => {
  it('M14: a missing target page is memoised as no headings (one lookup, not one per keystroke)', async () => {
    api.getPage.mockImplementation((n) => (n === 'Ghost'
      ? Promise.reject(Object.assign(new Error('not found'), { status: 404 }))
      : Promise.resolve({ content: '# P', metadata: {}, version: 1, markupSyntax: 'markdown' })));
    renderEditor('Existing');
    await screen.findByTestId('body-value');
    const lc = globalThis.__linkCompletion;
    expect(await lc.getHeadings('Ghost')).toEqual([]);
    expect(await lc.getHeadings('Ghost')).toEqual([]);
    expect(api.getPage.mock.calls.filter((c) => c[0] === 'Ghost')).toHaveLength(1);
  });

  it('other failures are not cached (retried on the next lookup)', async () => {
    api.getPage.mockImplementation((n) => (n === 'Flaky'
      ? Promise.reject(Object.assign(new Error('boom'), { status: 500 }))
      : Promise.resolve({ content: '# P', metadata: {}, version: 1, markupSyntax: 'markdown' })));
    renderEditor('Existing');
    await screen.findByTestId('body-value');
    const lc = globalThis.__linkCompletion;
    await expect(lc.getHeadings('Flaky')).rejects.toThrow('boom');
    await expect(lc.getHeadings('Flaky')).rejects.toThrow('boom');
    expect(api.getPage.mock.calls.filter((c) => c[0] === 'Flaky')).toHaveLength(2);
  });
});

describe('preview scroll sync', () => {
  it('syncEditor scrolls the editor without revealing folds (passive sync must not unfold)', async () => {
    globalThis.__scrollCalls = [];
    globalThis.__setScrollTops = [];
    const { container } = renderEditor('Existing');
    await screen.findByTestId('body-value');
    const preview = container.querySelector('.editor-preview');
    expect(preview).not.toBeNull();
    Object.defineProperty(preview, 'scrollHeight', { value: 800, configurable: true });
    Object.defineProperty(preview, 'clientHeight', { value: 200, configurable: true });
    preview.scrollTop = 300; // the reader scrolls the preview
    fireEvent.scroll(preview);
    await act(async () => { await new Promise((r) => setTimeout(r, 50)); });
    // it sets the scroll position only: scrollToLine (which reveals the target's folds) is never called
    expect(globalThis.__setScrollTops.length).toBeGreaterThan(0);
    expect(globalThis.__scrollCalls).toEqual([]);
  });
});
