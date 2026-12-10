import { useState, useEffect } from 'react';
import { useAuth } from '../hooks/useAuth';
import { useDeleteAccount, useProfile, useUpdateProfile } from '../queries/profile';
import { useNavigate } from 'react-router-dom';
import MyApiKeys from './MyApiKeys';
import { displayNameChanged, displayNameError, isDisplayNameRejection } from '../utils/displayName';
import { readStoredEditorMode, rememberEditorMode } from '../hooks/useEditorMode';
import { HOME_PATH } from '../utils/homePage';
import { isStaffDevice, setCountMyVisits } from '../analytics/umami';


export default function UserPreferencesPage() {
  const { user, logout, refresh } = useAuth();
  const navigate = useNavigate();

  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('');
  const [bio, setBio] = useState('');
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');

  const [saving, setSaving] = useState(false);
  const [editorMode, setEditorMode] = useState('live');
  const [savingEditorMode, setSavingEditorMode] = useState(false);
  const [countMe, setCountMe] = useState(() => !isStaffDevice());
  const [message, setMessage] = useState(null);
  const [error, setError] = useState(null);
  // Display name feedback: the server's 400/409 message, and whether the field has been left once
  // (so client-side rules are not shown while the user is still typing the first character).
  const [nameError, setNameError] = useState(null);
  const [nameTouched, setNameTouched] = useState(false);

  // Delete account state
  const [showDeleteSection, setShowDeleteSection] = useState(false);
  const [confirmName, setConfirmName] = useState('');
  const [deleting, setDeleting] = useState(false);
  const [deleteError, setDeleteError] = useState(null);

  // An unauthenticated session is sent home before any profile request is made.
  const authenticated = user?.authenticated === true;
  useEffect(() => {
    if (user && !user.authenticated) navigate(HOME_PATH);
  }, [user, navigate]);

  const profileQuery = useProfile({ enabled: authenticated });
  const updateProfile = useUpdateProfile();
  const deleteAccount = useDeleteAccount();
  const profile = profileQuery.data ?? null;

  // The form takes the profile once, when a fetch has landed (a profile cached from earlier is not enough: the
  // page still shows its loading text until the fresh answer arrives). Later cache writes, such as a save's
  // response, never overwrite what is being typed.
  const [hydrated, setHydrated] = useState(false);
  if (!hydrated && authenticated && !profileQuery.isFetching && (profileQuery.data || profileQuery.error)) {
    setHydrated(true);
    const data = profileQuery.data;
    if (data) {
      setFullName(data.fullName || '');
      setEmail(data.email || '');
      setBio(data.bio || '');
      // The same resolution the editor uses: the account's value, else this browser's remembered choice, else live.
      const accountMode = data.editorMode === 'live' || data.editorMode === 'source' ? data.editorMode : null;
      setEditorMode(accountMode ?? readStoredEditorMode() ?? 'live');
    } else {
      setError(profileQuery.error.message || 'Failed to load profile');
    }
  }
  const loading = !hydrated;

  // The server re-checks a display name only when it changes, so the browser does the same: a
  // legacy name that no longer satisfies the rules never blocks saving the bio or the email.
  const nameChanged = displayNameChanged(profile?.fullName, fullName);
  const clientNameError = nameChanged ? displayNameError(fullName) : null;
  const shownNameError = nameError || (nameTouched ? clientNameError : null);

  const handleSubmit = async (e) => {
    e.preventDefault();
    setError(null);
    setMessage(null);
    setNameError(null);

    if (clientNameError) {
      setNameTouched(true);
      return;
    }

    if (newPassword && newPassword !== confirmPassword) {
      setError('New passwords do not match');
      return;
    }

    setSaving(true);
    try {
      const data = { fullName: fullName.trim(), email, bio };
      if (newPassword) {
        data.currentPassword = currentPassword;
        data.newPassword = newPassword;
      }
      const updated = await updateProfile.mutateAsync(data);
      setFullName(updated.fullName ?? data.fullName);
      setCurrentPassword('');
      setNewPassword('');
      setConfirmPassword('');
      setMessage('Profile updated successfully');
      // The live session now carries the new name; re-read it so the sidebar shows it too.
      await refresh();
    } catch (err) {
      const message = err.body?.message || err.message || 'Failed to update profile';
      if (isDisplayNameRejection(err, nameChanged && !newPassword)) {
        setNameError(message);
      } else {
        setError(message);
      }
    } finally {
      setSaving(false);
    }
  };

  // Saves on change, independently of the profile form's Save button: only editorMode is sent.
  const handleEditorModeChange = async (e) => {
    const next = e.target.value;
    const previous = editorMode;
    setError(null);
    setMessage(null);
    setEditorMode(next);
    setSavingEditorMode(true);
    try {
      await updateProfile.mutateAsync({ editorMode: next });
      rememberEditorMode(next, 'server'); // just saved to the account: this browser mirrors the account's value
      setMessage('Default editing mode saved');
    } catch (err) {
      console.warn('[preferences] saving editor mode failed:', err?.message || err);
      setEditorMode(previous);
      setError(err.body?.message || err.message || 'Failed to save default editing mode');
    } finally {
      setSavingEditorMode(false);
    }
  };

  const handleDeleteAccount = async () => {
    setDeleteError(null);
    setDeleting(true);
    try {
      await deleteAccount.mutateAsync(confirmName);
      await logout();
      navigate(HOME_PATH);
    } catch (err) {
      setDeleteError(err.body?.message || err.message || 'Failed to delete account');
    } finally {
      setDeleting(false);
    }
  };

  if (!user || !user.authenticated) return null;

  if (loading) {
    return (
      <div style={{ padding: 'var(--space-xl)', textAlign: 'center', color: 'var(--text-muted)' }}>
        Loading profile...
      </div>
    );
  }

  const labelStyle = {
    display: 'block',
    fontSize: '0.8rem',
    fontWeight: 500,
    color: 'var(--text-muted)',
    marginBottom: 'var(--space-xs)',
    fontFamily: 'var(--font-ui)',
  };

  const inputStyle = {
    width: '100%',
    padding: 'var(--space-sm) var(--space-md)',
    border: '1px solid var(--border)',
    borderRadius: 'var(--radius-md)',
    fontSize: '1rem',
    background: 'var(--bg)',
    color: 'var(--text)',
    fontFamily: 'var(--font-ui)',
  };

  const readOnlyStyle = {
    ...inputStyle,
    background: 'var(--bg-sidebar)',
    color: 'var(--text-muted)',
    cursor: 'not-allowed',
  };

  const fieldStyle = {
    marginBottom: 'var(--space-md)',
  };

  const helpStyle = {
    margin: 'var(--space-xs) 0 0',
    fontSize: '0.75rem',
    color: 'var(--text-muted)',
    fontFamily: 'var(--font-ui)',
  };

  const fieldErrorStyle = {
    ...helpStyle,
    color: 'var(--color-danger, #ef4444)',
  };

  return (
    <div style={{ maxWidth: '560px', margin: '0 auto', padding: 'var(--space-xl)' }}>
      <h1 style={{
        fontFamily: 'var(--font-display)',
        fontSize: '2rem',
        fontWeight: 700,
        marginBottom: 'var(--space-xs)',
        color: 'var(--text)',
      }}>
        Preferences
      </h1>
      <p style={{
        color: 'var(--text-muted)',
        fontSize: '0.9rem',
        marginBottom: 'var(--space-xl)',
        fontFamily: 'var(--font-ui)',
      }}>
        Manage your account settings and password.
      </p>

      {message && (
        <div style={{
          background: 'var(--sage-light)',
          border: '1px solid var(--sage)',
          color: 'var(--sage)',
          padding: 'var(--space-sm) var(--space-md)',
          borderRadius: 'var(--radius-md)',
          fontSize: '0.875rem',
          marginBottom: 'var(--space-lg)',
        }}>
          {message}
        </div>
      )}

      {error && (
        <div className="error-banner" style={{ marginBottom: 'var(--space-lg)' }}>
          {error}
        </div>
      )}

      <form onSubmit={handleSubmit}>
        <fieldset style={{
          border: '1px solid var(--border)',
          borderRadius: 'var(--radius-lg)',
          padding: 'var(--space-lg)',
          marginBottom: 'var(--space-lg)',
        }}>
          <legend style={{
            fontFamily: 'var(--font-display)',
            fontSize: '1.1rem',
            fontWeight: 600,
            padding: '0 var(--space-sm)',
            color: 'var(--text)',
          }}>
            Profile Information
          </legend>

          <div style={fieldStyle}>
            <label htmlFor="pref-login-name" style={labelStyle}>Login name</label>
            <input
              id="pref-login-name"
              type="text"
              value={profile?.loginName || ''}
              readOnly
              aria-describedby="pref-login-name-help"
              style={readOnlyStyle}
            />
            <p id="pref-login-name-help" style={helpStyle}>
              You sign in with this. Only you and administrators can see it; everyone else sees your display name.
            </p>
          </div>

          <div style={fieldStyle}>
            <label style={labelStyle}>Wiki Name</label>
            <input
              type="text"
              value={profile?.wikiName || ''}
              readOnly
              style={readOnlyStyle}
            />
          </div>

          <div style={fieldStyle}>
            <label htmlFor="pref-display-name" style={labelStyle}>Display name</label>
            <input
              id="pref-display-name"
              type="text"
              value={fullName}
              onChange={e => { setFullName(e.target.value); setNameError(null); }}
              onBlur={() => setNameTouched(true)}
              autoComplete="nickname"
              aria-required="true"
              aria-invalid={shownNameError ? 'true' : undefined}
              aria-describedby={shownNameError ? 'pref-display-name-error' : 'pref-display-name-help'}
              style={shownNameError
                ? { ...inputStyle, borderColor: 'var(--color-danger, #ef4444)' }
                : inputStyle}
            />
            {shownNameError ? (
              <div
                id="pref-display-name-error"
                role="alert"
                data-testid="display-name-error"
                style={fieldErrorStyle}
              >
                {shownNameError}
              </div>
            ) : (
              <p id="pref-display-name-help" style={helpStyle}>
                The name other people see on your edits, comments and mentions. Required; 2 to 64
                characters; no &ldquo;@&rdquo;; and not already used by someone else.
              </p>
            )}
          </div>

          <div style={fieldStyle}>
            <label style={labelStyle}>Email</label>
            <input
              type="email"
              value={email}
              onChange={e => setEmail(e.target.value)}
              style={inputStyle}
            />
          </div>

          <div style={fieldStyle}>
            <label style={labelStyle}>Bio</label>
            <textarea
              value={bio}
              onChange={e => setBio(e.target.value)}
              maxLength={1000}
              rows={4}
              style={{
                ...inputStyle,
                resize: 'vertical',
                minHeight: '80px',
              }}
              placeholder="Tell others about yourself..."
            />
            <div style={{
              fontSize: '0.75rem',
              color: bio.length > 950 ? 'var(--color-danger, #ef4444)' : 'var(--text-muted)',
              textAlign: 'right',
              marginTop: 'var(--space-xs)',
            }}>
              {bio.length} / 1000
            </div>
          </div>
        </fieldset>

        <fieldset style={{
          border: '1px solid var(--border)',
          borderRadius: 'var(--radius-lg)',
          padding: 'var(--space-lg)',
          marginBottom: 'var(--space-lg)',
        }}>
          <legend style={{
            fontFamily: 'var(--font-display)',
            fontSize: '1.1rem',
            fontWeight: 600,
            padding: '0 var(--space-sm)',
            color: 'var(--text)',
          }}>
            Change Password
          </legend>

          <p style={{
            fontSize: '0.8rem',
            color: 'var(--text-muted)',
            marginBottom: 'var(--space-md)',
          }}>
            Leave blank to keep your current password.
          </p>

          <div style={fieldStyle}>
            <label style={labelStyle}>Current Password</label>
            <input
              type="password"
              value={currentPassword}
              onChange={e => setCurrentPassword(e.target.value)}
              style={inputStyle}
              autoComplete="current-password"
            />
          </div>

          <div style={fieldStyle}>
            <label style={labelStyle}>New Password</label>
            <input
              type="password"
              value={newPassword}
              onChange={e => setNewPassword(e.target.value)}
              style={inputStyle}
              autoComplete="new-password"
            />
          </div>

          <div style={fieldStyle}>
            <label style={labelStyle}>Confirm New Password</label>
            <input
              type="password"
              value={confirmPassword}
              onChange={e => setConfirmPassword(e.target.value)}
              style={inputStyle}
              autoComplete="new-password"
            />
          </div>
        </fieldset>

        <button
          type="submit"
          className="btn btn-primary"
          disabled={saving}
          style={{
            width: '100%',
            justifyContent: 'center',
            padding: 'var(--space-sm) var(--space-lg)',
          }}
        >
          {saving ? 'Saving...' : 'Save Changes'}
        </button>
      </form>

      <fieldset style={{
        border: '1px solid var(--border)',
        borderRadius: 'var(--radius-lg)',
        padding: 'var(--space-lg)',
        marginTop: 'var(--space-lg)',
      }}>
        <legend style={{
          fontFamily: 'var(--font-display)',
          fontSize: '1.1rem',
          fontWeight: 600,
          padding: '0 var(--space-sm)',
          color: 'var(--text)',
        }}>
          Editor
        </legend>
        <div style={fieldStyle}>
          <label htmlFor="pref-editor-mode" style={labelStyle}>Default editing mode</label>
          <select
            id="pref-editor-mode"
            aria-label="Default editing mode"
            value={editorMode}
            onChange={handleEditorModeChange}
            disabled={savingEditorMode}
            style={inputStyle}
          >
            <option value="live">Rich</option>
            <option value="source">Source</option>
          </select>
          <p style={helpStyle}>
            Which editor opens when you edit a page. Saved as soon as you change it.
          </p>
        </div>
      </fieldset>

      <fieldset style={{
        border: '1px solid var(--border)',
        borderRadius: 'var(--radius-lg)',
        padding: 'var(--space-lg)',
        marginTop: 'var(--space-lg)',
      }}>
        <legend style={{
          fontFamily: 'var(--font-display)',
          fontSize: '1.1rem',
          fontWeight: 600,
          padding: '0 var(--space-sm)',
          color: 'var(--text)',
        }}>
          Reader analytics
        </legend>
        <div style={fieldStyle}>
          <label htmlFor="pref-count-my-visits" style={{ ...labelStyle, display: 'flex', gap: 'var(--space-sm)', alignItems: 'center' }}>
            <input
              id="pref-count-my-visits"
              type="checkbox"
              checked={countMe}
              onChange={(e) => { setCountMyVisits(e.target.checked); setCountMe(e.target.checked); }}
            />
            Count my visits from this browser
          </label>
          <p style={helpStyle}>
            A browser that has signed in is left out of the wiki's reader numbers, even after you sign out. Tick this
            to count your own visits from this browser again.
          </p>
        </div>
      </fieldset>

      <MyApiKeys />

      {/* ------------------------------------------------------------------ */}
      {/* Delete account — danger zone                                         */}
      {/* ------------------------------------------------------------------ */}
      <div style={{
        marginTop: 'var(--space-xl)',
        borderTop: '2px solid var(--color-danger, #ef4444)',
        paddingTop: 'var(--space-lg)',
      }}>
        <h2 style={{
          fontFamily: 'var(--font-display)',
          fontSize: '1.1rem',
          fontWeight: 600,
          color: 'var(--color-danger, #ef4444)',
          marginBottom: 'var(--space-sm)',
        }}>
          Danger Zone
        </h2>

        <p style={{
          fontSize: '0.85rem',
          color: 'var(--text-muted)',
          marginBottom: 'var(--space-md)',
          fontFamily: 'var(--font-ui)',
        }}>
          Deleting your account is permanent and cannot be undone. Your past page
          contributions will remain on the wiki and will continue to be attributed
          to your username.
        </p>

        {!showDeleteSection ? (
          <button
            type="button"
            data-testid="delete-account-button"
            onClick={() => setShowDeleteSection(true)}
            style={{
              padding: 'var(--space-sm) var(--space-md)',
              border: '1px solid var(--color-danger, #ef4444)',
              borderRadius: 'var(--radius-md)',
              background: 'transparent',
              color: 'var(--color-danger, #ef4444)',
              fontFamily: 'var(--font-ui)',
              fontSize: '0.9rem',
              cursor: 'pointer',
              fontWeight: 500,
            }}
          >
            Delete my account
          </button>
        ) : (
          <div style={{
            border: '1px solid var(--color-danger, #ef4444)',
            borderRadius: 'var(--radius-lg)',
            padding: 'var(--space-lg)',
            background: 'var(--bg)',
          }}>
            <p style={{
              fontSize: '0.85rem',
              color: 'var(--text)',
              marginBottom: 'var(--space-md)',
              fontFamily: 'var(--font-ui)',
            }}>
              To confirm, type your login name <strong>{profile?.loginName}</strong> below.
            </p>

            {deleteError && (
              <div
                data-testid="delete-error"
                className="error-banner"
                style={{ marginBottom: 'var(--space-md)' }}
              >
                {deleteError}
              </div>
            )}

            <div style={{ marginBottom: 'var(--space-md)' }}>
              <label style={labelStyle}>Login Name</label>
              <input
                data-testid="delete-confirm-input"
                type="text"
                value={confirmName}
                onChange={e => setConfirmName(e.target.value)}
                style={inputStyle}
                autoComplete="off"
                spellCheck="false"
                placeholder={profile?.loginName || ''}
              />
            </div>

            <div style={{ display: 'flex', gap: 'var(--space-sm)' }}>
              <button
                type="button"
                data-testid="delete-confirm-button"
                disabled={confirmName !== (profile?.loginName || '') || deleting}
                onClick={handleDeleteAccount}
                style={{
                  padding: 'var(--space-sm) var(--space-md)',
                  border: 'none',
                  borderRadius: 'var(--radius-md)',
                  background: confirmName === (profile?.loginName || '') && !deleting
                    ? 'var(--color-danger, #ef4444)'
                    : 'var(--bg-sidebar)',
                  color: confirmName === (profile?.loginName || '') && !deleting
                    ? '#fff'
                    : 'var(--text-muted)',
                  fontFamily: 'var(--font-ui)',
                  fontSize: '0.9rem',
                  cursor: confirmName === (profile?.loginName || '') && !deleting
                    ? 'pointer'
                    : 'not-allowed',
                  fontWeight: 600,
                }}
              >
                {deleting ? 'Deleting…' : 'Permanently delete my account'}
              </button>
              <button
                type="button"
                onClick={() => { setShowDeleteSection(false); setConfirmName(''); setDeleteError(null); }}
                style={{
                  padding: 'var(--space-sm) var(--space-md)',
                  border: '1px solid var(--border)',
                  borderRadius: 'var(--radius-md)',
                  background: 'transparent',
                  color: 'var(--text-muted)',
                  fontFamily: 'var(--font-ui)',
                  fontSize: '0.9rem',
                  cursor: 'pointer',
                }}
              >
                Cancel
              </button>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
