import { useState } from 'react';
import useAsyncAction from '../../hooks/useAsyncAction';

const UNSET = Symbol('unset');

const ACTION_OPTIONS = {
  page: ['view', 'comment', 'edit', 'modify', 'upload', 'rename', 'delete'],
  wiki: ['createPages', 'createGroups', 'editPreferences', 'editProfile', 'login', 'export'],
  group: ['view', 'edit'],
};

const BUILT_IN_ROLES = ['Anonymous', 'Asserted', 'Authenticated', 'Admin', 'AllGroup'];

export default function PolicyGrantFormModal({ grant, isOpen, onClose, onSave }) {
  const isEdit = !!grant;
  const [form, setForm] = useState({
    principalType: 'role',
    principalName: '',
    permissionType: 'page',
    target: '*',
    selectedActions: [],
    allPermission: false,
  });
  const { run: save, busy: saving, error, setError } = useAsyncAction(onSave, {
    fallbackMessage: 'Failed to save policy grant',
    onSuccess: () => onClose(),
  });

  // Reset the form whenever the modal opens or is pointed at another grant. Done during
  // render (compare against the previous props) rather than in an effect, so the first
  // paint after opening already shows the right values. An existing grant whose actions
  // include '*' (or whose permissionType is 'all') loads as the AllPermission checkbox.
  const [prevGrant, setPrevGrant] = useState(UNSET);
  const [prevIsOpen, setPrevIsOpen] = useState(UNSET);
  if (grant !== prevGrant || isOpen !== prevIsOpen) {
    setPrevGrant(grant);
    setPrevIsOpen(isOpen);
    if (grant) {
      const actions = (grant.actions || '').split(',').map(a => a.trim()).filter(Boolean);
      const isAll = actions.includes('*') || grant.permissionType === 'all';
      setForm({
        principalType: grant.principalType || 'role',
        principalName: grant.principalName || '',
        permissionType: isAll ? 'page' : (grant.permissionType || 'page'),
        target: grant.target || '*',
        selectedActions: isAll ? [] : actions,
        allPermission: isAll,
      });
    } else {
      setForm({
        principalType: 'role',
        principalName: '',
        permissionType: 'page',
        target: '*',
        selectedActions: [],
        allPermission: false,
      });
    }
    setError(null);
  }

  if (!isOpen) return null;

  const set = (key) => (e) => setForm(f => ({ ...f, [key]: e.target.value }));

  const handlePermissionTypeChange = (e) => {
    setForm(f => ({ ...f, permissionType: e.target.value, selectedActions: [] }));
  };

  const handleActionToggle = (action) => {
    setForm(f => {
      const selected = f.selectedActions.includes(action)
        ? f.selectedActions.filter(a => a !== action)
        : [...f.selectedActions, action];
      return { ...f, selectedActions: selected };
    });
  };

  const handleAllPermissionToggle = () => {
    setForm(f => ({
      ...f,
      allPermission: !f.allPermission,
      selectedActions: [],
    }));
  };

  const handleSubmit = (e) => {
    e.preventDefault();
    const data = {
      principalType: form.principalType,
      principalName: form.principalName,
      permissionType: form.allPermission ? 'all' : form.permissionType,
      target: form.allPermission ? '*' : form.target,
      actions: form.allPermission ? '*' : form.selectedActions.join(','),
    };
    return save(data, isEdit ? grant.id : undefined);
  };

  const availableActions = ACTION_OPTIONS[form.permissionType] || [];

  return (
    <div className="modal-overlay" onClick={onClose}>
      <div className="modal-content admin-modal" onClick={(e) => e.stopPropagation()}>
        <h2 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-lg)' }}>
          {isEdit ? 'Edit Policy Grant' : 'Create Policy Grant'}
        </h2>

        {error && <div className="error-banner">{error}</div>}

        <form onSubmit={handleSubmit}>
          <div className="form-field">
            <label>Principal Type</label>
            <select value={form.principalType} onChange={set('principalType')}>
              <option value="role">Role</option>
              <option value="user">User</option>
              <option value="group">Group</option>
            </select>
          </div>

          <div className="form-field">
            <label>Principal Name</label>
            <input
              type="text"
              value={form.principalName}
              onChange={set('principalName')}
              required
              autoFocus
              list={form.principalType === 'role' ? 'built-in-roles' : undefined}
            />
            {form.principalType === 'role' && (
              <datalist id="built-in-roles">
                {BUILT_IN_ROLES.map(r => (
                  <option key={r} value={r} />
                ))}
              </datalist>
            )}
            {form.principalType === 'user' && (
              <p className="form-hint">
                Enter the user&apos;s login name. Full names and wiki names do not match user grants.
              </p>
            )}
          </div>

          <label style={{
            display: 'flex',
            alignItems: 'center',
            gap: 'var(--space-sm, 8px)',
            padding: 'var(--space-sm, 8px) var(--space-md, 12px)',
            background: form.allPermission ? 'var(--color-warning-bg, #fce4b8)' : 'var(--bg-sidebar)',
            borderRadius: 'var(--radius-md)',
            cursor: 'pointer',
            fontWeight: form.allPermission ? 600 : 400,
            fontSize: '0.9rem',
            marginBottom: 'var(--space-md, 12px)',
            border: '1px solid var(--border)',
          }}>
            <input
              type="checkbox"
              checked={form.allPermission}
              onChange={handleAllPermissionToggle}
              style={{ width: '16px', height: '16px' }}
            />
            Grant AllPermission (full admin access)
          </label>

          {!form.allPermission && (
            <>
              <div className="form-field">
                <label>Permission Type</label>
                <select value={form.permissionType} onChange={handlePermissionTypeChange}>
                  <option value="page">Page</option>
                  <option value="wiki">Wiki</option>
                  <option value="group">Group</option>
                </select>
              </div>

              <div className="form-field">
                <label>Target</label>
                <input
                  type="text"
                  value={form.target}
                  onChange={set('target')}
                  placeholder="* (all pages)"
                />
              </div>

              <div className="form-field">
                <label>Actions</label>
                <div style={{ display: 'flex', flexWrap: 'wrap', gap: 'var(--space-sm)' }}>
                  {availableActions.map(action => (
                    <label key={action} style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-xs)' }}>
                      <input
                        type="checkbox"
                        checked={form.selectedActions.includes(action)}
                        onChange={() => handleActionToggle(action)}
                      />
                      {action}
                    </label>
                  ))}
                </div>
              </div>
            </>
          )}

          <div className="modal-actions">
            <button type="button" className="btn btn-ghost" onClick={onClose}>Cancel</button>
            <button type="submit" className="btn btn-primary" disabled={saving}>
              {saving ? 'Saving…' : isEdit ? 'Save Changes' : 'Create Grant'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
