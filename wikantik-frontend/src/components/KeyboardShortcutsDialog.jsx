import { useMemo } from 'react';
import Modal from './ui/Modal';
import { useCommands } from '../commands/useCommands';
import { formatKeys } from '../utils/keyHints';

/**
 * Cheat sheet of every registered command that has keys, grouped by section. It reads the command registry (the
 * editor's `editorCommands.js` entries and the global ones), so a new command with `keys` appears with no change here.
 */
export default function KeyboardShortcutsDialog({ isOpen, onClose }) {
  const commands = useCommands();
  const groups = useMemo(() => {
    const bySection = new Map();
    commands.filter((c) => c.keys).forEach((c) => {
      const section = c.section || 'Other';
      if (!bySection.has(section)) bySection.set(section, []);
      bySection.get(section).push(c);
    });
    return [...bySection.entries()];
  }, [commands]);
  return (
    <Modal isOpen={isOpen} onClose={onClose} labelledBy="shortcuts-title" testId="keyboard-shortcuts" className="admin-modal shortcuts-dialog">
      <h3 id="shortcuts-title" className="shortcuts-title-heading">Keyboard shortcuts</h3>
      {groups.map(([section, list]) => (
        <section key={section} className="shortcut-group">
          <h4 className="shortcut-section">{section}</h4>
          <ul className="shortcut-list">
            {list.map((c) => (
              <li key={c.id} className="shortcut-row">
                <span className="shortcut-title">{c.title}</span>
                <kbd className="shortcut-keys">{formatKeys(c.keys)}</kbd>
              </li>
            ))}
          </ul>
        </section>
      ))}
      <button type="button" className="btn" onClick={onClose}>Close</button>
    </Modal>
  );
}
