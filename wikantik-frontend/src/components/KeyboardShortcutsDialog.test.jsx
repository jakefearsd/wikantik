import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, act, within } from '@testing-library/react';
import KeyboardShortcutsDialog from './KeyboardShortcutsDialog';
import { registerCommands, __resetRegistryForTest } from '../commands/registry';
import { buildEditorCommands } from '../utils/editorCommands';
import { formatKeys } from '../utils/keyHints';

const deps = () => Object.fromEntries(['format', 'save', 'pickImage', 'togglePreview', 'toggleRail', 'foldAll', 'unfoldAll',
  'toggleLivePreview', 'pastePlain', 'copyBlockLink', 'pickAccessRule', 'pickVideo', 'showSourcePane', 'find', 'replace', 'showShortcuts']
  .map((k) => [k, vi.fn()]));

describe('KeyboardShortcutsDialog', () => {
  beforeEach(() => __resetRegistryForTest());
  afterEach(() => __resetRegistryForTest());

  it('lists every registered command that has keys, formatted, and omits those without', () => {
    const cmds = buildEditorCommands(deps());
    registerCommands(cmds);
    render(<KeyboardShortcutsDialog isOpen onClose={vi.fn()} />);
    const dialog = screen.getByRole('dialog');
    const withKeys = cmds.filter((c) => c.keys);
    expect(withKeys.length).toBeGreaterThan(8);
    for (const c of withKeys) {
      const row = within(dialog).getByText(c.title, { selector: '.shortcut-title' }).closest('.shortcut-row');
      expect(row.textContent).toContain(formatKeys(c.keys));
    }
    const noKeys = cmds.find((c) => !c.keys);
    expect(within(dialog).queryByText(noKeys.title, { selector: '.shortcut-title' })).toBeNull();
  });

  it('shows a command registered later', () => {
    render(<KeyboardShortcutsDialog isOpen onClose={vi.fn()} />);
    expect(screen.queryByText('Brand new')).toBeNull();
    act(() => { registerCommands([{ id: 'x', title: 'Brand new', section: 'Editor', keys: 'Mod-Alt-Q', run: vi.fn() }]); });
    expect(screen.getByText('Brand new')).toBeTruthy();
  });

  it('renders nothing when closed', () => {
    registerCommands(buildEditorCommands(deps()));
    render(<KeyboardShortcutsDialog isOpen={false} onClose={vi.fn()} />);
    expect(screen.queryByRole('dialog')).toBeNull();
  });
});

describe('Keyboard shortcuts palette command', () => {
  it('is registered, has no keys of its own (Mod-/ is Toggle comment), and opens the dialog', () => {
    const d = deps();
    const cmd = buildEditorCommands(d).find((c) => c.id === 'keyboard-shortcuts');
    expect(cmd).toMatchObject({ title: 'Keyboard shortcuts' });
    expect(cmd.keys).toBeUndefined();
    cmd.run();
    expect(d.showShortcuts).toHaveBeenCalledTimes(1);
  });
});
