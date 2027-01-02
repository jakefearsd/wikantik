import Button from '../design-system/Button';
import FormDialog from '../design-system/FormDialog';

/**
 * The dialog that asks before an act. `title` names the act and its thing ("Delete ada?"), `children` say what goes
 * with it, `confirmLabel` is the act in words. `error` says why the last try failed and stays until the next one.
 * While `busy` it neither acts twice nor closes.
 */
export default function ToolConfirm({ title, children, confirmLabel, cancelLabel = 'Cancel', danger = true, busy = false, error, onConfirm, onCancel }) {
  return (
    <FormDialog title={title} onClose={busy ? () => {} : onCancel}>
      <div className="tool-dialog-text">{children}</div>
      {error && <div className="error-banner" role="alert">{error}</div>}
      <div className="modal-actions">
        <Button variant="subtle" onClick={onCancel} disabled={busy}>{cancelLabel}</Button>
        <Button variant={danger ? 'danger' : 'primary'} onClick={onConfirm} loading={busy}>{confirmLabel}</Button>
      </div>
    </FormDialog>
  );
}
