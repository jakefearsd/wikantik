/**
 * PageEditor and a page's design approval (DPA-50, DPA-51). The approval object comes with the page the editor loads
 * and with the answer to a save; no other call is made for it.
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
// eslint-disable-next-line testing-library/no-manual-cleanup -- flush async state between tests
import { screen, fireEvent, waitFor, act, cleanup, within } from '@testing-library/react';
import { renderWithQueryClient as render } from '../test/queryClient';
import { MemoryRouter, Route, Routes } from 'react-router-dom';

vi.mock('@uiw/react-codemirror', async () => {
  const React = (await vi.importActual('react')).default;
  return {
    default: function CodeMirrorStub({ value, onChange }) {
      return React.createElement('textarea', {
        'data-testid': 'cm-stub-textarea',
        value: value || '',
        onChange: (e) => onChange && onChange(e.target.value),
      });
    },
  };
});
const stay = vi.hoisted(() => ({ on: false }));
vi.mock('react-router-dom', async (importOriginal) => {
  const real = await importOriginal();
  const { useCallback } = await vi.importActual('react');
  return {
    ...real,
    useNavigate: () => {
      const navigate = real.useNavigate();
      // stable per navigate: the editor's load effect depends on it
      return useCallback((...args) => { if (!stay.on) navigate(...args); }, [navigate]);
    },
  };
});
vi.mock('../api/client', () => ({
  api: {
    getProfile: vi.fn().mockResolvedValue({ editorMode: null }),
    updateProfile: vi.fn().mockResolvedValue({}),
    getPage: vi.fn(),
    getBacklinks: vi.fn(() => Promise.resolve({ backlinks: [] })),
    savePage: vi.fn(),
    listAttachments: vi.fn(() => Promise.resolve({ attachments: [] })),
    listPages: vi.fn(() => Promise.resolve({ pages: [] })),
    scanMentions: vi.fn(() => Promise.resolve({ mentions: [] })),
    getFrontmatterSchema: vi.fn(() => Promise.resolve({ fields: [] })),
    listTags: vi.fn(() => Promise.resolve({ tags: [] })),
    validateFrontmatter: vi.fn(() => Promise.resolve({ metadata: {}, violations: [] })),
    search: vi.fn(() => Promise.resolve({ results: [] })),
  },
}));
vi.mock('../hooks/usePagePreview', () => ({ loadPreview: vi.fn(), evictPreview: vi.fn() }));
vi.mock('../queries/pages', async (importOriginal) => ({ ...(await importOriginal()), afterPageWrite: vi.fn() }));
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

const AT = '2027-01-01T10:00:00Z';
const approval = (state, extra = {}) => ({ state, version: 9, at: AT, ...extra });
const FIELDS_SENTENCE = 'changing the fields above the text (the frontmatter) does not';
const NOTE_SENTENCE = 'A change note is optional, and it is what the approver reads first.';

let toast;

function page(extra = {}) {
  return { content: 'Approved text.', metadata: {}, version: 12, markupSyntax: 'markdown', ...extra };
}

async function renderEditor(loaded) {
  api.getPage.mockResolvedValue(page(loaded));
  render(
    <MemoryRouter initialEntries={['/edit/Design']}>
      <NavigationGuardProvider>
        <Routes>
          <Route path="/edit/:name" element={<PageEditor />} />
          <Route path="/wiki/:name" element={<div data-testid="wiki-view">WIKI VIEW</div>} />
        </Routes>
      </NavigationGuardProvider>
    </MemoryRouter>,
  );
  expect(await screen.findByTestId('cm-stub-textarea')).toBeInTheDocument();
}

const save = () => fireEvent.click(screen.getByTestId('editor-save'));

beforeEach(() => {
  vi.clearAllMocks();
  stay.on = false;
  localStorage.clear();
  localStorage.setItem('wikantik.editor.mode', 'source');
  toast = { success: vi.fn(), error: vi.fn(), info: vi.fn() };
  useToast.mockReturnValue(toast);
  useAuth.mockReturnValue({ user: { authenticated: true, loginPrincipal: 'alice', roles: [] } });
  useDraft.mockReturnValue({ draft: null, saveDraft: vi.fn(), clearDraft: vi.fn() });
  useAttachments.mockReturnValue({ list: [], uploadAttachment: vi.fn(), renameAttachment: vi.fn(), deleteAttachment: vi.fn() });
  api.savePage.mockResolvedValue({ success: true, version: 13 });
});

afterEach(async () => {
  cleanup();
  await act(async () => { await Promise.resolve(); });
});

describe('DPA-50 the editor says when a page is approved', () => {
  it.each([
    ['approved', 'Version 9 is approved. Saving a change to the text marks the page as changed until the new text is '
      + 'approved;'],
    ['built', 'This text is confirmed as built under the approval of version 9. Saving a change to the text marks the '
      + 'page as changed until the new text is approved or confirmed;'],
  ])('a page in state %s says what it is and what a save does', async (state, words) => {
    await renderEditor({ approval: approval(state) });
    const note = screen.getByRole('note');
    expect(note).toHaveTextContent(words);
    expect(note).toHaveTextContent(FIELDS_SENTENCE);
    expect(note).toHaveTextContent(NOTE_SENTENCE);
    expect(within(note).queryByRole('link')).not.toBeInTheDocument();
    expect(api.getPage).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['changed_since_approval', 'The text differs from the approved version 9.', 'Show changes since version 9'],
    ['changed_since_built', 'The text has changed since it was confirmed as built. The approved version is 9.',
      'Compare with approved version 9'],
  ])('a page in state %s says so and links the diff from the approved version', async (state, words, label) => {
    await renderEditor({ approval: approval(state, { changed: ['DPA-50'] }) });
    const note = screen.getByRole('note');
    expect(note).toHaveTextContent(words);
    expect(note).toHaveTextContent(NOTE_SENTENCE);
    expect(within(note).getByRole('link', { name: label })).toHaveAttribute('href', '/diff/Design?from=9&to=12');
  });

  it('offers no diff link when the approved text is unavailable (DPA-22)', async () => {
    await renderEditor({ approval: approval('changed_since_approval') });
    expect(screen.getByRole('note')).toHaveTextContent('The text differs from the approved version 9.');
    expect(within(screen.getByRole('note')).queryByRole('link')).not.toBeInTheDocument();
  });

  it.each([
    ['no approval', undefined],
    ['a draft', { state: 'draft' }],
    ['a state this build does not know', approval('mystery')],
  ])('shows nothing for a page with %s', async (_label, value) => {
    await renderEditor({ approval: value });
    expect(screen.queryByRole('note')).not.toBeInTheDocument();
  });

  it('saves an approved page with an empty change note', async () => {
    await renderEditor({ approval: approval('approved') });
    save();
    await waitFor(() => expect(api.savePage).toHaveBeenCalledWith('Design',
      expect.objectContaining({ changeNote: 'Updated page' })));
    expect(await screen.findByTestId('wiki-view')).toBeInTheDocument();
  });
});

describe('DPA-51 the save answer says the text now differs', () => {
  it.each([
    ['changed_since_approval', 'Saved. The text now differs from the approved version 9.'],
    ['changed_since_built', 'Saved. The text has changed since it was confirmed as built.'],
  ])('tells the person once for %s', async (state, message) => {
    api.savePage.mockResolvedValue({ success: true, version: 13, approval: approval(state) });
    await renderEditor({ approval: approval('approved') });
    save();
    await screen.findByTestId('wiki-view');
    expect(toast.info).toHaveBeenCalledTimes(1);
    expect(toast.info).toHaveBeenCalledWith(message);
    expect(toast.success).not.toHaveBeenCalled();
  });

  it('keeps the warning count in the same single message', async () => {
    api.savePage.mockResolvedValue({
      success: true, version: 13, warnings: [{ message: 'w' }], approval: approval('changed_since_approval'),
    });
    await renderEditor({ approval: approval('approved') });
    save();
    await screen.findByTestId('wiki-view');
    expect(toast.info).toHaveBeenCalledTimes(1);
    expect(toast.info).toHaveBeenCalledWith(
      'Saved with 1 advisory warning. The text now differs from the approved version 9.');
  });

  it('says only Saved when the answer is still approved', async () => {
    api.savePage.mockResolvedValue({ success: true, version: 13, approval: approval('approved') });
    await renderEditor({ approval: approval('approved') });
    save();
    await screen.findByTestId('wiki-view');
    expect(toast.success).toHaveBeenCalledWith('Saved');
    expect(toast.info).not.toHaveBeenCalled();
  });
});

describe('the notice follows what a save answers', () => {
  it('a save that stays in the editor removes the notice when its answer has no approval', async () => {
    await renderEditor({ approval: approval('approved') });
    stay.on = true;
    save();
    await waitFor(() => expect(toast.success).toHaveBeenCalledWith('Saved'));
    expect(screen.queryByRole('note')).not.toBeInTheDocument();
  });

  it('an overwrite that stays in the editor removes the notice when its answer has no approval', async () => {
    api.savePage.mockRejectedValueOnce(Object.assign(new Error('conflict'), { status: 409 }));
    await renderEditor({ approval: approval('approved') });
    api.getPage.mockResolvedValue(page({ approval: approval('approved') }));
    stay.on = true;
    save();
    fireEvent.click(await screen.findByRole('button', { name: /overwrite/i }));
    await waitFor(() => expect(api.savePage).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.queryByRole('note')).not.toBeInTheDocument());
  });

  it('a version conflict takes the approval of the server page it fetched', async () => {
    api.savePage.mockRejectedValueOnce(Object.assign(new Error('conflict'), { status: 409 }));
    await renderEditor({ approval: approval('approved') });
    api.getPage.mockResolvedValue(page({ version: 13, approval: approval('changed_since_approval') }));
    save();
    await screen.findByRole('button', { name: /overwrite/i });
    expect(screen.getByRole('note')).toHaveTextContent('The text differs from the approved version 9.');
  });
});
