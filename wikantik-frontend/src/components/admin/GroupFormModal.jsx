import { useState } from 'react';
import useAsyncAction from '../../hooks/useAsyncAction';

const UNSET = Symbol('unset');

export default function GroupFormModal({ group, isOpen, onClose, onSave }) {
  const isEdit = !!group;
  const [form, setForm] = useState({ name: '', members: [] });
  const [newMember, setNewMember] = useState('');
  const { run: save, busy: saving, error, setError } = useAsyncAction(onSave, {
    fallbackMessage: 'Failed to save group',
    onSuccess: () => onClose(),
  });

  // Reset the form whenever the modal opens or is pointed at another group. Done during
  // render (compare against the previous props) rather than in an effect, so the first
  // paint after opening already shows the right values.
  const [prevGroup, setPrevGroup] = useState(UNSET);
  const [prevIsOpen, setPrevIsOpen] = useState(UNSET);
  if (group !== prevGroup || isOpen !== prevIsOpen) {
    setPrevGroup(group);
    setPrevIsOpen(isOpen);
    if (group) {
      setForm({ name: group.name, members: [...(group.members || [])] });
    } else {
      setForm({ name: '', members: [] });
    }
    setNewMember('');
    setError(null);
  }

  if (!isOpen) return null;

  const handleAddMember = () => {
    const trimmed = newMember.trim();
    if (!trimmed) return;
    if (form.members.includes(trimmed)) {
      setError(`"${trimmed}" is already a member`);
      return;
    }
    setForm(f => ({ ...f, members: [...f.members, trimmed] }));
    setNewMember('');
    setError(null);
  };

  const handleRemoveMember = (member) => {
    setForm(f => ({ ...f, members: f.members.filter(m => m !== member) }));
  };

  const handleMemberKeyDown = (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      handleAddMember();
    }
  };

  const handleSubmit = (e) => {
    e.preventDefault();
    return save({ name: form.name, members: form.members });
  };

  return (
    <div className="modal-overlay" onClick={onClose}>
      <div className="modal-content admin-modal" onClick={(e) => e.stopPropagation()}>
        <h2 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-lg)' }}>
          {isEdit ? 'Edit Group' : 'Create Group'}
        </h2>

        {error && <div className="error-banner">{error}</div>}

        <form onSubmit={handleSubmit}>
          <div className="form-field">
            <label>Group Name</label>
            <input
              type="text"
              value={form.name}
              onChange={(e) => setForm(f => ({ ...f, name: e.target.value }))}
              disabled={isEdit}
              required
              autoFocus={!isEdit}
            />
          </div>

          <div className="form-field">
            <label>Members</label>
            {form.members.length > 0 ? (
              <ul style={{ listStyle: 'none', padding: 0, margin: '0 0 var(--space-sm) 0' }}>
                {form.members.map(member => (
                  <li key={member} style={{
                    display: 'flex', alignItems: 'center', justifyContent: 'space-between',
                    padding: 'var(--space-xs) var(--space-sm)',
                    borderBottom: '1px solid var(--border)'
                  }}>
                    <span>{member}</span>
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm btn-danger"
                      onClick={() => handleRemoveMember(member)}
                    >
                      Remove
                    </button>
                  </li>
                ))}
              </ul>
            ) : (
              <p style={{ color: 'var(--text-secondary)', margin: '0 0 var(--space-sm) 0' }}>
                No members yet
              </p>
            )}
            <div style={{ display: 'flex', gap: 'var(--space-sm)' }}>
              <input
                type="text"
                value={newMember}
                onChange={(e) => setNewMember(e.target.value)}
                onKeyDown={handleMemberKeyDown}
                placeholder="Enter member name…"
                style={{ flex: 1 }}
              />
              <button type="button" className="btn btn-ghost btn-sm" onClick={handleAddMember}>
                Add
              </button>
            </div>
            <p className="form-hint">
              Enter each member&apos;s login name. Full names and wiki names are not accepted.
            </p>
          </div>

          <div className="modal-actions">
            <button type="button" className="btn btn-ghost" onClick={onClose}>Cancel</button>
            <button type="submit" className="btn btn-primary" disabled={saving}>
              {saving ? 'Saving…' : isEdit ? 'Save Changes' : 'Create Group'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
