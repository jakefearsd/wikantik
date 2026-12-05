/** Find and Replace on the REAL CodeMirror: the search panel opens from the editor handle and replace-all is one undo step. */
import { describe, it, expect, vi } from 'vitest';
import { render, act } from '@testing-library/react';
import { createRef } from 'react';
import { EditorView, runScopeHandlers } from '@codemirror/view';
import { undo } from '@codemirror/commands';
import { SearchQuery, setSearchQuery, replaceAll, searchPanelOpen } from '@codemirror/search';
import CodeEditor from './CodeEditor';
import { buildEditorCommands } from '../utils/editorCommands';

function mount(value) {
  const ref = createRef();
  const utils = render(<CodeEditor ref={ref} value={value} onChange={vi.fn()} />);
  const view = EditorView.findFromDOM(utils.container.querySelector('.cm-editor'));
  return { ref, view, ...utils };
}

describe('Find and Replace in the real editor', () => {
  it('Mod-F already opens the search panel (basicSetup binds searchKeymap)', () => {
    const { view } = mount('one two');
    view.focus();
    const ev = new KeyboardEvent('keydown', { key: 'f', ctrlKey: true, bubbles: true, cancelable: true });
    act(() => { runScopeHandlers(view, ev, 'editor'); });
    expect(searchPanelOpen(view.state)).toBe(true);
  });

  it('openSearch(false) opens the Find panel and openSearch(true) focuses the replace field', () => {
    const { ref, view, container } = mount('one two');
    act(() => { expect(ref.current.openSearch(false)).toBe(true); });
    expect(searchPanelOpen(view.state)).toBe(true);
    expect(container.querySelector('.cm-search input[name=search]')).not.toBeNull();
    act(() => { ref.current.openSearch(true); });
    expect(document.activeElement?.getAttribute('name')).toBe('replace');
  });

  it('the Find and Replace commands call the injected openers and carry key hints', () => {
    const find = vi.fn(); const replace = vi.fn();
    const cmds = buildEditorCommands({ format: vi.fn(), find, replace });
    const f = cmds.find((c) => c.id === 'editor-find');
    const r = cmds.find((c) => c.id === 'editor-replace');
    expect(f).toMatchObject({ title: 'Find', keys: 'Mod-F' });
    expect(r).toMatchObject({ title: 'Replace' });
    f.run(); r.run();
    expect(find).toHaveBeenCalledTimes(1);
    expect(replace).toHaveBeenCalledTimes(1);
  });

  it('replace-all edits the document and is one undo step', () => {
    const { ref, view } = mount('cat dog cat bird cat');
    act(() => { ref.current.openSearch(true); });
    act(() => { view.dispatch({ effects: setSearchQuery.of(new SearchQuery({ search: 'cat', replace: 'fox' })) }); });
    act(() => { replaceAll(view); });
    expect(view.state.doc.toString()).toBe('fox dog fox bird fox');
    act(() => { undo(view); });
    expect(view.state.doc.toString()).toBe('cat dog cat bird cat');
  });
});
