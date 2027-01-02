import { useState } from 'react';
import { displayNameChanged, displayNameError, isDisplayNameRejection } from '../../utils/displayName';

// Derives the form's field values from a user record (edit mode) or the blank
// defaults (create mode). Shared by the initial-mount lazy initializer and the
// render-time prop-change adjustment below, so both paths agree.
function buildForm(user) {
  return user
    ? { loginName: user.loginName, fullName: user.fullName || '', email: user.email || '', bio: user.bio || '', password: '' }
    : { loginName: '', fullName: '', email: '', bio: '', password: '' };
}

/**
 * The state, the checks and the saving of the account form, for both looks of it. `onSave(form)` must reject on failure;
 * on success the form calls `onClose`.
 */
export function useUserForm({ user, isOpen, onClose, onSave }) {
  const isEdit = !!user;
  const [form, setForm] = useState(() => buildForm(user));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(null);
  // The server's 400/409 message for the display name, and whether the field has been left once.
  const [nameError, setNameError] = useState(null);
  const [nameTouched, setNameTouched] = useState(false);

  const [prevUser, setPrevUser] = useState(user);
  const [prevIsOpen, setPrevIsOpen] = useState(isOpen);
  if (user !== prevUser || isOpen !== prevIsOpen) {
    setPrevUser(user);
    setPrevIsOpen(isOpen);
    setForm(buildForm(user));
    setError(null);
    setNameError(null);
    setNameTouched(false);
  }

  // A new account must have a valid display name. For an existing account the server re-checks it
  // only when it changes, so a legacy name that breaks the rules does not block other edits.
  const nameChanged = !isEdit || displayNameChanged(user.fullName, form.fullName);
  const clientNameError = nameChanged ? displayNameError(form.fullName) : null;
  const shownNameError = nameError || (nameTouched ? clientNameError : null);

  const handleSubmit = async (e) => {
    e.preventDefault();
    setError(null);
    setNameError(null);
    if (clientNameError) {
      setNameTouched(true);
      return;
    }
    setSaving(true);
    try {
      await onSave({ ...form, fullName: form.fullName.trim() });
      onClose();
    } catch (err) {
      if (err.status === 403) {
        setError('Session expired or not authorized. Please refresh the page and log in again.');
      } else if (isDisplayNameRejection(err, isEdit && nameChanged && !form.password)) {
        setNameError(err.message || 'That display name is not allowed');
      } else {
        setError(err.message || 'Failed to save user');
      }
    } finally {
      setSaving(false);
    }
  };

  const set = (key) => (e) => setForm(f => ({ ...f, [key]: e.target.value }));
  const setName = (e) => { set('fullName')(e); setNameError(null); };

  return { isEdit, form, saving, error, shownNameError, setNameTouched, handleSubmit, set, setName };
}
