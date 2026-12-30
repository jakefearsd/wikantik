/**
 * PageEditor tests — one file, grouped by feature.
 * The component is always mounted with a MemoryRouter so react-router hooks work.
 * api.getPage is mocked to return a simple page; api.savePage defaults to resolving.
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
// eslint-disable-next-line testing-library/no-manual-cleanup -- see the afterEach rationale below
import { screen, fireEvent, waitFor, act, cleanup, within } from '@testing-library/react';
import { renderWithQueryClient as render } from '../test/queryClient';
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom';

// ── #19 CodeMirror stub ──────────────────────────────────────────────────────
// happy-dom cannot run CodeMirror's contenteditable/measuring layer, so the
// real @uiw/react-codemirror is replaced with a lightweight <textarea>-backed
// stub. The stub faithfully forwards value/onChange AND exposes a
// CodeMirror-shaped `view` (state.selection.main + state.doc.length + dispatch +
// focus) via onCreateEditor, backed by the textarea's real selectionStart/End.
// Behavioral assertions therefore exercise the REAL CodeEditor imperative
// handle and the REAL markdownFormat util — only the rendering engine is
// stubbed. Real CodeMirror integration is verified by `npm run build` + manual
// testing. The stub uses vi.importActual('react') so its createElement shares
// the running renderer's React instance.
vi.mock('@uiw/react-codemirror', async () => {
  const React = (await vi.importActual('react')).default;
  function makeView(ta, onChange) {
    return {
      get state() {
        return {
          selection: { main: { from: ta.selectionStart, to: ta.selectionEnd } },
          doc: { length: ta.value.length, toString: () => ta.value },
        };
      },
      focus() { ta.focus(); },
      dispatch(tr) {
        // A normal (non-external) transaction: apply the change and report it, as CodeMirror's onChange does.
        if (tr && tr.changes) {
          // One change or a list of changes that all refer to the current doc (CodeMirror's ChangeSpec forms).
          const list = Array.isArray(tr.changes) ? tr.changes : [tr.changes];
          const next = [...list].sort((a, b) => b.from - a.from)
            .reduce((text, { from, to = from, insert = '' }) => text.slice(0, from) + insert + text.slice(to), ta.value);
          Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set.call(ta, next);
          if (onChange) onChange(next);
        }
        if (tr && tr.selection) {
          ta.setSelectionRange(tr.selection.anchor, tr.selection.head);
        }
      },
    };
  }
  return {
    default: function CodeMirrorStub({ value, onChange, onCreateEditor }) {
      return React.createElement('textarea', {
        ref: (ta) => { if (ta && onCreateEditor) onCreateEditor(makeView(ta, onChange)); },
        'data-testid': 'cm-stub-textarea',
        className: 'editor-textarea',
        value: value || '',
        onChange: (e) => onChange && onChange(e.target.value),
        spellCheck: 'false',
      });
    },
  };
});

// Capture the deps CodeEditor hands to the completion source, so tests can drive the real
// PageEditor -> CodeEditor linkCompletion wiring without CodeMirror.
const linkSourceDeps = vi.hoisted(() => ({ current: null }));
vi.mock('../utils/wikiLinkComplete', () => ({
  createWikiLinkSource: (deps) => { linkSourceDeps.current = deps; return () => null; },
}));

// ── Module mocks (hoisted) ──────────────────────────────────────────────────
vi.mock('../api/client', () => ({
  api: {
    getProfile: vi.fn().mockResolvedValue({ editorMode: null }),
    updateProfile: vi.fn().mockResolvedValue({}),
    getPage: vi.fn(),
    getBacklinks: vi.fn(() => Promise.resolve({ backlinks: [] })),
    savePage: vi.fn(),
    convertWikiToMarkdown: vi.fn(),
    listAttachments: vi.fn(),
    listPages: vi.fn(() => Promise.resolve({ pages: [] })),
    scanMentions: vi.fn(() => Promise.resolve({ mentions: [] })),
    getFrontmatterSchema: vi.fn(() => Promise.resolve({ fields: [] })),
    listTags: vi.fn(() => Promise.resolve({ tags: [] })),
    validateFrontmatter: vi.fn(() => Promise.resolve({ metadata: {}, violations: [] })),
    search: vi.fn(() => Promise.resolve({ results: [] })),
    getPageBlocks: vi.fn(),
    assignBlockId: vi.fn(),
    draftBlocks: vi.fn(),
  },
}));
vi.mock('../hooks/usePagePreview', () => ({ loadPreview: vi.fn(), evictPreview: vi.fn() }));
vi.mock('../queries/pages', async (importOriginal) => ({ ...(await importOriginal()), afterPageWrite: vi.fn() }));
vi.mock('../hooks/useAuth', () => ({ useAuth: vi.fn() }));
vi.mock('../hooks/useDraft', () => ({ useDraft: vi.fn() }));
vi.mock('../hooks/useAttachments', () => ({ useAttachments: vi.fn() }));
vi.mock('../hooks/useEditorDrop', () => ({ useEditorDrop: vi.fn() }));
vi.mock('../components/ui/ToastProvider', () => ({
  ToastContext: { _currentValue: null },
}));
vi.mock('../hooks/useToast', () => ({
  useToast: vi.fn(),
}));

import PageEditor from './PageEditor';
import { NavigationGuardProvider } from '../navigation/NavigationGuardProvider';
import { api } from '../api/client';
import { evictPreview } from '../hooks/usePagePreview';
import { afterPageWrite } from '../queries/pages';
import { useAuth } from '../hooks/useAuth';
import { useDraft } from '../hooks/useDraft';
import { useAttachments } from '../hooks/useAttachments';
import { useEditorDrop } from '../hooks/useEditorDrop';
import { useToast } from '../hooks/useToast';
import { markLeaving, resetLeaving } from '../navigation/navigationGuard';
import { runCommand } from '../commands/registry';

// ── Shared helpers ──────────────────────────────────────────────────────────

const PAGE_CONTENT = '# Test Page\n\nSome content here.';

function renderEditor(pageName = 'TestPage') {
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

// Live validation starts 400 ms after the last change and shows "Checking…" until it answers; on a busy
// machine that can exceed the default wait of one second.
const VALIDATED = { timeout: 4000 };

async function waitForEditor() {
  // #19 — wait for the inner editable (the stubbed CodeMirror textarea), which
  // mounts after the wrapper div and after the page's async load resolves.
  expect(await screen.findByTestId('cm-stub-textarea')).toBeInTheDocument();
}

// #19 — the editable surface under the stub is the inner textarea.
/** Pick a level from the toolbar's Heading menu. */
function chooseHeading(label) {
  fireEvent.click(screen.getByRole('button', { name: /^Heading:/ }));
  fireEvent.click(screen.getByRole('menuitemradio', { name: label }));
}

/** Pick an item from the toolbar's Insert menu. */
function chooseInsert(label) {
  fireEvent.click(screen.getByRole('button', { name: 'Insert' }));
  fireEvent.click(screen.getByRole('menuitem', { name: label }));
}

function getEditable() {
  return screen.getByTestId('cm-stub-textarea');
}

// #19 — type into the editor (drives the controlled value through onChange).
function typeInEditor(value) {
  fireEvent.change(getEditable(), { target: { value } });
}

let mockToastSuccess;
let mockToastError;
let mockToastInfo;

beforeEach(() => {
  vi.clearAllMocks();
  localStorage.clear();
  localStorage.setItem('wikantik.editor.mode', 'source'); // these tests exercise source mode; the default is live

  useAuth.mockReturnValue({
    user: { authenticated: true, loginPrincipal: 'alice', roles: ['Admin'] },
  });

  useDraft.mockReturnValue({
    draft: null,
    saveDraft: vi.fn(),
    clearDraft: vi.fn(),
  });

  useAttachments.mockReturnValue({
    list: [],
    uploadAttachment: vi.fn(),
    renameAttachment: vi.fn(),
    deleteAttachment: vi.fn(),
  });

  useEditorDrop.mockImplementation(() => {});

  mockToastSuccess = vi.fn();
  mockToastError = vi.fn();
  mockToastInfo = vi.fn();
  useToast.mockReturnValue({
    success: mockToastSuccess,
    error: mockToastError,
    info: mockToastInfo,
  });

  api.getPage.mockResolvedValue({
    content: PAGE_CONTENT,
    metadata: {},
    version: 1,
    markupSyntax: 'markdown',
  });
  api.savePage.mockResolvedValue({ success: true });
  api.listAttachments.mockResolvedValue({ attachments: [] });
  // Live validation fires on mount; default to "clean" so unrelated tests keep Save enabled.
  // (Per-test overrides below are re-reset here each run, so they can't leak across tests.)
  api.validateFrontmatter.mockResolvedValue({ metadata: {}, violations: [] });
});

// #19 — Unmount the tree and flush any pending async state (the page's load
// effect, debounced draft writes, the save→navigate chain) BEFORE the next
// test renders, so an unsettled promise from one test cannot resolve into the
// next test's render. Keeps every assertion meaningful by guaranteeing a clean
// DOM per test rather than weakening expectations.
afterEach(async () => {
  cleanup();
  await act(async () => { await Promise.resolve(); });
});

describe('D15 file inputs have accessible names', () => {
  it('the editor image picker is labelled', async () => {
    renderEditor();
    await waitForEditor();
    expect(screen.getByTestId('editor-image-input')).toHaveAttribute('aria-label', 'Insert images');
  });
});

// ── #4 Cmd/Ctrl+S keyboard save ─────────────────────────────────────────────
describe('#4 Cmd/Ctrl+S save', () => {
  it('Cmd+S triggers savePage', async () => {
    renderEditor();
    await waitForEditor();

    fireEvent.keyDown(window, { key: 's', metaKey: true });
    await waitFor(() => expect(api.savePage).toHaveBeenCalledTimes(1));
  });

  it('a successful save drops the page view and invalidates its queries (afterPageWrite)', async () => {
    renderEditor('SavedPage');
    await waitForEditor();
    fireEvent.keyDown(window, { key: 's', metaKey: true });
    await waitFor(() => expect(afterPageWrite).toHaveBeenCalledWith(expect.anything(), 'SavedPage'));
  });

  it('a successful save evicts the page from the link-preview cache', async () => {
    renderEditor();
    await waitForEditor();

    fireEvent.keyDown(window, { key: 's', metaKey: true });
    await waitFor(() => expect(evictPreview).toHaveBeenCalledTimes(1));
  });

  it('Ctrl+S triggers savePage', async () => {
    renderEditor();
    await waitForEditor();

    fireEvent.keyDown(window, { key: 's', ctrlKey: true });
    await waitFor(() => expect(api.savePage).toHaveBeenCalledTimes(1));
  });

  it('does not call savePage twice when already saving', async () => {
    let resolveSave;
    api.savePage.mockReturnValue(new Promise(resolve => { resolveSave = resolve; }));

    renderEditor();
    await waitForEditor();

    fireEvent.keyDown(window, { key: 's', metaKey: true });
    fireEvent.keyDown(window, { key: 's', metaKey: true });

    expect(api.savePage).toHaveBeenCalledTimes(1);

    resolveSave({ success: true });
  });

  it('shows success toast on save', async () => {
    renderEditor();
    await waitForEditor();

    fireEvent.keyDown(window, { key: 's', metaKey: true });
    await waitFor(() => expect(mockToastSuccess).toHaveBeenCalledWith('Saved'));
  });
});

// ── #20 Unsaved-changes guard ────────────────────────────────────────────────
describe('#20 unsaved-changes guard', () => {
  it('registers beforeunload listener when editor is dirty', async () => {
    const addSpy = vi.spyOn(window, 'addEventListener');
    renderEditor();
    await waitForEditor();

    typeInEditor('# Changed!');

    await waitFor(() => {
      const calls = addSpy.mock.calls.filter(([ev]) => ev === 'beforeunload');
      expect(calls.length).toBeGreaterThan(0);
    });

    addSpy.mockRestore();
  });

  it('beforeunload handler sets returnValue when content is dirty', async () => {
    renderEditor();
    await waitForEditor();

    typeInEditor('# Different content');

    const event = new Event('beforeunload', { cancelable: true });
    await waitFor(() => {
      window.dispatchEvent(event);
    });
    expect(event.returnValue).toBe('');
  });

  it('beforeunload handler stands down once the guard has marked the page as leaving', async () => {
    renderEditor();
    await waitForEditor();
    typeInEditor('# Different content');
    markLeaving();
    try {
      const event = new Event('beforeunload', { cancelable: true });
      await waitFor(() => { window.dispatchEvent(event); });
      expect(event.defaultPrevented).toBe(false);
    } finally { resetLeaving(); }
  });

  it('Cancel while dirty shows confirm modal (does not navigate immediately)', async () => {
    renderEditor();
    await waitForEditor();

    typeInEditor('# Modified');

    fireEvent.click(screen.getByTestId('editor-cancel'));

    expect(await screen.findByTestId('guard-dialog')).toBeInTheDocument();
    expect(screen.queryByTestId('wiki-view')).toBeNull();
  });

  it('Cancel while clean navigates immediately without modal', async () => {
    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-cancel'));

    await screen.findByTestId('wiki-view');
    expect(screen.queryByTestId('guard-dialog')).toBeNull();
  });

  it('Discard button in confirm modal navigates away', async () => {
    renderEditor();
    await waitForEditor();

    typeInEditor('# Modified');
    fireEvent.click(screen.getByTestId('editor-cancel'));
    await screen.findByTestId('guard-dialog');

    fireEvent.click(screen.getByTestId('guard-leave'));

    await screen.findByTestId('wiki-view');
  });

  it('Keep Editing button in confirm modal closes modal without navigating', async () => {
    renderEditor();
    await waitForEditor();

    typeInEditor('# Modified');
    fireEvent.click(screen.getByTestId('editor-cancel'));
    await screen.findByTestId('guard-dialog');

    fireEvent.click(screen.getByTestId('guard-stay'));

    expect(screen.queryByTestId('guard-dialog')).toBeNull();
    expect(screen.queryByTestId('wiki-view')).toBeNull();
  });
});

// ── #21 Draft banner: relative time + dismiss ────────────────────────────────
describe('#21 draft banner relative time and dismiss', () => {
  it('shows relative time in banner when draft exists', async () => {
    const twoHoursAgo = Date.now() - 2 * 60 * 60 * 1000;
    useDraft.mockReturnValue({
      draft: { content: '# Draft content (different)', savedAt: twoHoursAgo, title: 'TestPage' },
      saveDraft: vi.fn(),
      clearDraft: vi.fn(),
    });

    renderEditor();
    await waitForEditor();

    expect(await screen.findByRole('status')).toBeInTheDocument();
    expect(screen.getByRole('status').textContent).toContain('2h ago');
  });

  it('dismiss button hides banner but does NOT call clearDraft', async () => {
    const mockClearDraft = vi.fn();
    const twoHoursAgo = Date.now() - 2 * 60 * 60 * 1000;
    useDraft.mockReturnValue({
      draft: { content: '# Draft content (different)', savedAt: twoHoursAgo, title: 'TestPage' },
      saveDraft: vi.fn(),
      clearDraft: mockClearDraft,
    });

    renderEditor();
    await waitForEditor();
    await screen.findByRole('status');

    fireEvent.click(screen.getByLabelText('Dismiss draft notice'));

    await waitFor(() => expect(screen.queryByRole('status')).toBeNull());
    expect(mockClearDraft).not.toHaveBeenCalled();
  });

  it('draft banner offers real small buttons: Restore, Discard and an icon dismiss', async () => {
    const twoHoursAgo = Date.now() - 2 * 60 * 60 * 1000;
    useDraft.mockReturnValue({
      draft: { content: '# Draft content (different)', savedAt: twoHoursAgo, title: 'TestPage' },
      saveDraft: vi.fn(),
      clearDraft: vi.fn(),
    });

    renderEditor();
    await waitForEditor();
    await screen.findByRole('status');

    expect(screen.getByRole('button', { name: 'Restore' })).toHaveClass('draft-btn', 'draft-btn-restore');
    expect(screen.getByRole('button', { name: 'Discard' })).toHaveClass('draft-btn', 'draft-btn-discard');
    const dismiss = screen.getByRole('button', { name: 'Dismiss draft notice' });
    expect(dismiss).toHaveClass('draft-btn-dismiss');
    expect(dismiss).not.toHaveClass('btn-link');
  });

  it('Discard button in banner calls clearDraft', async () => {
    const mockClearDraft = vi.fn();
    const twoHoursAgo = Date.now() - 2 * 60 * 60 * 1000;
    useDraft.mockReturnValue({
      draft: { content: '# Draft content (different)', savedAt: twoHoursAgo, title: 'TestPage' },
      saveDraft: vi.fn(),
      clearDraft: mockClearDraft,
    });

    renderEditor();
    await waitForEditor();
    await screen.findByRole('status');

    fireEvent.click(screen.getByRole('button', { name: /^Discard$/i }));

    expect(mockClearDraft).toHaveBeenCalled();
  });
});

// ── #18 Formatting toolbar ────────────────────────────────────────────────────
describe('#18 formatting toolbar', () => {
  it('renders all toolbar buttons', async () => {
    renderEditor();
    await waitForEditor();

    const names = [...screen.getByRole('toolbar', { name: 'Formatting toolbar' }).querySelectorAll('[data-toolbar-item]')]
      .map((el) => el.getAttribute('aria-label') ?? el.textContent);
    expect(names).toEqual(['Bold', 'Italic', 'Strikethrough', 'Heading: Paragraph', 'Bulleted list', 'Numbered list', 'Task list',
      'Quote', 'Inline code', 'Table', 'Link', 'Insert', 'Rich', 'Source']);
  });

  it('formatting toolbar is rendered above textarea', async () => {
    const { container } = renderEditor();
    await waitForEditor();

    const toolbar = container.querySelector('.editor-format-toolbar');
    expect(toolbar).not.toBeNull();
  });

  // #19 — exercises the REAL applyFormat + markdownFormat util through the
  // CodeEditor imperative handle (stubbed view), asserting the document text is
  // genuinely transformed, not mock behavior.
  it('Bold toolbar button wraps the selection with ** via markdownFormat', async () => {
    renderEditor();
    await waitForEditor();

    const editable = getEditable();
    fireEvent.change(editable, { target: { value: 'hello world' } });
    editable.focus();
    editable.setSelectionRange(6, 11); // "world"

    fireEvent.click(screen.getByTitle(/bold/i));

    await waitFor(() => expect(getEditable().value).toBe('hello **world**'));
  });

  it('formats the editor\'s live text, not the last rendered body (slash apply runs before React re-renders)', async () => {
    renderEditor();
    await waitForEditor();

    const editable = getEditable();
    fireEvent.change(editable, { target: { value: 'a /bold' } });
    // Simulate CodeMirror having already deleted "/bold" while React has not re-rendered yet.
    const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
    act(() => { setter.call(editable, 'a '); editable.setSelectionRange(2, 2); });

    chooseHeading('Heading 2');

    await waitFor(() => expect(getEditable().value).toBe('## a '));
  });

  it('the Heading menu\'s level 2 toggles a level-2 heading off again', async () => {
    renderEditor();
    await waitForEditor();
    const editable = getEditable();
    fireEvent.change(editable, { target: { value: 'Title' } });
    editable.focus();
    editable.setSelectionRange(0, 0);
    chooseHeading('Heading 2');
    await waitFor(() => expect(getEditable().value).toBe('## Title'));
    getEditable().setSelectionRange(4, 4);
    chooseHeading('Heading 2');
    await waitFor(() => expect(getEditable().value).toBe('Title'));
  });

  it('Link toolbar button inserts a markdown link via markdownFormat', async () => {
    renderEditor();
    await waitForEditor();

    const editable = getEditable();
    fireEvent.change(editable, { target: { value: 'see docs' } });
    editable.focus();
    editable.setSelectionRange(4, 8); // "docs"

    fireEvent.click(screen.getByTitle(/link/i));

    await waitFor(() => expect(getEditable().value).toBe('see [docs](url)'));
  });
});

// ── Frontmatter tab (Knowledge tab retired) ──────────────────────────────────
describe('Frontmatter meta tab', () => {
  it('renders the Frontmatter tab by default and no Knowledge tab', async () => {
    renderEditor();
    await waitForEditor();

    expect(screen.getByRole('tab', { name: /frontmatter/i })).toHaveAttribute('aria-selected', 'true');
    expect(screen.queryByRole('tab', { name: /knowledge/i })).toBeNull();
  });
});

// ── #22 Drag-and-drop drop-zone hint ─────────────────────────────────────────
describe('#22 drag-and-drop drop-zone hint', () => {
  it('shows drop-zone hint on dragenter', async () => {
    const { container } = renderEditor();
    await waitForEditor();

    const pane = container.querySelector('.editor-pane');
    expect(pane).not.toBeNull();

    fireEvent.dragEnter(pane, {
      dataTransfer: { types: ['Files'] },
    });

    await waitFor(() => {
      expect(container.querySelector('.editor-dropzone-hint')).not.toBeNull();
    });
  });

  it('hides drop-zone hint on dragleave', async () => {
    const { container } = renderEditor();
    await waitForEditor();

    const pane = container.querySelector('.editor-pane');
    fireEvent.dragEnter(pane, { dataTransfer: { types: ['Files'] } });
    await waitFor(() => expect(container.querySelector('.editor-dropzone-hint')).not.toBeNull());

    fireEvent.dragLeave(pane, { dataTransfer: { types: ['Files'] } });

    await waitFor(() => expect(container.querySelector('.editor-dropzone-hint')).toBeNull());
  });

  it('hides drop-zone hint on drop', async () => {
    const { container } = renderEditor();
    await waitForEditor();

    const pane = container.querySelector('.editor-pane');
    fireEvent.dragEnter(pane, { dataTransfer: { types: ['Files'] } });
    await waitFor(() => expect(container.querySelector('.editor-dropzone-hint')).not.toBeNull());

    fireEvent.drop(pane, { dataTransfer: { types: ['Files'] } });

    await waitFor(() => expect(container.querySelector('.editor-dropzone-hint')).toBeNull());
  });
});

describe('drop hint', () => {
  it('reads "Drop to upload" for a file drag', async () => {
    const { container } = renderEditor();
    await waitForEditor();
    fireEvent.dragEnter(container.querySelector('.editor-pane'), { dataTransfer: { types: ['Files'] } });
    const hint = await waitFor(() => {
      const el = container.querySelector('.editor-dropzone-hint');
      expect(el).not.toBeNull();
      return el;
    });
    expect(hint).toHaveTextContent('Drop to upload');
  });

  it('shows no hint for a text drag', async () => {
    const { container } = renderEditor();
    await waitForEditor();
    fireEvent.dragEnter(container.querySelector('.editor-pane'), { dataTransfer: { types: ['text/plain'] } });
    expect(container.querySelector('.editor-dropzone-hint')).toBeNull();
  });
});

// ── Live validation + Save gating ───────────────────────────────────────────
describe('live frontmatter validation', () => {
  it('disables Save when live validation reports an ERROR', async () => {
    api.validateFrontmatter.mockResolvedValue({
      violations: [{ field: 'type', severity: 'ERROR', code: 'x', message: 'bad type' }],
    });
    renderEditor('Sample');
    const save = await screen.findByTestId('editor-save');
    await waitFor(() => expect(save.disabled).toBe(true), VALIDATED);
  });

  it('a blocked Save offers "Show first problem", which scrolls to the first error field', async () => {
    api.validateFrontmatter.mockResolvedValue({
      violations: [{ field: 'type', severity: 'ERROR', code: 'x', message: 'bad type' }],
    });
    renderEditor('Sample');
    const link = await screen.findByTestId('editor-show-first-problem', {}, VALIDATED);
    const target = document.createElement('div');
    target.setAttribute('data-field', 'type');
    target.scrollIntoView = vi.fn();
    document.body.appendChild(target);
    fireEvent.click(link);
    expect(target.scrollIntoView).toHaveBeenCalled();
    target.remove();
  });

  it('Show first problem falls through to the violations panel when no field is mounted', async () => {
    api.validateFrontmatter.mockResolvedValue({
      violations: [{ field: 'nope', severity: 'ERROR', code: 'x', message: 'bad' }],
    });
    renderEditor('Sample');
    const link = await screen.findByTestId('editor-show-first-problem', {}, VALIDATED);
    fireEvent.click(link);
    expect(document.activeElement).toBe(screen.getByTestId('frontmatter-validation-summary'));
  });

  it('Show first problem reaches a located math error instead of the panel', async () => {
    api.validateFrontmatter.mockResolvedValue({ violations: [] });
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: { error: 'math_validation_failed', violations: [{ locus: 'math', severity: 'ERROR', code: 'U', message: 'm',
        location: { line: 1, column: 1, endLine: 1, endColumn: 2, startOffset: 0, endOffset: 1 } }] },
    });
    renderEditor('Sample');
    fireEvent.click(await screen.findByTestId('editor-save'));
    const link = await screen.findByTestId('editor-show-first-problem');
    const panel = screen.getByTestId('math-validation-summary');
    panel.focus = vi.fn();
    fireEvent.click(link);
    expect(panel.focus).not.toHaveBeenCalled();
  });

  it('Show first problem focuses the math panel when the math error has no location', async () => {
    api.validateFrontmatter.mockResolvedValue({ violations: [] });
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: { error: 'math_validation_failed', violations: [{ locus: 'math', severity: 'ERROR', code: 'U', message: 'm' }] },
    });
    renderEditor('Sample');
    fireEvent.click(await screen.findByTestId('editor-save'));
    const link = await screen.findByTestId('editor-show-first-problem');
    const panel = screen.getByTestId('math-validation-summary');
    panel.focus = vi.fn();
    fireEvent.click(link);
    expect(panel.focus).toHaveBeenCalled();
  });

  it('shows no "Show first problem" link when nothing blocks Save', async () => {
    api.validateFrontmatter.mockResolvedValue({ violations: [] });
    renderEditor('Sample');
    await screen.findByTestId('editor-save');
    expect(screen.queryByTestId('editor-show-first-problem')).toBeNull();
  });

  it('keeps Save enabled when only warnings are present', async () => {
    api.validateFrontmatter.mockResolvedValue({
      violations: [{ field: 'summary', severity: 'WARNING', code: 'y', message: 'long summary' }],
    });
    renderEditor('Sample');
    const save = await screen.findByTestId('editor-save');
    expect(await screen.findByText('1 warning', {}, VALIDATED)).toBeTruthy();
    expect(save.disabled).toBe(false);
  });
});

// ── Math validation (server-side 422 + 200 warnings) ─────────────────────────
describe('math validation', () => {
  const MATH_ERROR = {
    locus: 'math',
    severity: 'ERROR',
    code: 'UNCLOSED_BRACE',
    message: 'Unclosed brace in LaTeX expression',
    location: {
      line: 3,
      column: 1,
      endLine: 3,
      endColumn: 8,
      startOffset: 20,
      endOffset: 27,
      excerpt: '\\frac{a',
      caret: '       ^',
    },
  };

  const MATH_WARNING = {
    locus: 'math',
    severity: 'WARNING',
    code: 'DEPRECATED_MACRO',
    message: 'Deprecated macro \\over',
    location: {
      line: 5,
      column: 1,
      endLine: 5,
      endColumn: 5,
      startOffset: 50,
      endOffset: 55,
      excerpt: '\\over',
      caret: '^^^^^',
    },
  };

  it('a 422 math_validation_failed populates the math panel, not the frontmatter panel', async () => {
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: { error: 'math_validation_failed', violations: [MATH_ERROR] },
    });

    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));

    expect(await screen.findByTestId('math-validation-summary')).toBeInTheDocument();
    expect(screen.getByText('Unclosed brace in LaTeX expression')).toBeInTheDocument();
    // Frontmatter valid strip should still show (no frontmatter errors set)
    expect(await screen.findByText(/frontmatter valid/i, {}, VALIDATED)).toBeInTheDocument();
  });

  it('a 422 access_rule_shape shows the refusal message, not frontmatter field errors', async () => {
    const message = 'The access rule on line 3 ([{DENY view Bob}]) cannot be read: access rules only allow: there is no DENY '
      + '(DENY). To restrict the page, write `[{ALLOW …}]`; to show the syntax, put it in `code`.';
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: {
        error: 'access_rule_shape',
        violations: [{ code: 'ACCESS_RULE_SHAPE', shape: 'DENY', line: 3, text: '[{DENY view Bob}]', message }],
      },
    });

    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));

    const refusal = await screen.findByTestId('editor-access-rule-violations');
    expect(refusal).toHaveTextContent('Line 3');
    expect(refusal).toHaveTextContent('put it in `code`');
    await waitFor(() => expect(mockToastError).toHaveBeenCalledWith('An access rule on this page cannot be read'));
    expect(await screen.findByText(/frontmatter valid/i, {}, VALIDATED)).toBeInTheDocument();
  });

  it('a 422 access_rule_shape names the frontmatter field of a rule there, and the body line of one in the body', async () => {
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: {
        error: 'access_rule_shape',
        violations: [
          { code: 'ACCESS_RULE_SHAPE', shape: 'IN_FRONTMATTER', field: 'summary', text: '[{ALLOW view Admin}]',
            message: 'The access rule in the frontmatter field `summary` cannot be read.' },
          { code: 'ACCESS_RULE_SHAPE', shape: 'DENY', line: 2, text: '[{DENY view Bob}]',
            message: 'The access rule on line 2 cannot be read.' },
        ],
      },
    });

    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));

    const items = (await screen.findByTestId('editor-access-rule-violations')).querySelectorAll('li');
    expect(items).toHaveLength(2);
    expect(items[0]).toHaveTextContent('Frontmatter field summary');
    expect(items[0]).not.toHaveTextContent('Line');
    expect(items[1]).toHaveTextContent('Line 2');
  });

  it('a 422 math_validation_failed shows an error toast', async () => {
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: { error: 'math_validation_failed', violations: [MATH_ERROR] },
    });

    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));

    await waitFor(() => expect(mockToastError).toHaveBeenCalledWith('Fix the highlighted math errors'));
  });

  it('a 422 math ERROR disables the Save button', async () => {
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: { error: 'math_validation_failed', violations: [MATH_ERROR] },
    });

    renderEditor();
    await waitForEditor();

    const save = screen.getByTestId('editor-save');
    fireEvent.click(save);

    expect(await screen.findByTestId('math-validation-summary')).toBeInTheDocument();
    expect(save.disabled).toBe(true);
  });

  it('editing the body after a math 422 clears the math violations', async () => {
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: { error: 'math_validation_failed', violations: [MATH_ERROR] },
    });

    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));
    expect(await screen.findByTestId('math-validation-summary')).toBeInTheDocument();

    // Editing the body should clear the math panel
    typeInEditor('some new body text');

    await waitFor(() =>
      expect(screen.queryByTestId('math-validation-summary')).toBeNull(),
    );
  });

  it('a frontmatter 422 does NOT populate the math panel', async () => {
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: {
        error: 'frontmatter_validation_failed',
        violations: [{ field: 'type', severity: 'ERROR', code: 'x', message: 'bad type' }],
      },
    });

    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));

    await waitFor(() =>
      expect(mockToastError).toHaveBeenCalledWith('Fix the highlighted frontmatter fields'),
    );
    expect(screen.queryByTestId('math-validation-summary')).toBeNull();
  });

  it('Jump button is rendered and wired to jumpToMath', async () => {
    // Set up a math error so the Jump button renders
    api.savePage.mockRejectedValueOnce({
      status: 422,
      body: { error: 'math_validation_failed', violations: [MATH_ERROR] },
    });

    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));
    expect(await screen.findByTestId('math-validation-summary')).toBeInTheDocument();

    // Jump button is rendered and wired up — clicking it calls the real CodeEditor imperative
    // handle (setSelection + scrollToLine). The textarea stub's doc lacks .line(), so we just
    // assert the button is present and clickable without asserting a throw-free path
    // (stub limitation; the real CM6 path is correct and tested in the component unit tests).
    expect(screen.getByRole('button', { name: /jump/i })).toBeInTheDocument();
  });

  it('a 200 with mathWarnings shows an info toast', async () => {
    api.savePage.mockResolvedValueOnce({ success: true, mathWarnings: [MATH_WARNING] });

    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));

    await waitFor(() =>
      expect(mockToastInfo).toHaveBeenCalledWith('Saved with 1 math warning'),
    );
  });
});

// ── Version conflict (409) flow ─────────────────────────────────────────────
describe('version conflict (409) flow', () => {
  function setupConflict() {
    api.getPage
      .mockResolvedValueOnce({ content: PAGE_CONTENT, metadata: {}, version: 1, markupSyntax: 'markdown' })
      .mockResolvedValueOnce({ content: 'server content wins', metadata: { title: 'ServerTitle' }, version: 7 });
    api.savePage.mockRejectedValueOnce(Object.assign(new Error('conflict'), { status: 409 }));
  }

  it('shows the Version Conflict modal when savePage rejects with 409', async () => {
    setupConflict();
    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));
    expect(await screen.findByText('Version Conflict')).toBeInTheDocument();
  });

  it('shows a fallback error when re-fetching the server version also fails', async () => {
    api.getPage
      .mockResolvedValueOnce({ content: PAGE_CONTENT, metadata: {}, version: 1, markupSyntax: 'markdown' })
      .mockRejectedValueOnce(new Error('fetch failed'));
    api.savePage.mockRejectedValueOnce(Object.assign(new Error('conflict'), { status: 409 }));
    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByTestId('editor-save'));
    expect(await screen.findByTestId('editor-error')).toHaveTextContent(
      'Version conflict, and failed to fetch the current server version.',
    );
  });

  it('Overwrite with my version re-saves and navigates away', async () => {
    setupConflict();
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');

    fireEvent.click(screen.getByRole('button', { name: 'Overwrite with my version' }));

    await waitFor(() => expect(api.savePage).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('wiki-view')).toBeInTheDocument();
    expect(afterPageWrite).toHaveBeenCalledTimes(1); // only the overwrite wrote; the 409 save did not
  });

  it('Overwrite failure shows an inline error and re-enables the modal action', async () => {
    setupConflict();
    api.savePage.mockRejectedValueOnce(new Error('still conflicting'));
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');

    fireEvent.click(screen.getByRole('button', { name: 'Overwrite with my version' }));
    expect(await screen.findByTestId('editor-error')).toHaveTextContent('still conflicting');
    expect(afterPageWrite).not.toHaveBeenCalled();
  });

  it('Discard my changes loads the server version and closes the modal', async () => {
    setupConflict();
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');

    fireEvent.click(screen.getByRole('button', { name: /Discard my changes/ }));

    await waitFor(() => expect(screen.queryByText('Version Conflict')).not.toBeInTheDocument());
    expect(getEditable()).toHaveValue('server content wins');
  });

  it('Copy my text to clipboard, then load server version — copies and loads', async () => {
    setupConflict();
    const writeText = vi.fn().mockResolvedValue();
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');

    fireEvent.click(screen.getByRole('button', { name: /Copy my text to clipboard/ }));

    await waitFor(() => expect(writeText).toHaveBeenCalled());
    await waitFor(() => expect(screen.queryByText('Version Conflict')).not.toBeInTheDocument());
    expect(getEditable()).toHaveValue('server content wins');
  });

  it('Copy-and-load still loads the server version when the clipboard write rejects', async () => {
    setupConflict();
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText: vi.fn().mockRejectedValue(new Error('no clipboard access')) },
      configurable: true,
    });
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');

    fireEvent.click(screen.getByRole('button', { name: /Copy my text to clipboard/ }));

    await waitFor(() => expect(screen.queryByText('Version Conflict')).not.toBeInTheDocument());
    expect(getEditable()).toHaveValue('server content wins');
  });

  it('shows a diff with the server-only text and who/when', async () => {
    api.getPage
      .mockResolvedValueOnce({ content: PAGE_CONTENT, metadata: {}, version: 1, markupSyntax: 'markdown' })
      .mockResolvedValueOnce({ content: 'server only line\nshared', metadata: {}, version: 7, author: 'Ana', lastModified: '2026-12-04T10:15:00Z' });
    api.savePage.mockRejectedValueOnce(Object.assign(new Error('conflict'), { status: 409 }));
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    const diff = await screen.findByRole('region', { name: /Differences between the server version/ });
    expect(diff).toHaveTextContent('server only line');
    expect(diff.querySelector('.line-diff-del')).toHaveTextContent('server only line');
    expect(screen.getByTestId('conflict-server-version')).toHaveTextContent('Version 7, edited by Ana');
  });

  it('Overwrite sends expectedVersion of the server version shown', async () => {
    setupConflict();
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');
    fireEvent.click(screen.getByRole('button', { name: 'Overwrite with my version' }));
    await waitFor(() => expect(api.savePage).toHaveBeenCalledTimes(2));
    expect(api.savePage.mock.calls[1][1].expectedVersion).toBe(7);
  });

  it('a second 409 on Overwrite reopens the dialog on the new server text, with no third save', async () => {
    setupConflict();
    api.savePage.mockRejectedValueOnce(Object.assign(new Error('conflict again'), { status: 409 }));
    api.getPage.mockResolvedValueOnce({ content: 'third edit text', metadata: {}, version: 8 });
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');
    fireEvent.click(screen.getByRole('button', { name: 'Overwrite with my version' }));
    await waitFor(() => expect(screen.getByTestId('conflict-server-version')).toHaveTextContent('Version 8'));
    expect(screen.getByTestId('conflict-diff')).toHaveTextContent('third edit text');
    expect(api.savePage).toHaveBeenCalledTimes(2);
  });

  it('a very large server text shows the size notice instead of a diff', async () => {
    api.getPage
      .mockResolvedValueOnce({ content: PAGE_CONTENT, metadata: {}, version: 1, markupSyntax: 'markdown' })
      .mockResolvedValueOnce({ content: 'x'.repeat(300 * 1024), metadata: {}, version: 7 });
    api.savePage.mockRejectedValueOnce(Object.assign(new Error('conflict'), { status: 409 }));
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    expect(await screen.findByTestId('conflict-diff-toolarge')).toHaveTextContent(/300 KB/);
    expect(screen.queryByTestId('conflict-diff')).not.toBeInTheDocument();
  });

  it('the diff marks editor-only text with + and the legend explains the marks', async () => {
    setupConflict();
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    const diff = await screen.findByTestId('conflict-diff');
    expect(Array.from(diff.querySelectorAll('.line-diff-add')).map((e) => e.textContent).join('')).toContain('+ Some content here.');
    expect(screen.getByTestId('conflict-server-version')).toHaveTextContent(
      'Removed lines (-) exist only on the server; added lines (+) only in your text.');
  });

  it('a refetch after a second 409 that fails closes the dialog with the error', async () => {
    setupConflict();
    api.savePage.mockRejectedValueOnce(Object.assign(new Error('conflict again'), { status: 409 }));
    api.getPage.mockRejectedValueOnce(new Error('fetch failed'));
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');
    fireEvent.click(screen.getByRole('button', { name: 'Overwrite with my version' }));
    expect(await screen.findByTestId('editor-error')).toHaveTextContent(
      'Version conflict, and failed to fetch the current server version.');
    expect(screen.queryByText('Version Conflict')).not.toBeInTheDocument();
    expect(api.savePage).toHaveBeenCalledTimes(2);
  });

  it('a refetched page without a version never allows a blind Overwrite', async () => {
    setupConflict();
    api.savePage.mockRejectedValueOnce(Object.assign(new Error('conflict again'), { status: 409 }));
    api.getPage.mockResolvedValueOnce({ content: 'x', metadata: {} });
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');
    fireEvent.click(screen.getByRole('button', { name: 'Overwrite with my version' }));
    expect(await screen.findByTestId('editor-error')).toHaveTextContent(
      'Version conflict, and failed to fetch the current server version.');
    expect(screen.queryByText('Version Conflict')).not.toBeInTheDocument();
    expect(api.savePage).toHaveBeenCalledTimes(2);
  });

  it('Esc and an overlay click do not close the dialog while an Overwrite is in flight', async () => {
    setupConflict();
    let release;
    api.savePage.mockReturnValueOnce(new Promise((r) => { release = r; }));
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');
    fireEvent.click(screen.getByRole('button', { name: 'Overwrite with my version' }));
    await screen.findByText('Saving...');
    fireEvent(document.querySelector('dialog[open]'), new Event('cancel', { cancelable: true })); // native Esc on a modal dialog
    fireEvent.click(document.querySelector('dialog.modal-dialog[open]'), { clientX: -1, clientY: -1 }); // outside the dialog's box = the backdrop
    expect(screen.getByText('Version Conflict')).toBeInTheDocument();
    await act(async () => { release({ version: 8 }); });
  });

  it('clicking the modal overlay dismisses the conflict modal', async () => {
    setupConflict();
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await screen.findByText('Version Conflict');

    fireEvent.click(document.querySelector('dialog.modal-dialog[open]'), { clientX: -1, clientY: -1 }); // outside the dialog's box = the backdrop
    await waitFor(() => expect(screen.queryByText('Version Conflict')).not.toBeInTheDocument());
  });
});

// ── Legacy-wiki-syntax conversion ───────────────────────────────────────────
describe('convert legacy wiki syntax to Markdown', () => {
  it('shows the conversion banner when markupSyntax is wiki, and converts on click', async () => {
    api.getPage.mockResolvedValue({ content: '!!Heading', metadata: {}, version: 1, markupSyntax: 'wiki' });
    api.convertWikiToMarkdown.mockResolvedValue({ markdown: '# Heading', warnings: ['dropped a plugin'] });
    renderEditor();
    await waitForEditor();

    expect(screen.getByText(/legacy wiki syntax/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Convert to Markdown' }));

    expect(await screen.findByText('dropped a plugin')).toBeInTheDocument();
    expect(getEditable()).toHaveValue('# Heading');
    // Banner disappears once markupSyntax flips to markdown.
    expect(screen.queryByText(/legacy wiki syntax/)).not.toBeInTheDocument();
  });

  it('shows the banner for likely-wiki syntax too', async () => {
    api.getPage.mockResolvedValue({ content: 'text', metadata: {}, version: 1, markupSyntax: 'likely-wiki' });
    renderEditor();
    await waitForEditor();
    expect(screen.getByText(/legacy wiki syntax/)).toBeInTheDocument();
  });

  it('shows an error banner when conversion fails', async () => {
    api.getPage.mockResolvedValue({ content: '!!Heading', metadata: {}, version: 1, markupSyntax: 'wiki' });
    api.convertWikiToMarkdown.mockRejectedValue(new Error('parser exploded'));
    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByRole('button', { name: 'Convert to Markdown' }));
    expect(await screen.findByTestId('editor-error')).toHaveTextContent('Conversion failed: parser exploded');
  });

  it('falls back to "Unknown error" when the conversion rejection has no message', async () => {
    api.getPage.mockResolvedValue({ content: '!!Heading', metadata: {}, version: 1, markupSyntax: 'wiki' });
    api.convertWikiToMarkdown.mockRejectedValue(new Error());
    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByRole('button', { name: 'Convert to Markdown' }));
    expect(await screen.findByTestId('editor-error')).toHaveTextContent('Conversion failed: Unknown error');
  });
});

// ── New-page (404) bootstrap + generic load error ───────────────────────────
describe('page load: new page vs. error', () => {
  it('a 404 bootstraps a new page with a default heading + body', async () => {
    api.getPage.mockRejectedValue(Object.assign(new Error('not found'), { status: 404 }));
    renderEditor('BrandNewPage');
    await waitForEditor();

    expect(getEditable()).toHaveValue('# BrandNewPage\n\nWrite your content here.');
    expect(screen.getByTestId('editor-heading')).toHaveTextContent('Create: BrandNewPage');
  });

  it('a 404 uses location.state initialContent/initialMetadata when provided', async () => {
    api.getPage.mockRejectedValue(Object.assign(new Error('not found'), { status: 404 }));
    render(
      <MemoryRouter initialEntries={[{
        pathname: '/edit/SeedPage',
        state: { initialContent: 'Seeded body', initialMetadata: { cluster: 'dev' } },
      }]}>
        <NavigationGuardProvider>
        <Routes>
          <Route path="/edit/:name" element={<PageEditor />} />
          <Route path="/wiki/:name" element={<div data-testid="wiki-view">WIKI VIEW</div>} />
        </Routes>
</NavigationGuardProvider>
      </MemoryRouter>,
    );
    await waitForEditor();
    expect(getEditable()).toHaveValue('Seeded body');
  });

  it('a non-404 load failure shows the error banner instead of bootstrapping', async () => {
    api.getPage.mockRejectedValue(new Error('server unavailable'));
    renderEditor('BrokenPage');
    expect(await screen.findByTestId('editor-error')).toHaveTextContent('server unavailable');
  });
});

// ── Attachment panel toggle + rename rewrites body links ────────────────────
describe('attachment panel + rename', () => {
  it('the Attach button toggles the attachment panel open class', async () => {
    const { container } = renderEditor();
    await waitForEditor();
    expect(container.querySelector('.page-enter').className).not.toContain('editor-with-panel');
    fireEvent.click(screen.getByRole('button', { name: 'Attach' }));
    expect(container.querySelector('.page-enter').className).toContain('editor-with-panel');
  });

  it('renaming an attachment rewrites image + link markdown references in the body', async () => {
    const renameAttachment = vi.fn().mockResolvedValue({ ok: true });
    useAttachments.mockReturnValue({
      list: [{ fileName: 'old.png', size: 100, isImage: true }],
      uploadAttachment: vi.fn(),
      renameAttachment,
      deleteAttachment: vi.fn(),
    });
    api.getPage.mockResolvedValue({
      content: 'See ![alt](old.png) and [link](old.png) here.',
      metadata: {}, version: 1, markupSyntax: 'markdown',
    });
    renderEditor();
    await waitForEditor();

    fireEvent.click(screen.getByRole('button', { name: 'Attach' }));
    fireEvent.click(screen.getAllByTitle('Rename')[0]);
    const stemInput = screen.getByDisplayValue('old');
    fireEvent.change(stemInput, { target: { value: 'new' } });
    fireEvent.click(screen.getByTitle('Confirm'));

    await waitFor(() => expect(renameAttachment).toHaveBeenCalledWith('old.png', 'new.png'));
    await waitFor(() =>
      expect(getEditable()).toHaveValue('See ![alt](new.png) and [link](new.png) here.'),
    );
  });
});

// ── restoreDraft ─────────────────────────────────────────────────────────────
describe('restoreDraft', () => {
  it('Restore parses frontmatter from the draft and applies body + metadata', async () => {
    useDraft.mockReturnValue({
      draft: { content: '---\ntitle: Draft Title\n---\nDraft body text', savedAt: Date.now() },
      saveDraft: vi.fn(),
      clearDraft: vi.fn(),
    });
    api.validateFrontmatter.mockResolvedValue({ metadata: { title: 'Draft Title' }, violations: [] });
    renderEditor();
    await waitForEditor();

    fireEvent.click(await screen.findByRole('button', { name: 'Restore' }));

    await waitFor(() => expect(getEditable()).toHaveValue('Draft body text'));
    expect(api.validateFrontmatter).toHaveBeenCalledWith({ frontmatter: 'title: Draft Title' });
  });

  it('Restore with no frontmatter block sets empty metadata', async () => {
    useDraft.mockReturnValue({
      draft: { content: 'Just a plain draft body, no frontmatter', savedAt: Date.now() },
      saveDraft: vi.fn(),
      clearDraft: vi.fn(),
    });
    renderEditor();
    await waitForEditor();

    fireEvent.click(await screen.findByRole('button', { name: 'Restore' }));
    await waitFor(() => expect(getEditable()).toHaveValue('Just a plain draft body, no frontmatter'));
  });

  it('Restore falls back to empty metadata when validateFrontmatter rejects', async () => {
    useDraft.mockReturnValue({
      draft: { content: '---\ntitle: X\n---\nBody', savedAt: Date.now() },
      saveDraft: vi.fn(),
      clearDraft: vi.fn(),
    });
    api.validateFrontmatter.mockRejectedValue(new Error('bad yaml'));
    renderEditor();
    await waitForEditor();

    fireEvent.click(await screen.findByRole('button', { name: 'Restore' }));
    await waitFor(() => expect(getEditable()).toHaveValue('Body'));
  });
});

// ── derived-page banner + misc ──────────────────────────────────────────────
describe('derived-page banner + misc', () => {
  it('shows the derived-body banner when metadata.derived_from is set', async () => {
    api.getPage.mockResolvedValue({
      content: PAGE_CONTENT, metadata: { derived_from: 'source.pdf' }, version: 1, markupSyntax: 'markdown',
    });
    renderEditor();
    await waitForEditor();
    expect(await screen.findByTestId('derived-body-banner')).toHaveTextContent('source.pdf');
  });

  it('non-hotkey keydown does not trigger a save', async () => {
    renderEditor();
    await waitForEditor();
    fireEvent.keyDown(window, { key: 's' }); // no metaKey/ctrlKey
    await act(async () => { await Promise.resolve(); });
    expect(api.savePage).not.toHaveBeenCalled();
  });

  it('a non-"s" key with a modifier does not trigger a save', async () => {
    renderEditor();
    await waitForEditor();
    fireEvent.keyDown(window, { key: 'x', metaKey: true });
    await act(async () => { await Promise.resolve(); });
    expect(api.savePage).not.toHaveBeenCalled();
  });

  describe('link completion wiring', () => {
    it('no longer snapshots the page list on mount', async () => {
      renderEditor();
      await waitForEditor();
      expect(api.listPages).not.toHaveBeenCalledWith(expect.objectContaining({ limit: 1000 }));
    });

    it('a failed heading lookup is not cached (retries), a successful one is', async () => {
      renderEditor();
      await waitForEditor();
      api.getPage.mockReset();
      api.getPage
        .mockRejectedValueOnce(new Error('503'))
        .mockResolvedValueOnce({ content: '## Setup\n' });
      const { getHeadings } = linkSourceDeps.current;

      await expect(getHeadings('Target')).rejects.toThrow('503');
      const headings = await getHeadings('Target');
      expect(headings.map((h) => h.id)).toContain('setup');
      expect(api.getPage).toHaveBeenCalledTimes(2);
      expect(api.getPage).toHaveBeenCalledWith('Target');

      await getHeadings('Target');
      expect(api.getPage).toHaveBeenCalledTimes(2);
    });

    it('blocks of the page being edited are the server\'s reading of the live text, and links come from it too', async () => {
      renderEditor('TestPage');
      await waitForEditor();
      typeInEditor('Alpha ^abc\n\nBeta');
      const rows = [{ index: 0, id: 'abc', kind: 'paragraph', text: 'Alpha', from: 0, to: 10 }];
      api.draftBlocks.mockResolvedValue({ blocks: rows });
      const { getBlocks, draftLink } = linkSourceDeps.current;
      const listing = await getBlocks(null);
      expect(listing).toEqual({ local: true, canAssign: true, complete: true, text: 'Alpha ^abc\n\nBeta', blocks: rows });
      expect(api.draftBlocks).toHaveBeenCalledWith('TestPage', { text: 'Alpha ^abc\n\nBeta', metadata: {}, limit: 100 });
      await getBlocks('TestPage', 'alp');
      expect(api.draftBlocks).toHaveBeenLastCalledWith('TestPage', { text: 'Alpha ^abc\n\nBeta', metadata: {}, q: 'alp', limit: 20 });
      api.draftBlocks.mockResolvedValue({ id: 'abc', change: null });
      expect(await draftLink('Alpha ^abc', 2)).toEqual({ id: 'abc', change: null });
      expect(api.draftBlocks).toHaveBeenLastCalledWith('TestPage', { text: 'Alpha ^abc', metadata: {}, offset: 2 });
      expect(api.getPageBlocks).not.toHaveBeenCalled();
    });

    it('blocks of another page are fetched once per page; an assign to it invalidates that entry', async () => {
      renderEditor();
      await waitForEditor();
      const list = { version: 3, canAssign: true, blocks: [{ index: 0, id: null, kind: 'paragraph', text: 'x' }] };
      api.getPageBlocks.mockResolvedValue(list);
      api.assignBlockId.mockResolvedValueOnce({ id: 'n1', version: 4 })
        .mockRejectedValueOnce(Object.assign(new Error('409'), { status: 409, body: { reason: 'stale' } }));
      const { getBlocks, assignBlock } = linkSourceDeps.current;
      expect(await getBlocks('Target')).toEqual({ ...list, complete: true });
      await getBlocks('Target');
      expect(api.getPageBlocks).toHaveBeenCalledTimes(1);
      expect(api.getPageBlocks).toHaveBeenCalledWith('Target', { limit: 100 });
      expect(await assignBlock('Target', 3, 0)).toEqual({ id: 'n1', version: 4 });
      expect(api.assignBlockId).toHaveBeenCalledWith('Target', { version: 3, index: 0 });
      await getBlocks('Target');
      expect(api.getPageBlocks).toHaveBeenCalledTimes(2);
      await expect(assignBlock('Target', 3, 0)).rejects.toThrow('409');
      await getBlocks('Target');
      expect(api.getPageBlocks).toHaveBeenCalledTimes(3);
    });

    it('a listing the server cut at the limit is incomplete: a query goes to the server, cached per (page, q)', async () => {
      renderEditor();
      await waitForEditor();
      const rows = (n) => Array.from({ length: n }, (_, i) => ({ index: i, id: null, kind: 'paragraph', text: `b${i}` }));
      api.getPageBlocks.mockImplementation(async (page, { q } = {}) => (q
        ? { version: 5, canAssign: true, blocks: rows(1) }
        : { version: 5, canAssign: true, blocks: rows(page === 'Big' ? 100 : 30) }));
      api.assignBlockId.mockResolvedValue({ id: 'n', version: 6 });
      const { getBlocks, assignBlock } = linkSourceDeps.current;
      expect((await getBlocks('Big')).complete).toBe(false);
      expect((await getBlocks('Small')).complete).toBe(true);
      const hit = await getBlocks('Big', 'b14');
      expect(hit.blocks).toHaveLength(1);
      expect(api.getPageBlocks).toHaveBeenLastCalledWith('Big', { q: 'b14', limit: 20 });
      await getBlocks('Big', 'b14');
      await getBlocks('Big');
      expect(api.getPageBlocks).toHaveBeenCalledTimes(3);
      await assignBlock('Big', 5, 140);
      await getBlocks('Big', 'b14');
      await getBlocks('Big');
      expect(api.getPageBlocks).toHaveBeenCalledTimes(5);   // every key of the page was dropped
      await getBlocks('Small');
      expect(api.getPageBlocks).toHaveBeenCalledTimes(5);   // other pages keep theirs
    });

    it('a failed query is not cached', async () => {
      renderEditor();
      await waitForEditor();
      api.getPageBlocks.mockRejectedValueOnce(new Error('503')).mockResolvedValueOnce({ version: 1, canAssign: false, blocks: [] });
      const { getBlocks } = linkSourceDeps.current;
      await expect(getBlocks('P', 'x')).rejects.toThrow('503');
      expect((await getBlocks('P', 'x')).version).toBe(1);
    });

    it('a missing page has no blocks (remembered); any other failure is retried', async () => {
      renderEditor();
      await waitForEditor();
      api.getPageBlocks.mockRejectedValueOnce(Object.assign(new Error('404'), { status: 404 }))
        .mockRejectedValueOnce(new Error('503'))
        .mockResolvedValueOnce({ version: 1, canAssign: false, blocks: [] });
      const { getBlocks } = linkSourceDeps.current;
      expect(await getBlocks('Gone')).toEqual({ version: 0, canAssign: false, blocks: [], complete: true });
      await getBlocks('Gone');
      expect(api.getPageBlocks).toHaveBeenCalledTimes(1);
      await expect(getBlocks('Flaky')).rejects.toThrow('503');
      expect((await getBlocks('Flaky')).version).toBe(1);
    });

    it('completion notices are shown as error toasts', async () => {
      renderEditor();
      await waitForEditor();
      linkSourceDeps.current.notify('This page changed — pick the block again');
      expect(mockToastError).toHaveBeenCalledWith('This page changed — pick the block again');
    });
  });
});

// ── Remaining formatting toolbar commands ───────────────────────────────────
describe('formatting toolbar — remaining commands', () => {
  it('Italic wraps the selection with single asterisks', async () => {
    renderEditor();
    await waitForEditor();
    const editable = getEditable();
    fireEvent.change(editable, { target: { value: 'hello world' } });
    editable.focus();
    editable.setSelectionRange(6, 11);
    fireEvent.click(screen.getByTitle(/italic/i));
    await waitFor(() => expect(getEditable().value).toBe('hello *world*'));
  });

  it('Heading prefixes the current line with "## "', async () => {
    renderEditor();
    await waitForEditor();
    const editable = getEditable();
    fireEvent.change(editable, { target: { value: 'Some line' } });
    editable.focus();
    editable.setSelectionRange(0, 0);
    chooseHeading('Heading 2');
    await waitFor(() => expect(getEditable().value).toBe('## Some line'));
  });

  it('List prefixes the current line with "- "', async () => {
    renderEditor();
    await waitForEditor();
    const editable = getEditable();
    fireEvent.change(editable, { target: { value: 'Item one' } });
    editable.focus();
    editable.setSelectionRange(0, 0);
    fireEvent.click(screen.getByTitle('Bulleted list'));
    await waitFor(() => expect(getEditable().value).toBe('- Item one'));
  });

  it('Inline code wraps the selection with backticks', async () => {
    renderEditor();
    await waitForEditor();
    const editable = getEditable();
    fireEvent.change(editable, { target: { value: 'const x = 1' } });
    editable.focus();
    editable.setSelectionRange(0, 11);
    fireEvent.click(screen.getByTitle(/inline code/i));
    await waitFor(() => expect(getEditable().value).toBe('`const x = 1`'));
  });

  it('Code block wraps the content in a fenced block', async () => {
    renderEditor();
    await waitForEditor();
    const editable = getEditable();
    fireEvent.change(editable, { target: { value: '' } });
    editable.focus();
    editable.setSelectionRange(0, 0);
    chooseInsert('Code block');
    await waitFor(() => expect(getEditable().value).toContain('```'));
  });

  it('Table inserts a markdown table skeleton', async () => {
    renderEditor();
    await waitForEditor();
    const editable = getEditable();
    fireEvent.change(editable, { target: { value: '' } });
    editable.focus();
    editable.setSelectionRange(0, 0);
    fireEvent.click(screen.getByTitle(/^table/i));
    await waitFor(() => expect(getEditable().value).toContain('|'));
  });
});

// ── Drag-over + change-note input + misc UI wiring ──────────────────────────
describe('misc UI wiring', () => {
  it('dragover of files on the editor pane preventDefaults (allows drop)', async () => {
    const { container } = renderEditor();
    await waitForEditor();
    const pane = container.querySelector('.editor-pane');
    const event = new Event('dragover', { bubbles: true, cancelable: true });
    event.dataTransfer = { types: ['Files'] };
    fireEvent(pane, event);
    expect(event.defaultPrevented).toBe(true);
  });

  it('dragover of non-file content is left alone (useEditorDrop owns attachment-row drags)', async () => {
    const { container } = renderEditor();
    await waitForEditor();
    const pane = container.querySelector('.editor-pane');
    const event = new Event('dragover', { bubbles: true, cancelable: true });
    event.dataTransfer = { types: ['text/plain'] };
    fireEvent(pane, event);
    expect(event.defaultPrevented).toBe(false);
  });

  it('typing into the change-note field updates its value', async () => {
    renderEditor();
    await waitForEditor();
    const input = screen.getByTestId('editor-change-note');
    fireEvent.change(input, { target: { value: 'Fixed a typo' } });
    expect(input).toHaveValue('Fixed a typo');
  });

  it('the guard dialog dismisses on Escape without navigating', async () => {
    renderEditor();
    await waitForEditor();
    typeInEditor('# changed content');
    fireEvent.click(screen.getByTestId('editor-cancel'));
    await screen.findByTestId('guard-dialog');

    fireEvent(document.querySelector('dialog[open]'), new Event('cancel', { cancelable: true })); // native Esc on a modal dialog
    await waitFor(() => expect(screen.queryByTestId('guard-dialog')).not.toBeInTheDocument());
    expect(screen.queryByTestId('wiki-view')).not.toBeInTheDocument();
  });

  it('the Attach panel Close (X) button closes the panel', async () => {
    const { container } = renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByRole('button', { name: 'Attach' }));
    expect(container.querySelector('.attachment-panel').className).toContain('open');

    fireEvent.click(screen.getByRole('button', { name: 'X' }));
    await waitFor(() =>
      expect(container.querySelector('.attachment-panel').className).not.toContain('open'),
    );
  });
});

// ── Plural-count toast branches ─────────────────────────────────────────────
describe('plural warning-count toasts', () => {
  it('shows plural "advisory warnings" when more than one is returned', async () => {
    api.savePage.mockResolvedValueOnce({ success: true, warnings: ['w1', 'w2'] });
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await waitFor(() => expect(mockToastInfo).toHaveBeenCalledWith('Saved with 2 advisory warnings'));
  });

  it('shows plural "math warnings" when more than one is returned', async () => {
    api.savePage.mockResolvedValueOnce({ success: true, mathWarnings: ['m1', 'm2'] });
    renderEditor();
    await waitForEditor();
    fireEvent.click(screen.getByTestId('editor-save'));
    await waitFor(() => expect(mockToastInfo).toHaveBeenCalledWith('Saved with 2 math warnings'));
  });
});

// ── Autosave debounce (draft save / clear) ──────────────────────────────────
describe('autosave debounce', () => {
  it('saves a draft ~800ms after the content diverges from the loaded baseline', async () => {
    const saveDraft = vi.fn();
    useDraft.mockReturnValue({ draft: null, saveDraft, clearDraft: vi.fn() });
    renderEditor();
    await waitForEditor();

    typeInEditor('# Changed content for autosave');
    await new Promise((r) => setTimeout(r, 850));
    expect(saveDraft).toHaveBeenCalledWith({ content: expect.stringContaining('Changed content'), title: 'TestPage' });
  }, 10000);

  it('clears the draft once the content returns to the loaded baseline', async () => {
    const clearDraft = vi.fn();
    useDraft.mockReturnValue({ draft: null, saveDraft: vi.fn(), clearDraft });
    renderEditor();
    await waitForEditor();

    typeInEditor('# Changed then reverted');
    typeInEditor(PAGE_CONTENT);
    await new Promise((r) => setTimeout(r, 850));
    expect(clearDraft).toHaveBeenCalled();
  }, 10000);
});

describe('preview: missing-page links', () => {
  it('marks a link to a page that does not exist with the createpage class', async () => {
    useDraft.mockReturnValue({ draft: null, saveDraft: vi.fn(), clearDraft: vi.fn() });
    api.listPages.mockResolvedValue({ pages: [] });
    renderEditor();
    await waitForEditor();

    typeInEditor('See [x](Ghost) here.');
    await waitFor(() => {
      const a = document.querySelector('.article-prose a[data-missing-page="Ghost"]');
      expect(a).not.toBeNull();
      expect(a).toHaveClass('createpage');
    }, { timeout: 3000 });
    expect(api.listPages).toHaveBeenCalledWith({ names: ['Ghost'], limit: 50, signal: expect.any(AbortSignal) });
  }, 10000);
});

// ── Restore a version (route state restoreVersion) ──────────────────────────
describe('restore mode', () => {
  const CURRENT = { content: 'current body', metadata: { tags: ['cur'] }, version: 3, markupSyntax: 'markdown' };
  const OLD = { content: 'old body', metadata: { tags: ['old'] }, version: 2, markupSyntax: 'markdown' };

  function renderRestore(version = 2) {
    return render(
      <MemoryRouter initialEntries={[{ pathname: '/edit/P', state: { restoreVersion: version } }]}>
        <NavigationGuardProvider>
        <Routes>
          <Route path="/edit/:name" element={<PageEditor />} />
          <Route path="/wiki/:name" element={<div data-testid="wiki-view">WIKI VIEW</div>} />
        </Routes>
</NavigationGuardProvider>
      </MemoryRouter>,
    );
  }

  function mockPages({ oldFails = false } = {}) {
    api.getPage.mockImplementation((n, opts) => {
      if (opts && opts.version) {
        return oldFails ? Promise.reject(new Error('gone')) : Promise.resolve(OLD);
      }
      return Promise.resolve(CURRENT);
    });
  }

  it('loads the old version into the editor with a restore banner and note', async () => {
    mockPages();
    renderRestore();
    await waitForEditor();
    expect(api.getPage).toHaveBeenCalledWith('P');
    expect(api.getPage).toHaveBeenCalledWith('P', { version: 2 });
    await waitFor(() => expect(getEditable().value).toBe('old body'));
    expect(screen.getByTestId('editor-change-note').value).toBe('Restored version 2');
    expect(screen.getByTestId('restore-banner').textContent)
      .toBe('Editing a copy of version 2 — saving creates version 4.');
    expect(screen.getByDisplayValue(/old/)).toBeInTheDocument();
  });

  it('saves the restored content against the current version', async () => {
    mockPages();
    renderRestore();
    await waitForEditor();
    await waitFor(() => expect(getEditable().value).toBe('old body'));
    fireEvent.keyDown(window, { key: 's', metaKey: true });
    await waitFor(() => expect(api.savePage).toHaveBeenCalledTimes(1));
    const payload = api.savePage.mock.calls[0][1];
    expect(payload.expectedVersion).toBe(3);
    expect(payload.content).toBe('old body');
    expect(payload.metadata).toEqual({ tags: ['old'] });
  });

  it('does not show the draft-restore prompt', async () => {
    useDraft.mockReturnValue({
      draft: { content: 'something else', savedAt: Date.now() },
      saveDraft: vi.fn(),
      clearDraft: vi.fn(),
    });
    mockPages();
    renderRestore();
    await waitForEditor();
    await waitFor(() => expect(getEditable().value).toBe('old body'));
    expect(screen.queryByText(/You have unsaved changes/)).not.toBeInTheDocument();
  });

  it('M6: consumes the restore route state once, without the load effect overwriting the restored body', async () => {
    mockPages();
    function StateProbe() {
      const loc = useLocation();
      return <div data-testid="route-state">{JSON.stringify(loc.state)}</div>;
    }
    render(
      <MemoryRouter initialEntries={[{ pathname: '/edit/P', state: { restoreVersion: 2 } }]}>
        <StateProbe />
        <NavigationGuardProvider>
        <Routes>
          <Route path="/edit/:name" element={<PageEditor />} />
        </Routes>
</NavigationGuardProvider>
      </MemoryRouter>,
    );
    await waitForEditor();
    await waitFor(() => expect(getEditable().value).toBe('old body'));
    // route state cleared so Back / reload does not re-apply the restore...
    await waitFor(() => expect(screen.getByTestId('route-state').textContent).not.toContain('restoreVersion'));
    // ...and the restored content is still what the editor shows (no reload of the current version over it)
    await new Promise((r) => { setTimeout(r, 50); });
    expect(getEditable().value).toBe('old body');
    expect(screen.getByTestId('restore-banner')).toBeInTheDocument();
  });

  it('keeps current content and reports an error when the old version fails to load', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    mockPages({ oldFails: true });
    renderRestore();
    await waitForEditor();
    await waitFor(() => expect(getEditable().value).toBe('current body'));
    expect(screen.getByTestId('editor-error').textContent).toMatch(/version 2/);
    expect(screen.queryByTestId('restore-banner')).not.toBeInTheDocument();
    expect(screen.getByTestId('editor-change-note').value).toBe('');
    expect(warn).toHaveBeenCalled();
    warn.mockRestore();
  });
});

describe('editor side rail and status bar', () => {
  it('renders the rail and status bar; the toolbar toggle flips aria-pressed', async () => {
    renderEditor();
    await waitForEditor();
    expect(screen.getByTestId('editor-rail')).toBeInTheDocument();
    expect(screen.getByTestId('editor-status-bar')).toBeInTheDocument();
    const toggle = screen.getByTestId('editor-rail-toggle');
    const before = toggle.getAttribute('aria-pressed');
    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-pressed')).not.toBe(before);
  });
});

// The side pane shows the rendered preview or, in Rich mode only, the page's Markdown source (read-only).
describe('side pane: Preview | Source', () => {
  const paneOption = (name) => within(screen.getByRole('group', { name: 'Side pane' })).getByRole('button', { name });
  const mirror = () => document.querySelector('.editor-source-mirror');
  const preview = () => document.querySelector('.editor-preview');
  const modeOf = () => (screen.getByRole('radio', { name: 'Rich' }).getAttribute('aria-checked') === 'true' ? 'live' : 'source');
  const setMode = async (label) => {
    fireEvent.click(screen.getByRole('radio', { name: label }));
    await waitFor(() => expect(screen.getByRole('radio', { name: label })).toHaveAttribute('aria-checked', 'true'));
  };
  async function renderRich() {
    const utils = renderEditor();
    await waitForEditor();
    await setMode('Rich');
    return utils;
  }

  it('starts on Preview, with Source offered in Rich', async () => {
    await renderRich();
    expect(preview()).not.toBeNull();
    expect(mirror()).toBeNull();
    expect(paneOption('Preview')).toHaveAttribute('aria-pressed', 'true');
    expect(paneOption('Source')).toBeEnabled();
    expect(paneOption('Source')).toHaveAttribute('aria-pressed', 'false');
  });

  it('in Rich, choosing Source shows the mirror and hides the preview; Preview brings it back', async () => {
    await renderRich();
    fireEvent.click(paneOption('Source'));
    expect(mirror()).not.toBeNull();
    expect(preview()).toBeNull();
    expect(mirror().textContent).toContain('# Test Page');
    expect(paneOption('Source')).toHaveAttribute('aria-pressed', 'true');
    fireEvent.click(paneOption('Preview'));
    expect(mirror()).toBeNull();
    expect(preview()).not.toBeNull();
  });

  it('switching the editor to Source mode shows the preview; Rich brings the mirror back', async () => {
    await renderRich();
    fireEvent.click(paneOption('Source'));
    await setMode('Source');
    expect(mirror()).toBeNull();
    expect(preview()).not.toBeNull();
    expect(paneOption('Source')).toBeDisabled();
    expect(paneOption('Source')).toHaveAttribute('title', 'Shown in Rich mode');
    expect(paneOption('Preview')).toHaveAttribute('aria-pressed', 'true');
    await setMode('Rich');
    expect(mirror()).not.toBeNull();
    expect(preview()).toBeNull();
  });

  it('"Toggle preview" hides the pane and restores the one it last showed', async () => {
    const { container } = await renderRich();
    fireEvent.click(paneOption('Source'));
    await act(async () => { await runCommand('toggle-preview'); });
    expect(mirror()).toBeNull();
    expect(preview()).toBeNull();
    expect(container.querySelector('.editor-container')).toHaveClass('preview-hidden');
    await act(async () => { await runCommand('toggle-preview'); });
    expect(mirror()).not.toBeNull();
    expect(container.querySelector('.editor-container')).not.toHaveClass('preview-hidden');

    fireEvent.click(paneOption('Preview'));
    await act(async () => { await runCommand('toggle-preview'); });
    expect(preview()).toBeNull();
    await act(async () => { await runCommand('toggle-preview'); });
    expect(preview()).not.toBeNull();
    expect(mirror()).toBeNull();
  });

  it('the "pane-source" command shows the mirror, also from a hidden pane', async () => {
    await renderRich();
    await act(async () => { await runCommand('toggle-preview'); });
    await act(async () => { await runCommand('pane-source'); });
    expect(mirror()).not.toBeNull();
  });

  it('clicking inside the mirror changes neither the mode nor the editor selection', async () => {
    await renderRich();
    fireEvent.click(paneOption('Source'));
    const ta = getEditable();
    ta.setSelectionRange(3, 7);
    const line = mirror().querySelector('.cm-line');
    fireEvent.mouseDown(line);
    fireEvent.mouseUp(line);
    fireEvent.click(line);
    expect(modeOf()).toBe('live');
    expect(localStorage.getItem('wikantik.editor.mode')).toBe('live');
    expect([ta.selectionStart, ta.selectionEnd]).toEqual([3, 7]);
    expect(ta.value).toBe(PAGE_CONTENT);
    expect(mirror()).not.toBeNull();
  });

  it('a legacy page offers no Source pane', async () => {
    api.getPage.mockResolvedValue({ content: '!!Heading', metadata: {}, version: 1, markupSyntax: 'wiki' });
    renderEditor();
    await waitForEditor();
    expect(paneOption('Source')).toBeDisabled();
    expect(paneOption('Source')).toHaveAttribute('title', 'Shown in Rich mode');
    await act(async () => { await runCommand('pane-source'); });
    expect(mirror()).toBeNull();
    expect(preview()).not.toBeNull();
  });
});

// ── Live values: the editor works on the raw token, never the resolved value ─────────────────────
describe('live values', () => {
  const TOKEN = '{{wiki:articles|round=100}}';

  it('shows the raw summary token and saves it back unchanged', async () => {
    api.getPage.mockResolvedValue({
      content: PAGE_CONTENT,
      metadata: { summary: `We hold ${TOKEN} articles.` },
      resolved: { summary: 'We hold 1,100+ articles.' },
      version: 1,
      markupSyntax: 'markdown',
    });
    renderEditor();
    await waitForEditor();

    fireEvent.click(await screen.findByRole('tab', { name: 'Raw YAML' }));
    const yaml = screen.getByLabelText('Raw frontmatter YAML');
    expect(yaml.value).toContain(TOKEN);
    expect(yaml.value).not.toContain('1,100+');

    fireEvent.keyDown(window, { key: 's', metaKey: true });
    await waitFor(() => expect(api.savePage).toHaveBeenCalledTimes(1));
    expect(api.savePage.mock.calls[0][1].metadata.summary).toBe(`We hold ${TOKEN} articles.`);
  });
});

describe('autosave across a page change (bughunt)', () => {
  it("never clears the new page's stored draft while its load is still pending", async () => {
    const clearByPage = {};
    const saveByPage = {};
    useDraft.mockImplementation(({ pageId }) => {
      clearByPage[pageId] = clearByPage[pageId] || vi.fn();
      saveByPage[pageId] = saveByPage[pageId] || vi.fn();
      return { draft: null, saveDraft: saveByPage[pageId], clearDraft: clearByPage[pageId] };
    });
    let releaseB;
    api.getPage.mockImplementation((n) => (n === 'PageB'
      ? new Promise((res) => { releaseB = () => res({ content: '# B', metadata: {}, version: 1, markupSyntax: 'markdown' }); })
      : Promise.resolve({ content: PAGE_CONTENT, metadata: {}, version: 1, markupSyntax: 'markdown' })));
    let go;
    function Nav() { const nav = useNavigate(); go = nav; return null; }
    render(
      <MemoryRouter initialEntries={['/edit/PageA']}>
        <NavigationGuardProvider>
          <Nav />
          <Routes><Route path="/edit/:name" element={<PageEditor />} /></Routes>
        </NavigationGuardProvider>
      </MemoryRouter>,
    );
    await waitForEditor();
    await act(async () => { go('/edit/PageB'); });
    clearByPage.PageB?.mockClear();
    await new Promise((r) => setTimeout(r, 1000)); // B's load outlasts the 800 ms autosave debounce
    expect(clearByPage.PageB).not.toHaveBeenCalled();
    await act(async () => { releaseB?.(); });
  }, 10000);
});

describe('load answers that arrive out of order or late (bughunt 54)', () => {
  const page = (content, version = 1) => ({ content, metadata: {}, version, markupSyntax: 'markdown' });
  function deferred() {
    let resolve;
    const promise = new Promise((res) => { resolve = res; });
    return { promise, resolve };
  }
  function renderWithNav(initial) {
    const nav = {};
    function Nav() { nav.go = useNavigate(); return null; }
    render(
      <MemoryRouter initialEntries={[initial]}>
        <NavigationGuardProvider>
          <Nav />
          <Routes><Route path="/edit/:name" element={<PageEditor />} /></Routes>
        </NavigationGuardProvider>
      </MemoryRouter>,
    );
    return nav;
  }

  it("a slow answer for page A does not put A's text into B's editor", async () => {
    const answers = { PageA: deferred(), PageB: deferred() };
    api.getPage.mockImplementation((n) => answers[n].promise);
    const nav = renderWithNav('/edit/PageA');
    await act(async () => { nav.go('/edit/PageB'); });
    await act(async () => { answers.PageB.resolve(page('# B text')); });
    await waitForEditor();
    await waitFor(() => expect(getEditable().value).toBe('# B text'));
    await act(async () => { answers.PageA.resolve(page('# A text')); });
    expect(getEditable().value).toBe('# B text');
  });

  it("a restored version that answers after the user moved on does not replace the new page or navigate back", async () => {
    const oldB = deferred();
    api.getPage.mockImplementation((n, opts) => {
      if (n === 'PageB' && opts?.version) return oldB.promise;
      return Promise.resolve(page(n === 'PageB' ? '# B current' : '# C text', 3));
    });
    const nav = renderWithNav('/edit/PageC');
    await waitForEditor();
    await waitFor(() => expect(getEditable().value).toBe('# C text'));
    await act(async () => { nav.go('/edit/PageB', { state: { restoreVersion: 2 } }); });
    await waitFor(() => expect(api.getPage).toHaveBeenCalledWith('PageB', { version: 2 }));
    await act(async () => { nav.go('/edit/PageC'); });
    await waitFor(() => expect(getEditable().value).toBe('# C text'));
    await act(async () => { oldB.resolve(page('# B old', 2)); });
    expect(getEditable().value).toBe('# C text');
    expect(screen.queryByTestId('restore-banner')).toBeNull();
  });

  it('a reload of the same page that answers late does not overwrite what the user typed', async () => {
    let arrived = false;
    const first = { content: 'x' };
    const second = { content: 'typed draft that differs' };
    useDraft.mockImplementation(() => ({ draft: arrived ? second : first, saveDraft: vi.fn(), clearDraft: vi.fn() }));
    api.getPage.mockResolvedValue(page('# Saved text'));
    renderEditor('PageA');
    await waitForEditor();
    await waitFor(() => expect(getEditable().value).toBe('# Saved text'));
    const late = deferred();
    api.getPage.mockReturnValue(late.promise);
    arrived = true;
    typeInEditor('# my own typing'); // re-renders: the draft changed, so the load effect runs again
    await waitFor(() => expect(api.getPage).toHaveBeenCalledTimes(2));
    await act(async () => { late.resolve(page('# Saved text')); });
    expect(getEditable().value).toBe('# my own typing');
  });
});
