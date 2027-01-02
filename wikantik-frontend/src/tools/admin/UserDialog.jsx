import Button from '../../design-system/Button';
import FormDialog from '../../design-system/FormDialog';
import TextArea from '../../design-system/TextArea';
import TextField from '../../design-system/TextField';
import { useUserForm } from '../../components/admin/useUserForm';

const BIO_LIMIT = 1000;
const PASSWORD_MIN = 8;

/** The form of a new account, or of an existing one when `user` is given. Render it while it is open. */
export default function UserDialog({ user, onClose, onSave }) {
  const { isEdit, form, saving, error, shownNameError, setNameTouched, handleSubmit, set, setName } =
    useUserForm({ user, isOpen: true, onClose, onSave });
  const field = (key) => ({ value: form[key], onChange: (value) => set(key)({ target: { value } }) });
  const length = form.password.length;

  return (
    <FormDialog title={isEdit ? `Edit ${user.fullName || user.loginName}` : 'New user'} onClose={onClose}>
      {error && <div className="error-banner" role="alert">{error}</div>}
      <form className="tool-form" onSubmit={handleSubmit}>
        <TextField label="Login name" {...field('loginName')} disabled={isEdit} required autoFocus={!isEdit}
          hint="Used to sign in and in access rules. Only administrators and the account owner see it." />
        <TextField label={<>Display name<span className="ui-field-required" aria-hidden="true">*</span></>}
          value={form.fullName} onChange={(value) => setName({ target: { value } })} onBlur={() => setNameTouched(true)}
          autoFocus={isEdit} aria-required="true" error={shownNameError}
          hint="What other people see. 2 to 64 characters, no “@”, and nobody else may have it." />
        <TextField label="Email" type="email" {...field('email')} />
        <TextArea label="Bio" {...field('bio')} rows={3} maxLength={BIO_LIMIT} hint={`${form.bio.length} of ${BIO_LIMIT} characters`} />
        <TextField label={isEdit ? 'New password' : 'Password'} type="password" autoComplete="new-password" {...field('password')}
          required={!isEdit} minLength={PASSWORD_MIN}
          hint={isEdit && length === 0 ? 'Leave it empty to keep the present one.' : `${length} of at least ${PASSWORD_MIN} characters`} />
        <div className="modal-actions">
          <Button variant="subtle" onClick={onClose}>Cancel</Button>
          <Button variant="primary" type="submit" loading={saving}>{isEdit ? 'Save changes' : 'Create user'}</Button>
        </div>
      </form>
    </FormDialog>
  );
}
