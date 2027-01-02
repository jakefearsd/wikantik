import ToolConfirm from '../../tools/ToolConfirm';
import { useToolScope } from '../../tools/ToolScope';

// ConfirmDialog.jsx
// Shared modal confirmation dialog for destructive/impactful admin actions: render it
// while a confirmation is pending and unmount it from `onConfirm`/`onCancel`. A click on
// the overlay counts as cancel. `message` is any node; `danger` styles the confirm button
// as destructive (default true).
export default function ConfirmDialog({
  title = 'Confirm',
  message,
  confirmLabel = 'Continue',
  cancelLabel = 'Cancel',
  danger = true,
  onConfirm,
  onCancel,
}) {
  const tool = useToolScope();
  if (tool) {
    return (
      <ToolConfirm title={title} confirmLabel={confirmLabel} cancelLabel={cancelLabel} danger={danger} onConfirm={onConfirm} onCancel={onCancel}>
        <p>{message}</p>
      </ToolConfirm>
    );
  }
  return (
    <div className="modal-overlay" onClick={onCancel}>
      <div className="modal-content admin-modal" role="dialog" onClick={(e) => e.stopPropagation()}>
        <h2 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-md)' }}>
          {title}
        </h2>
        <p style={{ marginBottom: 'var(--space-lg)' }}>{message}</p>
        <div className="admin-actions-row">
          <button
            className={`btn btn-primary${danger ? ' btn-danger' : ''}`}
            onClick={onConfirm}
          >
            {confirmLabel}
          </button>
          <button className="btn btn-ghost" onClick={onCancel}>{cancelLabel}</button>
        </div>
      </div>
    </div>
  );
}
